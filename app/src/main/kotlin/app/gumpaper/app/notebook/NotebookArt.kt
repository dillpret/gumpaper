package app.gumpaper.app.notebook

import android.graphics.Canvas
import android.graphics.Paint
import app.gumpaper.core.MmRect
import app.gumpaper.ink.SurfaceArt
import app.gumpaper.ink.text.PaperTexture
import app.gumpaper.text.layout.NotebookBinding
import kotlin.math.ceil
import kotlin.math.floor

/**
 * A notebook page's paper as bound (CREATE-08 notebook options): colour, texture, ruling (lines,
 * grid or dots at a spacing in millimetres, in the ruling colour) and an optional margin line.
 * Drawn into the page's tiles under all ink, and by export through the same code (ENG-15).
 * Page numbers are not part of the paper: pages move, so they are drawn over the tiles.
 */
class NotebookArt(private val b: NotebookBinding) : SurfaceArt {
    private val grain = PaperTexture.paint(b.paperTexture)
    private val rule = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = b.rulingArgb; style = Paint.Style.STROKE }
    private val dot = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = b.rulingArgb; style = Paint.Style.FILL }
    private val marginPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = b.marginLineArgb; style = Paint.Style.STROKE }

    override val opaque: Boolean get() = true
    override val paperArgb: Int get() = b.paperArgb

    override fun drawPaper(canvas: Canvas, local: MmRect, pxPerMm: Double) {
        canvas.drawColor(b.paperArgb or 0xFF000000.toInt())
        grain?.let { canvas.drawRect(local.minX.toFloat(), local.minY.toFloat(), local.maxX.toFloat(), local.maxY.toFloat(), it) }
        drawRuling(canvas, local, pxPerMm)
    }

    /** The ruling and margin line alone, in [local]. */
    fun drawRuling(canvas: Canvas, local: MmRect, pxPerMm: Double) {
        val s = b.rulingSpacingMm.coerceAtLeast(2.0)
        // A hairline that stays visible when zoomed out and fine when zoomed in.
        val w = (0.6 / pxPerMm).coerceIn(0.08, 0.25).toFloat()
        // Paints of its own: tiles of several densities are drawn at once on their own threads, and
        // with one shared paint a coarse tile's width got into a sharp tile half way down it, whose
        // lines came out thick from there on (owner 2026-12-23).
        val rule = Paint(rule).apply { strokeWidth = w }
        // Lines start one spacing in from the page top (and from the page left for a grid), like real paper.
        val x0 = local.minX.toFloat(); val x1 = local.maxX.toFloat()
        val y0 = local.minY.toFloat(); val y1 = local.maxY.toFloat()
        fun from(v: Double) = (floor(v / s) * s).let { if (it < v) it + s else it }
        when (b.ruling) {
            "lines" -> { var y = from(local.minY); while (y <= local.maxY) { if (y > 0.0) canvas.drawLine(x0, y.toFloat(), x1, y.toFloat(), rule); y += s } }
            "grid" -> {
                var y = from(local.minY); while (y <= local.maxY) { canvas.drawLine(x0, y.toFloat(), x1, y.toFloat(), rule); y += s }
                var x = from(local.minX); while (x <= local.maxX) { canvas.drawLine(x.toFloat(), y0, x.toFloat(), y1, rule); x += s }
            }
            "dots" -> {
                val r = (0.22 * s / 5).coerceIn(0.14, 0.32).toFloat()
                var y = from(local.minY)
                while (y <= local.maxY) {
                    var x = from(local.minX)
                    while (x <= local.maxX) { canvas.drawCircle(x.toFloat(), y.toFloat(), r, dot); x += s }
                    y += s
                }
            }
        }
        if (b.marginLine) {
            val marginPaint = Paint(marginPaint).apply { strokeWidth = w * 1.4f }
            val mx = MARGIN_LINE_MM.toFloat()
            if (mx >= local.minX && mx <= local.maxX) canvas.drawLine(mx, y0, mx, y1, marginPaint)
        }
    }

    companion object {
        /** Where the optional margin line runs, from the page's left edge. */
        const val MARGIN_LINE_MM = 22.0

        /** Page numbers at the foot of each page (CREATE-08): this tall, this far above the bottom edge. */
        const val NUMBER_SIZE_MM = 3.0
        const val NUMBER_FOOT_MM = 5.0
        /** The middle of the number, from the page's left edge: halfway across, or near the start of a page endless to the right. */
        fun numberX(b: NotebookBinding): Double = b.widthMm?.div(2) ?: 12.0
        fun numberArgb(b: NotebookBinding): Int = (if (b.night) 0x99FFFFFF else 0x88000000).toInt()

        /** How many ruling steps fit [mm] (for previews). */
        fun steps(mm: Double, spacing: Double) = ceil(mm / spacing).toInt()
    }
}
