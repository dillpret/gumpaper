package app.gumpaper.store

// Spec: SAVE-05, SAFE-03, SAFE-04, ANNO-11

import app.gumpaper.core.Id
import app.gumpaper.core.MmPoint
import app.gumpaper.core.MmRect
import app.gumpaper.core.MmSize
import app.gumpaper.core.StrokeCodec
import app.gumpaper.core.StrokePoints
import app.gumpaper.core.edit.Edit
import app.gumpaper.core.edit.EditCodec
import app.gumpaper.core.edit.History
import app.gumpaper.core.edit.Op
import app.gumpaper.core.ink.EraseSession
import app.gumpaper.core.model.Annotation
import app.gumpaper.core.model.Bag
import app.gumpaper.core.model.Book
import app.gumpaper.core.model.BookKind
import app.gumpaper.core.model.BrushStyle
import app.gumpaper.core.model.InkPortion
import app.gumpaper.core.model.Mark
import app.gumpaper.core.model.Surface
import app.gumpaper.core.model.SurfaceKind
import app.gumpaper.core.model.ToolType
import java.io.File
import java.nio.file.Files
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

class DocumentTest {
    private val dir: File = Files.createTempDirectory("gp-doc").toFile()
    private val t = 1_765_000_000_000L

    private class ManualScheduler : Scheduler {
        val queue = ArrayList<() -> Unit>()
        override fun schedule(delayMs: Long, task: () -> Unit) { queue += task }
        fun runAll() { while (queue.isNotEmpty()) queue.removeAt(0)() }
    }

    private class Setup(val writer: Store, val reader: Store, val sched: ManualScheduler, val doc: Document, val surface: Id, val style: Id)

    private fun setup(): Setup {
        val path = File(dir, "d.db").path
        val wdb = JdbcDb(path)
        Schema.migrator.migrate(wdb) { error("fresh") }
        val writer = Store(wdb)
        val bag = Bag(Id.new(), t).also(writer::insertBag)
        val book = Book(Id.new(), bag.id, BookKind.BIBLE, null, t).also(writer::insertBook)
        val scroll = Surface(Id.new(), book.id, SurfaceKind.BOUND_SCROLL, orderKey = "b", size = MmSize(150.0, 2000.0), createdAt = t, modifiedAt = t)
        writer.insertSurface(scroll)
        val style = writer.internStyle(BrushStyle(ToolType.PEN, 0xFF203040.toInt(), 0.5f), Id.new())
        val reader = Store(JdbcDb(path))
        val sched = ManualScheduler()
        val doc = Document(reader, SaveQueue(writer, sched), History(book.id, 100), clock = { t })
        return Setup(writer, reader, sched, doc, scroll.id, style)
    }

    private fun portion(mark: Id, surface: Id, x: Double, y: Double): InkPortion {
        val pts = StrokePoints(floatArrayOf(0f, 3f, 6f), floatArrayOf(0f, 1f, 0f), null, null)
        return InkPortion(Id.new(), mark, surface, MmPoint(x, y), pts.bounds().offset(x, y).outset(0.5), StrokeCodec.encode(pts))
    }

    private fun stroke(s: Setup, x: Double, y: Double): Pair<Edit, InkPortion> {
        val mark = Mark(Id.new(), Id.new(), s.style)
        val p = portion(mark.id, s.surface, x, y)
        return Edit(mark.action, s.doc.history.workspace, listOf(Op.AddMark(mark, listOf(p)))) to p
    }

    private val all = MmRect(0.0, 0.0, 150.0, 2000.0)

    @Test fun unsavedInkShowsAtOnceAndStaysAfterSaving() {
        val s = setup()
        val changed = ArrayList<MmRect>()
        s.doc.addListener { _, r -> changed += r }
        val (e, p) = stroke(s, 10.0, 10.0)
        s.doc.perform(e)
        assertEquals(listOf(p.id), s.doc.inkIn(s.surface, all).map { it.portion.id })
        assertEquals(0, s.reader.inkIn(s.surface, all).size, "not on disk yet")
        assertEquals(1, changed.size)
        s.sched.runAll()
        assertEquals(0, s.doc.unsavedPortions)
        assertEquals(listOf(p.id), s.doc.inkIn(s.surface, all).map { it.portion.id })
        assertEquals(s.style, s.doc.inkIn(s.surface, all).single().style)
    }

