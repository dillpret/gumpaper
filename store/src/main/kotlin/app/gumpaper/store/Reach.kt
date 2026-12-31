package app.gumpaper.store

import app.gumpaper.core.Id
import app.gumpaper.core.MmRect
import app.gumpaper.core.MmSize
import app.gumpaper.core.model.SurfaceKind
import app.gumpaper.text.layout.BibleBinding
import app.gumpaper.text.layout.ClipText
import app.gumpaper.text.layout.NotebookBinding
import kotlin.math.max

/**
 * How far what is written and placed in a book reaches over its paper, so that paper is only ever
 * taken off where nothing is (CREATE-12). What lies in the wastebasket counts too, as it can come
 * back. A thing that hangs over an edge reaches to that edge.
 */
object Reach {
    /** The least a page of [book] can be, bound as [now], to hold all that is on any of its pages. */
    fun pages(store: Store, book: Id, now: NotebookBinding): MmSize {
        val paper = now.paperArea
        val r = on(store, book, SurfaceKind.PAGE, paper)
        val heads = store.db.queryOne("SELECT MAX(h.x_mm + s.width_mm), MAX(h.y_mm + s.height_mm) FROM heading h JOIN surface s ON s.id = h.surface_id WHERE h.book_id = ?", book.toBytes()) {
            (it.doubleOrNull(0) ?: 0.0) to (it.doubleOrNull(1) ?: 0.0)
        } ?: (0.0 to 0.0)
        return if (r.isEmpty) MmSize(heads.first, heads.second) else MmSize(max(r.maxX, heads.first), max(r.maxY, heads.second))
    }

    /** The least blank paper left and right of a Bible's text. */
    class Margins(val left: Double, val right: Double)

    /** What the margins of [book], bound as [now], can be narrowed to with nothing cut off. */
    fun margins(store: Store, book: Id, now: BibleBinding): Margins {
        val textEnd = now.marginLeftMm + now.columnWidthMm
        val paper = MmRect(now.marginLeftMm - Rebinding.blankLeft(now), 0.0, textEnd + Rebinding.blankRight(now), 1e9)
        val r = on(store, book, SurfaceKind.BOUND_SCROLL, paper)
        val text = LEAST_MM + ClipText.numberRoomMm(now)
        return if (r.isEmpty) Margins(text, LEAST_MM) else Margins(max(text, now.marginLeftMm - r.minX), max(LEAST_MM, r.maxX - textEnd))
    }

    /** The box round all that is straight on the surfaces of [kind], within their [paper]. */
    private fun on(store: Store, book: Id, kind: SurfaceKind, paper: MmRect): MmRect {
        val ink = store.db.queryOne(
            """SELECT MIN(b.min_x), MIN(b.min_y), MAX(b.max_x), MAX(b.max_y) FROM surface s JOIN ink_portion p ON p.surface_seq = s.seq
               JOIN ink_portion_box b ON b.seq = p.seq WHERE s.book_id = ? AND s.kind = ?""", book.toBytes(), kind.code,
        ) { r -> r.doubleOrNull(0)?.let { MmRect(it, r.double(1), r.double(2), r.double(3)) } ?: MmRect.EMPTY } ?: MmRect.EMPTY
        val papers = store.db.query("SELECT id FROM surface WHERE book_id = ? AND kind = ?", book.toBytes(), kind.code) { Id.fromBytes(it.bytes(0)) }
        return papers.flatMap { store.clipsOn(it) + store.objectsOn(it) }.fold(ink) { a, p -> a.union(p.area()) }.intersect(paper)
    }

    /** Paper always left beside the text, as at binding. */
    private const val LEAST_MM = 6.0
}
