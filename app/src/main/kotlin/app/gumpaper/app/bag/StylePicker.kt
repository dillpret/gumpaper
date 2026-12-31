package app.gumpaper.app.bag

import android.content.Context
import android.graphics.Canvas
import android.graphics.Paint
import android.graphics.RectF
import android.graphics.drawable.GradientDrawable
import android.view.Gravity
import android.view.View
import android.widget.GridLayout
import android.widget.LinearLayout
import android.widget.PopupWindow
import android.widget.ScrollView
import android.widget.TextView
import app.gumpaper.app.ui.ColourPicker
import app.gumpaper.app.ui.SwatchBox
import app.gumpaper.app.ui.Ui

/**
 * A small card for restyling a bag thing in place (owner, 2026-12-18: real selectors, not "next
 * colour" or "next icon"): every colour as a swatch and, for dividers, every tab icon drawn on a
 * tab of the chosen colour. Each tap applies at once and the card stays open, so trying things is
 * easy; tapping outside closes it. Short words head each row because the card mixes kinds of choice.
 */
class StylePicker(
    context: Context,
    box: SwatchBox,
    colours: List<Int>,
    private var colour: Int,
    icons: List<String>? = null,
    private var icon: String? = null,
    private val onColour: (Int) -> Unit,
    private val onIcon: ((String) -> Unit)? = null,
) : LinearLayout(context) {
    private val iconViews = ArrayList<IconChip>()

    init {
        orientation = VERTICAL
        val pad = Ui.dp(context, 14f).toInt(); setPadding(pad, pad, pad, pad)
        background = GradientDrawable().apply { cornerRadius = Ui.dp(context, 18f); setColor(Ui.palette.card) }
        elevation = Ui.dp(context, 12f)
        addView(caption("Colour"))
        // On its way through the mixer a colour is only tried on the tabs here: each change to the bag is a step to undo.
        val picker = ColourPicker(context, "Colour", box, { colours }, { colour }, { mixed }, large = true) { c, done -> colour = c; refresh(); if (done) onColour(c) }
        addView(picker, LayoutParams(Ui.dp(context, 300f).toInt(), LayoutParams.WRAP_CONTENT))
        if (icons != null && onIcon != null) {
            addView(caption("Tab picture"), LayoutParams(LayoutParams.WRAP_CONTENT, LayoutParams.WRAP_CONTENT).apply { topMargin = pad })
            val ig = GridLayout(context).apply { columnCount = 5 }
            for (i in icons) {
                val chip = IconChip(context, i).apply {
                    contentDescription = "Tab picture: $i"
                    setOnClickListener { icon = i; refresh(); onIcon.invoke(i) }
                }
                iconViews += chip
                ig.addView(chip, GridLayout.LayoutParams().apply { width = Ui.dp(context, 56f).toInt(); height = Ui.dp(context, 52f).toInt() })
            }
            addView(ig, LayoutParams(LayoutParams.WRAP_CONTENT, LayoutParams.WRAP_CONTENT))
        }
        refresh()
    }

    private fun caption(t: String) = TextView(context).apply { typeface = Ui.font(context); textSize = 14f; setTextColor(Ui.INK); alpha = 0.8f; text = t }

    private fun refresh() = iconViews.forEach { it.invalidate() }

    /** A little tab in the chosen colour with one stitched picture on it; ringed when chosen. */
    private inner class IconChip(context: Context, val name: String) : View(context) {
        private val p = Paint(Paint.ANTI_ALIAS_FLAG)
        private val r = RectF()
        override fun onDraw(canvas: Canvas) {
            val w = width.toFloat(); val h = height.toFloat()
            p.style = Paint.Style.FILL; p.color = colour
            r.set(w * 0.14f, h * 0.16f, w * 0.86f, h * 0.84f); canvas.drawRoundRect(r, w * 0.14f, w * 0.14f, p)
            val k = w / 40f
            canvas.save(); canvas.scale(k, k)
            TabIcons.draw(canvas, name, 20f, h / k / 2f, 16f, 0xEEFFF6E6.toInt())
            canvas.restore()
            if (name == icon) {
                p.style = Paint.Style.STROKE; p.strokeWidth = w * 0.06f; p.color = Ui.ACCENT
                r.set(w * 0.05f, h * 0.06f, w * 0.95f, h * 0.94f); canvas.drawRoundRect(r, w * 0.2f, w * 0.2f, p)
            }
        }
    }

    companion object {
        fun show(parent: View, x: Float, y: Float, picker: StylePicker): PopupWindow =
            PopupWindow(ScrollView(parent.context).apply { addView(picker) }, LayoutParams.WRAP_CONTENT, LayoutParams.WRAP_CONTENT, true).apply {
                elevation = Ui.dp(parent.context, 50f)
                showAtLocation(parent, Gravity.TOP or Gravity.START, x.toInt(), y.toInt())
            }
    }
}
