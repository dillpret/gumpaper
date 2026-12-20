package app.gumpaper.app.notebook

import android.content.Context
import androidx.ink.authoring.InProgressStrokesView
import app.gumpaper.app.AppGraph
import app.gumpaper.core.Id
import app.gumpaper.core.model.Book
import app.gumpaper.core.model.Surface
import app.gumpaper.store.Document
import app.gumpaper.store.Edits
import app.gumpaper.store.NotebookShelf
import app.gumpaper.store.PendingWrite
import app.gumpaper.text.layout.NotebookBinding

/**
 * One open extra notebook in study (WU-21): its own document and undo history (SAFE-02), its
 * full-screen view (NOTE-02) and input, the waiting blank page (NOTE-05), and its remembered
 * place (NAV-02). The study screen keeps the satchel, bag and controls and hands them to it.
 */
class NotebookMode(context: Context, private val graph: AppGraph, val book: Book, ipv: InProgressStrokesView) {
    val binding: NotebookBinding = NotebookShelf.binding(graph.reader, book.id) ?: NotebookBinding()
    val history = Edits.loadHistory(graph.reader, book.id, HISTORY_DEPTH)
    val doc = Document(graph.reader, graph.saves, history)
    val view = NotebookView(context, graph.budget, graph.meshes, graph.reader, doc, binding)
    val input = NotebookInput(view, ipv, doc, book.id)

    var pages: NotebookShelf.Pages = NotebookShelf.Pages(emptyList(), null)
        private set
    /** The pages changed (added, moved, deleted, undone). */
    var onPagesChanged: (() -> Unit)? = null

    private val surfacesChanged: () -> Unit = { view.post { refreshPages() } }

    init {
        doc.addSurfaceListener(surfacesChanged)
        input.materialize = { id -> NotebookShelf.materialize(pages, id) }
        refreshPages()
        view.restore(graph.reader.meta(NotebookShelf.placeKey(book.id))?.split(',')?.let { p ->
            val x = p.getOrNull(0)?.toDoubleOrNull(); val y = p.getOrNull(1)?.toDoubleOrNull(); val z = p.getOrNull(2)?.toFloatOrNull()
            if (x != null && y != null && z != null) Triple(x, y, z) else null
        })
    }

    fun refreshPages() {
        pages = NotebookShelf.pages(doc, book.id, binding, pages.waiting, System.currentTimeMillis(), Id::new)
        view.setPages(pages.all)
        onPagesChanged?.invoke()
    }

    val stored: List<Surface> get() = pages.stored

    fun undo(): Boolean = doc.undo().also { if (it) view.live.clearFresh() }
    fun redo(): Boolean = doc.redo().also { if (it) view.live.clearFresh() }

    /** "Page 3 of 12" for the page pill, or null for a continuous notebook. */
    fun pageText(): String? = if (!binding.paged) null else "Page ${view.currentPage + 1} of ${pages.all.size}"

    fun remember() {
        if (view.pxPerMm <= 0f) return
        val value = "${view.ox},${view.oy},${view.pxPerMm}"
        graph.saves.submit(PendingWrite("notebook position") { it.setMeta(NotebookShelf.placeKey(book.id), value) })
    }

    fun release() {
        remember()
        doc.removeSurfaceListener(surfacesChanged)
        view.release()
    }

    private companion object { const val HISTORY_DEPTH = 500 }
}
