package app.gumpaper.app.study

import android.util.Log
import app.gumpaper.core.Id
import app.gumpaper.core.nav.NavHistory
import app.gumpaper.core.notes.NoteFocus
import app.gumpaper.ink.text.BibleArt
import app.gumpaper.ink.text.PrintedText
import app.gumpaper.ink.text.TextColours
import app.gumpaper.store.BibleShelf
import app.gumpaper.store.PendingWrite
import app.gumpaper.store.Settings
import app.gumpaper.text.layout.FrozenLayout
import kotlin.concurrent.thread

/**
 * Where in the Bible the screen is (WU-09): which of its scrolls lies open, going to another, the
 * chapter in view, and the place remembered from one time to the next.
 */
internal class ReadingPlace(table: StudyTable, private val around: Around) : StudyPart(table) {
    /** What is done about a scroll when another takes its place. */
    interface Around {
        /** The scroll on screen is about to be left. */
        fun leaving()
        /** Another scroll came on screen, at [yMm]. */
        fun arrived(yMm: Double)
        /** The chapter in view may be another one now. */
        fun moved()
    }

    val scrolls = BibleShelf.scrolls(graph.reader, bible)
    /** Which of [scrolls] is on screen. */
    var bookIndex = 0
        private set
    /** The scroll on screen, or null in a Bible without any. */
    val scroll get() = scrolls.getOrNull(bookIndex)
    private val layouts = HashMap<Id, FrozenLayout>()
    private val colours = table.look.let { TextColours(it.bodyArgb, it.verseNumberArgb, it.headingArgb, it.christArgb, it.chapterNumberArgb) }

    /** The name of the book of the Bible on screen, and of any book by its code, for screen readers. */
    val scrollName: String get() = scroll?.name ?: "Bible"
    fun nameOf(code: String): String = scrolls.firstOrNull { it.bookId == code }?.name ?: code

    /** The index of the scroll for [key] ("PSA", "PSA/23" or a history place), or -1. */
    fun scrollIndex(key: String): Int {
        val k = key.substringAfter(':')
        return scrolls.indexOfFirst { it.key == k }.takeIf { it >= 0 } ?: scrolls.indexOfFirst { it.bookId == k }
    }

    /** The scroll holding chapter [ch] of [code], or -1. */
    fun scrollOf(code: String, ch: Int) = scrolls.indexOfFirst { it.bookId == code && (it.chapter == null || it.chapter == ch) }

    fun layoutOf(i: Int): FrozenLayout = layouts.getOrPut(scrolls[i].surface.id) {
        BibleShelf.layout(graph.reader, scrolls[i].surface) ?: error("scroll ${scrolls[i].bookId} has no layout")
    }

    /** Opens Bible book [i] at [yMm] (and [zoom] when restoring). */
    fun openBook(i: Int, yMm: Double, zoom: Float = page.pxPerMm) {
        if (i !in scrolls.indices) return
        around.leaving()
        bookIndex = i
        val l = layoutOf(i)
        page.show(scrolls[i].surface.id, l, BibleArt(PrintedText(l, graph.fonts, colours), table.look.paperArgb, table.look.paperTexture), yMm, zoom)
        around.arrived(yMm); around.moved()
        layNeighbours(i)
    }

    /** Shows [yMm] of book [i]. ANNO-15: deliberately changing book clears focus; moving within a book never does. */
    fun goTo(i: Int, yMm: Double) {
        if (i != bookIndex) { notes.clear(NoteFocus.Reason.BOOK_CHANGED); openBook(i, yMm) } else page.jumpTo(yMm)
    }

    /** Reads the books either side of [i] in the background, so turning to the next one is instant. */
    private fun layNeighbours(i: Int) {
        val next = listOf(i + 1, i - 1).filter { it in scrolls.indices && scrolls[it].surface.id !in layouts }.map { scrolls[it].surface }
        if (next.isEmpty()) return
        thread(name = "gumpaper-neighbours", priority = Thread.MIN_PRIORITY) {
            for (s in next) runCatching { BibleShelf.layout(graph.reader, s)?.let { screen.post { layouts.getOrPut(s.id) { it } } } }.onFailure { Log.w("GumPaper", "not read ahead", it) }
        }
    }

    // ---- Chapters ----

    fun goToChapter(book: Int, chapter: Int) {
        val l = layoutOf(book)
        // The chapter's first line lands just below the controls along the top, never under them.
        val controls = if (page.pxPerMm > 0f) page.chromeTopPx / page.pxPerMm else 0f
        goTo(book, (l.chapterTop(chapter) ?: 0.0) - controls - 1.0)
        landed = Landing(scrolls[book].surface.id, page.oy, chapter)
        around.moved()
    }

    /** Where the last chapter jump came to rest, until the page moves. */
    private class Landing(val surface: Id, val yMm: Double, val chapter: Int)
    private var landed: Landing? = null

    fun currentChapter(): Int {
        val l = page.layout ?: return 1
        // A short chapter at the end of a book cannot scroll up to the probe: the one jumped to counts.
        landed?.let { if (it.surface == page.surface && it.yMm == page.oy) return it.chapter }
        val probe = page.oy + maxOf(page.height * 0.2f / page.pxPerMm, page.chromeTopPx / page.pxPerMm + 3f)
        return l.chapters.lastOrNull { it.top <= probe }?.chapter ?: l.chapters.firstOrNull()?.chapter ?: 1
    }

    /** The chapter [by] places along in the whole-book page on screen, or null past the book's ends. */
    fun chapterBeside(by: Int): Int? {
        val chapters = page.layout?.chapters ?: return null
        val now = currentChapter()
        return chapters.getOrNull(chapters.indexOfFirst { it.chapter == now } + by)?.chapter
    }

    fun canStep(by: Int) = if (scrolls[bookIndex].chapter == null) chapterBeside(by) != null else bookIndex + by in scrolls.indices

    // ---- Remembering the place (WU-09 acceptance 3) ----

    private val rememberTask = Runnable { remember() }
    fun scheduleRemember() { screen.removeCallbacks(rememberTask); screen.postDelayed(rememberTask, 1500) }

    fun remember() {
        notebook?.remember()
        val s = scroll ?: return
        val value = "${s.key},${page.oy},${page.pxPerMm},${page.ox}"
        graph.saves.submit(PendingWrite("position") { it.setMeta(positionKey, value) })
    }

    fun restore() {
        // Written as a place in the history is, and read as one: what makes no sense is left out.
        val saved = NavHistory.decode(graph.reader.meta(positionKey)).peek()
        val i = scrolls.indexOfFirst { it.key == saved?.book }
        if (saved != null && i >= 0) {
            openBook(i, saved.yMm, saved.zoom)
            page.panBy(((page.ox - saved.xMm) * page.pxPerMm).toFloat(), 0f)
        } else if (scrolls.isNotEmpty()) openBook(0, 0.0, 0f)
    }

    private val positionKey get() = Settings.position(bible.id)
}
