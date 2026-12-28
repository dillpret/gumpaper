package app.gumpaper.store

import app.gumpaper.core.Id
import app.gumpaper.core.MmRect
import app.gumpaper.core.bag.Kept
import app.gumpaper.core.bag.KeptOn
import app.gumpaper.core.bag.LabelInk
import app.gumpaper.core.ink.Placement2D
import app.gumpaper.core.keepsake.UseClusters
import app.gumpaper.core.model.Book
import app.gumpaper.core.model.BookKind
import app.gumpaper.core.model.Placed
import app.gumpaper.core.model.ScriptureClip
import app.gumpaper.core.model.Surface
import app.gumpaper.core.model.SurfaceKind
import app.gumpaper.text.decor.Decor

/**
 * What a Keepsake's collection holds (WU-28, TAG-01 to TAG-16), read fresh each time from what is
 * on the pages now: nothing about a collection is stored, so it can't go stale (TAG-13). Uses are
 * found by the Keepsake each mark and placed thing names, followed through whatever they lie on
 * down to the paper itself, and the ones near each other become one [Result] (TAG-09).
 *
 * Reads only what is saved: call after the save queue has flushed.
 */
object KeepsakeUses {
    /** One mark or placed thing: [on] is the surface it is on, [box] where it is on the result's paper. */
    class Use(val id: Id, val on: Id, val box: MmRect)

    /**
     * One place the Keepsake was used. [paper] is the scroll, page or margin section it is on, null
     * when the [book]'s cover itself carries the mark (TAG-14). [box] holds all its [uses].
     */
    class Result(
        val book: Book,
        val paper: Surface?,
        val box: MmRect,
        val uses: List<Use>,
        /** The clipping that carries it, when it is on one (TAG-16): its passage names the result. */
        val clip: ScriptureClip? = null,
        /** The Bible scroll it is on or, for a note, beside. */
        val scroll: BibleShelf.Scroll? = null,
        /** The note whose margin section it is in. */
        val note: Id? = null,
        /** How far down the scroll the note's marks start, in millimetres: its verse. */
        val noteY: Double = 0.0,
        /** Which page of a notebook, from 1; 0 for a notebook without pages. */
        val page: Int = 0,
    ) {
        /** Names this place while the collection is open, across reloads as long as its first use stays. */
        val key: String get() = "${paper?.id ?: book.id}/${uses.firstOrNull()?.id}"
    }

    /** Every result of [keepsake] in [bag]: Bibles first, in reading order, then notebooks (TAG-11). */
    fun results(store: Store, bag: Id, keepsake: Id): List<Result> {
        val books = store.books(bag).filter { it.trashedAt == null && store.binding(it.id)?.second != null }
        val ordered = books.filter { it.kind == BookKind.BIBLE } + books.filter { it.kind == BookKind.NOTEBOOK }
        val kept = store.kept(bag)
        val uses = uses(store, keepsake).groupBy { it.book }
        return ordered.flatMap { b ->
            val cover = onCover(kept, b.id, keepsake)
            val here = uses[b.id].orEmpty()
            (if (cover.isEmpty()) emptyList() else listOf(Result(b, null, cover.reduce(MmRect::union), emptyList()))) +
                when {
                    here.isEmpty() -> emptyList()
                    b.kind == BookKind.BIBLE -> inBible(store, b, here)
                    else -> inNotebook(store, b, here)
                }
        }
    }

    /** How many marks and things [keepsake] has left, counting no further than [limit] (the pocket shows it is filling). */
    fun count(store: Store, bag: Id, keepsake: Id, limit: Int): Int {
        val kept = store.kept(bag)
        val covers = store.books(bag).filter { it.trashedAt == null }.sumOf { onCover(kept, it.id, keepsake).size }
        if (covers >= limit) return limit
        return minOf(limit, covers + uses(store, keepsake).map { it.paper.id to it.clip?.id }.distinct().size)
    }

    /** Where [keepsake] marks [book]'s front cover: each stroke on the cover itself, and each thing laid there that is one or carries its ink (TAG-14). */
    private fun onCover(kept: Map<KeptOn, ByteArray>, book: Id, keepsake: Id): List<MmRect> {
        val ink = kept[KeptOn(book, Kept.INK)]?.let(LabelInk::decode)?.strokes.orEmpty().filter { it.keepsake == keepsake }.map { s ->
            val xs = (0 until s.points).map { s.xy[it * 2].toDouble() }; val ys = (0 until s.points).map { s.xy[it * 2 + 1].toDouble() }
            MmRect(xs.min(), ys.min(), xs.max(), ys.max())
        }
        return ink + Decor.decode(kept[KeptOn(book, Kept.LAID)], book).pieces.mapNotNull { it.useBox(keepsake) }
    }

    private class Found(val use: Use, val book: Id, val paper: Surface, val clip: ScriptureClip?)

    /** Where a surface lies: the paper under it, the way from its own millimetres to that paper's, and any clipping on the way. */
    private class Spot(val paper: Surface, val path: List<Placement2D>, val clip: ScriptureClip?)

