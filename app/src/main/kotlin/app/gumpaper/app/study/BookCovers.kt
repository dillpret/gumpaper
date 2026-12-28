package app.gumpaper.app.study

import app.gumpaper.app.bag.BookCover
import app.gumpaper.core.model.Book
import app.gumpaper.store.BibleShelf
import app.gumpaper.store.NotebookShelf
import app.gumpaper.text.layout.BibleBinding
import app.gumpaper.text.layout.NotebookBinding

/** The bag's books with their covers' looks, for the book divider and the bag views (BAG-02). */
internal class BookCovers(table: StudyTable) : StudyPart(table) {
    fun cover(b: Book, open: Boolean = b.id == bible.id): BookCover {
        val l = BibleShelf.binding(graph.reader, b.id) ?: BibleBinding()
        return BookCover(b, l.coverArgb, l.pageEdges, l.edgeArgb, open, graph.workshop(b.bag).contents)
    }

    fun notebookCover(b: Book): BookCover {
        val l = NotebookShelf.binding(graph.reader, b.id) ?: NotebookBinding()
        return BookCover(b, l.coverArgb or 0xFF000000.toInt(), l.pageEdges, l.edgeArgb, b.id == notebook?.book?.id, graph.workshop(b.bag).contents)
    }

    fun bibles(): List<BookCover> = BibleShelf.bibles(graph.reader, bible.bag).map { cover(it, open = it.id == bible.id && notebook == null) }

    /** Every book in the bag: the Bibles, then the extra notebooks. */
    fun all(): List<BookCover> = bibles() + NotebookShelf.notebooks(graph.reader, bible.bag).map(::notebookCover)
}
