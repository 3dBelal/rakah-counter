package com.rakah.counter

import android.annotation.SuppressLint
import android.content.Context
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.Rect
import android.graphics.Typeface
import android.text.SpannableStringBuilder
import android.text.Spanned
import android.text.style.ForegroundColorSpan
import android.text.style.RelativeSizeSpan
import android.util.TypedValue
import android.view.Gravity
import android.view.View
import android.widget.FrameLayout
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.TextView

/** Summarized adhkar after the fard prayer. */
data class Dhikr(val text: String, val count: Int, val note: String? = null,
                 val fajrMaghribCount: Int? = null, val fajrMaghribOnly: Boolean = false)

val ADHKAR = listOf(
    Dhikr("أَسْتَغْفِرُ اللهَ", 3),
    Dhikr("اللَّهُمَّ أَنْتَ السَّلَامُ وَمِنْكَ السَّلَامُ، تَبَارَكْتَ يَا ذَا الْجَلَالِ وَالْإِكْرَامِ", 1),
    Dhikr("لَا إِلَٰهَ إِلَّا اللهُ وَحْدَهُ لَا شَرِيكَ لَهُ، لَهُ الْمُلْكُ وَلَهُ الْحَمْدُ وَهُوَ عَلَىٰ كُلِّ شَيْءٍ قَدِيرٌ، اللَّهُمَّ لَا مَانِعَ لِمَا أَعْطَيْتَ، وَلَا مُعْطِيَ لِمَا مَنَعْتَ، وَلَا يَنْفَعُ ذَا الْجَدِّ مِنْكَ الْجَدُّ", 1),
    Dhikr("سُبْحَانَ اللهِ", 33),
    Dhikr("الْحَمْدُ لِلَّهِ", 33),
    Dhikr("اللهُ أَكْبَرُ", 33),
    Dhikr("لَا إِلَٰهَ إِلَّا اللهُ وَحْدَهُ لَا شَرِيكَ لَهُ، لَهُ الْمُلْكُ وَلَهُ الْحَمْدُ وَهُوَ عَلَىٰ كُلِّ شَيْءٍ قَدِيرٌ", 1, "تَمَامُ الْمِائَةِ"),
    Dhikr("آيَةُ الْكُرْسِيِّ", 1),
    Dhikr("الْإِخْلَاصُ، الْفَلَقُ، النَّاسُ", 1, fajrMaghribCount = 3),
    Dhikr("لَا إِلَٰهَ إِلَّا اللهُ وَحْدَهُ لَا شَرِيكَ لَهُ، لَهُ الْمُلْكُ وَلَهُ الْحَمْدُ، يُحْيِي وَيُمِيتُ، وَهُوَ عَلَىٰ كُلِّ شَيْءٍ قَدِيرٌ", 10,
        "بَعْدَ الْفَجْرِ وَالْمَغْرِبِ", fajrMaghribOnly = true),
)

/** Round counter whose digit is centered on its actual ink, not the font's line box. */
class CountView(context: Context, private val font: Typeface) : View(context) {
    var value = 0; set(v) { field = v; invalidate() }
    var color = Color.WHITE
    var ringColor = Color.GRAY
    private val text = Paint(Paint.ANTI_ALIAS_FLAG).apply { typeface = font; textAlign = Paint.Align.LEFT }
    private val ring = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.STROKE }
    private val b = Rect()
    override fun onDraw(c: Canvas) {
        val r = minOf(width, height) / 2f
        ring.color = ringColor; ring.strokeWidth = resources.displayMetrics.density
        c.drawCircle(width / 2f, height / 2f, r - ring.strokeWidth, ring)
        val s = arabicNumber(value)
        text.color = color; text.textSize = r * 0.95f
        text.getTextBounds(s, 0, s.length, b)
        c.drawText(s, width / 2f - b.exactCenterX(), height / 2f - b.exactCenterY(), text)
    }
}

@SuppressLint("ViewConstructor")
class AdhkarView(context: Context, private val font: Typeface) : FrameLayout(context) {

