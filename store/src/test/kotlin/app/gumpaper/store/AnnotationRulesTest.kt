package app.gumpaper.store

// Spec: ANNO-09, ANNO-01, ANNO-03, ANNO-04, ANNO-06, ANNO-08, ANNO-12, SAFE-01, SAFE-02, AC-06

import app.gumpaper.core.Id
import app.gumpaper.core.MmPoint
import app.gumpaper.core.MmRect
import app.gumpaper.core.MmSize
import app.gumpaper.core.StrokeCodec
import app.gumpaper.core.StrokePoints
import app.gumpaper.core.edit.Edit
import app.gumpaper.core.edit.History
import app.gumpaper.core.edit.Op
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
import app.gumpaper.core.notes.NoteFocus
import java.io.File
import java.nio.file.Files
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertTrue

/** The note rules of Section 6 at the document layer: how marks, notes and undo relate. */
class AnnotationRulesTest {
    private val dir: File = Files.createTempDirectory("gp-anno").toFile()
    private val t = 1_765_000_000_000L

    private class Now : Scheduler {
        override fun schedule(delayMs: Long, task: () -> Unit) = task()
    }

    private inner class Setup {
        val writer: Store
        val reader: Store
        val doc: Document
        val book: Book
        val scroll: Surface
        val style: Id
        init {
            val path = File(dir, "a${Id.new()}.db").path
            val wdb = JdbcDb(path)
            Schema.migrator.migrate(wdb) { error("fresh") }
            writer = Store(wdb)
            val bag = Bag(Id.new(), t).also(writer::insertBag)
            book = Book(Id.new(), bag.id, BookKind.BIBLE, null, t).also(writer::insertBook)
            scroll = Surface(Id.new(), book.id, SurfaceKind.BOUND_SCROLL, orderKey = "b", size = MmSize(150.0, 2000.0), createdAt = t, modifiedAt = t)
            writer.insertSurface(scroll)
            style = writer.internStyle(BrushStyle(ToolType.PEN, 0xFF203040.toInt(), 0.5f), Id.new())
            reader = Store(JdbcDb(path))
            doc = Document(reader, SaveQueue(writer, Now()), History(book.id, 100), clock = { t })
        }
        val focus = NoteFocus().also { f -> doc.onApplied = { f.applied(it) } }

        fun portion(mark: Id, surface: Id, x: Double, y: Double): InkPortion {
            val pts = StrokePoints(floatArrayOf(0f, 3f, 6f), floatArrayOf(0f, 1f, 0f), null, null)
            return InkPortion(Id.new(), mark, surface, MmPoint(x, y), pts.bounds().offset(x, y).outset(0.5), StrokeCodec.encode(pts))
        }

        /** What the study input does with a finished Bible stroke (StudyInput.onStrokesFinished). */
        fun mark(x: Double, y: Double, surface: Id = scroll.id): Mark {
            val action = Id.new()
            val target = focus.targetForNewMark()
            val newNote = if (target == NoteFocus.Target.CreateNote) {
                val section = Surface(Id.new(), book.id, SurfaceKind.MARGIN_SECTION, parent = scroll.id, orderKey = "", size = null, createdAt = t, modifiedAt = t)
                Annotation(Id.new(), book.id, scroll.id, section.id, null, 0xFFFFD000.toInt(), t) to section
            } else null
            val note = newNote?.first?.id ?: (target as? NoteFocus.Target.Join)?.note
            val mark = Mark(Id.new(), action, style, annotation = note)
            doc.perform(Edit(action, book.id, listOfNotNull(newNote?.let { Op.AddAnnotation(it.first, it.second) }, Op.AddMark(mark, listOf(portion(mark.id, surface, x, y))))))
            return mark
        }

        fun portionsOf(mark: Id) = doc.inkIn(scroll.id, all).map { it.portion }.filter { it.mark == mark }
    }

    private val all = MmRect(0.0, 0.0, 150.0, 2000.0)

    @Test fun plainMarksNeedNoNote() {
        val s = Setup()
        val m = s.mark(10.0, 10.0)
        assertEquals(null, m.annotation)
        assertTrue(s.doc.annotations(s.scroll.id).isEmpty(), "ANNO-01: an ordinary mark makes no note")
    }

