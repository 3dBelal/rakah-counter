package com.rakah.counter

import android.content.Context
import android.graphics.Bitmap
import android.graphics.BlurMaskFilter
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.LinearGradient
import android.graphics.Paint
import android.graphics.Shader
import android.graphics.Typeface
import android.os.SystemClock
import android.view.View
import java.nio.ByteBuffer
import java.util.concurrent.Executors
import kotlin.math.cos
import kotlin.math.pow
import kotlin.math.sin
import kotlin.random.Random

/** Background and number colors are matched per theme. */
data class Theme(val bg: Int, val number: Int, val label: Int)

val THEMES = listOf(
    Theme(Color.rgb(4, 8, 20), Color.rgb(48, 78, 135), Color.rgb(26, 40, 70)),     // night blue
    Theme(Color.rgb(9, 9, 10), Color.rgb(78, 78, 80), Color.rgb(40, 40, 42)),      // charcoal
    Theme(Color.rgb(12, 5, 20), Color.rgb(98, 70, 140), Color.rgb(50, 36, 72)),    // purple
    Theme(Color.rgb(18, 4, 6), Color.rgb(125, 45, 52), Color.rgb(64, 22, 26)),     // maroon
    Theme(Color.rgb(9, 6, 2), Color.rgb(120, 84, 26), Color.rgb(62, 43, 13)),      // amber
)

private const val ARABIC_DIGITS = "٠١٢٣٤٥٦٧٨٩"
fun arabicNumber(n: Int) = n.toString().map { ARABIC_DIGITS[it - '0'] }.joinToString("")

fun withAlpha(color: Int, a: Float) = Color.argb((a * 255).toInt().coerceIn(0, 255), Color.red(color), Color.green(color), Color.blue(color))

class CounterView(context: Context) : View(context) {

    var tracker: SujoodTracker? = null
    var prayer = Prayer.ISHA
    var theme = THEMES[0]
        set(v) { field = v; shaders = null; invalidate() }
    var debug = false
    var status = ""
    var debugInfo = ""
    var brightness = 0.1f
    var sliderActive = false

    private val quranFont = runCatching { Typeface.createFromAsset(context.assets, "fonts/AmiriQuran.ttf") }.getOrNull() ?: Typeface.SERIF
    private val thuluthFont = runCatching { Typeface.createFromAsset(context.assets, "fonts/LaylaThuluth.ttf") }.getOrNull() ?: quranFont

    // ---------------- background ----------------
    private var ink: Bitmap? = null
    private var inkAlpha = 0f                 // fades the pattern in once it is ready
    private val builder = Executors.newSingleThreadExecutor()
    private var builtFor = 0 to 0
    private var driftX = 0f
    private var lastFrame = 0L
    private val inkPaint = Paint(Paint.FILTER_BITMAP_FLAG)
    private val dimPaint = Paint()
    private var shaders: Pair<Shader, Shader>? = null

    override fun onSizeChanged(w: Int, h: Int, ow: Int, oh: Int) {
        shaders = null
        if (w <= 0 || h <= 0 || builtFor == w to h) return
        builtFor = w to h
        val dir = context.filesDir
        builder.execute {
            val bmp = PatternBuilder.inkBitmap(dir, w, h, thuluthFont)
            post { ink = bmp; inkAlpha = 0f; invalidate() }
        }
    }

    private fun zoneShaders(w: Float, h: Float): Pair<Shader, Shader> {
        val bg = theme.bg
        val top = LinearGradient(0f, 0f, 0f, h * Design.TOP_ZONE,
            intArrayOf(withAlpha(bg, Design.TOP_DIM), withAlpha(bg, Design.TOP_DIM), withAlpha(bg, 0f)),
            floatArrayOf(0f, 0.35f, 1f), Shader.TileMode.CLAMP)
        val y0 = h * (1 - Design.BOTTOM_ZONE)
        val bottom = LinearGradient(0f, y0, 0f, h,
            intArrayOf(withAlpha(bg, 0f), withAlpha(bg, Design.BOTTOM_DIM), withAlpha(bg, Design.BOTTOM_DIM)),
            floatArrayOf(0f, 0.5f, 1f), Shader.TileMode.CLAMP)
        return top to bottom
    }

