package app.gumpaper.app.notebook

import android.graphics.Color
import android.graphics.Paint
import app.gumpaper.app.export.Sheet
import app.gumpaper.core.MmRect
import app.gumpaper.core.export.ExportPlan
import app.gumpaper.core.model.Overhang
import app.gumpaper.ink.PageDrawing

/**
 * A notebook's pages as export sheets (EXPORT-01): each drawn by [PageDrawing] with the
 * notebook's own paper art and ink, exactly as its tiles are (ENG-15), plus the page number the
 * screen draws over them. The desk, shadows and cover peeking out are not part of a page.
 */
object NotebookSheets {
    private val EVERYWHERE = MmRect(-1e7, -1e7, 1e7, 1e7)

    /** Stored pages [range] (counting from 1) of a paged notebook. The waiting blank page is never exported. */
    fun pages(mode: NotebookMode, range: IntRange): List<Sheet> {
        val b = mode.binding
        val w = b.widthMm ?: return emptyList(); val h = b.heightMm ?: return emptyList()
        val stored = mode.stored
        return range.filter { it in 1..stored.size }.map { n ->
            val s = stored[n - 1]
            val paper = MmRect(0.0, 0.0, w, h)
            // Room for what hangs off the page, so nothing written there is lost (OBJECT-27).
            val region = Overhang.sheet(paper, paper, mode.view.lyingOn(s.id))
            Sheet(region.width, region.height, "page $n") { canvas, renderer, k ->
                if (region != paper) canvas.drawColor(Color.WHITE)
                // The page as its tiles show it: headings, clippings, photos and everything else on it.
                PageDrawing.draw(canvas, renderer, region, k, mode.view.pageContent(s.id, region, preview = false, skip = null, outline = s.outline, lifted = emptySet(), behindArgb = Color.WHITE))
                if (mode.view.numberShows(n - 1)) {
                    val p = Paint(Paint.ANTI_ALIAS_FLAG).apply {
                        textAlign = Paint.Align.CENTER; color = NotebookArt.numberArgb(b); textSize = (NotebookArt.NUMBER_SIZE_MM * k).toFloat()
                    }
                    canvas.drawText(n.toString(), ((w / 2 - region.minX) * k).toFloat(), ((h - NotebookArt.NUMBER_FOOT_MM - region.minY) * k).toFloat(), p)
                }
            }
        }
    }

    /**
     * A continuous notebook: its fixed size, or for an endless side the written area with a
     * little paper around it, cut into sheets a PDF can hold ([ExportPlan.canvasSheets]).
     */
    fun canvas(mode: NotebookMode): List<Sheet> {
        val s = mode.pages.all.firstOrNull() ?: return emptyList()
        val b = mode.binding
        val inkBounds = mode.doc.inkIn(s.id, EVERYWHERE, withPreview = false).fold(MmRect.EMPTY) { acc, i -> acc.union(i.portion.bounds) }
            .let { ink -> mode.view.lyingOn(s.id).fold(ink) { acc, p -> acc.union(p.area(1.0)) } }
        val rects = ExportPlan.canvasSheets(inkBounds, b.widthMm, b.heightMm)
        val paper = mode.view.areaOf(0)
        return rects.mapIndexed { i, cut ->
            val r = Overhang.sheet(cut, paper, mode.view.lyingOn(s.id))
            Sheet(r.width, r.height, if (rects.size == 1) "canvas" else "part ${i + 1}") { canvas, renderer, k ->
                if (r != cut) canvas.drawColor(Color.WHITE)
                PageDrawing.draw(canvas, renderer, r, k, mode.view.pageContent(s.id, r, preview = false, skip = null, outline = s.outline, lifted = emptySet(), behindArgb = Color.WHITE))
            }
        }
    }
}
