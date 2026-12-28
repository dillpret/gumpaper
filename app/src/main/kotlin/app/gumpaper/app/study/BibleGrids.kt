package app.gumpaper.app.study

import android.view.View.MeasureSpec
import android.view.ViewGroup.LayoutParams
import app.gumpaper.app.bible.BookPicker

/** The book and chapter grids behind the reference pill (NAV-01). */
internal class BibleGrids(table: StudyTable, private val reading: ReadingPlace, private val journey: Journey, private val card: PickerCard, private val onShare: () -> Unit) : StudyPart(table) {
    /** The picker for the book on screen, made and measured while the finger is still on its pill, so it is there as it lifts. */
    private var ready: Pair<Int, BookPicker>? = null

    init { card.onClose = { ready = null } }

    fun open() {
        val made = ready?.takeIf { it.first == reading.bookIndex }?.second
        card.close()
        card.show(made ?: picker(), 0f)
    }

    fun makeReady() {
        if (notebook != null || card.view != null || ready?.first == reading.bookIndex || screen.width == 0) return
        val p = picker()
        p.layoutParams = LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.MATCH_PARENT)
        p.measure(MeasureSpec.makeMeasureSpec(screen.width, MeasureSpec.EXACTLY), MeasureSpec.makeMeasureSpec(screen.height, MeasureSpec.EXACTLY))
        ready = reading.bookIndex to p
    }

    private fun picker(): BookPicker {
        val scrolls = reading.scrolls
        // One entry per Bible book, even when each chapter is its own page (BIBLE-03).
        val books = scrolls.map { it.bookId }.distinct()
        fun pagesOf(b: Int) = scrolls.indices.filter { scrolls[it].bookId == books[b] }
        return BookPicker(context, books.map { b -> scrolls.first { it.bookId == b }.name }, books,
            { b -> pagesOf(b).flatMap { i -> scrolls[i].chapter?.let(::listOf) ?: reading.layoutOf(i).chapters.map { it.chapter } } },
            books.indexOf(reading.scroll?.bookId).coerceAtLeast(0),
            onPick = { b, c -> card.close(); journey.jumpTo(pagesOf(b).firstOrNull { scrolls[it].chapter == c } ?: pagesOf(b).first(), c) }, onClose = { card.close() },
            onShare = onShare)
    }
}
