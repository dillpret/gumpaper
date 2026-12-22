package app.gumpaper.core.clip

import app.gumpaper.core.MmPoint
import app.gumpaper.core.MmRect

/**
 * Where a passage picked while taking notes lies down by itself (CLIP-12): just under the lowest
 * writing in view, in line with it, so it never covers anything and the writing carries on
 * beneath it. All in the page's own millimetres.
 */
object ClipLanding {
    /** Space left between the clipping and whatever is above or below it. */
    const val GAP_MM = 4.0
    /** Space kept to the page's edges. */
    const val EDGE_MM = 2.0
    /** Where it starts from the left on a page with nothing written in view. */
    const val INDENT_MM = 8.0

    /**
     * The top left corner for a clipping [width] by [height], or null when [page] has no room for
     * it below the writing. [things] are the boxes of everything on the page (ink, clippings,
     * photos, headings), [view] the part of the page on screen.
     */
    fun below(things: List<MmRect>, view: MmRect, page: MmRect, width: Double, height: Double): MmPoint? {
        val rows = rows(things)
        val from = rows.indexOfLast { it.minY < view.maxY && it.maxY > view.minY }
        var y = if (from >= 0) rows[from].maxY + GAP_MM else maxOf(view.minY, page.minY) + GAP_MM
        // Writing further down the page is never covered: the clipping goes in the first gap that holds it.
        for (next in rows.drop(from + 1)) {
            if (next.maxY + GAP_MM <= y) continue
            if (y + height + GAP_MM <= next.minY) break
            y = next.maxY + GAP_MM
        }
        if (y + height + EDGE_MM > page.maxY) return null
        return MmPoint(left(rows.getOrNull(from), view, page, width), y)
    }

    /** At the foot of a page that has no room left: it may lie over writing, but never off the paper. */
    fun atFoot(view: MmRect, page: MmRect, width: Double, height: Double): MmPoint =
        MmPoint(left(null, view, page, width), (page.maxY - height - EDGE_MM).coerceAtLeast(page.minY + EDGE_MM))

    private fun left(row: MmRect?, view: MmRect, page: MmRect, width: Double): Double {
        val x = if (row != null) maxOf(row.minX, view.minX + EDGE_MM) else maxOf(view.minX, page.minX) + INDENT_MM
        return x.coerceAtMost(page.maxX - width - EDGE_MM).coerceAtLeast(page.minX + EDGE_MM)
    }

    /** [things] joined into rows: boxes too close together for anything to lie between them are one. */
    private fun rows(things: List<MmRect>): List<MmRect> {
        val out = ArrayList<MmRect>()
        for (t in things.filter { !it.isEmpty }.sortedBy { it.minY }) {
            val last = out.lastOrNull()
            if (last != null && t.minY <= last.maxY + GAP_MM) out[out.lastIndex] = last.union(t) else out += t
        }
        return out
    }
}
