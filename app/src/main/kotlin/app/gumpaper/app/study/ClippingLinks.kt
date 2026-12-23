package app.gumpaper.app.study

import android.widget.Toast
import app.gumpaper.app.Ui
import app.gumpaper.app.keepsake.reference
import app.gumpaper.core.Id
import app.gumpaper.core.model.BookKind
import app.gumpaper.core.model.ScriptureClip
import app.gumpaper.core.nav.back
import app.gumpaper.core.notes.NoteFocus
import app.gumpaper.store.BibleShelf
import app.gumpaper.store.NotebookShelf

/**
 * The links between clippings and the passages they were cut from (CLIP-08, CLIP-11, LABEL-04),
 * followed either way.
 */
internal class ClippingLinks(study: StudyScreen) : StudyPart(study) {
    /**
     * XREF-07: where a clipping's cross references come from: its own Bible, or the default one
     * (named in the slip) while its own is in the wastebasket or thrown away.
     */
    fun xrefBible(c: ScriptureClip): Pair<Id, String?> {
        val own = graph.reader.books(bible.bag).firstOrNull { it.id == c.sourceBook }
        if (own != null && own.trashedAt == null) return c.sourceBook to null
        val d = BibleShelf.defaultBible(graph.reader, bible.bag) ?: return c.sourceBook to null
        val n = BibleShelf.bibles(graph.reader, bible.bag).indexOfFirst { it.id == d.id } + 1
        return d.id to "From your default Bible (Bible $n)"
    }

    /** Opens a clipping's passage in its Bible (from the notebook: Back returns to the notebook's Bible view). */
    fun showPassage(c: ScriptureClip) {
        // CLIP-11: the link pauses while its Bible is in the wastebasket and ends when it is thrown away.
        val own = graph.reader.books(bible.bag).firstOrNull { it.id == c.sourceBook }
        if (own == null || own.trashedAt != null) {
            val why = if (own == null) "The Bible this clipping was cut from was thrown away. The clipping keeps its words and reference."
                else "The Bible this clipping was cut from is in the wastebasket. Put it back to follow the link again."
            Toast.makeText(context, why, Toast.LENGTH_LONG).show()
            return
        }
        if (c.sourceBook != bible.id) {
            // That Bible opens at the passage; Back returns to the clipping (NAV-11).
            study.recordHop(link = true)
            study.inHand.settleHeld()
            study.onOpenBibleThen?.invoke(own) { it.links.landOnPassage(c) }
            return
        }
        if (scrollOf(c.bookCode, c.fromChapter) >= 0) { study.recordHop(link = true); landOnPassage(c) }
    }

    private fun scrollOf(code: String, ch: Int) = study.scrolls.indexOfFirst { it.bookId == code && (it.chapter == null || it.chapter == ch) }

    /** Shows the passage [c] was cut from in this Bible. Where it was left from is already in the history. */
    fun landOnPassage(c: ScriptureClip) {
        landOnVerse(c.bookCode, c.fromChapter, c.fromVerse)
    }

    /** Shows [code] [ch]:[v] just below the top controls, closing a notebook lying over the Bible. False when this Bible has no such page. */
    fun landOnVerse(code: String, ch: Int, v: Int): Boolean {
        val i = scrollOf(code, ch)
        if (i < 0) return false
        val l = study.layoutOf(i)
        study.closeNotebook()
        val k = page.pxPerMm
        val above = if (k > 0f) maxOf(8.0, page.chromeTopPx / k + 3.0) else 8.0
        val y = (l.verses.firstOrNull { it.chapter == ch && it.verse == v }?.top ?: l.chapterTop(ch) ?: 0.0) - above
        if (i != study.bookIndex) { study.notes.clear(NoteFocus.Reason.BOOK_CHANGED); study.openBook(i, y) } else page.jumpTo(y)
        return true
    }


    /**
     * Every live clipping cut from this Bible gets a small scrap beside its first verse on the
     * scroll on screen, tinted with the cover of the notebook it lies in (accent when it lies in
     * this Bible). Clippings in a notebook that is in the wastebasket show none (CLIP-09).
     */
    fun refreshBacklinks() {
        val l = page.layout ?: run { page.backlinks = emptyList(); return }
        val s = study.scrolls.getOrNull(study.bookIndex) ?: return
        val clips = doc.clipsFrom(bible.id).filter { it.bookCode == s.bookId && (s.chapter == null || s.chapter == it.fromChapter) }
        if (clips.isEmpty()) { page.backlinks = emptyList(); return }
        val books = graph.reader.books(bible.bag).associateBy { it.id }
        val covers = HashMap<Id, Int>()
        page.backlinks = clips.mapNotNull { c ->
            val home = books[c.book] ?: return@mapNotNull null
            if (home.trashedAt != null) return@mapNotNull null
            val y = l.verses.firstOrNull { it.chapter == c.fromChapter && it.verse == c.fromVerse }?.top ?: return@mapNotNull null
            val argb = if (home.kind == BookKind.NOTEBOOK)
                covers.getOrPut(home.id) { NotebookShelf.binding(graph.reader, home.id)?.coverArgb ?: Ui.ACCENT }
            else Ui.ACCENT
            StudyView.Backlink(c.id, y, argb)
        }.sortedBy { it.yMm }
    }

    /** CLIP-08: a backlink leads to its clipping, wherever it lies; Back returns here in one press (NAV-11). */
    fun goToClip(id: Id) {
        val c = doc.clip(id) ?: graph.reader.clipById(id) ?: return
        if (c.book == bible.id) {
            // On this Bible's page or in one of its notes' margin sections.
            if (c.parent == page.surface) { study.recordHop(link = true); page.glideTo(c.yMm, page.height / 3f); return }
            var note = page.surface?.let { sc -> doc.annotations(sc) }?.firstOrNull { it.section == c.parent }
            if (note == null) {
                // It lies in another of this Bible's books.
                note = graph.reader.annotationOf(c.parent)
                val at = study.scrolls.indexOfFirst { it.surface.id == (note?.scroll ?: c.parent) }
                if (at < 0) return
                study.recordHop(link = true)
                study.notes.clear(NoteFocus.Reason.BOOK_CHANGED)
                val top = note?.let { graph.reader.noteTop(it.id, it.scroll) } ?: c.yMm
                study.openBook(at, top - page.height / 3.0 / page.pxPerMm)
            } else study.recordHop(link = true)
            // The note is shown, not taken up: arriving by a link never moves the focus (ANNO-17).
            if (note != null) { study.openMargin(); study.marginNotes.showInMargin(note.id, c.yMm) }
            return
        }
        val book = NotebookShelf.notebooks(graph.reader, bible.bag).firstOrNull { it.id == c.book } ?: return
        study.recordHop(link = true); study.openNotebook(book, record = false)
        val n = notebook ?: return
        n.view.post {
            val i = n.view.indexOf(c.parent)
            if (i >= 0) {
                val centre = c.placement.toView(c.widthMm / 2, c.heightMm / 2)
                n.view.showPage(i, animate = false, atMm = centre.x to centre.y)
                n.view.glow(c.id)
            }
        }
    }
}