    private val dp = resources.displayMetrics.density
    private val scroll = ScrollView(context).apply { isVerticalScrollBarEnabled = false; overScrollMode = OVER_SCROLL_NEVER }
    private val list = LinearLayout(context).apply {
        orientation = LinearLayout.VERTICAL
        layoutDirection = LAYOUT_DIRECTION_RTL
        setPadding((22 * dp).toInt(), (70 * dp).toInt(), (22 * dp).toInt(), (60 * dp).toInt())
    }
    private val close = TextView(context).apply {
        text = "✕"; setTextSize(TypedValue.COMPLEX_UNIT_SP, 22f); alpha = 0.6f
        setPadding((18 * dp).toInt(), (18 * dp).toInt(), (18 * dp).toInt(), (18 * dp).toInt())
    }
    var onClose: (() -> Unit)? = null
    val isOpen get() = visibility == VISIBLE && alpha > 0f

    init {
        visibility = GONE
        isClickable = true            // keep touches away from the counter underneath
        scroll.addView(list)
        addView(scroll, LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.MATCH_PARENT))
        addView(close, LayoutParams(LayoutParams.WRAP_CONTENT, LayoutParams.WRAP_CONTENT, Gravity.TOP or Gravity.LEFT))
        close.setOnClickListener { onClose?.invoke() }
    }

    fun show(prayer: Prayer, theme: Theme) {
        val fm = prayer == Prayer.FAJR || prayer == Prayer.MAGHRIB
        val textColor = Color.rgb(
            minOf(255, (Color.red(theme.number) * 1.6f).toInt()),
            minOf(255, (Color.green(theme.number) * 1.6f).toInt()),
            minOf(255, (Color.blue(theme.number) * 1.6f).toInt()))
        val line = withAlpha(theme.number, 0.25f)
        setBackgroundColor(withAlpha(theme.bg, 0.55f))
        close.setTextColor(textColor)

        list.removeAllViews()
        list.addView(label("أَذْكَارُ الصَّلَاةِ", 30f, textColor, 1f))
        list.addView(label(prayer.label, 15f, textColor, 0.7f).apply { setPadding(0, 0, 0, (22 * dp).toInt()) })

        for (d in ADHKAR) {
            if (d.fajrMaghribOnly && !fm) continue
            var left = if (fm && d.fajrMaghribCount != null) d.fajrMaghribCount else d.count
            val row = LinearLayout(context).apply {
                orientation = LinearLayout.HORIZONTAL
                layoutDirection = LAYOUT_DIRECTION_RTL
                gravity = Gravity.CENTER_VERTICAL
                setPadding((4 * dp).toInt(), (12 * dp).toInt(), (4 * dp).toInt(), (12 * dp).toInt())
            }
            val sb = SpannableStringBuilder(d.text)
            d.note?.let {
                val start = sb.length
                sb.append("\n").append(it)
                sb.setSpan(RelativeSizeSpan(0.7f), start, sb.length, Spanned.SPAN_EXCLUSIVE_EXCLUSIVE)
                sb.setSpan(ForegroundColorSpan(withAlpha(textColor, 0.65f)), start, sb.length, Spanned.SPAN_EXCLUSIVE_EXCLUSIVE)
            }
            val txt = TextView(context).apply {
                text = sb; typeface = font; setTextColor(textColor)
                setTextSize(TypedValue.COMPLEX_UNIT_SP, 19f)
                setLineSpacing(0f, 1.35f)
                textDirection = TEXT_DIRECTION_RTL
            }
            val counter = CountView(context, font).apply { value = left; color = textColor; ringColor = line }
            row.addView(txt, LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f))
            row.addView(counter, LinearLayout.LayoutParams((38 * dp).toInt(), (38 * dp).toInt()).apply {
                marginStart = (12 * dp).toInt()
            })
            row.setOnClickListener {
                if (left == 0) return@setOnClickListener
                left--; counter.value = left
                if (left == 0) row.animate().alpha(0.3f).setDuration(400).start()
            }
            list.addView(row)
            list.addView(View(context).apply { setBackgroundColor(line) },
                LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, maxOf(1, dp.toInt())))
        }
        scroll.scrollTo(0, 0)
        alpha = 0f; visibility = VISIBLE
        animate().alpha(1f).setDuration(600).start()
    }

    fun hide() {
        animate().alpha(0f).setDuration(400).withEndAction { visibility = GONE }.start()
    }

    private fun label(s: String, sp: Float, color: Int, a: Float) = TextView(context).apply {
        text = s; typeface = font; setTextColor(color); alpha = a
        setTextSize(TypedValue.COMPLEX_UNIT_SP, sp); gravity = Gravity.CENTER
    }
}
