package app.gumpaper.store

import app.gumpaper.core.Id
import app.gumpaper.core.MmRect
import app.gumpaper.core.MmSize
import app.gumpaper.core.edit.Edit
import app.gumpaper.core.edit.Op
import app.gumpaper.core.model.Book
import app.gumpaper.core.model.BookKind
import app.gumpaper.core.model.Heading
import app.gumpaper.core.model.InkPortion
import app.gumpaper.core.model.Mark
import app.gumpaper.core.model.Surface
import app.gumpaper.core.model.SurfaceKind
import app.gumpaper.text.layout.NotebookBinding
import app.gumpaper.text.layout.NotebookBindingJson

/**
 * Extra notebooks (spec Section 7, WU-21): creating drafts, binding, and the page edits of the
 * page overview. A notebook is a book of [SurfaceKind.PAGE] surfaces in order, whose size is null
 * when they are endless (NOTE-12). The notebook is its own undo workspace (SAFE-02).
 */
object NotebookShelf {
    /** Bound, untrashed notebooks of [bag], oldest first. */
    fun notebooks(store: Store, bag: Id): List<Book> = store.books(bag).filter { b ->
        b.kind == BookKind.NOTEBOOK && b.trashedAt == null && store.binding(b.id)?.second != null
    }

    /** Unbound, untrashed notebook drafts of [bag] (CREATE-03), oldest first. */
    fun drafts(store: Store, bag: Id): List<Book> = store.books(bag).filter { b ->
        b.kind == BookKind.NOTEBOOK && b.trashedAt == null && store.binding(b.id)?.let { it.second == null } == true
    }

    /** A new notebook draft with [binding], saved as it is set up (CREATE-02, CREATE-03). */
    fun newDraft(store: Store, bag: Id, binding: NotebookBinding, now: Long, newId: () -> Id): Book {
        val book = Book(newId(), bag, BookKind.NOTEBOOK, null, now)
        store.db.transaction { store.insertBook(book); store.putBinding(book.id, NotebookBindingJson.encode(binding), null) }
        return book
    }

    /** CREATE-06: a new draft with [from]'s settings and none of its content. */
    fun draftLike(store: Store, from: Book, now: Long, newId: () -> Id): Book =
        newDraft(store, from.bag, binding(store, from.id) ?: NotebookBinding(), now, newId)

    /** Saves a draft's options; refuses once bound (CREATE-05). */
    fun saveDraft(store: Store, book: Id, binding: NotebookBinding) {
        val cur = store.binding(book) ?: error("no such draft")
        require(cur.second == null) { "a bound notebook's paper and structure are frozen" }
        store.putBinding(book, NotebookBindingJson.encode(binding), null)
    }

    /**
     * Bind (CREATE-05, NOTE-04): freezes size and ruling. The notebook starts with its first
     * page (the blank page after it is [pages]' waiting page).
     */
    fun bind(store: Store, book: Id, now: Long, newId: () -> Id): Surface {
        val (json, boundAt) = store.binding(book) ?: error("no such draft")
        require(boundAt == null) { "already bound" }
        val b = NotebookBindingJson.decode(json)
        val first = Surface(newId(), book, SurfaceKind.PAGE, orderKey = OrderKeys.after(""), size = b.surfaceSize, createdAt = now, modifiedAt = now)
        store.db.transaction {
            store.insertSurface(first)
            store.putBinding(book, json, now)
        }
        return first
    }

    /** Covers stay decoratable after binding (CREATE-07): only cover colour and material change. */
    fun restyleCover(store: Store, book: Id, coverArgb: Int? = null, coverMaterial: String? = null) {
        val cur = store.binding(book) ?: error("no such book")
        val b = NotebookBindingJson.decode(cur.first)
        store.putBinding(book, NotebookBindingJson.encode(b.copy(coverArgb = coverArgb ?: b.coverArgb, coverMaterial = coverMaterial ?: b.coverMaterial)), cur.second)
    }

    /** One page at a time or one long scroll (NOTE-11): a way of looking, so nothing on the pages moves and there is nothing to undo. */
    fun showOnePage(store: Store, book: Id, on: Boolean) {
        val (json, boundAt) = store.binding(book) ?: error("no such book")
        store.putBinding(book, NotebookBindingJson.encode(NotebookBindingJson.decode(json).copy(onePage = on)), boundAt)
    }

    fun binding(store: Store, book: Id): NotebookBinding? = store.binding(book)?.first?.let(NotebookBindingJson::decode)

