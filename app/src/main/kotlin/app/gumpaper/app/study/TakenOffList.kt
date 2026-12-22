package app.gumpaper.app.study

import app.gumpaper.app.AppGraph
import app.gumpaper.app.bag.Kept
import app.gumpaper.app.bag.TakenOffPage
import app.gumpaper.app.bag.TakenOffThing
import app.gumpaper.app.keepsake.reference
import app.gumpaper.core.Id
import app.gumpaper.core.bag.BagInk
import app.gumpaper.core.model.BookKind
import app.gumpaper.core.model.ScriptureClip
import app.gumpaper.store.BibleImport
import app.gumpaper.store.BibleShelf
import app.gumpaper.store.NotebookShelf
import app.gumpaper.store.TakenOffPaper
import app.gumpaper.store.Workshop
import app.gumpaper.text.layout.BibleBinding
import app.gumpaper.text.layout.NotebookBinding

/** Everything in [bag]'s wastebasket that was taken off paper or off the bag, with its words (SAFE-16). Reads what is saved. */
class TakenOffList(private val graph: AppGraph, private val bag: Id, private val workshop: Workshop, private val flapArgb: Int) {
    fun all(): List<Kept> = (onPaper() + onBag() + NotebookShelf.binnedPages(graph.reader, bag).map(::TakenOffPage)).sortedByDescending { it.at }

    private fun onPaper(): List<TakenOffThing> {
        val db = graph.reader
        val bibles = HashMap<Id, BibleBinding>(); val notebooks = HashMap<Id, NotebookBinding>()
        val names by lazy { db.books(bag).firstNotNullOfOrNull { it.textSource }?.let { BibleImport.books(db, it).toMap() }.orEmpty() }
        return TakenOffPaper.list(db, bag).map { e ->
            val notebook = e.book.kind == BookKind.NOTEBOOK
            val argb = if (notebook) notebooks.getOrPut(e.book.id) { NotebookShelf.binding(db, e.book.id) ?: NotebookBinding() }.paperArgb
                else bibles.getOrPut(e.book.id) { BibleShelf.binding(db, e.book.id) ?: BibleBinding() }.let { if (e.inNote) it.marginPaperArgb else it.paperArgb }
            val c = e.thing as? ScriptureClip
            val title = if (c != null && c.pasted == null) "Clipping of " + c.reference(names[c.bookCode] ?: c.bookCode) else TakenOffThing.nameOf(e.thing.surface.kind)
            val where = when {
                notebook && e.homeless -> "from a deleted notebook page"
                notebook -> if (e.page > 0) "from page ${e.page} of a notebook" else "from a notebook"
                e.inNote -> (if (e.homeless) "from a deleted note" else "from a note") + (e.scroll?.let { " beside $it" } ?: "")
                else -> e.scroll?.let { "from a page of $it" } ?: "from a Bible"
            }
            TakenOffThing(e.thing, e.thing.trashedAt ?: 0L, title, where, argb,
                stays = if (!e.homeless) null else if (e.paperWaits) "Put its ${if (e.inNote) "note" else "page"} back first" else if (e.inNote) "Its note is gone, so it can't go back" else "Its page is gone, so it can't go back")
        }
    }

    private fun onBag(): List<TakenOffThing> {
        val db = graph.reader
        val books = db.books(bag).filter { it.trashedAt == null }
        val covers = HashMap<Id, Pair<String, Int>>()
        for (b in books) {
            val notebook = b.kind == BookKind.NOTEBOOK
            val argb = (if (notebook) NotebookShelf.binding(db, b.id)?.coverArgb else BibleShelf.binding(db, b.id)?.coverArgb) ?: OPAQUE
            val name = if (notebook) "a notebook" else "a Bible"
            covers[b.id] = "from the cover of $name" to argb; covers[BagInk.spineOf(b.id)] = "from the spine of $name" to argb
        }
        for (d in workshop.contents.liveDividers) covers[BagInk.faceOf(d.id)] = "from a divider" to d.argb
        return workshop.takenOff(books.map { it.id }).map { t ->
            val (where, argb) = covers[t.wearer] ?: ("from the bag's flap" to flapArgb)
            TakenOffThing(t.piece.item, t.at, TakenOffThing.nameOf(t.piece.item.surface.kind), where, argb or OPAQUE, onBag = t)
        }
    }

    private companion object { val OPAQUE = 0xFF000000.toInt() }
}