    // ---------------- number + particles ----------------
    private val numberPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply { textAlign = Paint.Align.CENTER; typeface = quranFont }
    private val labelPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply { textAlign = Paint.Align.CENTER; typeface = quranFont }
    private val dotPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply { strokeCap = Paint.Cap.ROUND }
    private val blurCache = HashMap<Int, BlurMaskFilter>()

    private var shownNumber = -1
    private var oldNumber = -1
    private var animStart = -1L
    private var outP = FloatArray(0)          // per particle: x0, y0, x1, y1, size, delay
    private var inP = FloatArray(0)
    private val buckets = Array(8 * 3) { FloatArray(Design.PARTICLES * 4) }
    private val bucketCount = IntArray(8 * 3)

    private fun numberSize() = height * 0.44f
    private val numBounds = android.graphics.Rect()
    /** Baseline that puts the digit's actual ink centered at mid-screen. */
    private fun numberBaseline(n: Int): Float {
        numberPaint.textSize = numberSize()
        val s = arabicNumber(n)
        numberPaint.getTextBounds(s, 0, s.length, numBounds)
        return height * 0.5f - numBounds.exactCenterY()
    }

    /** Random points inside the number's shape, in screen coordinates. */
    private fun glyphPoints(n: Int, count: Int): FloatArray {
        val w = width; val size = numberSize()
        val top = (height * 0.5f - size).toInt().coerceAtLeast(0)
        val bandH = (size * 2).toInt().coerceAtMost(height - top)
        val bmp = Bitmap.createBitmap(w, bandH, Bitmap.Config.ALPHA_8)
        val c = Canvas(bmp)
        numberPaint.textSize = size; numberPaint.maskFilter = null; numberPaint.alpha = 255
        c.drawText(arabicNumber(n), w / 2f, numberBaseline(n) - top, numberPaint)
        val rb = bmp.rowBytes
        val buf = ByteArray(rb * bandH); bmp.copyPixelsToBuffer(ByteBuffer.wrap(buf)); bmp.recycle()
        val inside = ArrayList<Int>()
        var y = 0
        while (y < bandH) { var x = 0; while (x < w) { if ((buf[y * rb + x].toInt() and 0xFF) > 128) inside.add(y * w + x); x += 2 }; y += 2 }
        val out = FloatArray(count * 2)
        if (inside.isEmpty()) return out
        for (i in 0 until count) {
            val v = inside[Random.nextInt(inside.size)]
            out[i * 2] = (v % w) + Random.nextFloat() * 2
            out[i * 2 + 1] = (v / w) + top + Random.nextFloat() * 2
        }
        return out
    }

    private fun startTransition(from: Int, to: Int) {
        val n = Design.PARTICLES
        val u = width / 1080f
        val a = glyphPoints(from, n); val b = glyphPoints(to, n)
        outP = FloatArray(n * 6); inP = FloatArray(n * 6)
        for (i in 0 until n) {
            var ang = Random.nextFloat() * 6.2832f
            var d = (60 + Random.nextFloat() * 260) * u
            val o = i * 6
            outP[o] = a[i * 2]; outP[o + 1] = a[i * 2 + 1]
            outP[o + 2] = a[i * 2] + cos(ang) * d; outP[o + 3] = a[i * 2 + 1] + sin(ang) * d - 80 * u
            outP[o + 4] = 0.4f + Random.nextFloat() * Random.nextFloat() * Design.PARTICLE_SIZE * 2
            outP[o + 5] = Random.nextFloat() * 0.15f
            ang = Random.nextFloat() * 6.2832f
            d = (150 + Random.nextFloat() * 450) * u
            inP[o] = b[i * 2] + cos(ang) * d; inP[o + 1] = b[i * 2 + 1] + sin(ang) * d
            inP[o + 2] = b[i * 2]; inP[o + 3] = b[i * 2 + 1]
            inP[o + 4] = 0.4f + Random.nextFloat() * Random.nextFloat() * Design.PARTICLE_SIZE * 2
            inP[o + 5] = Random.nextFloat() * 0.25f
        }
        oldNumber = from
        animStart = SystemClock.uptimeMillis()
    }

