package com.rakah.counter

import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.Rect
import android.graphics.Typeface
import java.io.File
import java.nio.ByteBuffer
import kotlin.math.floor
import kotlin.math.hypot
import kotlin.math.roundToInt
import kotlin.math.sqrt

/** The values chosen in the design preview. Pixel values are for a 1080-px-wide screen. */
object Design {
    const val SEED = 11
    const val BIG_MAX = 0.76f
    const val BIG_MIN = 0.58f
    const val FILL_MIN = 0.02f
    const val GAP = 2
    const val TILT = 27f
    const val HARAKAT_ON_BIG = 0.5f
    const val SAME_APART = 1.2f
    const val OPACITY = 4          // big letters, out of 255
    const val FILLER_OPACITY = 16  // fillers, out of 255
    const val TOP_ZONE = 0.33f
    const val BOTTOM_ZONE = 0.25f
    const val EDGE_BLUR = 15f
    const val TOP_DIM = 0.35f
    const val BOTTOM_DIM = 0.35f
    const val DEPTH = 0.35f        // share of letters that are blurred ("far")
    const val FAR_BLUR = 13f
    const val DRIFT = 18f          // px per second, right → left
    const val PARTICLES = 5000
    const val PARTICLE_SIZE = 1.9f
    const val DURATION_MS = 1400L
    const val VERSION = 1          // bump to rebuild cached patterns

    val BIG = listOf("ب","ح","ع","م","ن","ه","و","ي","ص","ط","ل","ك","ق","س","ر","د","ف","ج","ا","لا","هـ","سـ","حـ","عـ")
    val HARAKAT = listOf("َ", "ُ", "ِ", "ّ", "ْ", "ً", "ٌ", "ٍ")
    val FILLERS = listOf("ﹶ","ﹸ","ﹺ","ﹼ","ﹾ","ﹰ","ﹲ","ﹴ",
                         "ع","ح","ه","ط","ء","ص","م","۞","۩")
}

/** Small seeded random generator (same algorithm as the design preview). */
class Rng(seed: Int) {
    private var a = seed
    fun next(): Double {
        a += 0x6D2B79F5
        var t = (a xor (a ushr 15)) * (1 or a)
        t = (t + ((t xor (t ushr 7)) * (61 or t))) xor t
        return ((t xor (t ushr 14)).toLong() and 0xFFFFFFFFL) / 4294967296.0
    }
    fun <T> pick(list: List<T>): T = list[(next() * list.size).toInt().coerceIn(0, list.size - 1)]
}

/**
 * Builds the background: Thuluth letters packed so they may touch but never overlap,
 * no same letter near the same letter, fillers in the gaps, tiling seamlessly left/right.
 * The result is one alpha ("ink") bitmap that already contains the depth blur and the
 * blurred top/bottom zones. It is drawn in the theme color, so themes switch instantly.
 */
class PatternBuilder(private val w: Int, private val h: Int, private val font: Typeface) {

    data class Glyph(val t: String, val key: String, val px: Float, val rot: Float,
                     val x: Float, val y: Float, val big: Boolean, val far: Boolean)

    private val g = 4
    private val gw = (w + g - 1) / g
    private val gh = (h + g - 1) / g
    private val occ = ByteArray(gw * gh)
    private val paint = Paint(Paint.ANTI_ALIAS_FLAG).apply { typeface = font; color = Color.WHITE }
    private val bounds = Rect()
    private val unit = w / 1080f

    /** Draws text with its visual center at (x, y), rotated. Used for masks and final art alike. */
    private fun drawCentered(c: Canvas, p: Paint, t: String, size: Float, rot: Float, x: Float, y: Float) {
        p.textSize = size
        p.getTextBounds(t, 0, t.length, bounds)
        c.save(); c.translate(x, y); c.rotate(Math.toDegrees(rot.toDouble()).toFloat())
        c.drawText(t, -bounds.exactCenterX(), -bounds.exactCenterY(), p)
        c.restore()
    }

    private fun dilate(on: BooleanArray, size: Int, r: Int): BooleanArray {
        val tmp = BooleanArray(on.size); val out = BooleanArray(on.size)
        for (y in 0 until size) for (x in 0 until size) {
            var hit = false
            for (dx in -r..r) { val xx = x + dx; if (xx in 0 until size && on[y * size + xx]) { hit = true; break } }
            tmp[y * size + x] = hit
        }
        for (y in 0 until size) for (x in 0 until size) {
            var hit = false
            for (dy in -r..r) { val yy = y + dy; if (yy in 0 until size && tmp[yy * size + x]) { hit = true; break } }
            out[y * size + x] = hit
        }
        return out
    }

