package app.gumpaper.store

import app.gumpaper.core.Id
import app.gumpaper.core.edit.Edit
import app.gumpaper.core.edit.Op
import app.gumpaper.core.model.Book
import app.gumpaper.core.model.BookKind
import app.gumpaper.core.model.Placed
import app.gumpaper.core.model.PlacedObject
import app.gumpaper.core.model.ScriptureClip
import app.gumpaper.core.model.Surface
import app.gumpaper.core.model.SurfaceKind
import app.gumpaper.text.DivisionPath

/**
 * The wastebasket's view of clippings, photos and other things taken off a notebook page, a Bible
 * or a note (SAFE-08, SAFE-16). They never left the store: [Placed.trashedAt] says they are gone,
 * so undoing the deletion takes them out of here by itself.
 *
 * Reads only what is saved: call after the save queue has flushed.
 */
object TakenOffPaper {
    /** [thing] with where it lay. */
    class Entry(
        val thing: Placed, val book: Book,
        /** Its page's number in a paged notebook, or 0. */
        val page: Int,
        /** The Bible book it lay on or beside, or null. */
        val scroll: String?,
        /** It lay in a note in the magic margin. */
        val inNote: Boolean,
        /** Its page or note is gone, so it can't be put back (SAFE-16). */
        val homeless: Boolean,
        /** What it lay on is in the wastebasket too: once that is put back, this can be. */
        val paperWaits: Boolean = false,
    )

    fun list(store: Store, bag: Id): List<Entry> {
        val things = store.trashedThings(bag)
        if (things.isEmpty()) return emptyList()
        val books = store.books(bag).associateBy { it.id }
        val binned = store.trashedPageIds()
        val pages = HashMap<Id, List<Id>>(); val names = HashMap<Id, Map<String, String>>()
        fun nameOf(book: Book, s: Surface?): String? {
            val code = s?.division?.let { DivisionPath.decode(it).parts[0] } ?: return null
            return book.textSource?.let { src -> names.getOrPut(src) { BibleImport.books(store, src).toMap() }[code] } ?: code
        }
        return things.map { t ->
            val book = books.getValue(t.book); val on = store.surfaceById(t.parent)?.takeIf { it.id !in binned }
            if (book.kind == BookKind.NOTEBOOK) {
                val paged = NotebookShelf.binding(store, book.id)?.paged == true
                val at = if (!paged || on == null) 0 else pages.getOrPut(book.id) { store.surfaces(book.id).filter { it.kind == SurfaceKind.PAGE }.map { it.id } }.indexOf(on.id) + 1
                return@map Entry(t, book, at, null, inNote = false, homeless = on == null, paperWaits = t.parent in binned)
            }
            val note = if (on?.kind == SurfaceKind.MARGIN_SECTION) store.annotationOf(on.id) else null
            val inNote = on == null || on.kind == SurfaceKind.MARGIN_SECTION
            Entry(t, book, 0, nameOf(book, if (inNote) note?.let { store.surfaceById(it.scroll) } else on), inNote, homeless = inNote && (note == null || note.trashedAt != null), paperWaits = note?.trashedAt != null)
        }
    }

    /** Puts [t] back where it lay, its ink with it: one undoable step in its book. */
    fun putBack(t: Placed): Edit = Edit(Id.new(), t.book, listOf(when (t) {
        is ScriptureClip -> Op.SetClipping(t, t.copy(trashedAt = null))
        is PlacedObject -> Op.SetObject(t, t.copy(trashedAt = null))
        else -> error("nothing else is laid on paper")
    }))
}
