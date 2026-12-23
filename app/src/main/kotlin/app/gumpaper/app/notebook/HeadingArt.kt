package app.gumpaper.app.notebook

import android.graphics.Canvas
import android.graphics.Paint
import android.graphics.RectF
import app.gumpaper.core.Id
import app.gumpaper.core.MmRect
import app.gumpaper.core.model.BrushStyle
import app.gumpaper.core.model.Heading
import app.gumpaper.core.model.InkPortion
import app.gumpaper.core.model.Outline
import app.gumpaper.ink.LyingArt
import app.gumpaper.ink.PaperEdge
import app.gumpaper.ink.SurfaceArt
import app.gumpaper.ink.TileContent
import app.gumpaper.text.layout.NotebookBinding

/**
 * Everything a notebook page shows in [region]: its paper and ink, each of [heads] on top like a
 * slip of the same paper with its title on it, then what is [lying] on the page. [inkRegion] is
 * [region] with room for see-through things; [ink] reads the ink on a surface.
 */
fun pageContent(
    page: Id, art: NotebookArt, binding: NotebookBinding, region: MmRect, heads: List<Heading>, lying: List<LyingArt>, inkRegion: MmRect, outline: Outline?, edge: PaperEdge? = null,
    ink: (Id, MmRect) -> List<Pair<InkPortion, BrushStyle>>,
): TileContent {
    // Past the edge of the page only what hangs off it shows (OBJECT-27).
    if (edge?.paper?.intersects(region) == false) return TileContent(null, emptyList(), lying = lying, paperArgb = art.paperArgb, edge = edge)
    val here = heads.filter { it.rect.intersects(region) }
    val written = ink(page, inkRegion)
    if (here.isEmpty()) return TileContent(art, written, outline, lying = lying, edge = edge)
    val titles = here.flatMap { h -> ink(h.id, region.offset(-h.xMm, -h.yMm)).map { NotebookView.onPage(it.first, h) to it.second } }
    return TileContent(art, written, outline, above = TileContent(HeadingArt(art, binding, here, cover = true), titles), lying = lying, edge = edge)
}

/**
 * A page's paper with its heading areas (NOTE-06): each area is a faint ruled box, drawn as if
 * with the stencil, marked with its level (1 to 3) in the top corner. Heavier for H1, lighter for
 * H3. Drawn above tints and below ink, so the title always reads on top, and by tiles,
 * thumbnails, the contents and export through the same code (ENG-15).
 *
 * With [cover] the areas lie over the page like slips of its paper: each hides most of what was
 * written under it (a faint ghost stays), keeps the page's ruling, and draws nothing outside
 * itself (owner 2026-12-21: a frame dropped on writing looked as if that writing became its
 * title). No layers, so a PDF keeps it sharp.
 */
class HeadingArt(private val paper: SurfaceArt, private val binding: NotebookBinding, private val headings: List<Heading>, private val cover: Boolean = false) : SurfaceArt {
    private val line = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.STROKE; color = frameColour(binding) }
    private val wash = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = (frameColour(binding) and 0x00FFFFFF) or 0x0D000000 }
    private val mark = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = frameColour(binding); textSize = 2.6f; isFakeBoldText = true }
    private val r = RectF()

    private val slip = Paint().apply { color = (binding.paperArgb and 0x00FFFFFF) or (COVER_ALPHA shl 24) }

    override val opaque: Boolean get() = !cover && paper.opaque
    override val paperArgb: Int get() = binding.paperArgb

    override fun drawPaper(canvas: Canvas, local: MmRect, pxPerMm: Double) {
        if (!cover) { paper.drawPaper(canvas, local, pxPerMm); return }
        for (h in headings) {
            val a = h.rect
            if (!a.intersects(local)) continue
            canvas.save()
            canvas.clipRect(a.minX.toFloat(), a.minY.toFloat(), a.maxX.toFloat(), a.maxY.toFloat())
            canvas.drawRoundRect(a.minX.toFloat(), a.minY.toFloat(), a.maxX.toFloat(), a.maxY.toFloat(), 1.2f, 1.2f, slip)
            (paper as? NotebookArt)?.drawRuling(canvas, a, pxPerMm)
            canvas.restore()
        }
    }

    override fun drawPrinted(canvas: Canvas, local: MmRect, pxPerMm: Double) {
        if (!cover) paper.drawPrinted(canvas, local, pxPerMm)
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
        /** How much of what lies under a heading area its paper hides (of 255). */
        const val COVER_ALPHA = 0xE6

        /** The ruling colour, a little stronger: the stencil's pencil line. */
        fun frameColour(b: NotebookBinding): Int {
            val base = b.rulingArgb and 0x00FFFFFF
            return base or (if (b.night) 0x99000000.toInt() else 0x80000000.toInt())
        }
    }
}
