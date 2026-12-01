package com.rakah.counter

import android.graphics.ImageFormat
import android.graphics.Rect
import android.graphics.YuvImage
import com.google.mlkit.vision.face.Face
import java.io.BufferedOutputStream
import java.io.BufferedWriter
import java.io.ByteArrayOutputStream
import java.io.DataOutputStream
import java.io.File
import java.nio.ByteBuffer

/**
 * Test builds only: records what the camera sees (grayscale, 320x240, ~6 fps) together
 * with what the app concluded for each frame, so a prayer can be replayed on a computer
 * with the tracking drawn on top (tools/render_session.py). Stays on the phone.
 *
 * frames.bin: repeated [int length][JPEG bytes]
 * meta.csv:   one line per frame (see HEADER) and "# t event" lines
 */
class PrayerVideo(root: File) {
    companion object {
        const val W = 320; const val H = 240
        const val INTERVAL_MS = 160L
        const val MAX_MS = 20 * 60_000L           // stop after 20 minutes
        const val HEADER = "idx,t,rot,base,view,face,state,sujood,rakah,armed,sitting,faces"
    }

    private val dir = root
    private var frames: DataOutputStream? = null
    private var meta: BufferedWriter? = null
    private var idx = 0
    private var started = 0L
    private var last = 0L
    val active get() = frames != null

    fun start(name: String, now: Long) {
        stop()
        dir.mkdirs()
        dir.listFiles()?.filter { it.isDirectory }?.sortedBy { it.name }?.dropLast(5)?.forEach { it.deleteRecursively() }
        val d = File(dir, name).apply { mkdirs() }
        frames = DataOutputStream(BufferedOutputStream(File(d, "frames.bin").outputStream(), 1 shl 16))
        meta = File(d, "meta.csv").bufferedWriter().apply { write(HEADER); newLine() }
        idx = 0; started = now; last = 0L
    }

    fun stop() {
        runCatching { frames?.close() }; runCatching { meta?.close() }
        frames = null; meta = null
    }

    fun flush() { runCatching { frames?.flush(); meta?.flush() } }

    /** Returns a JPEG of this frame if it's time for one (call from the camera thread). */
    fun grab(y: ByteBuffer, width: Int, height: Int, rowStride: Int, pixelStride: Int, now: Long): ByteArray? {
        if (!active || now - last < INTERVAL_MS) return null
        if (now - started > MAX_MS) { stop(); return null }
        last = now
        val nv21 = ByteArray(W * H * 3 / 2)
        val sx = width / W.toFloat(); val sy = height / H.toFloat()
        for (r in 0 until H) {
            val row = (r * sy).toInt() * rowStride
            for (c in 0 until W) nv21[r * W + c] = y.get(row + (c * sx).toInt() * pixelStride)
        }
        java.util.Arrays.fill(nv21, W * H, nv21.size, 128.toByte())   // no color
        val out = ByteArrayOutputStream(16_000)
        YuvImage(nv21, ImageFormat.NV21, W, H, null).compressToJpeg(Rect(0, 0, W, H), 60, out)
        return out.toByteArray()
    }

    /** Store a grabbed frame with the app's view of it (main thread). */
    fun write(jpeg: ByteArray, t: Long, rot: Int, base: Int, fullW: Int, faces: List<Face>, tr: SujoodTracker) {
        val f = frames ?: return; val m = meta ?: return
        runCatching {
            f.writeInt(jpeg.size); f.write(jpeg)
            // face boxes and points are in the rotated full-size frame; scale to 320-px width
            val k = W.toFloat() / fullW
            val fs = faces.joinToString("|") { face ->
                val b = face.boundingBox
                val pts = face.allLandmarks.joinToString(";") { "%.0f:%.0f".format(it.position.x * k, it.position.y * k) }
                "%.0f:%.0f:%.0f:%.0f/%s".format(b.left * k, b.top * k, b.right * k, b.bottom * k, pts)
            }
            m.write("$idx,$t,$rot,$base,%.3f,%.3f,${tr.state},${tr.sujoodCount},${tr.displayRakah},${tr.armed},${tr.sittingNow},\"$fs\"".format(tr.view, tr.face))
            m.newLine()
            idx++
        }
    }

    fun event(t: Long, text: String) { meta?.let { runCatching { it.write("# $t $text"); it.newLine() } } }
}
