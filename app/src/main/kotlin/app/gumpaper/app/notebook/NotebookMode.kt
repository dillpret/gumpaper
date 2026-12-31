package app.gumpaper.app.notebook

import android.content.Context
import android.graphics.Matrix
import android.graphics.RectF
import android.widget.PopupWindow
import androidx.ink.authoring.InProgressStrokesView
import app.gumpaper.app.clip.ClipArt
import app.gumpaper.app.clip.ClipPainter
import app.gumpaper.app.graph.AppGraph
import app.gumpaper.app.ui.HoldMenu
import app.gumpaper.app.ui.IconDrawable
import app.gumpaper.core.Id
import app.gumpaper.core.MmRect
import app.gumpaper.core.edit.Op
import app.gumpaper.core.model.Book
import app.gumpaper.core.model.Heading
import app.gumpaper.core.model.Placed
import app.gumpaper.core.model.Surface
import app.gumpaper.store.Document
import app.gumpaper.store.Edits
import app.gumpaper.store.NotebookShelf
import app.gumpaper.store.PendingWrite
import app.gumpaper.store.Settings
import app.gumpaper.text.layout.NotebookBinding

/**
 * One open extra notebook in study (WU-21): its own document and undo history (SAFE-02), its
 * full-screen view (NOTE-02) and input, the waiting blank page (NOTE-05), and its remembered
 * place (NAV-02). The study screen keeps the satchel, bag and controls and hands them to it.
 */
class NotebookMode(context: Context, private val graph: AppGraph, val book: Book, ipv: InProgressStrokesView, val clipArt: ClipArt) {
    val binding: NotebookBinding = NotebookShelf.binding(graph.reader, book.id) ?: NotebookBinding()
    val history = Edits.loadHistory(graph.reader, book.id, HISTORY_DEPTH, graph::noUndo)
    val doc = Document(graph.reader, graph.saves, history)
    val view = NotebookView(context, graph.budget, graph.meshes, graph.reader, doc, binding, graph.standIns)
    val input = NotebookInput(view, ipv, doc, book.id)

    var pages: NotebookShelf.Pages = NotebookShelf.Pages(emptyList(), null)
        private set
    /** The pages changed (added, moved, deleted, undone). */
    var onPagesChanged: (() -> Unit)? = null

    private val surfacesChanged: () -> Unit = { view.post { refreshPages() } }
    private val headingsChanged: () -> Unit = { view.post { refreshHeadings() } }

    /** Every heading in the notebook, as the contents shows them (NOTE-08). */
    var headings: List<Heading> = emptyList()
        private set
    /** Headings were placed, changed or removed (the contents redraws). */
    var onHeadingsChanged: (() -> Unit)? = null
    /** A heading area was just drawn (the stencil hands back the pen for the title). */
    var onHeadingDrawn: (() -> Unit)? = null
    /** Edits from heading moves and menus, for Undo's state. */
    var onEdited: (() -> Unit)? = null

    /** Something about the clippings, photos, stickers, notes or scraps changed (placed, moved, taped, taken off, undone). */
    var onClipsChanged: (() -> Unit)? = null

