package app.gumpaper.app.study

import android.view.View
import android.view.ViewGroup.LayoutParams
import app.gumpaper.app.bible.StudyInput
import app.gumpaper.app.notebook.ContentsPage
import app.gumpaper.app.notebook.NotebookMode
import app.gumpaper.app.notebook.PageOverview
import app.gumpaper.core.model.Book
import app.gumpaper.core.notes.NoteFocus
import app.gumpaper.store.NotebookShelf
import app.gumpaper.store.Settings

/**
 * An extra notebook open full screen over the Bible (NOTE-02, WU-21), with its contents page and
 * its page overview. The satchel, bag, quick slots, Undo and Redo stay where they are and act on
 * the notebook; the reference pill names the page and opens the contents, the side pills turn
 * pages (NOTE-03), which are endless ones too (NOTE-12).
 */
internal class NotebookOver(
    table: StudyTable, private val panel: MarginPanel, private val row: TopRow, private val hand: ToolInHand, private val things: PaperThings, private val lettering: LetteringOnPaper,
    private val held: ClippingInHand, private val pasting: NotebookPasting, private val collections: KeepsakeCollections, private val sharing: SharingCards,
    private val around: Around,
) : StudyPart(table) {
    interface Around {
        /** A notebook is about to take the place of what is open: the place being left joins the history. */
        fun leaving()
        /** Pen and fingers go to [n] now, or back to the Bible when it is null. */
        fun taken(n: NotebookMode?)
        /** Another page, or another part of it, is in view. */
        fun moved()
        /** Its paper and colours are to be changed. */
        fun change(book: Book)
    }

    /** What the Bible shows, which is out of sight meanwhile. */
    private val bibleViews get() = listOf(page, margin, panel.divider)

    fun open(book: Book, record: Boolean = true) {
        if (notebook?.book?.id == book.id) return
        if (record) around.leaving() // NAV-04: opening a notebook is a book switch
        lettering.finishLetters(); held.settle()
        notebook?.let { it.release(); screen.removeView(it.view) }
        notes.clear(NoteFocus.Reason.BOOK_CHANGED)
        val n = NotebookMode(context, graph, book, table.ipv, clipArt)
        bibleViews.forEach { it.visibility = View.INVISIBLE }
        table.notebook = n
        screen.addView(n.view, screen.indexOfChild(table.ipv), LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.MATCH_PARENT))
        row.forNotebook()
        pasting.closePastePreview(); held.cancel()
        things.wireNotebookClips(n)
        n.input.pen = hand.ink; n.input.erasing = input.tool == StudyInput.Tool.ERASER; n.input.eraserRadiusPx = { input.eraserRadiusPx }
        n.input.onEdited = { refreshUndo(); collections.peekPrints() }
        n.input.onFingerDrag = hand::hintStylus
        n.onEdited = { refreshUndo(); collections.peekPrints() }
        hand.useTweezers(hand.tweezers); hand.useTape(hand.tapeRoll); hand.useLetters(hand.letterStyle)
        // After drawing a heading box the pen comes back, ready for the title (NOTE-06).
        n.onHeadingDrawn = { hand.inkAgain() }
        row.place()
        n.view.onCameraChanged = { n.moved(); refreshPills(); around.moved() }
        n.onPagesChanged = { refreshPills() }
        around.taken(n)
        graph.saveMeta(openKey, book.id.toString())
        graph.saveMeta(Settings.lastNotebook(bible.id), book.id.toString())
        refreshUndo(); refreshPills()
        // What another app shared goes in a book that is kept.
        if (!graph.trial) pasting.takeShared()
    }

    /** Back to the Bible from a notebook. */
    fun close() {
        val n = notebook ?: return
        lettering.finishLetters(); held.settle()
        closePages(); closeContents(); fromContents = false
        hand.dropStencil(); hand.choose(input.tool)
        things.closeLookCard(); pasting.closePastePreview(); held.cancel(); things.clipMenu?.dismiss(); n.input.cancelLift()
        n.release(); screen.removeView(n.view); table.notebook = null
        bibleViews.forEach { it.visibility = View.VISIBLE }
        row.forBible()
        around.taken(null)
        graph.saveMeta(openKey, "")
        refreshUndo(); page.invalidate()
    }

    /** NAV-02: a notebook left open reopens where it was. */
    fun reopen() {
        val id = graph.reader.meta(openKey)?.takeIf { it.isNotEmpty() } ?: return
        NotebookShelf.notebooks(graph.reader, bible.bag).firstOrNull { it.id.toString() == id }?.let { screen.post { if (notebook == null) open(it, record = false) } }
    }

    fun release() { notebook?.release(); table.notebook = null }

    private val openKey get() = Settings.openNotebook(bible.id)

    /** Names the page on the reference pill, and says whether there is one before and after it. */
    fun refreshPills() {
        val n = notebook ?: return
        row.showReference(n.pageText())
        val i = n.view.currentPage
        row.showSteps(back = i > 0, on = i < n.pages.all.lastIndex)
    }

    /** Turns the page. Before the first one lies the contents (NOTE-08: "at the front"). */
    fun step(by: Int) {
        val n = notebook ?: return
        if (by < 0 && n.view.currentPage == 0) openContents() else n.view.showPage(n.view.currentPage + by)
    }

    /** The page overview card (NOTE-05), when open. */
    var pages: PageOverview? = null
        private set

    fun openPages() {
        val n = notebook ?: return
        closePages(); things.finishLoose()
        val o = PageOverview(context, n, onPick = { i -> closePages(); n.view.showPage(i, animate = false) }, onClose = { closePages() },
            onShare = { i -> sharing.openNotebookExport(i) }, onChange = { closePages(); around.change(n.book) }.takeUnless { graph.trial })
        pages = o
        table.layOver(o, 36f)
    }

    fun closePages(): Boolean {
        val o = pages ?: return false
        o.release(); screen.removeView(o); pages = null
        refreshUndo()
        return true
    }

    /** The notebook's contents page (NOTE-08), when open. */
    var contents: ContentsPage? = null
        private set
    /** Set after a jump from the contents: Back returns there in one press (WU-22). */
    var fromContents = false

    fun openContents() {
        val n = notebook ?: return
        closeContents(); closePages()
        fromContents = false
        val c = ContentsPage(context, n,
            onPick = { h -> closeContents(); n.showHeading(h); fromContents = true },
            onPages = { closeContents(); openPages() },
            onClose = { closeContents() },
            onShare = { closeContents(); sharing.openNotebookExport() })
        contents = c
        table.layOver(c, 36f)
    }

    fun closeContents(): Boolean {
        val c = contents ?: return false
        c.release(); screen.removeView(c); contents = null
        return true
    }
}
