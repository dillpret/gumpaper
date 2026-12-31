package app.gumpaper.app.study

import app.gumpaper.core.edit.Edit
import app.gumpaper.core.edit.Op

/** Undo and Redo, which show what they changed (WU-14, SAFE-07). */
internal class UndoReveal(table: StudyTable, private val reading: ReadingPlace, private val panel: MarginPanel, private val marginNotes: MarginKeeper, private val things: PaperThings, private val travel: Travel) : StudyPart(table) {
    fun undo(): Boolean = notebook?.let { n -> n.undo().also { refreshUndo(); if (it) { things.revealLoose(n.doc.lastStep); again(n.doc.lastStep) } } }
        ?: doc.undo().also { if (it) { afterStep(); things.revealLoose(doc.lastStep) } }
    fun redo(): Boolean = notebook?.let { n -> n.redo().also { refreshUndo(); if (it) again(n.doc.lastStep) } } ?: doc.redo().also { if (it) afterStep() }

    private fun afterStep() { page.live.clearFresh(); margin.clearFresh(); refreshUndo(); if (!again(doc.lastStep)) reveal(doc.lastStep) }

    /** A step that changed the book itself shows on every page (CREATE-12): once the press is over, all is drawn anew. */
    private fun again(step: Edit?): Boolean {
        if (step?.rebinds != true) return false
        screen.post { travel.openAgain() }
        return true
    }


    /**
     * SAFE-07: if a step changed something off screen, in another book or in a collapsed margin,
     * the view pans (and opens the margin) to show it: read-first, no focus, no history entry.
     */
    private fun reveal(edit: Edit?) {
        edit ?: return
        val portions = edit.ops.flatMap { op ->
            when (op) {
                is Op.AddMark -> op.portions
                is Op.RemoveMark -> op.portions
                is Op.ReplacePortions -> op.removed + op.added
                else -> emptyList()
            }
        }
        val noteIds = edit.ops.mapNotNull { op ->
            when (op) {
                is Op.AddAnnotation -> op.note.id
                is Op.RemoveAnnotation -> op.note.id
                is Op.TrashAnnotation -> op.note
                else -> null
            }
        }.toMutableSet()
        // Ink on a Bible scroll: this book or another one.
        val onScroll = portions.groupBy { p -> reading.scrolls.indexOfFirst { it.surface.id == p.surface } }.filterKeys { it >= 0 }
        val target = onScroll[reading.bookIndex]?.let { reading.bookIndex to it } ?: onScroll.entries.firstOrNull()?.let { it.key to it.value }
        if (target != null) {
            val (i, ps) = target
            val top = ps.minOf { it.bounds.minY }; val bottom = ps.maxOf { it.bounds.maxY }
            val viewH = page.height / page.pxPerMm
            if (i != reading.bookIndex) reading.goTo(i, top - viewH * 0.3)
            else if (bottom < page.oy || top > page.oy + viewH) page.jumpTo(top - viewH * 0.3)
        }
        // Ink in a margin section: open the margin and line the section up.
        margin.sections.filter { s -> portions.any { it.surface == s.note.section } }.forEach { noteIds += it.note.id }
        // A collapsed margin may hold no laid-out sections, so also ask the document (AC-36).
        reading.scroll?.let { sc -> doc.annotations(sc.surface.id).filter { n -> portions.any { it.surface == n.section } }.forEach { noteIds += it.id } }
        val note = noteIds.firstOrNull { id -> margin.sections.any { it.note.id == id } } ?: noteIds.firstOrNull() ?: return
        panel.open()
        screen.post {
            marginNotes.refreshMargin()
            val s = margin.sections.firstOrNull { it.note.id == note } ?: return@post
            val f = s.fragments.firstOrNull()
            if (f != null) {
                val viewH = page.height / page.pxPerMm
                if (f.top < page.oy || f.top > page.oy + viewH) page.jumpTo(f.top - viewH * 0.3)
            }
            marginNotes.alignMarginTo(note)
        }
    }
}
