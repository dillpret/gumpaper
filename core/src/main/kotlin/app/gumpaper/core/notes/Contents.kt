package app.gumpaper.core.notes

import app.gumpaper.core.Id
import app.gumpaper.core.model.Heading

/**
 * A notebook's live contents (NOTE-08): every heading in reading order, ordered by page, then
 * top to bottom, then left to right, then creation time. Headings are never nested by force
 * (NOTE-09: no compulsory parent headings); the level only sets the indent.
 */
object Contents {
    class Entry(val heading: Heading, val pageIndex: Int) {
        val level get() = heading.level
    }

    /** Tops within this many millimetres count as one line, so a row of headings reads left to right. */
    const val SAME_LINE_MM = 2.0

    /**
     * Orders [headings] for the contents. [pageIndex] gives each page's position in the notebook;
     * a heading whose page is not listed (being deleted) is left out.
     */
    fun of(headings: List<Heading>, pageIndex: (Id) -> Int?): List<Entry> =
        headings.filter { it.trashedAt == null }
            .mapNotNull { h -> pageIndex(h.page)?.let { Entry(h, it) } }
            .sortedWith(
                compareBy<Entry> { it.pageIndex }
                    .thenBy { Math.round(it.heading.yMm / SAME_LINE_MM) }
                    .thenBy { it.heading.xMm }
                    .thenBy { it.heading.surface.createdAt }
                    .thenBy { it.heading.id.toString() },
            )
}