    // ---- Pages (NOTE-05) ----

    /**
     * The pages shown: every page up to the last used one ([stored]), then one
     * blank page ([waiting]), so exactly one always waits after the last. Writing on a waiting page
     * that is not stored yet ([fresh]) stores it in the same undo step as the stroke ([materialize]).
     *
     * Pages at the end that lost what was on them are stored still, since Undo may fill them again,
     * but only the first of them is shown, as the waiting page; the others are [hidden].
     */
    class Pages(val stored: List<Surface>, val waiting: Surface?, val hidden: List<Surface> = emptyList(), val fresh: Boolean = true, /** Blank pages are kept because one of them is on screen. */ val lingering: Boolean = false) {
        val all: List<Surface> get() = if (waiting == null) stored else stored + waiting
        /** Every stored page in order, also those not shown: what moving and copying a page counts with. [stored] is its beginning. */
        val kept: List<Surface> get() = (if (waiting == null || fresh) stored else stored + waiting) + hidden

        fun sameAs(o: Pages) = all == o.all && hidden == o.hidden && fresh == o.fresh && stored.size == o.stored.size
    }

    /**
     * [doc]'s pages of [book], with [waiting] reused while it is still the page after the last
     * (its id must stay the same while it is on screen, since its tiles and wet ink name it).
     * No page up to [seen], the last one on the screen, ever goes from under its reader.
     */
    fun pages(doc: Document, book: Id, binding: NotebookBinding, waiting: Surface?, now: Long, newId: () -> Id, seen: Id? = null): Pages {
        val every = doc.surfaces(book, SurfaceKind.PAGE)
        val used = usedPages(doc, book, every)
        val shown = maxOf(used, every.indexOfFirst { it.id == seen })
        every.getOrNull(shown)?.let { return Pages(every.take(shown), it, every.drop(shown + 1), fresh = false, lingering = shown > used) }
        val lastKey = every.lastOrNull()?.orderKey ?: ""
        val w = waiting?.takeIf { it.orderKey > lastKey && every.none { s -> s.id == it.id } }
            ?: Surface(newId(), book, SurfaceKind.PAGE, orderKey = OrderKeys.after(lastKey), size = binding.surfaceSize, createdAt = now, modifiedAt = now)
        return Pages(every, w, lingering = shown > used)
    }

    /** How many of [every] page there are up to the last with something on it; the first always counts. */
    private fun usedPages(doc: Document, book: Id, every: List<Surface>): Int {
        val headed by lazy { doc.headings(book).mapTo(HashSet()) { it.page } }
        val last = every.indexOfLast { p -> doc.hasInkOn(p.id) || (doc.clipsOn(p.id) + doc.objectsOn(p.id)).any { it.trashedAt == null } || p.id in headed }
        return (last + 1).coerceIn(minOf(1, every.size), every.size)
    }

    /** Ops that store the waiting page [page] before a stroke on it, or nothing when it is stored. */
    fun materialize(pages: Pages, page: Id): List<Op> =
        pages.waiting?.takeIf { pages.fresh && it.id == page }?.let { listOf(Op.AddSurface(it)) } ?: emptyList()

    /** NOTE-05 reorder: moves [page] to sit before [before] (null: to the end). */
    fun move(doc: Document, workspace: Id, stored: List<Surface>, page: Id, before: Id?): Edit? {
        val cur = stored.firstOrNull { it.id == page } ?: return null
        val rest = stored.filter { it.id != page }
        val at = if (before == null) rest.size else rest.indexOfFirst { it.id == before }.takeIf { it >= 0 } ?: return null
        val key = OrderKeys.between(rest.getOrNull(at - 1)?.orderKey, rest.getOrNull(at)?.orderKey)
        if (stored.indexOf(cur) == at) return null
        return Edit(Id.new(), workspace, listOf(Op.SetSurfaceOrder(page, cur.orderKey, key))).also(doc::perform)
    }

