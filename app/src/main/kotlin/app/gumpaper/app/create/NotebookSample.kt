package app.gumpaper.app.create

import android.annotation.SuppressLint
import android.content.Context
import android.graphics.Canvas
import android.graphics.Paint
import app.gumpaper.app.notebook.NotebookArt
import app.gumpaper.app.notebook.NotebookView
import app.gumpaper.app.surface.CoverPeek
import app.gumpaper.app.ui.Ui
import app.gumpaper.core.MmRect
import app.gumpaper.text.layout.NotebookBinding
import kotlin.math.max
import kotlin.math.min

/**
 * The sample of a notebook being bound (CREATE-04), its paper drawn by the notebook's own art: two
 * pages one under the other as in the notebook, or a single one where they are turned; an endless
 * side runs on past the edge.
 */
@SuppressLint("ViewConstructor")
class NotebookSample(context: Context, private val binding: () -> NotebookBinding) : SamplePane(context) {
    private val number = Paint(Paint.ANTI_ALIAS_FLAG or Paint.LINEAR_TEXT_FLAG).apply { textAlign = Paint.Align.CENTER; textSize = NotebookArt.NUMBER_SIZE_MM.toFloat() }
    private var art = NotebookArt(binding())
    private var drawn = binding()

    private val w get() = binding().widthMm?.toFloat() ?: ENDLESS_W
    private val h get() = binding().heightMm?.toFloat() ?: ENDLESS_H
    private val pages get() = if (binding().turned) 1 else 2

    override val inkArgb get() = if (binding().night) 0xFFE8E2D6.toInt() else 0xFF22304A.toInt()
    override val closed get() = binding().let {
        Closed("Your notebook, closed", it.coverArgb or 0xFF000000.toInt(), it.coverMaterial, it.pageEdges, it.edgeArgb, it.widthMm?.toFloat() ?: 148f, it.heightMm?.toFloat() ?: 210f)
    }

    override fun reach() = w to h * pages + (pages - 1) * GAP
    /** A whole page; an endless side is as long as there is room for. */
    override fun whole(w: Float, h: Float): Float {
        val b = binding()
        return min(b.widthMm?.let { w / (it.toFloat() + 2f) } ?: actualPxPerMm, b.heightMm?.let { h / (it.toFloat() + 2f) } ?: actualPxPerMm)
    }

    override fun remark(): String? {
        val b = binding()
        return when {
            b.widthMm == null && b.heightMm == null -> "Every page carries on to the right and downwards."
            b.widthMm == null -> "Every page carries on to the right."
            b.heightMm == null -> "Every page carries on downwards."
            else -> null
        }
    }

    override fun hint() = if (writing) null else "Try your pen on the page: this writing is never kept. Pinch to zoom."

    override fun drawSample(c: Canvas, left: Float, top: Float, s: Float) {
        val b = binding()
        if (b != drawn) { drawn = b; art = NotebookArt(b) }
        c.save(); c.translate(left, top); c.scale(s, s)
        for (i in 0 until pages) {
            val y = i * (h + GAP)
            // What of this page is on screen: an endless one is far longer than that.
            val seen = MmRect(max(0f, -left / s).toDouble(), max(0f, -top / s - y).toDouble(), min(w, (width - left) / s).toDouble(), min(h, (height - top) / s - y).toDouble())
            if (seen.isEmpty) continue
            c.save(); c.translate(0f, y)
            BindSample.openBook(c, w, h, b.coverArgb or 0xFF000000.toInt(), b.coverMaterial, CoverPeek.edge(b.pageEdges, b.edgeArgb))
            c.clipRect(0f, 0f, w, h)
            art.drawPaper(c, seen, s.toDouble())
            if (b.heightMm != null && b.pageNumbers) {
                number.color = NotebookArt.numberArgb(b); number.typeface = Ui.font(context)
                c.drawText("${i + 1}", NotebookArt.numberX(b).toFloat(), h - NotebookArt.NUMBER_FOOT_MM.toFloat(), number)
            }
            c.restore()
        }
        c.restore()
    }

    private companion object {
        /** How much of an endless page can be moved about in. */
        const val ENDLESS_W = 600f
        const val ENDLESS_H = 900f
        const val GAP = NotebookView.GAP_MM.toFloat()
    }
}
