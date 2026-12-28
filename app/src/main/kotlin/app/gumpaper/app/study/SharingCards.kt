package app.gumpaper.app.study

import app.gumpaper.app.bible.BibleSheets
import app.gumpaper.app.bible.MarginView
import app.gumpaper.app.clip.reference
import app.gumpaper.app.export.ExportCard
import app.gumpaper.app.export.Exporter
import app.gumpaper.app.notebook.NotebookSheets
import app.gumpaper.app.surface.LyingLayer
import app.gumpaper.core.Id
import app.gumpaper.core.export.ExportPlan
import app.gumpaper.core.model.PlacedObject
import app.gumpaper.text.layout.Clipping
import java.util.concurrent.FutureTask

/**
 * Sharing as PDF or PNG (WU-30, EXPORT-01): the share card for a notebook, a Bible book or one
 * note.
 */
internal class SharingCards(table: StudyTable, private val reading: ReadingPlace, private val picker: PickerCard, private val closePages: () -> Unit) : StudyPart(table) {

    /** The share card, when open. */
    var exportCard: ExportCard? = null
        private set

    private fun showExport(card: ExportCard) {
        closeExport()
        exportCard = card
        table.layOver(card, 44f)
    }

    fun closeExport(): Boolean {
        val c = exportCard ?: return false
        screen.removeView(c); exportCard = null
        return true
    }

    /** How many things on [paper] show a picture. */
    private fun photosOn(layer: LyingLayer, paper: Id) = layer.on(paper).count { (it as? PlacedObject)?.look?.picture != null }

    /**
     * The share card for the open notebook: pages of a paged notebook, starting from [pageIndex]
     * (or the page on screen), or the whole canvas of a continuous one.
     */
    fun openNotebookExport(pageIndex: Int? = null) {
        val n = notebook ?: return
        closePages()
        val stored = n.stored.size
        val current = ((pageIndex ?: n.view.currentPage) + 1).coerceIn(1, stored.coerceAtLeast(1))
        val paged = n.binding.paged
        fun photosIn(range: IntRange) = n.stored.filterIndexed { i, _ -> !paged || i + 1 in range }.sumOf { s -> photosOn(n.view.layer, s.id) }
        showExport(ExportCard(context, if (paged) "Share pages" else "Share this notebook", if (paged) stored else 0, current,
            export = { range, format, _, quality ->
                val sheets = if (paged) NotebookSheets.pages(n, range) else NotebookSheets.canvas(n)
                val words = if (paged) ExportPlan.rangeWords(range, stored) else "canvas"
                Exporter.write(context, graph.meshes, sheets, format, listOf("notebook"), words, quality = quality, photos = photosIn(range))
            },
            onClose = { closeExport() }, hasPhotos = { r, _ -> photosIn(r) > 0 }))
    }

    /**
     * The share card for the Bible book on screen (EXPORT-04): its chapters as bound, with their
     * marks, and optionally their margin notes beside them. A chapter-per-page binding shares the
     * chapter on screen.
     */
    fun openBibleExport() {
        picker.close()
        val layout = page.layout ?: return
        val s = reading.scroll ?: return
        val anchors = layout.chapters
        val count = anchors.size.coerceAtLeast(1)
        val currentChapter = reading.currentChapter()
        val current = (anchors.indexOfFirst { it.chapter == currentChapter } + 1).coerceIn(1, count)
        // Counted for the whole book on screen: near enough to share out the memory photos take.
        fun photosIn(notes: Boolean) = photosOn(page.layer, s.surface.id) + if (notes) margin.sections.sumOf { photosOn(margin.layer, it.note.section) } else 0
        showExport(ExportCard(context, "Share ${s.name}", if (count > 1) count else 0, current,
            export = { range, format, notes, quality ->
                val sheets = FutureTask { BibleSheets.chapters(page, margin, range, notes) }.also { screen.post(it) }.get()
                val first = anchors.getOrNull(range.first - 1)?.chapter ?: s.chapter
                val last = anchors.getOrNull(range.last - 1)?.chapter ?: s.chapter
                val words = when {
                    first == null -> s.name
                    first == last -> "${s.name} $first"
                    else -> "${s.name} $first-$last"
                }
                Exporter.write(context, graph.meshes, sheets, format, listOf(words), if (notes) "with notes" else "", quality = quality, photos = photosIn(notes))
            },
            onClose = { closeExport() }, unit = "chapter", option = "With margin notes", hasPhotos = { _, notes -> photosIn(notes) > 0 }))
    }

    /** The share card for one note (EXPORT-01): its margin section as it looks. */
    fun openNoteExport(sec: MarginView.Section) {
        val sheet = margin.exportSheet(sec) ?: return
        val photos = photosOn(margin.layer, sec.note.section)
        val where = sec.fragments.firstOrNull()?.let { f -> page.layout?.let { l -> Clipping.reference(l, f, margin.bookName) } } ?: margin.bookName
        showExport(ExportCard(context, "Share note", 0, 1,
            export = { _, format, _, quality -> Exporter.write(context, graph.meshes, listOf(sheet), format, listOf("note"), where, quality = quality, photos = photos) },
            onClose = { closeExport() }, hasPhotos = { _, _ -> photos > 0 }))
    }
}
