package app.gumpaper.store

// Spec: XREF-05, CLIP-01, CLIP-04, CLIP-05, CLIP-08, CLIP-10, OBJECT-09

import app.gumpaper.core.Id
import app.gumpaper.core.MmSize
import app.gumpaper.core.edit.Edit
import app.gumpaper.core.edit.EditCodec
import app.gumpaper.core.edit.History
import app.gumpaper.core.edit.Op
import app.gumpaper.core.model.Bag
import app.gumpaper.core.model.Book
import app.gumpaper.core.model.BookKind
import app.gumpaper.core.model.ScriptureClip
import app.gumpaper.core.model.Surface
import app.gumpaper.core.model.SurfaceKind
import java.io.File
import java.nio.file.Files
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

class ScriptureClipTest {
    private val dir: File = Files.createTempDirectory("gp-clip").toFile()
    private val t = 1_765_000_000_000L

    private class Sched : Scheduler {
        val queue = ArrayList<() -> Unit>()
        override fun schedule(delayMs: Long, task: () -> Unit) { queue += task }
        fun runAll() { while (queue.isNotEmpty()) queue.removeAt(0)() }
    }

    private fun clipOn(book: Id, parent: Id) = ScriptureClip(
        Surface(Id.new(), book, SurfaceKind.SCRIPTURE_CLIPPING, parent = parent, orderKey = "", size = MmSize(60.0, 18.5), createdAt = t, modifiedAt = t),
        sourceBook = book, bookCode = "JOB", fromChapter = 38, fromVerse = 4, toChapter = 38, toVerse = 7, xMm = 4.0, yMm = 12.5,
    )

    @Test fun `XREF-05 placing a clipping is one undoable edit that survives saving and reloading`() {
        val path = File(dir, "c.db").path
        val wdb = JdbcDb(path)
        Schema.migrator.migrate(wdb) { error("fresh") }
        val writer = Store(wdb)
        val bag = Bag(Id.new(), t).also(writer::insertBag)
        val book = Book(Id.new(), bag.id, BookKind.BIBLE, null, t).also(writer::insertBook)
        val scroll = Surface(Id.new(), book.id, SurfaceKind.BOUND_SCROLL, orderKey = "b", size = MmSize(150.0, 2000.0), createdAt = t, modifiedAt = t)
        writer.insertSurface(scroll)
        val reader = Store(JdbcDb(path))
        val sched = Sched()
        val doc = Document(reader, SaveQueue(writer, sched), History(book.id, 100), clock = { t })

        val clip = clipOn(book.id, scroll.id)
        val edit = Edit(Id.new(), book.id, listOf(Op.AddClipping(clip)))
        assertEquals(setOf(scroll.id), edit.touchedSurfaces())
        doc.perform(edit)
        assertEquals(listOf(clip), doc.clipsOn(scroll.id), "shown before it is saved")
        sched.runAll()
        assertEquals(listOf(clip), reader.clipsOn(scroll.id))
        assertEquals(listOf(clip), doc.clipsOn(scroll.id))

        assertTrue(doc.undo())
        assertTrue(doc.clipsOn(scroll.id).isEmpty(), "undo takes it away before the save")
        sched.runAll()
        assertTrue(reader.clipsOn(scroll.id).isEmpty())
        assertTrue(doc.redo()); sched.runAll()
        assertEquals(listOf(clip), reader.clipsOn(scroll.id))
    }

    @Test fun `clipping ops round-trip through the undo log`() {
        val clip = clipOn(Id.new(), Id.new())
        val e = Edit(Id.new(), Id.new(), listOf(Op.AddClipping(clip), Op.RemoveClipping(clip.copy(xMm = 9.0, rotDeg = 3f, scale = 1.2f, trashedAt = 5L))))
        val back = EditCodec.decode(EditCodec.encode(e))
        assertEquals(clip, (back.ops[0] as Op.AddClipping).clip)
        assertEquals(9.0, (back.ops[1] as Op.RemoveClipping).clip.xMm)
        assertEquals(5L, (back.ops[1] as Op.RemoveClipping).clip.trashedAt)
    }