    private fun tryPlace(t: String, px: Float, rot: Float, cx: Float, cy: Float, gap: Int): Boolean {
        val s = px / g
        paint.textSize = s
        paint.getTextBounds(t, 0, t.length, bounds)
        if (bounds.isEmpty) return false
        val r = (hypot(bounds.width().toFloat(), bounds.height().toFloat()) / 2).toInt() + gap + 2
        val size = r * 2
        val bmp = Bitmap.createBitmap(size, size, Bitmap.Config.ALPHA_8)
        drawCentered(Canvas(bmp), paint, t, s, rot, r.toFloat(), r.toFloat())
        val rb = bmp.rowBytes
        val buf = ByteArray(rb * size)
        bmp.copyPixelsToBuffer(ByteBuffer.wrap(buf)); bmp.recycle()
        val on = BooleanArray(size * size)
        var any = false
        for (y in 0 until size) for (x in 0 until size)
            if ((buf[y * rb + x].toInt() and 0xFF) > 30) { on[y * size + x] = true; any = true }
        if (!any) return false
        val gx0 = (cx / g).roundToInt() - r
        val gy0 = (cy / g).roundToInt() - r
        // cheap test of the glyph itself first; only spend time on the gap halo if that passes
        for (y in 0 until size) {
            val gy = gy0 + y; if (gy < 0 || gy >= gh) continue
            for (x in 0 until size) if (on[y * size + x] && occ[gy * gw + Math.floorMod(gx0 + x, gw)].toInt() != 0) return false
        }
        val test = if (gap > 0) dilate(on, size, gap) else on
        for (y in 0 until size) {
            val gy = gy0 + y; if (gy < 0 || gy >= gh) continue
            for (x in 0 until size) if (test[y * size + x] && occ[gy * gw + Math.floorMod(gx0 + x, gw)].toInt() != 0) return false
        }
        for (y in 0 until size) {
            val gy = gy0 + y; if (gy < 0 || gy >= gh) continue
            for (x in 0 until size) if (on[y * size + x]) occ[gy * gw + Math.floorMod(gx0 + x, gw)] = 1
        }
        return true
    }

    private fun lettersNear(out: List<Glyph>, x: Float, y: Float, px: Float): Set<String> {
        val used = HashSet<String>()
        for (p in out) {
            var dx = kotlin.math.abs(p.x - x); dx = minOf(dx, w - dx)
            val dy = p.y - y
            val lim = (p.px + px) * 0.5f * Design.SAME_APART
            if (dx < lim && kotlin.math.abs(dy) < lim && dx * dx + dy * dy < lim * lim) used.add(p.key)
        }
        return used
    }

    fun layout(): List<Glyph> {
        val rnd = Rng(Design.SEED)
        val out = ArrayList<Glyph>()
        fun tilt() = ((rnd.next() * 2 - 1) * Design.TILT * Math.PI / 180).toFloat()
        fun far() = rnd.next() < Design.DEPTH

        val steps = 7
        for (s in 0 until steps) {
            val frac = Design.BIG_MAX + (Design.BIG_MIN - Design.BIG_MAX) * (s / (steps - 1f))
            repeat(40 + s * 40) {
                val px = (w * frac * (0.9 + rnd.next() * 0.2)).toFloat()
                val x = (rnd.next() * w).toFloat(); val y = (rnd.next() * h).toFloat(); val rot = tilt()
                val near = lettersNear(out, x, y, px)
                val pool = Design.BIG.filter { it !in near }
                if (pool.isEmpty()) return@repeat
                val key = rnd.pick(pool)
                val t = if (rnd.next() < Design.HARAKAT_ON_BIG) key + rnd.pick(Design.HARAKAT) else key
                if (tryPlace(t, px, rot, x, y, Design.GAP)) out.add(Glyph(t, key, px, rot, x, y, true, far()))
            }
        }
        var frac = minOf(Design.BIG_MIN * 0.6f, 0.12f)
        val fgap = if (Design.GAP > 0) maxOf(1, Design.GAP - 1) else 0
        while (frac >= Design.FILL_MIN) {
            repeat((300 * (0.12f / frac)).roundToInt()) {
                val px = (w * frac * (0.85 + rnd.next() * 0.3)).toFloat()
                val x = (rnd.next() * w).toFloat(); val y = (rnd.next() * h).toFloat(); val rot = tilt()
                val near = lettersNear(out, x, y, px)
                val pool = Design.FILLERS.filter { it !in near }
                if (pool.isEmpty()) return@repeat
                val t = rnd.pick(pool)
                if (tryPlace(t, px, rot, x, y, fgap)) out.add(Glyph(t, t, px, rot, x, y, false, far()))
            }
            frac *= 0.8f
        }
        return out
    }

    // ---------------- rendering to one ink layer ----------------