    /** Every live use, on the paper it is on. */
    private fun uses(store: Store, keepsake: Id): List<Found> {
        val finder = Finder(store)
        val ink = store.keepsakeInk(keepsake).mapNotNull { i -> finder.spot(i.surface)?.let { it.found(i.portion, i.surface, i.bounds) } }
        val things = store.keepsakeObjects(keepsake).mapNotNull { o -> finder.spot(o.parent)?.let { it.found(o.id, o.parent, o.area()) } }
        return ink + things
    }

    private fun Spot.found(id: Id, on: Id, box: MmRect) = Found(Use(id, on, path.fold(box) { b, p -> p.box(b) }), paper.book, paper, clip)

    /** The upright box round [r] once placed. */
    private fun Placement2D.box(r: MmRect): MmRect {
        val c = listOf(toView(r.minX, r.minY), toView(r.maxX, r.minY), toView(r.maxX, r.maxY), toView(r.minX, r.maxY))
        return MmRect(c.minOf { it.x }, c.minOf { it.y }, c.maxOf { it.x }, c.maxOf { it.y })
    }

    /** Finds each surface's [Spot] once; null for anything taken off, so its uses don't show (TAG-13). */
    private class Finder(private val store: Store) {
        private val spots = HashMap<Id, Spot?>()
        private val binned by lazy { store.trashedPageIds() }

        fun spot(id: Id): Spot? = if (id in spots) spots[id] else locate(id).also { spots[id] = it }

        private fun locate(id: Id): Spot? {
            val s = store.surfaceById(id) ?: return null
            return when (s.kind) {
                SurfaceKind.PAGE -> if (id in binned) null else Spot(s, emptyList(), null)
                SurfaceKind.BOUND_SCROLL, SurfaceKind.MARGIN_SECTION -> Spot(s, emptyList(), null)
                SurfaceKind.HEADING -> store.headingById(id)?.takeIf { it.trashedAt == null }?.let { on(it.page, Placement2D.at(it.xMm, it.yMm), null) }
                else -> {
                    val clip = store.clipById(id)
                    val placed: Placed = clip ?: store.objectById(id) ?: return null
                    if (placed.trashedAt != null) null else on(placed.parent, placed.placement, clip?.takeIf { it.pasted == null })
                }
            }
        }

        private fun on(parent: Id, place: Placement2D, clip: ScriptureClip?): Spot? =
            spot(parent)?.let { Spot(it.paper, listOf(place) + it.path, clip ?: it.clip) }
    }

    /** One result per group of neighbours on each paper; a clipping's own uses stay together (TAG-16). */
    private fun group(on: List<Found>, make: (Found, MmRect, List<Use>) -> Result): List<Result> =
        on.groupBy { it.paper.id to it.clip?.id }.values.flatMap { same ->
            UseClusters.group(same.map { it.use.box }).map { g -> make(same[g[0]], g.map { same[it].use.box }.reduce(MmRect::union), g.map { same[it].use }) }
        }

    private fun inBible(store: Store, book: Book, uses: List<Found>): List<Result> {
        val scrolls = BibleShelf.scrolls(store, book)
        val at = scrolls.withIndex().associate { (i, s) -> s.surface.id to i }
        // A note's results stand where its marks are on the page (TAG-11); a deleted note has none.
        class Beside(val note: Id, val scroll: Id, val y: Double)
        val notes = uses.map { it.paper }.filter { it.kind == SurfaceKind.MARGIN_SECTION }.distinctBy { it.id }.mapNotNull { s ->
            store.annotationOf(s.id)?.takeIf { it.trashedAt == null }?.let { a -> s.id to Beside(a.id, a.scroll, store.noteTop(a.id, a.scroll) ?: 0.0) }
        }.toMap()
        class Placed(val scroll: Int, val y: Double, val margin: Double, val result: Result)
        return group(uses.filter { it.paper.id in at || it.paper.id in notes }) { f, box, us ->
            val n = notes[f.paper.id]
            Result(book, f.paper, box, us, f.clip, scrolls.getOrNull(at[n?.scroll ?: f.paper.id] ?: -1), n?.note, n?.y ?: 0.0)
        }.map { r ->
            val n = notes[r.paper!!.id]
            Placed(at[n?.scroll ?: r.paper.id] ?: Int.MAX_VALUE, n?.y ?: r.box.minY, if (n == null) -1.0 else r.box.minY, r)
        }.sortedWith(compareBy({ it.scroll }, { it.y }, { it.margin }, { it.result.box.minX })).map { it.result }
    }

    private fun inNotebook(store: Store, book: Book, uses: List<Found>): List<Result> {
        val pages = store.surfaces(book.id).filter { it.kind == SurfaceKind.PAGE }.sortedWith(compareBy({ it.orderKey }, { it.id.toString() }))
        val at = pages.withIndex().associate { (i, s) -> s.id to i }
        val paged = NotebookShelf.binding(store, book.id)?.paged != false
        return group(uses.filter { it.paper.id in at }) { f, box, us -> Result(book, f.paper, box, us, f.clip, page = if (paged) at.getValue(f.paper.id) + 1 else 0) }
            .sortedWith(compareBy({ at.getValue(it.paper!!.id) }, { it.box.minY }, { it.box.minX }))
    }
}