    /**
     * NOTE-05 duplicate: a copy of [page] right after it, with its ink copied as new marks of
     * the same brush styles (a copy is new writing, so erasing one never touches the other).
     */
    fun duplicate(doc: Document, workspace: Id, stored: List<Surface>, page: Id, now: Long, newId: () -> Id): Edit? {
        val i = stored.indexOfFirst { it.id == page }.takeIf { it >= 0 } ?: return null
        val src = stored[i]
        val copy = src.copy(id = newId(), orderKey = OrderKeys.between(src.orderKey, stored.getOrNull(i + 1)?.orderKey), createdAt = now, modifiedAt = now)
        val action = newId()
        val ops = ArrayList<Op>()
        ops += Op.AddSurface(copy)
        // Its headings come too, each a new heading with its title copied (NOTE-05, NOTE-06).
        val surfaceOf = HashMap<Id, Id>().apply { put(src.id, copy.id) }
        for (h in headingsOn(doc, src)) {
            val id = newId()
            surfaceOf[h.id] = id
            ops += Op.AddHeading(h.copy(surface = h.surface.copy(id = id, parent = copy.id, createdAt = now, modifiedAt = now)))
        }
        // Its clippings come too, each a copy with its own backlink and its handwriting (CLIP-10).
        for (c in doc.clipsOn(src.id)) {
            val id = newId()
            surfaceOf[c.id] = id
            ops += Op.AddClipping(c.copy(surface = c.surface.copy(id = id, parent = copy.id, orderKey = c.stackKey, createdAt = now, modifiedAt = now)))
        }
        // Photos, stickers, notes and scraps come too; a copied photo still uses the one stored picture (IMPORT-02).
        for (o in doc.objectsOn(src.id)) {
            val id = newId()
            surfaceOf[o.id] = id
            ops += Op.AddObject(o.copy(surface = o.surface.copy(id = id, parent = copy.id, orderKey = o.stackKey, createdAt = now, modifiedAt = now)))
        }
        // One new mark per old one, so a stroke that ran onto a heading is still one stroke.
        val byMark = surfaceOf.keys.flatMap { doc.inkIn(it, EVERYWHERE, withPreview = false) }.groupBy { it.portion.mark }
        for ((old, ink) in byMark) {
            val mark = Mark(newId(), action, ink.first().style, keepsake = doc.keepsakeOf(old))
            ops += Op.AddMark(mark, ink.map { InkPortion(newId(), mark.id, surfaceOf.getValue(it.portion.surface), it.portion.origin, it.portion.bounds, it.portion.points) })
        }
        return Edit(action, workspace, ops).also(doc::perform)
    }

    /** The headings lying on [page]. */
    fun headingsOn(doc: Document, page: Surface): List<Heading> = doc.headings(page.book).filter { it.page == page.id }

    /** Whether [page] holds any ink: deleting it then asks first (NOTE-05). */
    fun hasInk(doc: Document, book: Id, page: Id): Boolean =
        doc.inkIn(page, EVERYWHERE, withPreview = false).isNotEmpty() || doc.headings(book).any { it.page == page } || doc.clipsOn(page).isNotEmpty() || doc.objectsOn(page).isNotEmpty()

    /**
     * NOTE-05 delete, one undoable step: a page with anything on it goes to the wastebasket whole
     * (SAFE-18), a blank one is just gone. The last stored page can be deleted too; the waiting
     * blank page then stands alone.
     */
    fun delete(doc: Document, workspace: Id, stored: List<Surface>, page: Id, now: Long = System.currentTimeMillis()): Edit? {
        val s = stored.firstOrNull { it.id == page } ?: return null
        val op = if (hasInk(doc, workspace, page)) Op.TrashSurface(s, null, now) else Op.RemoveSurface(s)
        return Edit(Id.new(), workspace, listOf(op)).also(doc::perform)
    }

    /** A page in the wastebasket: [number] is where it would stand in its notebook again. */
    class BinnedPage(val page: Surface, val book: Book, val at: Long, val number: Int)

    /** The pages in [bag]'s wastebasket, newest first (SAFE-18). */
    fun binnedPages(store: Store, bag: Id): List<BinnedPage> {
        val binned = store.trashedPages(bag)
        if (binned.isEmpty()) return emptyList()
        val books = store.books(bag).associateBy { it.id }
        val live = binned.map { it.first.book }.distinct().associateWith { b -> store.surfaces(b).filter { it.kind == SurfaceKind.PAGE } }
        return binned.map { (p, at) -> BinnedPage(p, books.getValue(p.book), at, live.getValue(p.book).count { it.orderKey <= p.orderKey } + 1) }
    }

    /**
     * Puts [p] back where it was among [live], its notebook's pages now, with everything on it: one
     * undoable step. When a page made since took its very place, it comes right after that one.
     */
    fun putBack(p: BinnedPage, live: List<Surface>): Edit {
        val back = Op.TrashSurface(p.page, p.at, null)
        val same = live.indexOfFirst { it.orderKey == p.page.orderKey }
        if (same < 0) return Edit(Id.new(), p.page.book, listOf(back))
        val key = OrderKeys.between(p.page.orderKey, live.drop(same + 1).firstOrNull { it.orderKey > p.page.orderKey }?.orderKey)
        return Edit(Id.new(), p.page.book, listOf(back, Op.SetSurfaceOrder(p.page.id, p.page.orderKey, key)))
    }

