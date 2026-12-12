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
    class Scroll(val surface: Surface, val bookId: String, val name: String)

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
        val books = BibleImport.books(store, source)
        val typesetter = { BibleTypesetter(binding, measurer, fontHashes = BundledFonts.identities(binding.bodyFamily, binding.headingFamily)) }
        val layouts = books.mapIndexed { i, (id, _) ->
            val chapters = chapterNumbers(store, source, id).map { n ->
                BibleTypesetter.Chapter(n, ScriptureItem.parseChapter(BibleImport.chapterItems(store, source, id, n)!!))
            }
            typesetter().typeset(chapters).also { progress(i + 1, books.size) }
        }
        val book = Book(newId(), bag, BookKind.BIBLE, source, now)
        store.db.transaction {
            store.insertBook(book)
            store.putBinding(book.id, BibleBindingJson.encode(binding), now)
            books.forEachIndexed { i, (id, _) ->
                val l = layouts[i]
                val s = Surface(
                    newId(), book.id, SurfaceKind.BOUND_SCROLL, orderKey = "%03d".format(i), size = MmSize(l.widthMm, l.heightMm),
                    createdAt = now, modifiedAt = now, division = DivisionPath.bible(id).encode(),
                )
                store.insertSurface(s)
                store.putLayout(s.id, l)
            }
        }
        return book
    }

    /** The scrolls of a bound Bible in canonical order, with Bible book names. */
    fun scrolls(store: Store, book: Book): List<Scroll> {
        val names = book.textSource?.let { BibleImport.books(store, it).toMap() } ?: emptyMap()
        return store.surfaces(book.id).filter { it.kind == SurfaceKind.BOUND_SCROLL && it.division != null }.map {
            val id = DivisionPath.decode(it.division!!).parts[0]
            Scroll(it, id, names[id] ?: id)
        }
    }

    fun binding(store: Store, book: Id): BibleBinding? = store.binding(book)?.first?.let(BibleBindingJson::decode)

    fun layout(store: Store, scroll: Surface): FrozenLayout? = store.layout(scroll.id)

    private fun chapterNumbers(store: Store, source: Id, book: String): List<Int> = store.db.query(
        "SELECT path FROM text_division WHERE source_id = ? AND path LIKE ? ORDER BY ord", source.toBytes(), "bible:$book/%",
    ) { DivisionPath.decode(it.string(0)).parts[1].toInt() }
}
