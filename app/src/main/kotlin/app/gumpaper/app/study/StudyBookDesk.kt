package app.gumpaper.app.study

import android.util.Log
import app.gumpaper.app.bag.BibleDesk
import app.gumpaper.app.bag.Kept
import app.gumpaper.app.bag.NoteEntry
import app.gumpaper.app.bag.TakenOffPage
import app.gumpaper.app.bag.TakenOffThing
import app.gumpaper.app.bag.TestPaper
import app.gumpaper.core.Id
import app.gumpaper.core.edit.Edit
import app.gumpaper.core.edit.Op
import app.gumpaper.core.model.Book
import app.gumpaper.core.model.BookKind
import app.gumpaper.core.model.SurfaceKind
import app.gumpaper.ink.text.PaintMeasurer
import app.gumpaper.store.BibleShelf
import app.gumpaper.store.Edits
import app.gumpaper.store.HeavyDataset
import app.gumpaper.store.NotebookShelf
import app.gumpaper.store.Settings
import app.gumpaper.store.TakenOffPaper
import app.gumpaper.text.layout.BibleBinding
import app.gumpaper.text.layout.NotebookBinding

/**
 * The bag's Bibles and notebooks for the bag views (BIBLE-08 to BIBLE-10), and what its wastebasket
 * holds (SAFE-08 to SAFE-12): every change is saved on the save thread before the screen shows it.
 */
internal class StudyBookDesk(table: StudyTable, private val marginNotes: MarginKeeper, private val links: ClippingLinks, private val journey: Journey, private val covers: BookCovers, private val travel: Travel, private val around: Around) : StudyPart(table), BibleDesk {
    interface Around {
        /** The books in the bag changed: the workshop shows them anew. */
        fun booksChanged()
        fun closeWorkshop()
    }

    override fun covers() = BibleShelf.bibles(graph.reader, bible.bag).map(covers::cover)
    override fun papers(): List<TestPaper> {
        val open = notebook?.book?.id ?: bible.id
        val books = BibleShelf.bibles(graph.reader, bible.bag) + NotebookShelf.notebooks(graph.reader, bible.bag)
        return books.sortedByDescending { it.id == open }.flatMap { b ->
            if (b.kind == BookKind.NOTEBOOK) listOf(TestPaper("A notebook's paper", (NotebookShelf.binding(graph.reader, b.id) ?: NotebookBinding()).paperArgb))
            else (BibleShelf.binding(graph.reader, b.id) ?: BibleBinding()).let { l ->
                listOf(TestPaper("A Bible's paper and print", l.paperArgb, l.bodyArgb), TestPaper("A Bible's magic margin", l.marginPaperArgb))
            }
        }
    }
    override fun defaultId() = BibleShelf.defaultBible(graph.reader, bible.bag)?.id
    override fun setDefault(book: Id) { graph.change { BibleShelf.setDefaultBible(it, bible.bag, book) } }
    override fun canTrash(book: Book) = BibleShelf.canTrash(graph.reader, book)
    override fun trash(book: Book, newDefault: Id?) {
        if (graph.change { BibleShelf.trash(it, book, newDefault, System.currentTimeMillis()) } != true) return
        around.booksChanged()
        journey.forget(book.id) // NAV-08
        // NAV-10: deleting the open Bible lands on the most recent remaining history place in
        // another Bible, else on the default one, read-first, never on nothing.
        if (book.id == bible.id) screen.post {
            around.closeWorkshop()
            if (!journey.goBack(biblesOnly = true)) BibleShelf.defaultBible(graph.reader, bible.bag)?.let { next -> travel.openBible(next) }
        }
    }
    // The wastebasket holds deleted notebooks beside deleted Bibles (SAFE-09).
    override fun trashed() = (BibleShelf.trashed(graph.reader, bible.bag).map(covers::cover) +
        NotebookShelf.trashed(graph.reader, bible.bag).map(covers::notebookCover)).sortedByDescending { it.book.trashedAt }
    override fun restore(book: Id) { bringBack(book) }

    /** False when it could not be done, which the owner is told. */
    private fun bringBack(book: Id): Boolean {
        val nb = graph.reader.books(bible.bag).firstOrNull { it.id == book }?.kind == BookKind.NOTEBOOK
        graph.change { if (nb) NotebookShelf.restore(it, book) else BibleShelf.restore(it, book) } ?: return false
        around.booksChanged(); links.refreshBacklinks(); page.invalidate()
        return true
    }
    override fun dispose(book: Book) {
        graph.change { if (book.kind == BookKind.NOTEBOOK) NotebookShelf.dispose(it, book) else BibleShelf.dispose(it, book) } ?: return
        links.refreshBacklinks(); page.invalidate()
    }