    init {
        view.clipPainter = ClipPainter(view, clipArt, graph.meshes).apply {
            inkOf = { id, r -> doc.inkIn(id, r).map { it.portion to view.style(it.style) } }
            epochNow = { view.tiles.epochNow }
        }
        view.objectArt = graph.objectArt
        view.bag = book.bag
        doc.onApplied = { e ->
            // At once, not posted: a moved clipping is let go in the same frame (no flicker back).
            val changed = HashSet<Id>()
            for (op in e.ops) when (op) {
                is Op.AddClipping -> changed += op.clip.parent
                is Op.RemoveClipping -> changed += op.clip.parent
                is Op.SetClipping -> { changed += op.from.parent; changed += op.to.parent }
                is Op.AddObject -> changed += op.item.parent
                is Op.RemoveObject -> changed += op.item.parent
                is Op.SetObject -> { changed += op.from.parent; changed += op.to.parent }
                else -> Unit
            }
            if (e.ops.any { it is Op.TrashSurface }) refreshClips() else if (changed.isNotEmpty()) refreshClips(changed)
            if (e.touchedSurfaces().any { it in lastPages }) recountPages()
        }
        refreshClips()
        doc.addSurfaceListener(surfacesChanged)
        input.materialize = { id -> NotebookShelf.materialize(pages, id) }
        doc.addHeadingListener(headingsChanged)
        input.onStencil = { i, r -> drawHeading(i, r) }
        input.onHeadingMoved = { h, r ->
            val placed = NotebookShelf.setHeading(doc, book.id, h, h.placed(r.minX, r.minY, r.width, r.height), System.currentTimeMillis())
            view.drop(placed); onEdited?.invoke()
        }
        input.onHeadingMenu = { h, x, y -> headingMenu(h, x, y) }
        refreshPages()
        refreshHeadings()
        view.restore(graph.reader.meta(Settings.notebookPlace(book.id))?.let(NotebookPlace::decode))
    }

    fun refreshClips() {
        val clips = doc.clipsInBook(book.id); val objects = doc.objectsInBook(book.id)
        view.setLying((clips.keys + objects.keys).associateWith { page -> (clips[page].orEmpty() + objects[page].orEmpty()).sortedWith(Placed.STACK) })
        onClipsChanged?.invoke()
    }

    /** The same after something changed on [pages] only: the rest of the notebook is not read again at every drop. */
    private fun refreshClips(pages: Set<Id>) {
        val now = pages.associateWith { (doc.clipsOn(it) + doc.objectsOn(it)).sortedWith(Placed.STACK) }
        view.setLying((view.layer.lying + now).filterValues { it.isNotEmpty() })
        onClipsChanged?.invoke()
    }

    /**
     * The boxes of everything on page [i] from the top of [seen] down, for finding a clear place
     * (CLIP-12): ink, headings and whatever lies there. On an endless page only as far down as a
     * thing [height] tall could need.
     */
    fun boxesOn(i: Int, seen: MmRect, height: Double): List<MmRect> {
        val page = view.pages.getOrNull(i) ?: return emptyList()
        val area = view.areaOf(i)
        val r = MmRect(maxOf(seen.minX, area.minX), maxOf(seen.minY, area.minY), if (binding.widthMm != null) area.maxX else seen.maxX,
            minOf(seen.maxY + seen.height + 3 * height, area.maxY))
        return (doc.inkIn(page.id, r).map { it.portion.bounds } + view.headingsOn(page.id).map { it.rect } + view.lyingOn(page.id).filter { it.trashedAt == null }.map { it.area() })
            .filter { it.intersects(r) }
    }

    /** What everything on [page] takes up, in its millimetres: its writing and whatever lies there; empty for a blank page. */
    fun writtenOn(page: Id): MmRect =
        (doc.inkIn(page, NotebookShelf.EVERYWHERE, withPreview = false).map { it.portion.bounds } + view.lyingOn(page).map { it.area(1.0) } + view.headingsOn(page).map { it.rect })
            .fold(MmRect.EMPTY) { all, r -> all.union(r) }

    fun refreshPages() = show(countPages())

    private fun countPages() = NotebookShelf.pages(doc, book.id, binding, pages.waiting, System.currentTimeMillis(), Id::new, seen = view.lastInView)

    private fun show(now: NotebookShelf.Pages) {
        pages = now
        lastPages = (now.hidden + listOfNotNull(now.waiting, now.stored.lastOrNull())).mapTo(HashSet()) { it.id }
        view.setPages(now.all)
        onPagesChanged?.invoke()
    }

    /** The pages that decide where the notebook ends, by being blank or not (NOTE-05). */
    private var lastPages: Set<Id> = emptySet()