    @Test fun notesShareALineAndOneNoteHasManyMarks() {
        val s = Setup()
        s.focus.newNotePressed()
        val a1 = s.mark(10.0, 100.0)
        val noteA = s.focus.focused!!
        val a2 = s.mark(40.0, 100.0)
        s.focus.newNotePressed()
        val b1 = s.mark(12.0, 100.5)
        val noteB = s.focus.focused!!
        assertTrue(noteA != noteB)
        assertEquals(setOf(a1.id, a2.id), s.doc.marksOf(noteA).toSet(), "ANNO-04: one note, many marks")
        assertEquals(listOf(b1.id), s.doc.marksOf(noteB), "ANNO-03: a second note on the same line")
        val bounds = s.doc.noteBounds(s.scroll.id)
        assertTrue(bounds.getValue(noteA).any { a -> bounds.getValue(noteB).any { it.intersects(a) } }, "notes may overlap")
        // Each mark belongs to at most one note: no mark is listed under both.
        assertTrue(s.doc.marksOf(noteA).intersect(s.doc.marksOf(noteB).toSet()).isEmpty())
    }

    @Test fun focusedMarksJoinWhereverTheyAre() {
        val s = Setup()
        s.focus.newNotePressed()
        s.mark(10.0, 10.0)
        val note = s.focus.focused!!
        val far = s.mark(120.0, 1900.0)
        assertEquals(note, far.annotation, "ANNO-06: no proximity heuristic")
        assertEquals(2, s.doc.marksOf(note).size)
    }

    @Test fun erasingEveryMarkKeepsTheNote() {
        val s = Setup()
        s.focus.newNotePressed()
        val m1 = s.mark(10.0, 10.0)
        val note = s.focus.focused!!
        val m2 = s.mark(30.0, 10.0)
        // The eraser removes whole portions as one edit.
        val gone = s.portionsOf(m1.id) + s.portionsOf(m2.id)
        assertEquals(2, gone.size)
        s.doc.perform(Edit(Id.new(), s.book.id, listOf(Op.ReplacePortions(gone, emptyList()))))
        assertTrue(s.doc.inkIn(s.scroll.id, all).isEmpty())
        assertEquals(listOf(note), s.doc.annotations(s.scroll.id).map { it.id }, "ANNO-08, ANNO-12, AC-06: the note and its section stay")
        assertEquals(note, s.focus.focused, "erasing does not unfocus it either")
        assertEquals(listOf(note), s.reader.annotations(s.scroll.id).map { it.id }, "and it is saved that way")
    }

    @Test fun undoFollowsChronologyAcrossBibleAndMargin() {
        val s = Setup()
        s.focus.newNotePressed()
        val bibleMark = s.mark(10.0, 10.0)
        val section = s.doc.annotations(s.scroll.id).single().section
        val sectionMark = Mark(Id.new(), Id.new(), s.style)
        s.doc.perform(Edit(sectionMark.action, s.book.id, listOf(Op.AddMark(sectionMark, listOf(s.portion(sectionMark.id, section, 5.0, 5.0))))))
        val second = s.mark(60.0, 10.0)
        val region = MmRect(0.0, 0.0, 400.0, 400.0)
        // SAFE-01: one history for the Bible and its margin, newest first.
        assertTrue(s.doc.undo()); assertTrue(s.portionsOf(second.id).isEmpty())
        assertEquals(1, s.doc.inkIn(section, region).size)
        assertTrue(s.doc.undo()); assertTrue(s.doc.inkIn(section, region).isEmpty())
        assertEquals(1, s.portionsOf(bibleMark.id).size)
        assertTrue(s.doc.undo()); assertTrue(s.portionsOf(bibleMark.id).isEmpty())
        assertTrue(s.doc.annotations(s.scroll.id).isEmpty())
    }

    @Test fun aNoteBelongsToTheScrollItWasMadeOn() {
        val s = Setup()
        s.focus.newNotePressed()
        s.mark(10.0, 10.0)
        val note = s.focus.focused!!
        val other = Surface(Id.new(), s.book.id, SurfaceKind.BOUND_SCROLL, orderKey = "c", size = MmSize(150.0, 2000.0), createdAt = t, modifiedAt = t)
        s.writer.insertSurface(other)
        // ANNO-09: the margin of another scroll (another chapter page) never lists it.
        assertEquals(listOf(note), s.doc.annotations(s.scroll.id).map { it.id })
        assertTrue(s.doc.annotations(other.id).isEmpty())
        assertEquals(s.scroll.id, s.doc.annotations(s.scroll.id).single().scroll)
    }

    @Test fun eachBookKeepsItsOwnHistory() {
        val a = History(Id.new(), 10)
        val other = Id.new()
        // SAFE-02: an edit of another book can never enter this book's undo history.
        assertFailsWith<IllegalArgumentException> { a.record(Edit(Id.new(), other, emptyList())) }
        assertEquals(null, a.undo())
    }
}
