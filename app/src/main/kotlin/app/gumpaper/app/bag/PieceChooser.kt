package app.gumpaper.app.bag

import android.annotation.SuppressLint
import android.content.Context
import android.graphics.Canvas
import android.graphics.drawable.GradientDrawable
import android.view.Gravity
import android.view.View
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.TextView
import app.gumpaper.app.Ui
import app.gumpaper.core.Id
import app.gumpaper.core.bag.BagContents
import app.gumpaper.core.model.ToolLook

/**
 * The bag's own stickers, papers or rolls of tape laid out to take one from (BAG-17): each is
 * shown as it looks, since they have no names.
 */
@SuppressLint("ViewConstructor")
class PieceChooser(context: Context, title: String, groups: List<Pair<String?, List<BagContents.Item>>>, private val chosen: Id?, empty: String, private val styleOf: (Id) -> ToolLook?, private val onPick: (BagContents.Item) -> Unit) : LinearLayout(context) {
    init {
        orientation = VERTICAL; isClickable = true
        val pad = Ui.dp(context, 18f).toInt()
        setPadding(pad, pad * 3 / 4, pad, pad)
        background = GradientDrawable().apply { cornerRadius = Ui.dp(context, 18f); setColor(Ui.CARD); setStroke(Ui.dp(context, 1f).toInt(), Ui.palette.line) }
        elevation = Ui.dp(context, 12f)
        addView(words(title, 20f).apply { isAccessibilityHeading = true })
        val rows = LinearLayout(context).apply { orientation = VERTICAL }
        val shown = groups.filter { it.second.isNotEmpty() }
        if (shown.isEmpty()) rows.addView(words(empty, 15f).apply { maxWidth = Ui.dp(context, 320f).toInt() }, LayoutParams(LayoutParams.WRAP_CONTENT, LayoutParams.WRAP_CONTENT).apply { topMargin = pad / 2 })
        for ((name, items) in shown) {
            if (name != null) rows.addView(words(name, 14f).apply { alpha = 0.72f; isAccessibilityHeading = true }, LayoutParams(LayoutParams.WRAP_CONTENT, LayoutParams.WRAP_CONTENT).apply { topMargin = pad * 2 / 3; bottomMargin = pad / 4 })
            items.withIndex().chunked(COLUMNS).forEach { chunk ->
                rows.addView(LinearLayout(context).apply {
                    orientation = HORIZONTAL
                    val s = Ui.dp(context, CELL).toInt(); val m = Ui.dp(context, 4f).toInt()
                    for ((i, item) in chunk) addView(Cell(item, i + 1), LayoutParams(s, s).apply { setMargins(m, m, m, m) })
                }, LayoutParams(LayoutParams.WRAP_CONTENT, LayoutParams.WRAP_CONTENT))
            }
        }
        // A full sticker book scrolls.
        addView(ScrollView(context).apply { isVerticalFadingEdgeEnabled = true; addView(rows) }, LayoutParams(LayoutParams.WRAP_CONTENT, LayoutParams.WRAP_CONTENT))
    }

    private fun words(t: String, size: Float) = TextView(context).apply { typeface = Ui.font(context); text = t; textSize = size; setTextColor(Ui.INK); gravity = Gravity.START }

    private inner class Cell(private val item: BagContents.Item, number: Int) : View(context) {
        private val look = item.stationery.style?.let(styleOf)
        init {
            val on = item.stationery.id == chosen
            background = GradientDrawable().apply { cornerRadius = Ui.dp(context, 14f); setColor(if (on) Ui.palette.cellOn else Ui.palette.cell); if (on) setStroke(Ui.dp(context, 2f).toInt(), Ui.ACCENT) }
            isClickable = true; isFocusable = true; isSelected = on
            contentDescription = (if (item.stationery.keepsake != null) item.stationery.tool.keepsakeTitle() else item.stationery.tool.title()) + " $number"
            setOnClickListener { onPick(item) }
        }

        override fun onDraw(canvas: Canvas) {
            val s = ToolArt.size(item.stationery.tool); val room = 0.78f
            val k = minOf(width * room / s.widthMm, height * room / s.lengthMm)
            canvas.save(); canvas.translate(width / 2f, (height - s.lengthMm * k) / 2); canvas.scale(k, k)
            ToolArt.draw(canvas, item.stationery.tool, look)
            if (item.stationery.keepsake != null) KeepsakeArt.ribbon(canvas, item.stationery.tool)
            canvas.restore()
        }
    }

    companion object { const val COLUMNS = 6; const val CELL = 84f }
}
