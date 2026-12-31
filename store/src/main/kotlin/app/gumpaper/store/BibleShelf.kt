package app.gumpaper.store

import app.gumpaper.core.Id
import app.gumpaper.core.MmSize
import app.gumpaper.core.model.Bag
import app.gumpaper.core.model.Book
import app.gumpaper.core.model.BookKind
import app.gumpaper.core.model.Surface
import app.gumpaper.core.model.SurfaceKind
import app.gumpaper.text.DivisionPath
import app.gumpaper.text.ScriptureItem
import app.gumpaper.text.layout.BibleBinding
import app.gumpaper.text.layout.BibleBindingJson
import app.gumpaper.text.layout.BibleTypesetter
import app.gumpaper.text.layout.BundledFonts
import app.gumpaper.text.layout.FrozenLayout
import app.gumpaper.text.layout.TextMeasurer

/**
 * Binding Bibles and finding them again (WU-08, WU-17 groundwork). A bound Bible is a book of
 * one bound scroll per Bible book (the default whole-book scroll, BIBLE-02), each holding its
 * frozen layout; the scroll names its division ("bible:PSA").
 */
object BibleShelf {
    /** One Bible book's scroll in a bound Bible. */
    /** One bound page: a whole book, or one chapter when bound by chapter (BIBLE-03). */
    class Scroll(val surface: Surface, val bookId: String, val name: String, val chapter: Int? = null) {
        /** Stable name of this page for remembered places and history, e.g. "PSA" or "PSA/23". */
        val key: String get() = if (chapter == null) bookId else "$bookId/$chapter"
    }

    /** The bag shown in Phase 1 (one bag; more later, BOOKS-01). Creates it on first use. */
    fun firstBag(store: Store, newId: () -> Id, now: Long): Bag =
        store.bags().firstOrNull() ?: Bag(newId(), now).also(store::insertBag)

    /** Bound (not trashed) Bibles of [bag], oldest first. */
    fun bibles(store: Store, bag: Id): List<Book> = store.books(bag).filter { b ->
        b.kind == BookKind.BIBLE && b.trashedAt == null && store.binding(b.id)?.second != null
    }

    /**
     * Typesets every book of [source] and binds a new Bible with [binding], all in one
     * transaction (a crash leaves either nothing or a whole Bible). Typesetting happens before
     * the transaction; [progress] gets (books done, total).
     */
    fun bind(
        store: Store, bag: Id, source: Id, binding: BibleBinding, measurer: TextMeasurer,
        now: Long, newId: () -> Id, progress: (Int, Int) -> Unit = { _, _ -> },
    ): Book {
        val book = Book(newId(), bag, BookKind.BIBLE, source, now)
        store.db.transaction { store.insertBook(book); store.putBinding(book.id, BibleBindingJson.encode(binding), null) }
        return bindDraft(store, book.id, measurer, now, newId, progress)
    }

    /** A new unbound Bible (CREATE-03): saved as it is set up, bound later. */
    fun newDraft(store: Store, bag: Id, source: Id, binding: BibleBinding, now: Long, newId: () -> Id): Book {
        val book = Book(newId(), bag, BookKind.BIBLE, source, now)
        store.db.transaction { store.insertBook(book); store.putBinding(book.id, BibleBindingJson.encode(binding), null) }
        return book
    }

    /** Saves a draft's options; refuses once the book is bound (CREATE-05). */
    fun saveDraft(store: Store, book: Id, binding: BibleBinding) {
        val cur = store.binding(book) ?: error("no such draft")
        require(cur.second == null) { "a bound book's layout is frozen" }
        store.putBinding(book, BibleBindingJson.encode(binding), null)
    }

    /**
     * Covers stay decoratable after binding (CREATE-07): a bound Bible's cover colour and material
     * can change; nothing that affects the frozen layout or the paper can.
     */
    fun restyleCover(store: Store, book: Id, coverArgb: Int? = null, coverMaterial: String? = null) {
        val cur = store.binding(book) ?: error("no such book")
        val b = BibleBindingJson.decode(cur.first)
        val next = b.copy(coverArgb = coverArgb ?: b.coverArgb, coverMaterial = coverMaterial ?: b.coverMaterial)
        store.putBinding(book, BibleBindingJson.encode(next), cur.second)
    }

    /** Unbound, untrashed Bible drafts of [bag], oldest first. */
    fun drafts(store: Store, bag: Id): List<Book> = store.books(bag).filter { b ->
        b.kind == BookKind.BIBLE && b.trashedAt == null && store.binding(b.id)?.let { it.second == null } == true
    }

