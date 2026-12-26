package my.kemudi.ui

import android.content.Context
import android.content.res.ColorStateList
import android.graphics.Typeface
import android.graphics.drawable.GradientDrawable
import android.graphics.drawable.RippleDrawable
import android.util.TypedValue
import android.view.Gravity
import android.view.View
import android.view.ViewGroup.LayoutParams.MATCH_PARENT
import android.view.ViewGroup.LayoutParams.WRAP_CONTENT
import android.view.animation.Animation
import android.view.animation.LinearInterpolator
import android.view.animation.RotateAnimation
import android.widget.FrameLayout
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.TextView
import androidx.core.content.ContextCompat
import androidx.core.content.res.ResourcesCompat
import my.kemudi.R

/**
 * View builders for the v5 design: white page, one blue, Switzer, hairlines instead of cards,
 * Lucide line icons, 4/8 dp spacing. Every screen is built from these so the tokens stay in one place.
 */
class Ui(private val c: Context) {
    fun dp(v: Int): Int = (v * c.resources.displayMetrics.density).toInt()
    fun col(id: Int): Int = ContextCompat.getColor(c, id)

    private val regular = ResourcesCompat.getFont(c, R.font.switzer_regular) ?: Typeface.DEFAULT
    private val medium = ResourcesCompat.getFont(c, R.font.switzer_medium) ?: Typeface.DEFAULT
    private val semibold = ResourcesCompat.getFont(c, R.font.switzer_semibold) ?: Typeface.DEFAULT_BOLD

    enum class Weight { REGULAR, MEDIUM, SEMIBOLD }

    fun rounded(fill: Int, radius: Int, stroke: Int? = null): GradientDrawable = GradientDrawable().apply {
        setColor(fill)
        cornerRadius = dp(radius).toFloat()
        if (stroke != null) setStroke(dp(1), stroke)
    }

    /** Pressed state for anything tappable, clipped to the same shape. */
    private fun pressable(base: GradientDrawable, dark: Boolean = false) =
        RippleDrawable(ColorStateList.valueOf(if (dark) 0x33FFFFFF else 0x1F6B7C73), base, base)

    fun column(padH: Int = 0, padV: Int = 0): LinearLayout = LinearLayout(c).apply {
        orientation = LinearLayout.VERTICAL
        setPadding(dp(padH), dp(padV), dp(padH), dp(padV))
    }

    fun rowLayout(): LinearLayout = LinearLayout(c).apply {
        orientation = LinearLayout.HORIZONTAL
        gravity = Gravity.CENTER_VERTICAL
    }

    fun text(s: String, size: Float = 15f, color: Int = R.color.text, weight: Weight = Weight.REGULAR): TextView =
        TextView(c).apply {
            text = s
            setTextSize(TypedValue.COMPLEX_UNIT_SP, size)
            setTextColor(col(color))
            typeface = when (weight) {
                Weight.REGULAR -> regular
                Weight.MEDIUM -> medium
                Weight.SEMIBOLD -> semibold
            }
            fontFeatureSettings = "tnum"
            // Switzer is a Helvetica-class grotesque and sets tighter than Inter did, so large
            // text needs a hair less tracking to stop the letters from touching.
            letterSpacing = when {
                size >= 26f -> -0.02f
                size >= 20f -> -0.012f
                else -> 0f
            }
            includeFontPadding = false
            setLineSpacing(dp(4).toFloat(), 1f)
        }

    fun icon(res: Int, tint: Int, size: Int = 20): ImageView = ImageView(c).apply {
        setImageResource(res)
        setColorFilter(col(tint))
        layoutParams = LinearLayout.LayoutParams(dp(size), dp(size))
    }

    /** Screen title row. */
    fun title(s: String, trailing: View? = null): LinearLayout = rowLayout().apply {
        minimumHeight = dp(56)
        addView(text(s, 28f, R.color.text, Weight.SEMIBOLD), LinearLayout.LayoutParams(0, WRAP_CONTENT, 1f))
        if (trailing != null) addView(trailing)
    }

