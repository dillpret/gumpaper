package app.gumpaper.app.study

import android.util.Log
import app.gumpaper.app.bag.KeepsakeArt
import app.gumpaper.app.keepsake.CollectionView
import app.gumpaper.core.Id
import app.gumpaper.core.model.BookKind
import app.gumpaper.core.model.Place
import app.gumpaper.core.nav.NavLocation
import app.gumpaper.core.nav.back
import app.gumpaper.core.notes.NoteFocus
import app.gumpaper.store.KeepsakeUses
import app.gumpaper.text.layout.VerseHit

/**
 * Keepsake collections over the study screen (Section 11, WU-28): opening one, going to a use and
 * back, and the prints peeking from each pocket.
 */
internal class KeepsakeCollections(study: StudyScreen) : StudyPart(study) {

    /** The open collection, over everything else. */
    var collection: CollectionView? = null
        private set
    /** It was reopened by Back: the place it was first opened from is already in the history. */
    private var collectionReturned = false
    /** How many places each Keepsake was used, up to the few its pocket shows (TAG-05). */
    val prints = HashMap<Id, Int>()

    fun keepsake(id: String) = bagTools.contents.items.firstOrNull { it.stationery.keepsake?.toString() == id && it.stationery.trashedAt == null }

    /** Empties a Keepsake's clipping pocket over the screen (TAG-05, TAG-11), at [from] when Back returns to it. */
    fun openCollection(keepsake: Id, from: CollectionView.Place? = null) {
        val item = keepsake(keepsake.toString()) ?: return
        closeCollection(); collectionReturned = from != null
        val v = CollectionView(context, graph, item.stationery, bagTools.contents.container(keepsake)?.container?.argb ?: KeepsakeArt.paperFor(item.stationery.style?.let { graph.reader.look(it) }),
            study.bag.bookCovers(), from, onOpen = { openUse(it) }, onClose = { closeCollection() })
        collection = v
        study.layOver(v, 42f)
        v.requestApplyInsets()
    }

    fun closeCollection(): Boolean {
        val v = collection ?: return false
        v.release(); study.removeView(v); collection = null
        return true
    }

    /** TAG-12: goes to where the Keepsake was used; Back returns to the collection as it was (AC-27). */
    private fun openUse(r: KeepsakeUses.Result) {
        val v = collection ?: return
        if (!collectionReturned) study.recordHop()
        val at = v.place
        study.nav.push(NavLocation("${v.keepsake}$COLLECTION${at.book ?: ""}/${at.scroll ?: ""}", at.rows, 0f, 0.0, link = true)); study.saveNav()
        closeCollection(); study.bag.closeBag(); study.bag.closeWorkshop(); study.contentsReturn = false
        // TAG-14: a cover opens its book where it was left.
        if (r.book.kind == BookKind.NOTEBOOK) { study.openNotebook(r.book, record = false); if (r.paper != null) showUseOnPage(r) }
        else if (r.book.id != bible.id) { study.inHand.settleHeld(); if (r.paper == null) study.onOpenBible?.invoke(r.book) else study.onOpenBibleThen?.invoke(r.book) { it.collections.showUseOnScroll(r) } }
        else if (r.paper == null) study.closeNotebook()
        else showUseOnScroll(r)
    }

    private fun showUseOnPage(r: KeepsakeUses.Result) {
        val n = notebook ?: return
        n.view.post {
            val i = n.view.indexOf(r.paper!!.id)
            if (i < 0) return@post
            n.view.showPage(i, animate = false, atMm = (r.box.minX + r.box.maxX) / 2 to (r.box.minY + r.box.maxY) / 2)
            (r.clip?.id ?: r.uses.singleOrNull()?.id)?.let { n.view.glow(it) }
        }
    }

    private fun showUseOnScroll(r: KeepsakeUses.Result) {
        val i = study.scrolls.indexOfFirst { it.key == r.scroll?.key }
        if (i < 0) return
        study.closeNotebook()
        if (i != study.bookIndex) study.notes.clear(NoteFocus.Reason.BOOK_CHANGED)
        val note = r.note
        val top = if (note == null) r.box.minY else r.noteY
        // A third of the way down, with what comes before it still in view.
        val y = top - page.height / 3.0 / page.pxPerMm
        if (i != study.bookIndex) study.openBook(i, y) else page.jumpTo(y)
        if (note == null) { lightUses(r); return }
        study.openMargin() // shown, not taken up (ANNO-17)
        // The margin lays its notes out for the scroll first.
        study.marginNotes.showInMargin(note, r.box.minY)
    }

    /** Lamplight falls on the uses for a moment, so the eye finds them. */
    private fun lightUses(r: KeepsakeUses.Result) =
        study.xrefs.glow(r.uses.map { VerseHit.Box(it.box.minX, it.box.minY - 0.6, it.box.maxX, it.box.maxY + 0.6) })

    /** Back to a collection it left by one of its clippings: the same part of it, as far down. */
    fun returnToCollection(to: NavLocation) {
        val k = keepsake(to.book.substringBefore(':'))?.stationery?.keepsake ?: error("the Keepsake is gone")
        val (book, scroll) = to.book.substringAfter(COLLECTION).split('/').let { it[0] to it.getOrElse(1) { "" } }
        openCollection(k, CollectionView.Place(book.takeIf { it.isNotEmpty() }?.let(Id::parse), scroll.ifEmpty { null }, to.yMm))
    }

    /** NAV-08: a deleted Keepsake's collection leaves the history for good. */
    fun forgetCollections() {
        val was = study.nav.size
        study.nav.removeIf { it.book.contains(COLLECTION) && keepsake(it.book.substringBefore(':')) == null }
        if (study.nav.size != was) study.saveNav()
    }

    /** Counts what peeks out of each clipping pocket, from what is on the pages now. */
    fun countPrints() {
        val all = bagTools.contents.items.mapNotNull { it.stationery.keepsake }
        if (all.isEmpty()) return
        graph.saveHandler.post {
            graph.saves.flush()
            val found = runCatching { all.associateWith { KeepsakeUses.count(graph.reader, bible.bag, it, KeepsakeArt.PEEKING) } }.onFailure { Log.w("GumPaper", "the pockets were not counted", it) }.getOrNull() ?: return@post
            study.post { if (found != prints) { prints.clear(); prints.putAll(found); satchel.invalidate(); study.bag.openBagView?.invalidate(); study.bag.workshop?.refreshPrints() } }
        }
    }

    private val countLater = Runnable { countPrints() }
    /** Writing with a Keepsake whose pocket is not full yet: its first prints appear as they are made. */
    fun peekPrints() {
        val k = input.pen?.keepsake ?: return
        if ((prints[k] ?: 0) < KeepsakeArt.PEEKING) { study.removeCallbacks(countLater); study.postDelayed(countLater, PEEK_MS) }
    }

    companion object {
        /** Between a Keepsake's id and what of its collection was shown, in a history place. */
        const val COLLECTION = ":collection/"
        const val PEEK_MS = 500L
    }
}