    /**
     * Bind (CREATE-05, ENG-01): typesets every book of the draft's text with its options and
     * freezes the result, all in one transaction; [progress] gets (books done, total). [also] is
     * what belongs to binding it, done in that transaction: a book that is bound can't be bound
     * again, so nothing may be left to go wrong afterwards. [only] binds just these chapters of these
     * books, for a sample ([TrialBag]).
     */
    fun bindDraft(store: Store, bookId: Id, measurer: TextMeasurer, now: Long, newId: () -> Id, progress: (Int, Int) -> Unit = { _, _ -> },
        only: Map<String, List<Int>>? = null, also: (Book) -> Unit = {}): Book {
        val book = store.books(store.db.queryOne("SELECT bag_id FROM book WHERE id = ?", bookId.toBytes()) { Id.fromBytes(it.bytes(0)) }!!)
            .first { it.id == bookId }
        val (json, boundAt) = store.binding(bookId)!!
        require(boundAt == null) { "already bound" }
        val binding = BibleBindingJson.decode(json)
        val source = book.textSource!!
        val books = BibleImport.books(store, source).filter { only == null || it.first in only }
        val typesetter = { BibleTypesetter(binding, measurer, fontHashes = BundledFonts.identities(binding.bodyFamily, binding.headingFamily)) }
        // One page per book, or per chapter (BIBLE-03): (division, layout) in canonical order.
        val pages = books.flatMapIndexed { i, (id, _) ->
            val chs = chapters(store, source, id, only?.get(id))
            (if (binding.chapterPages) chs.map { c -> DivisionPath.bible(id, c.number) to typesetter().typeset(listOf(c)) }
            else listOf(DivisionPath.bible(id) to typesetter().typeset(chs))).also { progress(i + 1, books.size) }
        }
        store.db.transaction {
            pages.forEachIndexed { i, (division, l) ->
                val s = Surface(
                    newId(), book.id, SurfaceKind.BOUND_SCROLL, orderKey = "%05d".format(i), size = MmSize(l.widthMm, l.heightMm),
                    createdAt = now, modifiedAt = now, division = division.encode(),
                )
                store.insertSurface(s)
                store.putLayout(s.id, l)
            }
            store.putBinding(book.id, json, now)
            also(book)
        }
        return book
    }

    /** The parsed chapters of one Bible book, for typesetting. */
    fun chapters(store: Store, source: Id, book: String, only: List<Int>? = null): List<BibleTypesetter.Chapter> = (only ?: chapterNumbers(store, source, book)).map { n ->
        BibleTypesetter.Chapter(n, ScriptureItem.parseChapter(BibleImport.chapterItems(store, source, book, n)!!))
    }

    /** The default Bible of [bag] (BIBLE-10): the one the owner chose, else the oldest bound one. */
    fun defaultBible(store: Store, bag: Id): Book? {
        val all = bibles(store, bag)
        val chosen = store.meta(Settings.defaultBible(bag))
        return all.firstOrNull { it.id.toString() == chosen } ?: all.firstOrNull()
    }

    fun setDefaultBible(store: Store, bag: Id, book: Id) = store.setMeta(Settings.defaultBible(bag), book.toString())

    /** BIBLE-08: a Bible may go to the wastebasket only while another bound one stays in its bag. */
    fun canTrash(store: Store, book: Book): Boolean = bibles(store, book.bag).any { it.id != book.id }

    /**
     * Moves a Bible to the wastebasket as one unit, margin and ink included (BIBLE-09). Deleting the
     * default makes [newDefault] (or the oldest remaining Bible) the default (BIBLE-10). Its place
     * history goes with it (NAV-08). Returns false if it is the last Bible.
     */
    fun trash(store: Store, book: Book, newDefault: Id?, now: Long): Boolean {
        if (!canTrash(store, book)) return false
        val wasDefault = defaultBible(store, book.bag)?.id == book.id
        store.db.transaction {
            store.setBookTrashed(book.id, now)
            if (wasDefault) {
                val next = bibles(store, book.bag).firstOrNull { it.id == newDefault } ?: bibles(store, book.bag).first()
                setDefaultBible(store, book.bag, next.id)
            }
            if (store.meta(Settings.LAST_BIBLE) == book.id.toString()) store.setMeta(Settings.LAST_BIBLE, "")
        }
        return true
    }

    /** Bibles of [bag] in the wastebasket, most recently deleted first. */
    fun trashed(store: Store, bag: Id): List<Book> = store.books(bag)
        .filter { it.kind == BookKind.BIBLE && it.trashedAt != null }.sortedByDescending { it.trashedAt }

    /** Takes a Bible back out of the wastebasket. It does not become the default again (BIBLE-10). */
    fun restore(store: Store, book: Id) = store.setBookTrashed(book, null)

