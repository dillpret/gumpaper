package app.gumpaper.app.pictures

import android.content.Context
import android.graphics.drawable.GradientDrawable
import android.view.Gravity
import android.view.View
import android.widget.LinearLayout
import android.widget.TextView
import app.gumpaper.app.ui.IconDrawable
import app.gumpaper.app.ui.Ui

/**
 * The small card shown while something new is held over the page (NAV-11): what to do with it, a
 * button that lays it down, and a cross that puts it away. It sits at the foot of the screen,
 * clear of the thing being placed, and also says when a picture is still being read or was not
 * one. Placing also works by tapping beside the thing, so the card is never the only way.
 */
class PlaceBar(context: Context, onPlace: () -> Unit, onCancel: () -> Unit) : LinearLayout(context) {
    private val words = TextView(context).apply { typeface = Ui.font(context); textSize = 15f; setTextColor(Ui.INK); accessibilityLiveRegion = View.ACCESSIBILITY_LIVE_REGION_POLITE }
    private val place = Ui.pill(context, "Place it") { onPlace() }.apply { contentDescription = "Place it"; Ui.selected(this, true) }
    private val cross = Ui.iconPill(context, IconDrawable.Icon.CLOSE, "Put it away") { onCancel() }

    init {
        orientation = HORIZONTAL; gravity = Gravity.CENTER_VERTICAL
        val pad = Ui.dp(context, 8f).toInt()
        setPadding(pad * 2, pad, pad, pad)
        background = GradientDrawable().apply { cornerRadius = Ui.dp(context, 24f); setColor((Ui.palette.card and 0x00FFFFFF) or 0xF5000000.toInt()); setStroke(Ui.dp(context, 1f).toInt(), Ui.palette.line) }
        addView(words, LayoutParams(LayoutParams.WRAP_CONTENT, LayoutParams.WRAP_CONTENT).apply { rightMargin = pad * 2 })
        addView(place, LayoutParams(LayoutParams.WRAP_CONTENT, LayoutParams.WRAP_CONTENT).apply { rightMargin = pad })
        addView(cross, LayoutParams(LayoutParams.WRAP_CONTENT, LayoutParams.WRAP_CONTENT))
        // Touches on the card never reach the page beneath.
        isClickable = true
    }

    /** Something is being read: nothing to place yet. */
    fun wait(text: String) { words.text = text; place.visibility = GONE }
    /** It is in the fingers. */
    fun ready(text: String) { words.text = text; place.visibility = VISIBLE }
    /** It did not work; the cross closes the card. */
    fun fail(text: String) { words.text = text; place.visibility = GONE }

    val text: String get() = words.text.toString()
}