    // ---- The wastebasket (SAFE-09 to SAFE-12) ----

    /**
     * Moves a notebook to the wastebasket with everything in it. Its clippings' backlinks hide
     * while it is there (CLIP-09); a Bible that had it open forgets it.
     */
    fun trash(store: Store, book: Id, now: Long) = store.db.transaction {
        store.setBookTrashed(book, now)
        store.db.exec("UPDATE meta SET value = '' WHERE key LIKE 'study.notebook.%' AND value = ?", book.toString())
    }

    /** Notebooks of [bag] in the wastebasket, most recently deleted first. */
    fun trashed(store: Store, bag: Id): List<Book> = store.books(bag)
        .filter { it.kind == BookKind.NOTEBOOK && it.trashedAt != null && store.binding(it.id)?.second != null }.sortedByDescending { it.trashedAt }

    /** Takes a notebook back out; its clippings' backlinks show again. */
    fun restore(store: Store, book: Id) = store.setBookTrashed(book, null)

    /** Throws a notebook away for good: only from the wastebasket, after confirmation (SAFE-12). */
    fun dispose(store: Store, book: Book) {
        require(book.trashedAt != null) { "only a notebook in the wastebasket can be thrown away" }
        store.disposeBook(book.id)
    }

    // ---- Headings (NOTE-06 to NOTE-09) ----

    /** Smallest heading area, so a tap never makes a sliver. */
    const val MIN_HEADING_W_MM = 12.0
    const val MIN_HEADING_H_MM = 6.0

    /**
     * A new heading area of [level] at [rect] on [page] (NOTE-07). Waiting-page [before] ops (a
     * heading on the blank page stores it) go first in the same step.
     */
    fun addHeading(doc: Document, workspace: Id, page: Surface, level: Int, rect: MmRect, now: Long, before: List<Op> = emptyList(), newId: () -> Id = Id::new): Heading {
        val w = maxOf(rect.width, MIN_HEADING_W_MM); val h = maxOf(rect.height, MIN_HEADING_H_MM)
        val surface = Surface(newId(), page.book, SurfaceKind.HEADING, parent = page.id, orderKey = "", size = MmSize(w, h), createdAt = now, modifiedAt = now)
        val heading = Heading(surface, level, rect.minX, rect.minY)
        doc.perform(Edit(newId(), workspace, before + Op.AddHeading(heading)))
        return heading
    }

    /** Moves, resizes or relevels [from] to [to] (NOTE-07); never smaller than its title ink. */
    fun setHeading(doc: Document, workspace: Id, from: Heading, to: Heading, now: Long): Heading? {
        val ink = inkBounds(doc, from.id)
        val w = maxOf(to.widthMm, MIN_HEADING_W_MM, ink?.maxX ?: 0.0); val h = maxOf(to.heightMm, MIN_HEADING_H_MM, ink?.maxY ?: 0.0)
        val next = to.placed(to.xMm, to.yMm, w, h).let { it.copy(surface = it.surface.copy(modifiedAt = now)) }
        if (next.level == from.level && next.rect == from.rect) return null
        doc.perform(Edit(Id.new(), workspace, listOf(Op.SetHeading(from, next))))
        return next
    }

    /** Takes a heading away with its title (one undoable step). */
    fun removeHeading(doc: Document, workspace: Id, heading: Heading): Edit {
        val ink = doc.inkIn(heading.id, EVERYWHERE, withPreview = false).map { it.portion }
        val ops = ArrayList<Op>()
        if (ink.isNotEmpty()) ops += Op.ReplacePortions(ink, emptyList())
        ops += Op.RemoveHeading(heading)
        return Edit(Id.new(), workspace, ops).also(doc::perform)
    }

    /** Where a heading's title ink reaches, in its own millimetres, or null when it has none. */
    fun inkBounds(doc: Document, heading: Id): MmRect? =
        doc.inkIn(heading, EVERYWHERE, withPreview = false).map { it.portion.bounds }.reduceOrNull { a, b -> a.union(b) }

    /** A region larger than any page or canvas, for reading all of a surface's ink. */
    val EVERYWHERE = MmRect(-1e9, -1e9, 1e9, 1e9)

}