    /**
     * Group of rows on the plain page. Rows carry 16 dp of side padding; the negative margin takes it
     * back so their text lines up with the rest of the page.
     */
    fun section(heading: String? = null): LinearLayout = column().apply {
        layoutParams = LinearLayout.LayoutParams(MATCH_PARENT, WRAP_CONTENT).apply {
            topMargin = dp(20); marginStart = -dp(16); marginEnd = -dp(16)
        }
        if (heading != null) addView(text(heading, 13f, R.color.muted, Weight.MEDIUM).apply {
            setPadding(dp(16), dp(14), dp(16), dp(6))
        })
    }

    fun divider(): View = View(c).apply {
        setBackgroundColor(col(R.color.line))
        layoutParams = LinearLayout.LayoutParams(MATCH_PARENT, dp(1))
    }

    /** Status row: Lucide icon in the status colour, label, optional hint. */
    fun check(state: Check, label: String, hint: String = ""): LinearLayout {
        val (res, tint) = when (state) {
            Check.OK -> R.drawable.ic_check to R.color.ok
            Check.BAD -> R.drawable.ic_alert to R.color.bad
            Check.WAIT -> R.drawable.ic_pending to R.color.faint
        }
        val r = rowLayout().apply {
            setPadding(dp(16), dp(12), dp(16), dp(12))
            minimumHeight = dp(56)
        }
        r.addView(icon(res, tint).apply { (layoutParams as LinearLayout.LayoutParams).marginEnd = dp(12) })
        val col = column()
        col.addView(text(label, 15f, if (state == Check.WAIT) R.color.muted else R.color.text))
        if (hint.isNotEmpty()) col.addView(text(hint, 13f, if (state == Check.BAD) R.color.bad else R.color.muted).apply {
            setPadding(0, dp(2), 0, 0)
        })
        r.addView(col, LinearLayout.LayoutParams(0, WRAP_CONTENT, 1f))
        return r
    }

    /** Label left, value right. */
    fun keyValue(label: String, value: String, valueColor: Int = R.color.muted): LinearLayout = rowLayout().apply {
        setPadding(dp(16), dp(12), dp(16), dp(12))
        minimumHeight = dp(52)
        addView(text(label, 15f), LinearLayout.LayoutParams(0, WRAP_CONTENT, 1f))
        addView(text(value, 15f, valueColor))
    }

    /** Tappable row with a trailing chevron, for links. */
    fun link(label: String, value: String, onClick: () -> Unit): LinearLayout = keyValue(label, value, R.color.accent).apply {
        addView(icon(R.drawable.ic_chevron, R.color.faint, 18).apply { (layoutParams as LinearLayout.LayoutParams).marginStart = dp(4) })
        background = pressable(rounded(col(R.color.card), 0))
        isClickable = true
        setOnClickListener { onClick() }
    }

    /** Label left, value right, whole row tappable, value in normal ink. For masked secrets. */
    fun keyValueTap(label: String, value: String, onClick: () -> Unit): LinearLayout =
        keyValue(label, value, R.color.muted).apply {
            background = pressable(rounded(col(R.color.card), 0))
            isClickable = true
            isFocusable = true
            setOnClickListener { onClick() }
        }

    fun button(label: String, primary: Boolean, iconRes: Int? = null, onClick: () -> Unit): LinearLayout =
        rowLayout().apply {
            gravity = Gravity.CENTER
            val base = if (primary) rounded(col(R.color.accent), 14) else rounded(col(R.color.soft), 14)
            background = pressable(base, dark = primary)
            val ink = if (primary) R.color.on_accent else R.color.accent
            if (iconRes != null) addView(icon(iconRes, ink, 18).apply { (layoutParams as LinearLayout.LayoutParams).marginEnd = dp(8) })
            addView(text(label, 16f, ink, Weight.SEMIBOLD))
            layoutParams = LinearLayout.LayoutParams(MATCH_PARENT, dp(52)).apply { topMargin = dp(10) }
            isClickable = true
            isFocusable = true
            setOnClickListener { onClick() }
        }