    /** Something came onto one of the [lastPages] or went: another blank page may have to wait, or one less. */
    private fun recountPages() { val now = countPages(); if (now.sameAs(pages)) pages = now else show(now) }

    /** The reader moved: blank pages that stayed only because they were on screen can go (NOTE-05). */
    fun moved() { if (pages.lingering && view.lastInView != pages.all.last().id) view.post { recountPages() } }

    val stored: List<Surface> get() = pages.stored

    fun refreshHeadings() {
        headings = doc.headings(book.id)
        view.setHeadings(headings)
        onHeadingsChanged?.invoke()
    }

    /** NOTE-07: the stencil drew an area on page [i]; writing on the blank page stores it too. */
    private fun drawHeading(i: Int, r: MmRect) {
        val page = pages.all.getOrNull(i) ?: return
        val level = input.stencilLevel ?: 1
        NotebookShelf.addHeading(doc, book.id, page, level, r, System.currentTimeMillis(), NotebookShelf.materialize(pages, page.id))
        onEdited?.invoke()
        onHeadingDrawn?.invoke()
    }

    /**
     * A held heading's menu on the shared [HoldMenu]: its level as three
     * chips, and taking it away (NOTE-07, NOTE-09). Every choice undoes.
     */
    private fun headingMenu(h: Heading, x: Float, y: Float) {
        val i = pages.all.indexOfFirst { it.id == h.page }
        val r = if (i < 0) RectF(x - 1f, y - 1f, x + 1f, y + 1f) else {
            val m = Matrix(); view.screenToPage(i).invert(m)
            RectF(h.rect.minX.toFloat(), h.rect.minY.toFloat(), h.rect.maxX.toFloat(), h.rect.maxY.toFloat()).also { m.mapRect(it) }
        }
        headingMenuShown = HoldMenu.show(view, r, "Heading",
            listOf(HoldMenu.Item(IconDrawable.Icon.REMOVE, "Remove heading", danger = true) {
                NotebookShelf.removeHeading(doc, book.id, h); onEdited?.invoke()
            }),
            choice = HoldMenu.Choice("Level", listOf("1", "2", "3"), h.level - 1) { k ->
                NotebookShelf.setHeading(doc, book.id, h, h.copy(level = k + 1), System.currentTimeMillis()); onEdited?.invoke()
            },
        )
    }

    /** The open heading menu (tests). */
    var headingMenuShown: PopupWindow? = null
        private set

    /** NOTE-09: shows heading [h] near the top of the screen. */
    fun showHeading(h: Heading) {
        val i = pages.all.indexOfFirst { it.id == h.page }.takeIf { it >= 0 } ?: return
        view.showArea(i, h.rect)
    }

    fun undo(): Boolean = doc.undo().also { if (it) view.live.clearFresh() }
    fun redo(): Boolean = doc.redo().also { if (it) view.live.clearFresh() }

    /** Shows one page at a time or one long scroll from now on (NOTE-11). Endless pages are always turned (NOTE-12). */
    fun showOnePage(on: Boolean) {
        view.turned = on || binding.heightMm == null
        graph.saves.submit(PendingWrite("a notebook's pages") { NotebookShelf.showOnePage(it, book.id, on) })
    }

    /** "Page 3 of 12" for the page pill. */
    fun pageText(): String = "Page ${view.currentPage + 1} of ${pages.all.size}"

    fun remember() {
        if (view.pxPerMm <= 0f) return
        val value = view.place().encode()
        graph.saves.submit(PendingWrite("notebook position") { it.setMeta(Settings.notebookPlace(book.id), value) })
    }

    fun release() {
        remember()
        doc.removeSurfaceListener(surfacesChanged)
        doc.removeHeadingListener(headingsChanged)
        input.release()
        view.release()
    }

    private companion object { const val HISTORY_DEPTH = 500 }
}