    /** Throws a Bible away for good: only from the wastebasket, after the stronger warning (BIBLE-09). */
    fun dispose(store: Store, book: Book) {
        require(book.trashedAt != null) { "only a Bible in the wastebasket can be thrown away" }
        store.db.transaction {
            // CLIP-11: clippings cut from it elsewhere become standalone text: they keep its text
            // source and look, and their reference, but lead nowhere.
            val binding = store.binding(book.id)?.first
            if (book.textSource != null && binding != null && clippingsElsewhere(store, book.id) > 0)
                store.setMeta(Settings.ghost(book.id), "${book.textSource}\n$binding")
            store.disposeBook(book.id)
        }
    }

    /** Live clippings cut from Bible [book] that lie in other books (its delete warning says how many, CLIP-11). */
    fun clippingsElsewhere(store: Store, book: Id): Int = store.clipsFrom(book).count { it.trashedAt == null && it.book != book }

    /** A disposed Bible's text source and look, kept for its clippings (CLIP-11), or null. */
    fun ghost(store: Store, book: Id): Pair<Id, BibleBinding>? {
        val v = store.meta(Settings.ghost(book))?.takeIf { it.isNotEmpty() } ?: return null
        val nl = v.indexOf('\n').takeIf { it > 0 } ?: return null
        return runCatching { Id.parse(v.substring(0, nl)) to BibleBindingJson.decode(v.substring(nl + 1)) }.getOrNull()
    }

    /** A note waiting in the wastebasket, with the Bible book it was written beside. */
    class TrashedNote(val id: Id, val book: Id, val bookName: String, val argb: Int, val at: Long)

    /** Notes deleted from the bag's live Bibles, newest first (SAFE-09). */
    fun trashedNotes(store: Store, bag: Id): List<TrashedNote> {
        val names = HashMap<Id, Map<String, String>>()
        val books = store.books(bag).associateBy { it.id }
        // One that went because it was empty has nothing to put back (MARGIN-14).
        return store.trashedNotes(bag).filter { noteLinks(store, it.id).isNotEmpty() || holdsAnything(store, it.id) }.map { r ->
            val src = books[r.book]?.textSource
            val map = src?.let { s -> names.getOrPut(s) { BibleImport.books(store, s).toMap() } } ?: emptyMap()
            val code = r.division?.let { DivisionPath.decode(it).parts[0] }
            TrashedNote(r.id, r.book, code?.let { map[it] ?: it } ?: "", r.argb, r.at)
        }
    }

    /** Whether [note]'s margin section has ink, or anything lying in it or taken off it. */
    private fun holdsAnything(store: Store, note: Id): Boolean = store.db.queryOne(
        """SELECT EXISTS (SELECT 1 FROM ink_portion WHERE surface_seq = s.seq) OR EXISTS (SELECT 1 FROM surface t WHERE t.parent_id = s.id)
           FROM annotation a JOIN surface s ON s.id = a.section_id WHERE a.id = ?""", note.toBytes(),
    ) { it.long(0) } == 1L

    /** Keeps the marks a deleted note was linked to, so a restore can link them again. */
    fun saveNoteLinks(store: Store, note: Id, marks: List<Id>) = store.setMeta(Settings.noteLinks(note), marks.joinToString(","))

    /** The marks [note] had when deleted that still exist and belong to no other note. */
    fun noteLinks(store: Store, note: Id): List<Id> = store.meta(Settings.noteLinks(note)).orEmpty().split(',').filter { it.isNotEmpty() }
        .map(Id::parse).filter { m -> store.mark(m)?.let { it.annotation == null } == true }

    /** The scrolls of a bound Bible in canonical order, with Bible book names. */
    fun scrolls(store: Store, book: Book): List<Scroll> {
        val names = book.textSource?.let { BibleImport.books(store, it).toMap() } ?: emptyMap()
        return store.surfaces(book.id).filter { it.kind == SurfaceKind.BOUND_SCROLL && it.division != null }.map {
            val parts = DivisionPath.decode(it.division!!).parts
            Scroll(it, parts[0], names[parts[0]] ?: parts[0], parts.getOrNull(1)?.toIntOrNull())
        }
    }

    fun binding(store: Store, book: Id): BibleBinding? = store.binding(book)?.first?.let(BibleBindingJson::decode)

    fun layout(store: Store, scroll: Surface): FrozenLayout? = store.layout(scroll.id)?.let { l -> binding(store, scroll.book)?.let(l::within) ?: l }

    private fun chapterNumbers(store: Store, source: Id, book: String): List<Int> = store.db.query(
        "SELECT path FROM text_division WHERE source_id = ? AND path LIKE ? ORDER BY ord", source.toBytes(), "bible:$book/%",
    ) { DivisionPath.decode(it.string(0)).parts[1].toInt() }
}