    /** The one big status mark on Home: solid blue when connected, a thin ring otherwise. */
    fun statusCircle(res: Int, look: Circle): View = FrameLayout(c).apply {
        background = GradientDrawable().apply {
            shape = GradientDrawable.OVAL
            setColor(col(when (look) { Circle.SOLID -> R.color.accent; Circle.PROBLEM -> R.color.bad_soft; else -> R.color.page }))
            if (look == Circle.RING || look == Circle.BUSY) setStroke(dp(2), col(R.color.ring))
        }
        val tint = when (look) { Circle.SOLID -> R.color.on_accent; Circle.PROBLEM -> R.color.bad; else -> R.color.accent }
        val mark = ImageView(c).apply { setImageResource(res); setColorFilter(col(tint)) }
        addView(mark, FrameLayout.LayoutParams(dp(60), dp(60), Gravity.CENTER))
        if (look == Circle.BUSY) mark.startAnimation(
            RotateAnimation(0f, 360f, Animation.RELATIVE_TO_SELF, 0.5f, Animation.RELATIVE_TO_SELF, 0.5f).apply {
                duration = 1400; repeatCount = Animation.INFINITE; interpolator = LinearInterpolator()
            })
        layoutParams = LinearLayout.LayoutParams(dp(168), dp(168)).apply {
            gravity = Gravity.CENTER_HORIZONTAL; topMargin = dp(36); bottomMargin = dp(28)
        }
    }

    /** Filled up to [done] of [total]. */
    fun progress(done: Int, total: Int): LinearLayout = rowLayout().apply {
        layoutParams = LinearLayout.LayoutParams(MATCH_PARENT, dp(4)).apply { topMargin = dp(20) }
        repeat(total) { i ->
            addView(View(c).apply { background = rounded(col(if (i < done) R.color.accent else R.color.line), 2) },
                LinearLayout.LayoutParams(0, MATCH_PARENT, 1f).apply { if (i > 0) marginStart = dp(5) })
        }
    }

    /** Segmented control; [onPick] gets the chosen index. */
    fun segmented(options: List<String>, selected: Int, onPick: (Int) -> Unit): LinearLayout = rowLayout().apply {
        background = rounded(col(R.color.soft), 12)
        setPadding(dp(3), dp(3), dp(3), dp(3))
        options.forEachIndexed { i, label ->
            val on = i == selected
            addView(text(label, 14f, if (on) R.color.accent else R.color.muted, Weight.MEDIUM).apply {
                gravity = Gravity.CENTER
                setPadding(0, dp(9), 0, dp(9))
                if (on) background = rounded(col(R.color.card), 10, col(R.color.line))
                isClickable = true
                setOnClickListener { onPick(i) }
            }, LinearLayout.LayoutParams(0, WRAP_CONTENT, 1f))
        }
    }

    /** Switch drawn to match the mockup; the whole row toggles it. */
    fun toggleRow(label: String, hint: String, on: Boolean, onChange: (Boolean) -> Unit): LinearLayout = rowLayout().apply {
        setPadding(dp(16), dp(12), dp(16), dp(12))
        minimumHeight = dp(56)
        val col = column()
        col.addView(text(label, 15f))
        if (hint.isNotEmpty()) col.addView(text(hint, 13f, R.color.muted).apply { setPadding(0, dp(2), 0, 0) })
        addView(col, LinearLayout.LayoutParams(0, WRAP_CONTENT, 1f))
        val track = FrameLayout(c).apply { background = rounded(col(if (on) R.color.accent else R.color.line), 13) }
        track.addView(View(c).apply { background = rounded(col(R.color.card), 10) },
            FrameLayout.LayoutParams(dp(20), dp(20), Gravity.CENTER_VERTICAL or (if (on) Gravity.END else Gravity.START)).apply {
                marginStart = dp(3); marginEnd = dp(3)
            })
        addView(track, LinearLayout.LayoutParams(dp(44), dp(26)))
        background = pressable(rounded(col(R.color.card), 0))
        isClickable = true
        setOnClickListener { onChange(!on) }
    }

    fun mono(s: String): TextView = text(s, 11.5f, R.color.muted).apply {
        typeface = Typeface.MONOSPACE
        setTextIsSelectable(true)
    }
}

enum class Check { OK, BAD, WAIT }

enum class Circle { RING, BUSY, SOLID, PROBLEM }
