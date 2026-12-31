package app.gumpaper.app.bible

import android.graphics.Color
import android.graphics.Paint
import app.gumpaper.app.export.Sheet
import app.gumpaper.core.MmRect
import app.gumpaper.core.export.ExportPlan
import app.gumpaper.core.model.Overhang
import app.gumpaper.ink.PageDrawing
import app.gumpaper.ink.PaperEdge
import app.gumpaper.ink.TileContent

/**
 * Bible chapters as export sheets (EXPORT-04): the bound scroll as it is printed and marked,
 * drawn by the same page code as its tiles (ENG-15), cut into pages about the shape of A-series
 * paper between lines. With margin notes, each page carries the margin beside it, every note of
 * the page level with its passage (pushed down only by the note above), and grows to hold them.
 */
object BibleSheets {
    /** Pages are at most this many times as tall as the Bible is wide (A-series paper). */
    private const val PAGE_RATIO = 1.4142
    private const val NOTE_GAP_MM = 2.0

    /**
     * Sheets for chapters [range] of the scroll on screen, counted from 1 in the order the
     * scroll's chapters come ([app.gumpaper.text.layout.FrozenLayout.chapters]). Gathered on the
     * UI thread; drawn on the export thread.
     */
    fun chapters(page: StudyView, margin: MarginView, range: IntRange, withNotes: Boolean): List<Sheet> {
        val scroll = page.surface ?: return emptyList()
        val layout = page.layout ?: return emptyList()
        val art = page.artFor(scroll) ?: return emptyList()
        val anchors = layout.chapters
        val whole = layout.paper; val w = whole.width
        val tops = DoubleArray(layout.lines.size) { layout.lines[it].top }
        val bottoms = DoubleArray(layout.lines.size) { layout.lines[it].bottom }
        val bibleArgb = margin.bibleArgb or 0xFF000000.toInt()
        val notesW = margin.shownWidthMm
        val sections = if (withNotes) margin.sections.mapNotNull { s ->
            val f = s.fragments.minByOrNull { it.top } ?: return@mapNotNull null
            val e = margin.exportSection(s, notesW) ?: return@mapNotNull null
            Triple(f.top - (s.clipTop - s.placed.top), e, f.top)
        } else emptyList()
        val chosen = if (anchors.isEmpty()) listOf(0.0 to layout.heightMm) else range.filter { it in 1..anchors.size }.map { i ->
            val top = if (i == 1) 0.0 else anchors[i - 1].top
            val bottom = anchors.getOrNull(i)?.top ?: layout.heightMm
            top to bottom
        }
        val out = ArrayList<Sheet>()
        for ((ct, cb) in chosen) {
            val bands = ExportPlan.bands(tops, bottoms, ct, cb, w * PAGE_RATIO)
            bands.forEachIndexed { bi, (bt, bb) ->
                val last = bi == bands.lastIndex
                val here = sections.filter { (_, _, passage) -> passage >= bt && (passage < bb || (last && passage < cb)) }.sortedBy { it.first }
                val (noteTops, notesH) = ExportPlan.stackBeside(here.map { (it.first - bt).coerceAtLeast(0.0) }, here.map { it.second.heightMm }, NOTE_GAP_MM)
                // Room for what hangs off the page, so nothing written there is lost (OBJECT-27).
                val cut = MmRect(whole.minX, bt, whole.maxX, bb); val paper = whole
                val region = Overhang.sheet(cut, paper, page.layer.on(scroll))
                val above = bt - region.minY
                val h = maxOf(region.height, above + notesH)
                val sheetW = if (withNotes) region.width + notesW else region.width
                out += Sheet(sheetW, h, "page ${out.size + 1}") { c, renderer, k ->
                    val ink = page.inkFor(scroll, region)
                    val left = whole.minX - region.minX
                    if (region != cut) c.drawColor(Color.WHITE)
                    if (h > region.height) c.drawRect((left * k).toFloat(), (region.height * k).toFloat(), ((left + w) * k).toFloat(), (h * k).toFloat(), Paint().apply { color = bibleArgb })
                    PageDrawing.draw(c, renderer, region, k, TileContent(art, ink, lying = page.layer.art(scroll, region, preview = false, lifted = emptySet()), edge = PaperEdge(paper, Color.WHITE)))
                    if (withNotes) {
                        c.save(); c.translate((region.width * k).toFloat(), 0f)
                        c.drawRect(0f, 0f, (notesW * k).toFloat(), (h * k).toFloat(), Paint().apply { color = margin.paperArgb or 0xFF000000.toInt() })
                        here.forEachIndexed { i, (_, e, _) ->
                            c.save(); c.translate(0f, ((above + noteTops[i]) * k).toFloat()); e.draw(c, renderer, k); c.restore()
                        }
                        // The divider's seam between the Bible and its margin.
                        c.drawRect(0f, 0f, (0.35 * k).toFloat(), (h * k).toFloat(), Paint().apply { color = 0x33000000 })
                        c.restore()
                    }
                }
            }
        }
        return out
    }
}
