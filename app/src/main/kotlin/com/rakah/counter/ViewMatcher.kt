package com.rakah.counter

import kotlin.math.sqrt

/**
 * Remembers the *shape* of what the camera sees when nothing is over the phone
 * (ceiling, lamp, corners) and reports how similar the current view is to it.
 *
 * Every frame is reduced to a small grid and normalized (mean removed, contrast
 * scaled to 1), so overall brightness and the camera's auto-exposure do not matter:
 * only the pattern does. A body close over the camera destroys the pattern → ~0.
 */
class ViewMatcher {
    companion object { const val GW = 32; const val GH = 24; private const val N = GW * GH }

    private var ref: FloatArray? = null
    @Volatile var learnRequested = true
    private var learning = false
    private var learnCount = 0
    private val acc = FloatArray(N)
    val hasReference get() = ref != null

    /** Average a Y (luma) plane into a GW x GH grid. */
    fun grid(buf: java.nio.ByteBuffer, w: Int, h: Int, rowStride: Int, pixelStride: Int): FloatArray {
        val g = FloatArray(N)
        val bw = w / GW; val bh = h / GH
        for (gy in 0 until GH) for (gx in 0 until GW) {
            var s = 0; var n = 0
            var y = gy * bh
            while (y < (gy + 1) * bh) {
                var x = gx * bw
                while (x < (gx + 1) * bw) { s += buf.get(y * rowStride + x * pixelStride).toInt() and 0xFF; n++; x += 3 }
                y += 3
            }
            g[gy * GW + gx] = if (n > 0) s.toFloat() / n else 0f
        }
        return g
    }

    /** Returns null when the view is almost uniform (fully covered / no detail). */
    private fun normalize(v: FloatArray): FloatArray? {
        val mean = v.average().toFloat()
        var ss = 0f
        for (x in v) ss += (x - mean) * (x - mean)
        val std = sqrt(ss / v.size)
        if (std < 2.5f) return null
        return FloatArray(v.size) { (v[it] - mean) / std }
    }

    /**
     * Similarity to the remembered empty view: ~1 = same view, ~0 = blocked.
     * NaN while learning / before a reference exists.
     */
    fun match(grid: FloatArray): Float {
        if (learnRequested) { learnRequested = false; learning = true; learnCount = 0; acc.fill(0f) }
        val v = normalize(grid)
        if (learning) {
            if (v != null) { for (i in 0 until N) acc[i] += v[i]; learnCount++ }
            if (learnCount >= 12) { ref = normalize(acc); learning = false }
            return Float.NaN
        }
        val r = ref ?: return Float.NaN
        if (v == null) return 0f
        var dot = 0f
        for (i in 0 until N) dot += v[i] * r[i]
        val c = dot / N
        // Follow slow changes (sunlight moving, lamp turned on) while the view is clear.
        if (c > 0.85f) {
            val blended = FloatArray(N) { r[it] * 0.98f + v[it] * 0.02f }
            normalize(blended)?.let { ref = it }
        }
        return c
    }
}
