package app.gumpaper.app.notebook

import android.graphics.Canvas
import android.graphics.Paint
import app.gumpaper.core.MmRect
import app.gumpaper.ink.SurfaceArt
import app.gumpaper.ink.text.PaperTexture
import app.gumpaper.text.layout.NotebookBinding
import app.gumpaper.text.layout.Ruled
import kotlin.math.ceil
import kotlin.math.floor
import kotlin.math.max
import kotlin.math.min

/**
 * A notebook page's paper as bound (CREATE-08 notebook options): colour, texture, ruling (where
 * [Ruled] says, in the ruling colour) and an optional margin line.
 * Drawn into the page's tiles under all ink, and by export through the same code (ENG-15).
 * Page numbers are not part of the paper: pages move, so they are drawn over the tiles.
 */
class NotebookArt(private val b: NotebookBinding) : SurfaceArt {
    private val ruled = Ruled(b)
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
        // A hairline that stays visible when zoomed out and fine when zoomed in.
        val w = (0.6 / pxPerMm).coerceIn(0.08, 0.25).toFloat()
        // Paints of its own: tiles of several densities are drawn at once on their own threads, and
        // with one shared paint a coarse tile's width got into a sharp tile half way down it, whose
        // lines came out thick from there on (owner 2026-12-23).
        val rule = Paint(rule).apply { strokeWidth = w }
        ruled.rows(local.minY - DOT_MM, local.maxY + if (b.ruling == "guides") ruled.step / 2 else DOT_MM).forEach { y -> ruled.columns.forEach { row(canvas, local, y, it, rule) } }
        if (b.ruling == "grid") upright(canvas, local, rule)
        val y0 = max(local.minY, 0.0).toFloat(); val y1 = local.maxY.toFloat()
        fun line(x: Double, p: Paint) { if (x >= local.minX - 1 && x <= local.maxX + 1) canvas.drawLine(x.toFloat(), y0, x.toFloat(), y1, p) }
        val strong = Paint(rule).apply { strokeWidth = w * 1.4f }
        val m = ruled.middle; val p = ruled.parting
        if (m != null && p != null) {
            val from = max(p.start, local.minY); val to = min(p.endInclusive, local.maxY)
            if (to > from && m in local.minX - 1..local.maxX + 1) canvas.drawLine(m.toFloat(), from.toFloat(), m.toFloat(), to.toFloat(), strong)
        }
        for (y in listOfNotNull(ruled.headY, ruled.footY)) if (y in local.minY - DOT_MM..local.maxY + DOT_MM) canvas.drawLine(local.minX.toFloat(), y.toFloat(), local.maxX.toFloat(), y.toFloat(), strong)
        if (b.marginLine) line(b.marginLineMm, Paint(marginPaint).apply { strokeWidth = w * 1.4f })
    }

    /** One row of the ruling in [column]. */
    private fun row(canvas: Canvas, local: MmRect, y: Double, column: MmRect, rule: Paint) {
        val x0 = max(local.minX, column.minX).toFloat(); val x1 = min(local.maxX, column.maxX).toFloat()
        if (x1 < x0) return
        when (b.ruling) {
            "lines", "grid" -> canvas.drawLine(x0, y.toFloat(), x1, y.toFloat(), rule)
            "guides" -> { canvas.drawLine(x0, y.toFloat(), x1, y.toFloat(), rule); broken(canvas, x0, x1, (y - ruled.step / 2).toFloat(), column.minX, rule) }
            "dots", "slanted" -> {
                val r = (0.22 * ruled.step / 5).coerceIn(0.14, 0.32).toFloat()
                ruled.across(column, local.minX - DOT_MM, local.maxX + DOT_MM, ruled.shifted(y)).forEach { canvas.drawCircle(it.toFloat(), y.toFloat(), r, dot) }
            }
        }
    }

    /** The broken line of the handwriting guides, its dashes counted from the column's edge so that tiles meet. */
    private fun broken(canvas: Canvas, x0: Float, x1: Float, y: Float, from: Double, rule: Paint) {
        var x = from + floor((x0 - from) / DASH_MM) * DASH_MM
        while (x < x1) { canvas.drawLine(max(x, x0.toDouble()).toFloat(), y, min(x + DASH_MM / 2, x1.toDouble()).toFloat(), y, rule); x += DASH_MM }
    }

    private fun upright(canvas: Canvas, local: MmRect, rule: Paint) {
        val y0 = max(local.minY, ruled.area.minY).toFloat(); val y1 = min(local.maxY, ruled.area.maxY).toFloat()
        if (y1 > y0) for (c in ruled.columns) ruled.across(c, local.minX, local.maxX).forEach { canvas.drawLine(it.toFloat(), y0, it.toFloat(), y1, rule) }
    }

    companion object {
        /** A dash of the handwriting guides and the gap after it. */
        private const val DASH_MM = 3.0
        /** What reaches over the edge of a piece drawn is drawn in both: no dot is cut in half. */
        private const val DOT_MM = 0.4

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
