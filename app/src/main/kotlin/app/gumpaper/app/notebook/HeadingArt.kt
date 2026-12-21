package app.gumpaper.app.notebook

import android.graphics.Canvas
import android.graphics.Paint
import android.graphics.RectF
import app.gumpaper.core.MmRect
import app.gumpaper.core.model.Heading
import app.gumpaper.ink.SurfaceArt
import app.gumpaper.text.layout.NotebookBinding

/**
 * A page's paper with its heading areas (NOTE-06): each area is a faint ruled box, drawn as if
 * with the stencil, marked with its level (1 to 3) in the top corner. Heavier for H1, lighter for
 * H3. Drawn into the page tiles above tints and below ink, so the title always reads on top, and
 * by thumbnails, the contents and export through the same code (ENG-15).
 */
class HeadingArt(private val paper: SurfaceArt, binding: NotebookBinding, private val headings: List<Heading>) : SurfaceArt {
    private val line = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.STROKE; color = frameColour(binding) }
    private val wash = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = (frameColour(binding) and 0x00FFFFFF) or 0x0D000000 }
    private val mark = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = frameColour(binding); textSize = 2.6f; isFakeBoldText = true }
    private val r = RectF()

    override val opaque: Boolean get() = paper.opaque

    override fun drawPaper(canvas: Canvas, local: MmRect, pxPerMm: Double) = paper.drawPaper(canvas, local, pxPerMm)

    override fun drawPrinted(canvas: Canvas, local: MmRect, pxPerMm: Double) {
        paper.drawPrinted(canvas, local, pxPerMm)
        for (h in headings) {
            val a = h.rect
            if (!a.intersects(local)) continue
            r.set(a.minX.toFloat(), a.minY.toFloat(), a.maxX.toFloat(), a.maxY.toFloat())
            if (h.level == 1) canvas.drawRoundRect(r, 1.2f, 1.2f, wash)
            // Never thinner than a hairline on screen.
            line.strokeWidth = maxOf(WIDTHS[h.level - 1], (0.8 / pxPerMm).toFloat())
            canvas.drawRoundRect(r, 1.2f, 1.2f, line)
            canvas.drawText(h.level.toString(), r.left + 0.9f, r.top + 2.8f, mark)
        }
    }

    companion object {
        private val WIDTHS = floatArrayOf(0.35f, 0.25f, 0.18f)

        /** The ruling colour, a little stronger: the stencil's pencil line. */
        fun frameColour(b: NotebookBinding): Int {
            val base = b.rulingArgb and 0x00FFFFFF
            return base or (if (b.night) 0x99000000.toInt() else 0x80000000.toInt())
        }
    }
}