    @Test fun `CLIP-04 CLIP-05 CLIP-10 moving, resizing, taping and moving to another page are one undoable step each`() {
        val path = File(dir, "m.db").path
        val wdb = JdbcDb(path)
        Schema.migrator.migrate(wdb) { error("fresh") }
        val writer = Store(wdb)
        val bag = Bag(Id.new(), t).also(writer::insertBag)
        val bible = Book(Id.new(), bag.id, BookKind.BIBLE, null, t).also(writer::insertBook)
        val notebook = Book(Id.new(), bag.id, BookKind.NOTEBOOK, null, t).also(writer::insertBook)
        fun page(key: String) = Surface(Id.new(), notebook.id, SurfaceKind.PAGE, orderKey = key, size = MmSize(148.0, 210.0), createdAt = t, modifiedAt = t).also(writer::insertSurface)
        val p1 = page("a"); val p2 = page("b")
        val reader = Store(JdbcDb(path))
        val sched = Sched()
        val doc = Document(reader, SaveQueue(writer, sched), History(notebook.id, 100), clock = { t })
        val clip = ScriptureClip(
            Surface(Id.new(), notebook.id, SurfaceKind.SCRIPTURE_CLIPPING, parent = p1.id, orderKey = "", size = MmSize(60.0, 18.5), createdAt = t, modifiedAt = t),
            sourceBook = bible.id, bookCode = "PSA", fromChapter = 23, fromVerse = 1, toChapter = 23, toVerse = 6, xMm = 4.0, yMm = 12.5,
        )
        doc.perform(Edit(Id.new(), notebook.id, listOf(Op.AddClipping(clip)))); sched.runAll()

        val moved = clip.copy(surface = clip.surface.copy(parent = p2.id, size = MmSize(80.0, 14.0)), xMm = 20.0, yMm = 30.0, rotDeg = -4f, scale = 1.3f, taped = true)
        doc.perform(Edit(Id.new(), notebook.id, listOf(Op.SetClipping(clip, moved))))
        assertTrue(doc.clipsOn(p1.id).isEmpty(), "unsaved: gone from the first page")
        assertEquals(listOf(moved), doc.clipsOn(p2.id))
        sched.runAll()
        assertEquals(listOf(moved), reader.clipsOn(p2.id), "saved with its new page, size, place, turn, scale and tape")
        assertEquals(listOf(moved), doc.clipsFrom(bible.id), "CLIP-08: one backlink, to where it is now")

        assertTrue(doc.undo()); sched.runAll()
        assertEquals(listOf(clip), reader.clipsOn(p1.id))
        assertTrue(reader.clipsOn(p2.id).isEmpty())

        // Taking it off keeps the row (its ink may need it back) and hides its backlink.
        val off = clip.copy(trashedAt = t + 5)
        doc.perform(Edit(Id.new(), notebook.id, listOf(Op.SetClipping(clip, off)))); sched.runAll()
        assertTrue(doc.clipsOn(p1.id).isEmpty())
        assertTrue(doc.clipsFrom(bible.id).isEmpty())
        assertEquals(off, reader.clipById(clip.id))
        assertTrue(doc.undo()); sched.runAll()
        assertEquals(listOf(clip), doc.clipsFrom(bible.id))
    }

    @Test fun `SetClipping round-trips through the undo log with the taped flag`() {
        val clip = clipOn(Id.new(), Id.new())
        val to = clip.copy(taped = true, xMm = 3.0)
        val back = EditCodec.decode(EditCodec.encode(Edit(Id.new(), Id.new(), listOf(Op.SetClipping(clip, to)))))
        val op = back.ops.single() as Op.SetClipping
        assertEquals(clip, op.from); assertEquals(to, op.to)
        assertEquals(setOf(clip.parent, clip.id), Edit(Id.new(), Id.new(), listOf(Op.SetClipping(clip, to))).touchedSurfaces())
    }
}
