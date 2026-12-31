package app.gumpaper.app.ui

import android.annotation.SuppressLint
import android.content.Context
import android.graphics.drawable.GradientDrawable
import android.view.Gravity
import android.view.View
import android.widget.LinearLayout
import android.widget.TextView

/**
 * A quiet word beside a sample when the colours chosen are hard to read together, with one button
 * that puts them right (Dillon, 2026-12-31: a warning, never a rule). It goes by itself once they read.
 */
@SuppressLint("ViewConstructor")
class HardToRead(context: Context, button: String, fix: () -> Unit) : LinearLayout(context) {
    private val words = TextView(context).apply { typeface = Ui.font(context); textSize = 15f; setTextColor(Ui.INK) }

    init {
        gravity = Gravity.CENTER_VERTICAL
        val p = Ui.dp(context, 10f).toInt(); setPadding(p * 2, p, p, p)
        background = GradientDrawable().apply { cornerRadius = Ui.dp(context, 16f); setColor(Ui.CARD); setStroke(Ui.dp(context, 1.5f).toInt(), Ui.ACCENT) }
        accessibilityLiveRegion = View.ACCESSIBILITY_LIVE_REGION_POLITE
        addView(words, LayoutParams(0, LayoutParams.WRAP_CONTENT, 1f))
        addView(Ui.pill(context, button, fix).apply { elevation = 0f }, LayoutParams(LayoutParams.WRAP_CONTENT, LayoutParams.WRAP_CONTENT).apply { leftMargin = p })
        visibility = GONE
    }

    /** What is hard to read, or null when all is well. */
    fun say(text: String?) {
        if (text != null && words.text.toString() != text) words.text = text
        visibility = if (text == null) GONE else VISIBLE
    }
}
