package app.gumpaper.app.notebook

import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import app.gumpaper.app.export.Sheet
import app.gumpaper.core.MmRect
import app.gumpaper.core.export.ExportPlan
import app.gumpaper.core.model.Overhang
import app.gumpaper.ink.PageDrawing
import app.gumpaper.text.layout.NotebookBinding

/**
 * A notebook's pages as export sheets (EXPORT-01): each drawn by [PageDrawing] with the
 * notebook's own paper art and ink, exactly as its tiles are (ENG-15), plus the page number the
 * screen draws over them. The desk, shadows and cover peeking out are not part of a page.
 */
object NotebookSheets {
    /**
     * Stored pages [range] (counting from 1). The waiting blank page is never exported. A page of a
     * set size is one sheet; an endless one is its written part with a little paper round it, cut
     * into sheets a PDF can hold ([ExportPlan.canvasSheets]).
     */
    fun pages(mode: NotebookMode, range: IntRange): List<Sheet> = range.filter { it in 1..mode.stored.size }.flatMap { n -> page(mode, n) }

    private fun page(mode: NotebookMode, n: Int): List<Sheet> {
        val b = mode.binding; val s = mode.stored[n - 1]
        val finite = b.widthMm != null && b.heightMm != null
        val cuts = ExportPlan.canvasSheets(if (finite) MmRect.EMPTY else mode.writtenOn(s.id), b.widthMm, b.heightMm)
        return cuts.mapIndexed { i, cut ->
            // Room for what hangs off the page, so nothing written there is lost (OBJECT-27).
            val region = Overhang.sheet(cut, b.paperArea, mode.view.lyingOn(s.id))
            Sheet(region.width, region.height, if (cuts.size == 1) "page $n" else "page $n part ${i + 1}") { canvas, renderer, k ->
                if (region != cut) canvas.drawColor(Color.WHITE)
                // The page as its tiles show it: headings, clippings, photos and everything else on it.
                PageDrawing.draw(canvas, renderer, region, k, mode.view.pageContent(s.id, region, preview = false, skip = null, outline = s.outline, lifted = emptySet(), behindArgb = Color.WHITE))
                if (mode.view.numberShows(n - 1)) drawNumber(canvas, b, n, region, k)
            }
        }
    }

    private fun drawNumber(canvas: Canvas, b: NotebookBinding, n: Int, region: MmRect, k: Double) {
        val foot = (b.heightMm ?: return) - NotebookArt.NUMBER_FOOT_MM
        val p = Paint(Paint.ANTI_ALIAS_FLAG).apply { textAlign = Paint.Align.CENTER; color = NotebookArt.numberArgb(b); textSize = (NotebookArt.NUMBER_SIZE_MM * k).toFloat() }
        canvas.drawText(n.toString(), ((NotebookArt.numberX(b) - region.minX) * k).toFloat(), ((foot - region.minY) * k).toFloat(), p)
    }
}