    @Test fun whetherAnythingIsWrittenAgreesWithTheInk() {
        val s = setup(); val other = Id.new()
        fun agrees(written: Boolean, whenItIs: String) {
            assertEquals(written, s.doc.inkIn(s.surface, all).isNotEmpty(), whenItIs)
            assertEquals(written, s.doc.hasInkOn(s.surface), whenItIs)
            assertEquals(false, s.doc.hasInkOn(other), "another page, $whenItIs")
        }
        agrees(false, "nothing written")
        val (e1, _) = stroke(s, 10.0, 10.0); val (e2, _) = stroke(s, 20.0, 10.0)
        s.doc.perform(e1); agrees(true, "written, not saved")
        s.sched.runAll(); agrees(true, "saved")
        s.doc.perform(e2); s.doc.undo(); agrees(true, "one of two taken back")
        s.doc.undo(); agrees(false, "all taken back, not saved")
        s.sched.runAll(); agrees(false, "all taken back and saved")
        s.doc.redo(); agrees(true, "written again")
    }

    @Test fun undoAndRedoBeforeAndAfterSaving() {
        val s = setup()
        val (e1, p1) = stroke(s, 10.0, 10.0)
        val (e2, p2) = stroke(s, 20.0, 10.0)
        s.doc.perform(e1); s.doc.perform(e2)
        assertTrue(s.doc.undo())
        assertEquals(listOf(p1.id), s.doc.inkIn(s.surface, all).map { it.portion.id }, "undo before any save")
        s.sched.runAll()
        assertEquals(listOf(p1.id), s.doc.inkIn(s.surface, all).map { it.portion.id })
        assertEquals(listOf(p1.id), s.reader.inkIn(s.surface, all).map { it.first.id })
        assertTrue(s.doc.redo())
        assertEquals(listOf(p1.id, p2.id), s.doc.inkIn(s.surface, all).map { it.portion.id })
        s.sched.runAll()
        assertEquals(listOf(p1.id, p2.id), s.reader.inkIn(s.surface, all).map { it.first.id })
        // The history survives a reload.
        val h = Edits.loadHistory(s.reader, s.doc.history.workspace, 100)
        assertTrue(h.canUndo)
    }

    @Test fun erasingReplacesPortionsAndKeepsTheirStyle() {
        val s = setup()
        val (e, p) = stroke(s, 10.0, 10.0)
        s.doc.perform(e); s.sched.runAll()
        val half = portion(p.mark, s.surface, 10.0, 10.0)
        s.doc.perform(Edit(Id.new(), s.doc.history.workspace, listOf(Op.ReplacePortions(listOf(p), listOf(half)))))
        val ink = s.doc.inkIn(s.surface, all)
        assertEquals(listOf(half.id), ink.map { it.portion.id })
        assertEquals(s.style, ink.single().style)
        s.sched.runAll()
        assertEquals(listOf(half.id), s.doc.inkIn(s.surface, all).map { it.portion.id })
    }

    @Test fun regionAndSurfaceFilterUnsavedInk() {
        val s = setup()
        s.doc.perform(stroke(s, 10.0, 10.0).first)
        s.doc.perform(stroke(s, 10.0, 900.0).first)
        assertEquals(1, s.doc.inkIn(s.surface, MmRect(0.0, 0.0, 150.0, 100.0)).size)
        assertEquals(0, s.doc.inkIn(Id.new(), all).size)
    }

