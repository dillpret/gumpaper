package app.gumpaper.app.bag

import android.annotation.SuppressLint
import android.content.Context
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.drawable.GradientDrawable
import android.view.View
import android.widget.FrameLayout
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.TextView
import app.gumpaper.app.IconDrawable
import app.gumpaper.app.Ui
import app.gumpaper.core.MmSize
import app.gumpaper.core.bag.BagContents
import app.gumpaper.core.model.BrushStyle
import app.gumpaper.ink.Strokes

/**
 * Drawing a sticker of your own (Section 9.2): a blank card and the pens, pencils and markers of
 * the bag. What is drawn becomes the sticker, cut round its edge; the card itself does not.
 */
@SuppressLint("ViewConstructor")
class StickerDesk(
    context: Context,
    tools: List<BagContents.Item>,
    styleOf: (app.gumpaper.core.Id) -> BrushStyle?,
    meshes: Strokes.MeshCache,
    /** Given the drawing trimmed to its ink, and its size in millimetres. */
    onMade: (Bitmap, MmSize) -> Unit,
    onCancel: () -> Unit,
) : FrameLayout(context) {
    private val pens = tools.mapNotNull { t -> t.stationery.style?.let(styleOf)?.let { t to it } }
    private var style: BrushStyle = pens.firstOrNull()?.second ?: BrushStyle(app.gumpaper.core.model.ToolType.PEN, 0xFF1F2A44.toInt(), 0.6f)
    val scratch = ScratchSheet(context, meshes, MmSize(CARD_MM, CARD_MM)) { style }

    init {
        setBackgroundColor(Ui.palette.bench)
        isClickable = true
        val gap = Ui.dp(context, 8f).toInt()
        val cells = ArrayList<View>()
        val list = LinearLayout(context).apply { orientation = LinearLayout.VERTICAL }
        pens.chunked(2).forEach { two ->
            list.addView(LinearLayout(context).apply {
                orientation = LinearLayout.HORIZONTAL
                for (i in 0 until 2) {
                    val p = two.getOrNull(i)
                    addView(if (p == null) View(context) else penCell(p.first, p.second) { me ->
                        style = p.second; cells.forEach { mark(it, it === me) }
                    }.also { cells += it }, LinearLayout.LayoutParams(0, Ui.dp(context, 52f).toInt(), 1f).apply { if (i == 0) rightMargin = gap })
                }
            }, LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT).apply { bottomMargin = gap })
        }
        cells.forEachIndexed { i, c -> mark(c, i == 0) }
        val blank = TextView(context).apply { typeface = Ui.font(context); textSize = 14f; setTextColor(Ui.INK); alpha = 0.85f }
        addView(BenchLayout.lay(context, "Draw a sticker", "Draw it on the card with anything from your bag. It is cut out round what you draw.", null, ScrollView(context).apply { addView(list) }, scratch,
            onUndo = null, doneLabel = "Make the sticker", extra = listOf(Ui.iconPill(context, IconDrawable.Icon.CLOSE, "Leave without making it") { onCancel() }, blank)) {
            val made = scratch.drawing(PX_PER_MM)?.let(::trim)
            if (made == null) blank.text = "Draw something first." else onMade(made, MmSize(made.width / PX_PER_MM, made.height / PX_PER_MM))
        }, LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.MATCH_PARENT))
        scratch.onInk = { blank.text = "" }
        setOnApplyWindowInsetsListener { v, insets ->
            @Suppress("DEPRECATION") v.setPadding(insets.systemWindowInsetLeft, insets.systemWindowInsetTop, insets.systemWindowInsetRight, insets.systemWindowInsetBottom)
            insets
        }
    }

    private fun mark(v: View, on: Boolean) {
        (v.background as GradientDrawable).run { setColor(if (on) Ui.palette.cellOn else Ui.palette.cell); setStroke(Ui.dp(context, if (on) 2f else 1f).toInt(), if (on) Ui.ACCENT else Ui.palette.line) }
        v.isSelected = on
    }

    private fun penCell(t: BagContents.Item, st: BrushStyle, act: (View) -> Unit): View = object : View(context) {
        override fun onDraw(canvas: Canvas) {
            val s = ToolArt.size(t.stationery.tool)
            val k = minOf(width * 0.84f / s.lengthMm, height * 0.7f / s.widthMm)
            canvas.translate((width - s.lengthMm * k) / 2, height / 2f); canvas.scale(k, k); canvas.rotate(-90f)
            ToolArt.draw(canvas, t.stationery.tool, st)
        }
    }.apply {
        background = GradientDrawable().apply { cornerRadius = Ui.dp(context, 12f) }
        contentDescription = "Draw with this ${t.stationery.tool.code}"; isClickable = true
        setOnClickListener { act(this) }
    }

    companion object {
        const val CARD_MM = 60.0
        const val PX_PER_MM = 20.0

        /** [b] cut down to what is drawn on it, or null when nothing is. */
        fun trim(b: Bitmap): Bitmap? {
            val w = b.width; val row = IntArray(w)
            var x0 = w; var x1 = -1; var y0 = b.height; var y1 = -1
            for (y in 0 until b.height) {
                b.getPixels(row, 0, w, 0, y, w, 1)
                val a = row.indexOfFirst { it ushr 24 > 8 }; if (a < 0) continue
                x0 = minOf(x0, a); x1 = maxOf(x1, row.indexOfLast { it ushr 24 > 8 }); if (y < y0) y0 = y; y1 = y
            }
            return if (x1 < 0) null else Bitmap.createBitmap(b, x0, y0, x1 - x0 + 1, y1 - y0 + 1)
        }
    }
}