    override fun notebooks() = NotebookShelf.notebooks(graph.reader, bible.bag).map(covers::notebookCover)
    override fun trashNotebook(book: Book) {
        if (notebook?.book?.id == book.id) travel.closeNotebook()
        graph.change { NotebookShelf.trash(it, book.id, System.currentTimeMillis()) } ?: return
        journey.forget(book.id) // NAV-08: restoring it does not bring these back
        around.booksChanged(); links.refreshBacklinks(); page.invalidate()
    }
    override fun restyleNotebookCover(book: Id, coverArgb: Int) { graph.change { NotebookShelf.restyleCover(it, book, coverArgb = coverArgb) } }
    override fun change(book: Book) { if (graph.trial) return; around.closeWorkshop(); travel.changeBook(book) }
    override fun clippingsFrom(book: Id): Int { graph.onSaveThread { graph.saves.flush() }; return BibleShelf.clippingsElsewhere(graph.reader, book) }

    override fun wastebasketBytes(): Long = graph.reader.wastebasketBytes(bible.bag)

    override fun makeTestBible(like: Book, done: (Book?) -> Unit) {
        Thread({
            val made = runCatching {
                graph.onSaveThread { store ->
                    graph.saves.flush()
                    val now = System.currentTimeMillis()
                    val draft = BibleShelf.newDraft(store, like.bag, like.textSource!!, BibleShelf.binding(store, like.id) ?: BibleBinding(), now, Id::new)
                    val book = BibleShelf.bindDraft(store, draft.id, PaintMeasurer(graph.fonts), now, Id::new)
                    HeavyDataset.populate(store, book, now = now)
                    book
                }
            }.onFailure { Log.e("GumPaper", "test Bible failed", it) }.getOrNull()
            screen.post { around.booksChanged(); done(made) }
        }, "gumpaper-test-bible").start()
    }

    override fun restyleCover(book: Id, coverArgb: Int?, coverMaterial: String?) {
        graph.change { BibleShelf.restyleCover(it, book, coverArgb, coverMaterial) }
    }

    override fun trashedNotes(): List<NoteEntry> {
        graph.onSaveThread { graph.saves.flush() }
        return BibleShelf.trashedNotes(graph.reader, bible.bag).map { NoteEntry(it.id, it.book, it.bookName, it.argb, it.at) }
    }

    override fun restoreNote(note: NoteEntry) {
        val links = BibleShelf.noteLinks(graph.reader, note.id)
        val ops = listOf<Op>(Op.TrashAnnotation(note.id, note.at, null)) +
            links.map { Op.SetMarkAnnotation(it, null, note.id) }
        val edit = Edit(Id.new(), note.book, ops)
        if (note.book == bible.id) { doc.perform(edit); refreshUndo(); marginNotes.scheduleMarginRefresh(); graph.onSaveThread { graph.saves.flush() } }
        // A note of another Bible comes back without an undo step there (its history isn't loaded).
        else graph.change { s -> Edits.apply(s, edit) }
    }

    override fun disposeNote(note: NoteEntry) {
        graph.change { it.disposeNote(note.id); it.setMeta(Settings.noteLinks(note.id), "") } ?: return
        // SAFE-12: the Bible's undo history went with it.
        if (note.book == bible.id) { table.history.clear(); refreshUndo(); marginNotes.scheduleMarginRefresh() }
    }

    private val art by lazy { TakenOffArt(graph, table.art, clipArt) }
    override fun drawTakenOff(t: Kept, w: Int, h: Int, lifePx: Float) = art.draw(t, w, h, lifePx)

    override fun takenOff(): List<Kept> {
        graph.onSaveThread { graph.saves.flush() }
        return TakenOffList(graph, bible.bag, bagTools).all()
    }

    override fun putBack(t: Kept) {
        if (t.stays != null) return
        val edit = when (t) {
            is TakenOffThing -> { t.onBag?.let { bagTools.putBack(it); return }; TakenOffPaper.putBack(t.thing) }
            is TakenOffPage -> {
                val book = t.binned.book
                if (book.trashedAt != null && !bringBack(book.id)) return
                NotebookShelf.putBack(t.binned, graph.reader.surfaces(book.id).filter { it.kind == SurfaceKind.PAGE })
            }
        }
        when (edit.workspace) {
            notebook?.book?.id -> notebook!!.doc.perform(edit)
            bible.id -> { doc.perform(edit); marginNotes.scheduleMarginRefresh() }
            // Like a note of another Bible: no undo step there, as its history isn't loaded.
            else -> graph.change { s -> Edits.apply(s, edit) } ?: return
        }
        graph.onSaveThread { graph.saves.flush() }
        refreshUndo(); links.refreshBacklinks(); page.invalidate()
    }

    override fun throwAway(things: List<Kept>) {
        val (onBag, onPaper) = things.filterIsInstance<TakenOffThing>().partition { it.onBag != null }
        val pages = things.filterIsInstance<TakenOffPage>().map { it.binned }
        bagTools.disposeTakenOff(onBag.map { it.onBag!! })
        // SAFE-12: an undo history that knew one of them went with it.
        val cleared = graph.change { s -> s.disposeThings(onPaper.map { it.thing }) + pages.filter { s.disposePage(it.page.id) }.map { it.book.id } } ?: return
        if (bible.id in cleared) table.history.clear()
        notebook?.let { if (it.book.id in cleared) it.history.clear() }
        refreshUndo()
    }
}
