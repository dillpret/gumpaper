package app.gumpaper.app.create

import android.content.Context
import android.graphics.Canvas
import app.gumpaper.app.bag.swatchBox
import app.gumpaper.app.graph.AppGraph
import app.gumpaper.app.graph.TrialDesk
import app.gumpaper.core.model.Book
import app.gumpaper.core.model.BrushStyle
import app.gumpaper.core.model.InkOnPaper
import app.gumpaper.core.model.Legible
import app.gumpaper.core.model.SurfaceKind
import app.gumpaper.store.BibleShelf
import app.gumpaper.store.NotebookShelf
import app.gumpaper.store.Reach
import app.gumpaper.store.Rebinding
import app.gumpaper.store.Store
import app.gumpaper.text.layout.BibleBinding
import app.gumpaper.text.layout.NotebookBinding
import kotlin.concurrent.thread
import kotlin.math.ceil

/**
 * The binding workshop for a book that is bound already (CREATE-12): the choices that move nothing
 * on its pages, tried on those pages themselves. Nothing is changed until it is asked for, and then
 * all of it is one step that Undo takes back.
 */
internal abstract class BoundWorkshop<B : Any>(context: Context, graph: AppGraph, book: Book, protected val from: B, private val onDone: () -> Unit) :
    BookWorkshop<B>(context, graph, book, from, graph.workshop(book.bag).swatchBox(), tryOuts = null) {
    /** Changes the book itself to [b]. */
    protected abstract fun apply(store: Store, b: B)

    override fun keep(b: B) = Unit
    override fun trying(): TrialDesk.Trying? = null

    /** Leaves the book as it was. */
    fun back() = onDone()

    override fun confirmBind() {
        val b = binding
        if (b != from) graph.change { apply(it, b); true } ?: return
        onDone()
    }

    /** The inks written with on papers of these kinds, once they are read. */
    protected inner class Written(vararg on: SurfaceKind) {
        @Volatile private var inks: List<BrushStyle> = emptyList()
        init { thread(name = "gumpaper-inks") { inks = Rebinding.inks(graph.reader, draft.id, on.toSet()); post { rows.refresh() } } }

        /** A warning when writing that could be read on [was] can't on [paper], unless it is kept readable ([kept]); its fix is to do that. */
        fun lost(name: String, was: Int, paper: (B) -> Int, kept: (B) -> Boolean, keep: (B) -> B) = Printed<B>(name, InkOnPaper.LEAST,
            { b -> inks.firstOrNull { !kept(b) && !InkOnPaper.isLost(it, was) && InkOnPaper.isLost(it, paper(b)) }?.argb ?: Legible.readable(paper(b), paper(b), InkOnPaper.LEAST) }, paper) { b, _ -> keep(b) }
    }

    protected companion object {
        const val ABOUT = "Tried on your own pages. Nothing you wrote or placed moves, and Undo takes it all back."
    }
}

/** Another look for a bound notebook. */
internal class NotebookChange(context: Context, graph: AppGraph, book: Book, onDone: () -> Unit) :
    BoundWorkshop<NotebookBinding>(context, graph, book, NotebookShelf.binding(graph.reader, book.id) ?: NotebookBinding(), onDone) {
    override val preview = OwnNotebook(context, graph, book) { binding }
    private val written = Written(SurfaceKind.PAGE, SurfaceKind.HEADING)

    init { lay(Words("Change this notebook", ABOUT, "Every colour below can still be changed. Your writing can follow the paper.", "Use this"), later = ::back) }

    override fun options() {
        rows.notebookPaper(from, bound = true); rows.pageFrame()
        val least = Reach.pages(graph.reader, draft.id, from)
        rows.pages(PageSizes(screenMm(resources), least), if (least.width <= 0.0) null else
            "Pages can be larger, or smaller down to ${ceil(least.width).toInt()} by ${ceil(least.height).toInt()} mm: as far as what is on them reaches, the wastebasket included.")
        rows.notebookCover()
    }

    override fun isNight(b: NotebookBinding) = b.night
    override fun withLook(night: Boolean) = binding.onPaper(if (night == from.night) from.paperArgb else notebookLook(night).paperArgb, from)
    override fun drawLook(c: Canvas, night: Boolean, w: Float, h: Float) = LookScrap.notebook(c, night, w, h)
    override fun paperOf(b: NotebookBinding) = b.paperArgb
    override fun printed(b: NotebookBinding) = listOfNotNull(
        Printed<NotebookBinding>("ruling", Legible.RULING, { it.rulingArgb }) { x, c -> x.copy(rulingArgb = c) }.takeIf { b.ruling != "blank" },
        written.lost("some of your writing", from.paperArgb, { it.paperArgb }, { it.inkReads }) { it.copy(inkReads = true) },
    )
    override fun redraw(was: NotebookBinding) = preview.again()
    override fun apply(store: Store, b: NotebookBinding) { Rebinding.change(store, draft.id, b, System.currentTimeMillis()) }
}

/** Another look for a bound Bible and its magic margin. */
internal class BibleChange(context: Context, graph: AppGraph, book: Book, onDone: () -> Unit) :
    BoundWorkshop<BibleBinding>(context, graph, book, BibleShelf.binding(graph.reader, book.id) ?: BibleBinding(), onDone) {
    override val preview = OwnBible(context, graph, book) { binding }
    private val onPages = Written(SurfaceKind.BOUND_SCROLL)
    private val inMargin = Written(SurfaceKind.MARGIN_SECTION)

    init { lay(Words("Change this Bible", ABOUT, "Every colour below can still be changed. Your writing can follow the paper.", "Use this"), later = ::back) }

    override fun options() {
        rows.biblePaper(from, bound = true); rows.printColours(); rows.magicMargin(from, bound = true); rows.bibleCover()
        rows.sideMargins(Reach.margins(graph.reader, draft.id, from), from)
        rows.group("The text") { rows.explain("The size, typeface and lines of the text stay as they were bound, so that every mark stays on its words.") }
    }

    override fun isNight(b: BibleBinding) = b.night
    override fun withLook(night: Boolean) = binding.onPaper(if (night == from.night) from.paperArgb else BibleBinding().withLook(night).paperArgb, from)
    override fun drawLook(c: Canvas, night: Boolean, w: Float, h: Float) = LookScrap.bible(c, night, w, h)
    override fun settled(b: BibleBinding) = b.matched()
    override fun paperOf(b: BibleBinding) = b.paperArgb
    override fun printed(b: BibleBinding) = printedOn(b) + listOf(
        onPages.lost("some of your writing", from.paperArgb, { it.paperArgb }, { it.inkReads }) { it.copy(inkReads = true) },
        inMargin.lost("some of your notes", from.marginPaperArgb, { it.marginPaperArgb }, { it.inkReads }) { it.copy(inkReads = true) },
    )
    override fun redraw(was: BibleBinding) = preview.again()
    override fun apply(store: Store, b: BibleBinding) { Rebinding.change(store, draft.id, b, System.currentTimeMillis()) }
}