    @Test fun rubbingOutShowsAtOnceAndIsKeptOrDropped() {
        val s = setup()
        val (e, p) = stroke(s, 10.0, 10.0)
        s.doc.perform(e); s.sched.runAll()
        val told = ArrayList<String>()
        s.doc.addListener(object : Document.Listener {
            override fun changed(surface: Id, region: MmRect) { told += "changed" }
            override fun rubbed(surface: Id, region: MmRect) { told += "rubbed ${region.minX}" }
            override fun rubbedOut(surface: Id, region: MmRect) { told += "kept" }
        })
        fun now() = s.doc.inkIn(s.surface, all).map { it.portion.id }
        fun change(removed: List<InkPortion>, dropped: List<InkPortion>, added: List<InkPortion>, x: Double) =
            s.doc.rub(EraseSession.Change(removed, dropped, added, mapOf(s.surface to MmRect(x, 0.0, x + 1, 1.0)))) { s.style }
        val piece = portion(p.mark, s.surface, 12.0, 10.0)
        change(listOf(p), emptyList(), listOf(piece), 1.0)
        assertEquals(listOf(piece.id), now())
        s.doc.dropRubbed()
        assertEquals(listOf(p.id), now(), "cancelled")
        val smaller = portion(p.mark, s.surface, 14.0, 10.0)
        change(listOf(p), emptyList(), listOf(piece), 2.0)
        change(emptyList(), listOf(piece), listOf(smaller), 3.0)
        assertEquals(listOf(smaller.id), now(), "a piece cut again")
        s.doc.keepRubbed(Edit(Id.new(), s.doc.history.workspace, listOf(Op.ReplacePortions(listOf(p), listOf(smaller)))))
        assertEquals(listOf(smaller.id), now())
        s.sched.runAll()
        assertEquals(listOf(smaller.id), now())
        assertEquals(listOf("rubbed 1.0", "changed", "rubbed 2.0", "rubbed 3.0", "kept", "kept"), told, "only what was touched is drawn again")
        s.doc.undo()
        assertEquals(listOf(p.id), now())
    }

    @Test fun creatingANoteWithItsFirstMarkIsOneUndoStep() {
        val s = setup()
        val book = s.reader.surfaces(s.reader.books(s.reader.bags().first().id).first().id).first().book
        val section = Surface(Id.new(), book, SurfaceKind.MARGIN_SECTION, parent = s.surface, orderKey = "", size = null, createdAt = t, modifiedAt = t)
        val note = Annotation(Id.new(), book, s.surface, section.id, null, 0xFFFFD000.toInt(), t)
        val action = Id.new()
        val mark = Mark(Id.new(), action, s.style, annotation = note.id)
        val edit = Edit(action, book, listOf(Op.AddAnnotation(note, section), Op.AddMark(mark, listOf(portion(mark.id, s.surface, 10.0, 10.0)))))
        val decoded = EditCodec.decode(EditCodec.encode(edit))
        assertEquals(note, (decoded.ops[0] as Op.AddAnnotation).note)
        assertEquals(section, (decoded.ops[0] as Op.AddAnnotation).section)

        var applied = 0
        s.doc.onApplied = { applied++ }
        s.doc.perform(edit)
        assertEquals(listOf(note), s.doc.annotations(s.surface), "shown before the save")
        s.sched.runAll()
        assertEquals(listOf(note), s.reader.annotations(s.surface))
        assertEquals(note.id, s.reader.mark(mark.id)?.annotation)

        s.doc.undo()
        assertTrue(s.doc.annotations(s.surface).isEmpty(), "undo hides the note at once")
        s.sched.runAll()
        assertTrue(s.reader.annotations(s.surface).isEmpty())
        assertEquals(null, s.reader.mark(mark.id))
        s.doc.redo(); s.sched.runAll()
        assertEquals(listOf(note), s.reader.annotations(s.surface))
        assertEquals(3, applied)

        // MARGIN-14: deleting moves the note to the wastebasket and unlinks its marks, in one undo step.
        assertEquals(listOf(mark.id), s.doc.marksOf(note.id))
        val delete = Edit(Id.new(), book, listOf(Op.TrashAnnotation(note.id, null, t + 5)) + s.doc.marksOf(note.id).map { Op.SetMarkAnnotation(it, note.id, null) })
        s.doc.perform(delete)
        assertEquals(t + 5, s.doc.annotations(s.surface).single().trashedAt, "shown as trashed before the save")
        assertTrue(s.doc.noteBounds(s.surface).isEmpty(), "its marks are plain marks now")
        s.sched.runAll()
        assertEquals(t + 5, s.reader.annotations(s.surface).single().trashedAt)
        assertEquals(null, s.reader.mark(mark.id)?.annotation)
        s.doc.undo(); s.sched.runAll()
        assertEquals(null, s.reader.annotations(s.surface).single().trashedAt)
        assertEquals(listOf(note.id), s.doc.noteBounds(s.surface).keys.toList())
    }
}
