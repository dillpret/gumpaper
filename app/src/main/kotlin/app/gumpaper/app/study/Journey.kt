package app.gumpaper.app.study

import android.app.AlertDialog
import android.util.Log
import app.gumpaper.app.notebook.NotebookPlace
import app.gumpaper.core.Id
import app.gumpaper.core.model.Book
import app.gumpaper.core.model.BookKind
import app.gumpaper.core.nav.BackStep
import app.gumpaper.core.nav.NavHistory
import app.gumpaper.core.nav.NavLocation
import app.gumpaper.core.nav.back
import app.gumpaper.core.notes.NoteFocus
import app.gumpaper.store.BibleShelf
import app.gumpaper.store.NotebookShelf
import app.gumpaper.store.Settings
import kotlin.math.abs

/** Navigation history and Back (WU-16, NAV-03 to NAV-11), and the jumps that add to it. */
internal class Journey(
    table: StudyTable, private val reading: ReadingPlace, private val travel: Travel, private val held: Held, private val collections: Collections,
) : StudyPart(table) {
    /** Keepsake collections, which are history places too (TAG-12). */
    interface Collections {
        /** Whether the Keepsake [id] is still in the bag. */
        fun has(id: String): Boolean
        fun returnTo(to: NavLocation)
    }

    /**
     * One history for the whole bag (NAV-04): its Bibles and notebooks share it. A place names its
     * book and page as "<book id>:<scroll key>" (a notebook's page key is that page's id; older
     * places have none and count from its first page).
     */
    private val navKey get() = Settings.history(bible.bag)
    val nav: NavHistory by lazy { graph.nav(bible.bag, navKey) }

    private fun here(): NavLocation? {
        notebook?.let { n -> return n.view.place().let { p -> NavLocation("${n.book.id}:${p.page ?: ""}", p.y, p.zoom, p.x) } }
        return reading.scroll?.let { NavLocation("${bible.id}:${it.key}", page.oy, page.pxPerMm, page.ox) }
    }

    /** NAV-08: a deleted book's places leave the history for good. */
    fun forget(book: Id) { nav.removeIf { it.book.startsWith("$book:") }; save() }

    /** A chapter or book jump: the place being left joins the history (NAV-04). */
    fun recordHop(link: Boolean = false) {
        val h = here()?.copy(link = link) ?: return
        val last = nav.peek()
        if (last != null && last.book == h.book && abs(last.yMm - h.yMm) < 1.0) { if (last.link == link) return; nav.pop() }
        nav.push(h); save()
    }

    fun save() = graph.saveMeta(navKey, nav.encode())

    fun jumpTo(book: Int, chapter: Int) {
        if (book !in reading.scrolls.indices) return
        recordHop()
        reading.goToChapter(book, chapter)
    }

    /**
     * BIBLE-03: the pills beside the reference step by chapter. In a whole-book binding they stop at
     * the book's ends, so a single tap never switches books; bound by chapter they turn the page.
     */
    fun step(by: Int) {
        val s = reading.scroll ?: return; val to = reading.bookIndex + by
        if (s.chapter == null) reading.chapterBeside(by)?.let { jumpTo(reading.bookIndex, it) }
        else if (to in reading.scrolls.indices) { recordHop(); reading.goTo(to, 0.0) }
    }

    /**
     * NAV-11 step 7: returns to the previous location without recording a new one. Deleted
     * destinations are skipped (NAV-08); one that fails to load is reported by name and kept in
     * the history so the next Back retries it (NAV-09).
     */
    fun goBack(biblesOnly: Boolean = false): Boolean {
        // Only bound, live books: drafts and the wastebasket are never history places (NAV-08).
        val books = (BibleShelf.bibles(graph.reader, bible.bag) + NotebookShelf.notebooks(graph.reader, bible.bag)).associateBy { it.id.toString() }
        val step = nav.back({ to ->
            val id = to.book.substringBefore(':')
            when {
                biblesOnly && books[id]?.kind != BookKind.BIBLE -> false
                to.book.contains(COLLECTION) -> collections.has(id)
                id == bible.id.toString() -> !biblesOnly && reading.scrollIndex(to.book) >= 0
                else -> id in books
            }
        }) { to -> arrive(to, books[to.book.substringBefore(':')]) }
        save()
        return when (step) {
            is BackStep.Went -> { reading.scheduleRemember(); true }
            BackStep.Empty -> false
            is BackStep.Failed -> {
                val book = books[step.to.book.substringBefore(':')]
                val name = if (book?.kind == BookKind.NOTEBOOK) "The notebook"
                    else reading.scrolls.getOrNull(reading.scrollIndex(step.to.book))?.let { s -> s.name + (s.chapter?.let { " $it" } ?: "") } ?: step.to.book
                showLoadFailure(name, step.error)
                false
            }
        }
    }

    /**
     * Goes to a history place: in this Bible, in one of the bag's notebooks (opened over this
     * Bible), or in another Bible, whose own study screen then opens there.
     */
    fun arrive(to: NavLocation, book: Book? = null) {
        if (to.book.contains(COLLECTION)) { collections.returnTo(to); return }
        if (book != null && book.id != bible.id) {
            if (book.kind == BookKind.NOTEBOOK) {
                travel.openNotebook(book, record = false)
                notebook?.view?.restore(NotebookPlace(NotebookPlace.pageOf(to.book.substringAfter(':')), to.xMm, to.yMm, to.zoom))
            } else {
                held.settle()
                travel.openBible(book) { it.atPlace(to) }
            }
            return
        }
        val i = reading.scrollIndex(to.book)
        reading.layoutOf(i) // loads (and checks) the frozen layout before anything moves
        if (notebook != null) travel.closeNotebook()
        if (i != reading.bookIndex) notes.clear(NoteFocus.Reason.BOOK_CHANGED)
        reading.openBook(i, to.yMm, to.zoom)
        page.panBy(((page.ox - to.xMm) * page.pxPerMm).toFloat(), 0f)
    }

    /** NAV-09: an unexpected load failure is said out loud, never skipped silently. */
    var lastLoadFailure: String? = null
        private set

    private fun showLoadFailure(what: String, error: Throwable) {
        val message = "$what could not be opened (${error.message ?: error.javaClass.simpleName}). It stays in your history: press Back to try again."
        lastLoadFailure = message
        Log.w("GumPaper", message, error)
        AlertDialog.Builder(context).setMessage(message).setPositiveButton("OK", null).show()
    }

    companion object {
        /** Between a Keepsake's id and what of its collection was shown, in a history place. */
        const val COLLECTION = ":collection/"
    }
}