    /** Ink values are scaled so 255 = a filler at full strength (Design.FILLER_OPACITY). */
    fun render(glyphs: List<Glyph>): ByteArray {
        val far = Bitmap.createBitmap(w, h, Bitmap.Config.ALPHA_8)
        val near = Bitmap.createBitmap(w, h, Bitmap.Config.ALPHA_8)
        val cf = Canvas(far); val cn = Canvas(near)
        val p = Paint(Paint.ANTI_ALIAS_FLAG).apply { typeface = font; color = Color.WHITE }
        val bigA = 255f * Design.OPACITY / Design.FILLER_OPACITY
        for (gl in glyphs) {
            var a = if (gl.big) bigA else 255f
            if (gl.far) a *= 0.75f
            p.alpha = a.roundToInt().coerceIn(0, 255)
            for (ox in intArrayOf(-w, 0, w)) {
                val x = gl.x + ox
                if (x < -gl.px * 1.6f || x > w + gl.px * 1.6f) continue
                drawCentered(if (gl.far) cf else cn, p, gl.t, gl.px, gl.rot, x, gl.y)
            }
        }
        val farInk = toInts(far); far.recycle()
        val nearInk = toInts(near); near.recycle()
        gaussian(farInk, Design.FAR_BLUR * unit)
        val ink = IntArray(w * h) { farInk[it] + nearInk[it] }
        val blurred = ink.copyOf()
        gaussian(blurred, Design.EDGE_BLUR * unit)
        val out = ByteArray(w * h)
        for (y in 0 until h) {
            val m = zoneMask(y / h.toFloat())
            val row = y * w
            for (x in 0 until w) {
                val v = ink[row + x] * (1 - m) + blurred[row + x] * m
                out[row + x] = (v / 256f).roundToInt().coerceIn(0, 255).toByte()
            }
        }
        return out
    }

    private fun toInts(b: Bitmap): IntArray {
        val rb = b.rowBytes
        val buf = ByteArray(rb * h); b.copyPixelsToBuffer(ByteBuffer.wrap(buf))
        val out = IntArray(w * h)
        for (y in 0 until h) for (x in 0 until w) out[y * w + x] = (buf[y * rb + x].toInt() and 0xFF) * 256
        return out
    }

    /** 1 = fully blurred. Top zone eases out by TOP_ZONE, bottom zone eases in over the last BOTTOM_ZONE. */
    private fun zoneMask(t: Float): Float {
        val top = Design.TOP_ZONE; val bz = Design.BOTTOM_ZONE; val b = 1 - bz
        val mt = when { top <= 0 -> 0f; t <= top * 0.35f -> 1f; t >= top -> 0f
                        else -> 1 - (t - top * 0.35f) / (top * 0.65f) }
        val mb = when { bz <= 0 -> 0f; t <= b -> 0f; t >= b + bz * 0.5f -> 1f
                        else -> (t - b) / (bz * 0.5f) }
        return maxOf(mt, mb)
    }

    /** Gaussian blur approximated by 3 box blurs. Wraps left/right (seamless drift), clamps top/bottom. */
    private fun gaussian(a: IntArray, sigma: Float) {
        if (sigma < 0.5f) return
        val tmp = IntArray(a.size)
        for (box in boxes(sigma)) {
            val r = (box - 1) / 2
            boxH(a, tmp, r); boxV(tmp, a, r)
        }
    }

    private fun boxes(sigma: Float, n: Int = 3): IntArray {
        val wIdeal = sqrt(12.0 * sigma * sigma / n + 1)
        var wl = floor(wIdeal).toInt(); if (wl % 2 == 0) wl--
        val wu = wl + 2
        val mIdeal = (12.0 * sigma * sigma - n * wl * wl - 4.0 * n * wl - 3.0 * n) / (-4.0 * wl - 4)
        val m = mIdeal.roundToInt()
        return IntArray(n) { if (it < m) wl else wu }
    }

    private fun boxH(src: IntArray, dst: IntArray, r: Int) {
        val d = 2 * r + 1
        for (y in 0 until h) {
            val row = y * w
            var sum = 0L
            for (k in -r..r) sum += src[row + Math.floorMod(k, w)]
            for (x in 0 until w) {
                dst[row + x] = (sum / d).toInt()
                sum += src[row + Math.floorMod(x + r + 1, w)] - src[row + Math.floorMod(x - r, w)]
            }
        }
    }

    private fun boxV(src: IntArray, dst: IntArray, r: Int) {
        val d = 2 * r + 1
        for (x in 0 until w) {
            var sum = 0L
            for (k in -r..r) sum += src[k.coerceIn(0, h - 1) * w + x]
            for (y in 0 until h) {
                dst[y * w + x] = (sum / d).toInt()
                sum += src[(y + r + 1).coerceIn(0, h - 1) * w + x] - src[(y - r).coerceIn(0, h - 1) * w + x]
            }
        }
    }

    companion object {
        /** Returns the ink layer for this screen size, from cache or freshly built. */
        fun inkBitmap(cacheDir: File, w: Int, h: Int, font: Typeface): Bitmap {
            val file = File(cacheDir, "pattern-v${Design.VERSION}-${w}x$h.bin")
            val bytes = runCatching { file.readBytes() }.getOrNull()?.takeIf { it.size == w * h }
                ?: PatternBuilder(w, h, font).let { b -> b.render(b.layout()) }.also { runCatching { file.writeBytes(it) } }
            val bmp = Bitmap.createBitmap(w, h, Bitmap.Config.ALPHA_8)
            val rb = bmp.rowBytes
            if (rb == w) bmp.copyPixelsFromBuffer(ByteBuffer.wrap(bytes))
            else {
                val padded = ByteArray(rb * h)
                for (y in 0 until h) System.arraycopy(bytes, y * w, padded, y * rb, w)
                bmp.copyPixelsFromBuffer(ByteBuffer.wrap(padded))
            }
            return bmp
        }
    }
}