    private fun blur(r: Float): BlurMaskFilter? {
        val k = r.toInt(); if (k < 1) return null
        return blurCache.getOrPut(k) { BlurMaskFilter(k.toFloat(), BlurMaskFilter.Blur.NORMAL) }
    }

    private fun drawNumber(c: Canvas, n: Int, alpha: Float, blurPx: Float) {
        if (alpha <= 0.01f) return
        numberPaint.textSize = numberSize()
        numberPaint.color = theme.number
        numberPaint.alpha = (alpha * 255).toInt().coerceIn(0, 255)
        numberPaint.maskFilter = blur(blurPx)
        c.drawText(arabicNumber(n), width / 2f, numberBaseline(n), numberPaint)
        numberPaint.maskFilter = null
    }

    private fun clamp01(t: Float) = t.coerceIn(0f, 1f)
    private fun smooth(t: Float) = t * t * (3 - 2 * t)

    private fun collect(arr: FloatArray, p: Float, start: Float, span: Float, outward: Boolean, u: Float) {
        val n = arr.size / 6
        for (i in 0 until n) {
            val o = i * 6
            val t = clamp01((p - start - arr[o + 5]) / span)
            if (t <= 0f || t >= 1f) continue
            val e = if (outward) 1 - (1 - t) * (1 - t) else 1 - (1 - t).pow(3)
            val x = arr[o] + (arr[o + 2] - arr[o]) * e
            val y = arr[o + 1] + (arr[o + 3] - arr[o + 1]) * e
            val a = if (outward) (1 - t) * 0.9f
                    else minOf(1f, t * 2.5f) * (if (t > 0.85f) (1 - t) / 0.15f else 1f) * 0.9f
            val ab = (a * 7.99f).toInt().coerceIn(0, 7)
            val s = arr[o + 4]
            val sb = when { s < 1.2f -> 0; s < 2.4f -> 1; else -> 2 }
            val k = ab * 3 + sb
            val c = bucketCount[k]
            if (c + 2 > buckets[k].size) continue
            buckets[k][c] = x; buckets[k][c + 1] = y
            bucketCount[k] = c + 2
        }
    }

    private fun drawTransition(c: Canvas, p: Float) {
        val u = width / 1080f
        val outT = smooth(clamp01(p / 0.25f))
        drawNumber(c, oldNumber, 1 - outT, 18 * u * outT)
        bucketCount.fill(0)
        collect(outP, p, 0f, 0.45f, true, u)
        collect(inP, p, 0.2f, 0.55f, false, u)
        drawBuckets(c, theme.number, u)
        val inT = smooth(clamp01((p - 0.75f) / 0.25f))
        drawNumber(c, shownNumber, inT, 14 * u * (1 - inT))
    }

    private fun drawBuckets(c: Canvas, color: Int, u: Float) {
        dotPaint.color = color
        val sizes = floatArrayOf(0.8f * u, 1.8f * u, 3.0f * u)
        for (k in buckets.indices) {
            val cnt = bucketCount[k]; if (cnt == 0) continue
            dotPaint.alpha = (((k / 3) + 0.5f) / 8f * 255).toInt()
            dotPaint.strokeWidth = maxOf(1f, sizes[k % 3] * 1.5f)
            c.drawPoints(buckets[k], 0, cnt, dotPaint)
        }
    }

    // ---------------- "التشهد" label: same particle + blur animation as the numbers ----------------
    private val tashahhudText = "التشهد"
    private var labelShown = false
    private var labelAnimStart = -1L
    private var labelAppearing = true
    private var labelP = FloatArray(0)
    private fun labelSize() = height * 0.05f
    private fun labelBaseline() = height * 0.77f

