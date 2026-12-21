package app.gumpaper.app.notebook

import android.graphics.Paint
import app.gumpaper.app.export.Sheet
import app.gumpaper.core.MmRect
import app.gumpaper.core.export.ExportPlan
import app.gumpaper.ink.PageDrawing
import app.gumpaper.ink.TileContent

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
        val art = NotebookArt(b)
        return range.filter { it in 1..stored.size }.map { n ->
            val s = stored[n - 1]
            Sheet(w, h, "page $n") { canvas, renderer, k ->
                val region = MmRect(0.0, 0.0, w, h)
                val ink = mode.doc.inkIn(s.id, region, withPreview = false).map { it.portion to mode.view.style(it.style) }
                PageDrawing.draw(canvas, renderer, region, k, TileContent(art, ink, s.outline))
                drawClips(mode, s.id, canvas, renderer, k, region)
                if (b.pageNumbers) {
                    val p = Paint(Paint.ANTI_ALIAS_FLAG).apply {
                        textAlign = Paint.Align.CENTER; color = NotebookArt.numberArgb(b); textSize = (NotebookArt.NUMBER_SIZE_MM * k).toFloat()
                    }
                    canvas.drawText(n.toString(), (w / 2 * k).toFloat(), ((h - NotebookArt.NUMBER_FOOT_MM) * k).toFloat(), p)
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
        val art = NotebookArt(b)
        val rects = ExportPlan.canvasSheets(inkBounds, b.widthMm, b.heightMm)
        return rects.mapIndexed { i, r ->
            Sheet(r.width, r.height, if (rects.size == 1) "canvas" else "part ${i + 1}") { canvas, renderer, k ->
                val ink = mode.doc.inkIn(s.id, r, withPreview = false).map { it.portion to mode.view.style(it.style) }
                PageDrawing.draw(canvas, renderer, r, k, TileContent(art, ink, s.outline))
                drawClips(mode, s.id, canvas, renderer, k, r)
            }
        }
    }

    /**
     * The scripture clippings lying on [page] (CLIP-01), with their own ink and tape, turned and
     * scaled as on screen; [region] is the page area at the canvas origin.
     */
    private fun drawClips(mode: NotebookMode, page: app.gumpaper.core.Id, canvas: android.graphics.Canvas, renderer: app.gumpaper.ink.TileRenderer, k: Double, region: MmRect) {
        val clips = mode.doc.clipsInBook(mode.book.id)[page] ?: return
        val art = mode.clipArt
        for (c in clips) {
            val l = art.layout(c) ?: continue
            val ink = mode.doc.inkIn(c.id, EVERYWHERE, withPreview = false).map { it.portion to mode.view.style(it.style) }
            val pad = (app.gumpaper.app.study.ClipFade.PAD_MM * k).toFloat()
            canvas.save()
            canvas.translate(((c.xMm - region.minX) * k).toFloat(), ((c.yMm - region.minY) * k).toFloat())
            if (c.rotDeg != 0f) canvas.rotate(c.rotDeg)
            if (c.scale != 1f) canvas.scale(c.scale, c.scale)
            canvas.save(); canvas.translate(-pad, -pad)
            art.drawScrap(canvas, l, c.sourceBook, k.toFloat(), mode.binding.paperArgb, ink, renderer)
            canvas.restore()
            if (c.taped) app.gumpaper.app.study.ClipPainter.drawTape(canvas, (l.widthMm * k).toFloat(), k.toFloat())
            canvas.restore()
        }
    }
}
