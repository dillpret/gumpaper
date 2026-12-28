package app.gumpaper.app.study

import android.util.Log
import app.gumpaper.app.bag.KeepsakeArt
import app.gumpaper.app.keepsake.CollectionView
import app.gumpaper.core.Id
import app.gumpaper.core.model.BookKind
import app.gumpaper.core.model.Place
import app.gumpaper.core.nav.NavLocation
import app.gumpaper.store.KeepsakeUses
import app.gumpaper.text.layout.VerseHit

/**
 * Keepsake collections over the study screen (Section 11, WU-28): opening one, going to a use and
 * back, and the prints peeking from each pocket.
 */
internal class KeepsakeCollections(table: StudyTable, private val reading: ReadingPlace, private val panel: MarginPanel, private val marginNotes: MarginKeeper, private val xrefs: CrossRefSlips, private val journey: Journey, private val covers: BookCovers, private val held: Held, private val travel: Travel, private val around: Around) : StudyPart(table) {
    interface Around {
        /** A use was picked: the bag and the workshop go before it is shown. */
        fun putBagAway()
        /** Other counts peek from the pockets now. */
        fun printsChanged()
    }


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
        val v = CollectionView(context, graph, table.art, item.stationery, bagTools.contents.container(keepsake)?.container?.argb ?: KeepsakeArt.paperFor(item.stationery.style?.let { graph.reader.look(it) }),
            covers.all(), from, onOpen = { openUse(it) }, onClose = { closeCollection() })
        collection = v
        table.layOver(v, 42f)
        v.requestApplyInsets()
    }

    fun closeCollection(): Boolean {
        val v = collection ?: return false
        v.release(); screen.removeView(v); collection = null
        return true
    }

    /** TAG-12: goes to where the Keepsake was used; Back returns to the collection as it was (AC-27). */
    private fun openUse(r: KeepsakeUses.Result) {
        val v = collection ?: return
        if (!collectionReturned) travel.recordHop()
        val at = v.place
        journey.nav.push(NavLocation("${v.keepsake}${Journey.COLLECTION}${at.book ?: ""}/${at.scroll ?: ""}", at.rows, 0f, 0.0, link = true)); journey.save()
        closeCollection(); around.putBagAway()
        // TAG-14: a cover opens its book where it was left.
        if (r.book.kind == BookKind.NOTEBOOK) { travel.openNotebook(r.book, record = false); if (r.paper != null) showUseOnPage(r) }
        else if (r.book.id != bible.id) { held.settle(); if (r.paper == null) travel.openBible(r.book) else travel.openBible(r.book) { it.atUse(r) } }
        else if (r.paper == null) travel.closeNotebook()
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

    fun showUseOnScroll(r: KeepsakeUses.Result) {
        val i = reading.scrolls.indexOfFirst { it.key == r.scroll?.key }
        if (i < 0) return
        travel.closeNotebook()
        val note = r.note
        val top = if (note == null) r.box.minY else r.noteY
        // A third of the way down, with what comes before it still in view.
        val y = top - page.height / 3.0 / page.pxPerMm
        reading.goTo(i, y)
        if (note == null) { lightUses(r); return }
        panel.open() // shown, not taken up (ANNO-17)
        // The margin lays its notes out for the scroll first.
        marginNotes.showInMargin(note, r.box.minY)
    }

    /** Lamplight falls on the uses for a moment, so the eye finds them. */
    private fun lightUses(r: KeepsakeUses.Result) =
        xrefs.glow(r.uses.map { VerseHit.Box(it.box.minX, it.box.minY - 0.6, it.box.maxX, it.box.maxY + 0.6) })

    /** Back to a collection it left by one of its clippings: the same part of it, as far down. */
    fun returnToCollection(to: NavLocation) {
        val k = keepsake(to.book.substringBefore(':'))?.stationery?.keepsake ?: error("the Keepsake is gone")
        val (book, scroll) = to.book.substringAfter(Journey.COLLECTION).split('/').let { it[0] to it.getOrElse(1) { "" } }
        openCollection(k, CollectionView.Place(book.takeIf { it.isNotEmpty() }?.let(Id::parse), scroll.ifEmpty { null }, to.yMm))
    }

    /** NAV-08: a deleted Keepsake's collection leaves the history for good. */
    fun forgetCollections() {
        val was = journey.nav.size
        journey.nav.removeIf { it.book.contains(Journey.COLLECTION) && keepsake(it.book.substringBefore(':')) == null }
        if (journey.nav.size != was) journey.save()
    }

    /** Counts what peeks out of each clipping pocket, from what is on the pages now. */
    fun countPrints() {
        val all = bagTools.contents.items.mapNotNull { it.stationery.keepsake }
        if (all.isEmpty()) return
        graph.saveHandler.post {
            graph.saves.flush()
            val found = runCatching { all.associateWith { KeepsakeUses.count(graph.reader, bible.bag, it, KeepsakeArt.PEEKING) } }.onFailure { Log.w("GumPaper", "the pockets were not counted", it) }.getOrNull() ?: return@post
            screen.post { if (found != prints) { prints.clear(); prints.putAll(found); satchel.invalidate(); around.printsChanged() } }
        }
    }

    private val countLater = Runnable { countPrints() }
    /** Writing with a Keepsake whose pocket is not full yet: its first prints appear as they are made. */
    fun peekPrints() {
        val k = input.pen?.keepsake ?: return
        if ((prints[k] ?: 0) < KeepsakeArt.PEEKING) { screen.removeCallbacks(countLater); screen.postDelayed(countLater, PEEK_MS) }
    }

    private companion object {
        const val PEEK_MS = 500L
    }
}