    /** Random points inside the label's letters, in screen coordinates. */
    private fun labelPoints(count: Int): FloatArray {
        val w = width; val size = labelSize()
        val top = (labelBaseline() - size * 1.4f).toInt().coerceAtLeast(0)
        val bandH = (size * 2.2f).toInt().coerceAtMost(height - top)
        val bmp = Bitmap.createBitmap(w, bandH, Bitmap.Config.ALPHA_8)
        val p = Paint(labelPaint).apply { textSize = size; maskFilter = null; alpha = 255 }
        Canvas(bmp).drawText(tashahhudText, w / 2f, labelBaseline() - top, p)
        val rb = bmp.rowBytes
        val buf = ByteArray(rb * bandH); bmp.copyPixelsToBuffer(ByteBuffer.wrap(buf)); bmp.recycle()
        val inside = ArrayList<Int>()
        for (y in 0 until bandH) for (x in 0 until w) if ((buf[y * rb + x].toInt() and 0xFF) > 128) inside.add(y * w + x)
        val out = FloatArray(count * 2)
        if (inside.isEmpty()) return out
        for (i in 0 until count) {
            val v = inside[Random.nextInt(inside.size)]
            out[i * 2] = (v % w) + Random.nextFloat(); out[i * 2 + 1] = (v / w) + top + Random.nextFloat()
        }
        return out
    }

    private fun startLabelAnim(appear: Boolean) {
        val n = 1800; val u = width / 1080f
        val pts = labelPoints(n)
        labelP = FloatArray(n * 6)
        for (i in 0 until n) {
            val o = i * 6
            val ang = Random.nextFloat() * 6.2832f
            if (appear) {        // a cloud gathers into the word
                val d = (120 + Random.nextFloat() * 320) * u
                labelP[o] = pts[i * 2] + cos(ang) * d; labelP[o + 1] = pts[i * 2 + 1] + sin(ang) * d
                labelP[o + 2] = pts[i * 2]; labelP[o + 3] = pts[i * 2 + 1]
                labelP[o + 5] = Random.nextFloat() * 0.25f
            } else {             // the word breaks apart and drifts away
                val d = (50 + Random.nextFloat() * 200) * u
                labelP[o] = pts[i * 2]; labelP[o + 1] = pts[i * 2 + 1]
                labelP[o + 2] = pts[i * 2] + cos(ang) * d; labelP[o + 3] = pts[i * 2 + 1] + sin(ang) * d - 60 * u
                labelP[o + 5] = Random.nextFloat() * 0.15f
            }
            labelP[o + 4] = 0.4f + Random.nextFloat() * Random.nextFloat() * Design.PARTICLE_SIZE * 2
        }
        labelAppearing = appear
        labelAnimStart = SystemClock.uptimeMillis()
    }

    private fun drawLabelWord(c: Canvas, alpha: Float, blurPx: Float) {
        if (alpha <= 0.01f) return
        labelPaint.textSize = labelSize(); labelPaint.color = theme.label
        labelPaint.alpha = (alpha * 255).toInt().coerceIn(0, 255)
        labelPaint.maskFilter = blur(blurPx)
        c.drawText(tashahhudText, width / 2f, labelBaseline(), labelPaint)
        labelPaint.maskFilter = null; labelPaint.alpha = 255
    }

    private fun drawTashahhud(c: Canvas, want: Boolean, now: Long) {
        if (want != labelShown) { labelShown = want; startLabelAnim(want) }
        val u = width / 1080f
        val p = if (labelAnimStart > 0) (now - labelAnimStart) / Design.DURATION_MS.toFloat() else 1f
        if (p >= 1f) { if (labelShown) drawLabelWord(c, 1f, 0f); return }
        bucketCount.fill(0)
        if (labelAppearing) {
            collect(labelP, p, 0.1f, 0.6f, false, u)
            drawBuckets(c, theme.label, u)
            val inT = smooth(clamp01((p - 0.7f) / 0.3f))
            drawLabelWord(c, inT, 12 * u * (1 - inT))
        } else {
            val outT = smooth(clamp01(p / 0.3f))
            drawLabelWord(c, 1 - outT, 14 * u * outT)
            collect(labelP, p, 0f, 0.5f, true, u)
            drawBuckets(c, theme.label, u)
        }
    }

