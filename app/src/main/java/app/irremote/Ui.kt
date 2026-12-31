package app.irremote

import android.app.Activity
import android.graphics.Color
import android.graphics.Typeface
import android.graphics.drawable.GradientDrawable
import android.graphics.drawable.StateListDrawable
import android.os.SystemClock
import android.text.TextUtils
import android.view.Gravity
import android.view.HapticFeedbackConstants
import android.view.View
import android.view.ViewGroup.LayoutParams.MATCH_PARENT
import android.widget.LinearLayout
import android.widget.TextView

val INK = Color.parseColor("#101214")
val SURFACE = Color.parseColor("#2A3037")
val ACCENT = Color.parseColor("#D9482B")
val GREEN = Color.parseColor("#1E7F4F")
val TEXT = Color.WHITE
val MUTED = Color.parseColor("#C3CAD1")

/** Colors a button can be given. White text is readable on all of them. */
val BUTTON_COLORS = linkedMapOf("Red" to 0xFFB3261E.toInt(), "Orange" to 0xFFB45309.toInt(), "Gold" to 0xFF856A00.toInt(), "Green" to GREEN,
    "Teal" to 0xFF0F766E.toInt(), "Blue" to 0xFF1D5FBF.toInt(), "Purple" to 0xFF7B3FB5.toInt())
fun buttonColor(name: String?) = BUTTON_COLORS[name] ?: SURFACE

fun Activity.dp(n: Int) = (n * resources.displayMetrics.density + 0.5f).toInt()

fun Activity.column() = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }
fun Activity.row() = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL }

/** Adds a child that takes [weight] of the space, so buttons grow to fill the screen. */
fun LinearLayout.fill(v: View, weight: Float = 1f) =
    addView(v, if (orientation == LinearLayout.VERTICAL) LinearLayout.LayoutParams(MATCH_PARENT, 0, weight) else LinearLayout.LayoutParams(0, MATCH_PARENT, weight))

fun LinearLayout.fixed(v: View, height: Int) = addView(v, LinearLayout.LayoutParams(MATCH_PARENT, height))

fun Activity.text(s: String, size: Float = 20f, color: Int = TEXT, center: Boolean = true) = TextView(this).apply {
    text = s
    textSize = size
    setTextColor(color)
    gravity = if (center) Gravity.CENTER else Gravity.CENTER_VERTICAL
    setPadding(dp(12), dp(4), dp(12), dp(4))
}

private var lastTap = 0L
var vibrateOnTap = true

/** A big button inside a cell with a gap around it. The gap counts as part of the button, to forgive a poor touchscreen. */
fun Activity.big(label: String, color: Int = SURFACE, size: Float = 24f, small: String? = null, enabled: Boolean = true, pad: Int = 10, tap: () -> Unit): View {
    fun shape(c: Int) = GradientDrawable().apply { setColor(c); cornerRadius = dp(14).toFloat() }
    val face = column().apply {
        gravity = Gravity.CENTER
        setPadding(dp(pad), dp(4), dp(pad), dp(4))
        background = StateListDrawable().apply {
            addState(intArrayOf(android.R.attr.state_pressed), shape(Color.WHITE))
            addState(intArrayOf(), shape(color))
        }
        isDuplicateParentStateEnabled = true
        addView(text(label, size).apply {
            typeface = Typeface.DEFAULT_BOLD
            maxLines = 2
            ellipsize = TextUtils.TruncateAt.END
            setPadding(0, 0, 0, 0)
        })
        if (small != null) addView(text(small, 16f, if (color == SURFACE) MUTED else TEXT).apply { maxLines = 1; ellipsize = TextUtils.TruncateAt.END; setPadding(0, 0, 0, 0) })
    }
    return LinearLayout(this).apply {
        setPadding(dp(5), dp(5), dp(5), dp(5))
        addView(face, LinearLayout.LayoutParams(MATCH_PARENT, MATCH_PARENT))
        contentDescription = label
        isEnabled = enabled
        alpha = if (enabled) 1f else 0.35f
        if (enabled) setOnClickListener {
            // A worn touchscreen can report one tap twice.
            val now = SystemClock.uptimeMillis()
            if (now - lastTap < 250) return@setOnClickListener
            lastTap = now
            if (vibrateOnTap) it.performHapticFeedback(HapticFeedbackConstants.VIRTUAL_KEY, HapticFeedbackConstants.FLAG_IGNORE_GLOBAL_SETTING)
            tap()
        }
    }
}