    // ---------------- draw ----------------
    val sliderTop get() = height * 0.88f

    override fun onDraw(canvas: Canvas) {
        val w = width.toFloat(); val h = height.toFloat()
        val t = tracker ?: return
        if (w <= 0 || h <= 0) return
        val now = SystemClock.uptimeMillis()
        val dt = if (lastFrame == 0L) 0f else minOf(0.1f, (now - lastFrame) / 1000f)
        lastFrame = now

        canvas.drawColor(theme.bg)
        ink?.let { bmp ->
            driftX = (driftX + Design.DRIFT * (w / 1080f) * dt) % w
            inkAlpha = minOf(1f, inkAlpha + dt / 1.5f)
            inkPaint.color = theme.number
            inkPaint.alpha = (Design.FILLER_OPACITY * inkAlpha).toInt()
            canvas.drawBitmap(bmp, -driftX, 0f, inkPaint)
            canvas.drawBitmap(bmp, w - driftX, 0f, inkPaint)
        }
        val sh = shaders ?: zoneShaders(w, h).also { shaders = it }
        dimPaint.shader = sh.first; canvas.drawRect(0f, 0f, w, h * Design.TOP_ZONE, dimPaint)
        dimPaint.shader = sh.second; canvas.drawRect(0f, h * (1 - Design.BOTTOM_ZONE), w, h, dimPaint)

        // number (particles when it changes)
        val n = t.displayRakah
        if (n != shownNumber) {
            val from = shownNumber
            shownNumber = n
            if (from >= 0) startTransition(from, n)
        }
        val p = (now - animStart) / Design.DURATION_MS.toFloat()
        if (animStart > 0 && p < 1f) drawTransition(canvas, p) else drawNumber(canvas, shownNumber, 1f, 0f)

        labelPaint.color = theme.label
        labelPaint.textSize = h * 0.06f
        canvas.drawText(prayer.label, w / 2, h * 0.13f, labelPaint)
        drawTashahhud(canvas, t.showTashahhud, now)   // sitting for tashahhud: say so under the number
        drawCalibrationStatus(canvas, w, h, t, now)
        if (status.isNotEmpty()) {
            labelPaint.textSize = h * 0.026f
            canvas.drawText(status, w / 2, h * 0.85f, labelPaint)
        }

        drawSlider(canvas, w, h)
        drawEdgeGlow(canvas, w, h, t)
        if (debug) drawDebug(canvas, t, w, h)
        postInvalidateOnAnimation()       // the background is always gently moving
    }

    private val linePaint = Paint(Paint.ANTI_ALIAS_FLAG).apply { strokeCap = Paint.Cap.ROUND }

    // ---------------- edge glow: calibration status ----------------
    // Not ready (waiting to lie flat / for you to stand clear / measuring): a soft red glow
    // that slowly waves around the edges. Ready: one gentle green pulse, then nothing.
    private val glowPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE; strokeJoin = Paint.Join.ROUND; strokeCap = Paint.Cap.ROUND
    }
    private val glowPath = android.graphics.Path()
    private var readyFlashAt = -1L
    private val glowStart = SystemClock.uptimeMillis()

    fun flashReady() { readyFlashAt = SystemClock.uptimeMillis() }

    // ---------------- status line while not ready, and the manual-mode marker ----------------
    /** Set by the activity: the camera picture is too dark to see you. */
    var tooDark = false
    private var statusAlpha = 0f
    private var lastStatus = ""
    private var manualSince = -1L
    fun enteredManual() { manualSince = SystemClock.uptimeMillis() }

    private fun drawCalibrationStatus(c: Canvas, w: Float, h: Float, t: SujoodTracker, now: Long) {
        if (t.manual) {
            labelPaint.color = theme.label; labelPaint.alpha = 255
            labelPaint.textSize = h * 0.026f
            c.drawText("يدوي", w / 2, h * 0.17f, labelPaint)                 // "manual"
            val age = (now - manualSince) / 1000f
            if (manualSince > 0 && age < 5f) {                                // short how-to, then it fades
                labelPaint.alpha = (255 * clamp01(minOf(age / 0.4f, (5f - age) / 1f))).toInt()
                labelPaint.textSize = h * 0.028f
                c.drawText("اضغط على الشاشة بعد كل ركعة", w / 2, h * 0.83f, labelPaint)   // "tap the screen after each rak'ah"
                labelPaint.alpha = 255
            }
            return
        }
        val waiting = t.phase != SujoodTracker.Phase.READY
        val text = when {
            !waiting -> lastStatus
            t.waiting == SujoodTracker.Waiting.NOT_FLAT -> "ضع الهاتف على الأرض"            // put the phone down flat
            tooDark -> "الإضاءة ضعيفة"                                                 // the light is too weak
            t.waiting == SujoodTracker.Waiting.STEP_BACK -> "ابتعد عن الهاتف"          // step back from the phone
            t.waiting == SujoodTracker.Waiting.LOOKING_FOR_FACE -> "أبحث عن وجهك…"      // looking for your face
            else -> "معايرة…"                                                          // calibrating
        }
        lastStatus = text
        statusAlpha = if (waiting) minOf(1f, statusAlpha + 0.08f) else maxOf(0f, statusAlpha - 0.04f)
        if (statusAlpha <= 0.01f || text.isEmpty()) return
        labelPaint.color = theme.label
        labelPaint.alpha = (255 * statusAlpha).toInt()
        labelPaint.textSize = h * 0.034f
        c.drawText(text, w / 2, h * 0.77f, labelPaint)
        labelPaint.alpha = (190 * statusAlpha).toInt()
        labelPaint.textSize = h * 0.022f
        c.drawText("اسحب للأسفل للعدّ اليدوي", w / 2, h * 0.81f, labelPaint)        // swipe down to count manually
        labelPaint.alpha = 255
    }

    private fun drawEdgeGlow(c: Canvas, w: Float, h: Float, t: SujoodTracker) {
        val now = SystemClock.uptimeMillis()
        val secs = (now - glowStart) / 1000f
        if (t.phase != SujoodTracker.Phase.READY) {
            val breathe = 0.55f + 0.45f * kotlin.math.sin(secs * 0.9f)          // slow breathing
            glowEdges(c, w, h, Color.rgb(190, 45, 45), 0.22f + 0.18f * breathe, wave = true, secs = secs)
        } else if (readyFlashAt > 0) {
            val p = (now - readyFlashAt) / 1600f
            if (p in 0f..1f) {
                val a = kotlin.math.sin(p * Math.PI.toFloat())                   // fade in, then out, once
                glowEdges(c, w, h, Color.rgb(60, 190, 100), 0.55f * a, wave = false, secs = secs)
            }
        }
    }

    /**
     * A solid band of color coming in from outside the screen's edges. Its inner edge is
     * soft (blurred) and, while waiting, slowly waves; there is no thin line anywhere.
     */
    private fun glowEdges(c: Canvas, w: Float, h: Float, color: Int, alpha: Float, wave: Boolean, secs: Float) {
        if (alpha <= 0.01f) return
        glowPaint.style = Paint.Style.FILL
        glowPaint.color = color
        // deep soft layer, then a denser layer closer to the border
        bandLayer(c, w, h, depth = w * 0.13f, amp = if (wave) w * 0.05f else 0f, blurPx = w * 0.09f, alpha = alpha * 0.7f, secs = secs, phase = 0f)
        bandLayer(c, w, h, depth = w * 0.06f, amp = if (wave) w * 0.03f else 0f, blurPx = w * 0.04f, alpha = alpha, secs = secs, phase = 1.7f)
        glowPaint.maskFilter = null
    }

    private fun bandLayer(c: Canvas, w: Float, h: Float, depth: Float, amp: Float, blurPx: Float,
                          alpha: Float, secs: Float, phase: Float) {
        val pad = blurPx * 2                                  // outer edge well off-screen: solid at the border
        val per = 2 * (w + h)
        val steps = 200
        glowPath.reset()
        glowPath.fillType = android.graphics.Path.FillType.EVEN_ODD
        glowPath.addRect(-pad, -pad, w + pad, h + pad, android.graphics.Path.Direction.CW)
        for (i in 0..steps) {                                 // inner, wavy edge of the band
            val s = per * i / steps
            val d = depth + amp * kotlin.math.sin(s / (w * 0.9f) * 6.2832f - secs * 0.9f + phase)
            val px: Float; val py: Float
            when {
                s < w -> { px = s; py = d }
                s < w + h -> { px = w - d; py = s - w }
                s < 2 * w + h -> { px = w - (s - w - h); py = h - d }
                else -> { px = d; py = h - (s - 2 * w - h) }
            }
            if (i == 0) glowPath.moveTo(px, py) else glowPath.lineTo(px, py)
        }
        glowPath.close()
        glowPaint.alpha = (alpha * 255).toInt().coerceIn(0, 255)
        glowPaint.maskFilter = blur(blurPx)
        c.drawPath(glowPath, glowPaint)
    }

    private fun drawSlider(canvas: Canvas, w: Float, h: Float) {
        val y = h * 0.94f
        val left = w * 0.2f; val right = w * 0.8f
        linePaint.color = theme.label
        linePaint.alpha = if (sliderActive) 255 else 150
        linePaint.strokeWidth = h * 0.003f
        canvas.drawLine(left, y, right, y, linePaint)
        linePaint.color = theme.number
        linePaint.alpha = if (sliderActive) 255 else 170
        canvas.drawCircle(left + (right - left) * brightness, y, h * (if (sliderActive) 0.012f else 0.008f), linePaint)
    }

    fun sliderValueAt(x: Float): Float = ((x - width * 0.2f) / (width * 0.6f)).coerceIn(0f, 1f)

    private val debugPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = Color.rgb(170, 170, 170); typeface = Typeface.MONOSPACE }

    private fun drawDebug(canvas: Canvas, t: SujoodTracker, w: Float, h: Float) {
        debugPaint.textSize = h * 0.022f
        val lines = listOf(
            "TEST MODE (double-tap to exit)",
            "state ${t.state}  sujood ${t.sujoodCount}  armed ${t.armed}",
            "view %.2f  face %.3f  stood ${t.confirmedRakahs}".format(t.view, t.face),
            "calibrated ${t.calibrated}  face %.3f  view %.2f".format(t.standFace, t.standView),
            "sitting ${t.sittingNow}  watch ${t.watchingSit}",
            "blocked below %.2f  (vol +/-)".format(t.blockedBelow),
            debugInfo,
        )
        var y = h * 0.2f
        for (l in lines) { canvas.drawText(l, w * 0.05f, y, debugPaint); y += debugPaint.textSize * 1.3f }
        val top = h * 0.62f; val bottom = h * 0.76f; val left = w * 0.05f; val right = w * 0.95f
        fun yOf(r: Float) = bottom - r.coerceIn(0f, 1f) * (bottom - top)
        linePaint.strokeWidth = 3f; linePaint.alpha = 255
        linePaint.color = Color.rgb(160, 40, 40)
        canvas.drawLine(left, yOf(t.blockedBelow), right, yOf(t.blockedBelow), linePaint)
        linePaint.color = Color.rgb(150, 110, 30)
        canvas.drawLine(left, yOf(t.clearAbove), right, yOf(t.clearAbove), linePaint)
        linePaint.color = Color.rgb(200, 200, 200)
        val n = t.history.size
        val step = (right - left) / (n - 1)
        for (i in 1 until n) {
            val a = t.history[(t.historyPos + i - 1) % n]; val b = t.history[(t.historyPos + i) % n]
            canvas.drawLine(left + (i - 1) * step, yOf(a), left + i * step, yOf(b), linePaint)
        }
    }

    override fun onDetachedFromWindow() { super.onDetachedFromWindow(); builder.shutdown() }
}
