package app.gumpaper.store

// Spec: SAFE-18, SAFE-09, SAFE-10, SAFE-12, NOTE-05, CLIP-09, AC-44, TAG-13

import app.gumpaper.core.Id
import app.gumpaper.core.MmPoint
import app.gumpaper.core.MmRect
import app.gumpaper.core.MmSize
import app.gumpaper.core.edit.Edit
import app.gumpaper.core.edit.EditCodec
import app.gumpaper.core.edit.History
import app.gumpaper.core.edit.Op
import app.gumpaper.core.model.BrushStyle
import app.gumpaper.core.model.InkPortion
import app.gumpaper.core.model.Mark
import app.gumpaper.core.model.ObjectLook
import app.gumpaper.core.model.Picture
import app.gumpaper.core.model.PlacedObject
import app.gumpaper.core.model.ScriptureClip
import app.gumpaper.core.model.Surface
import app.gumpaper.core.model.SurfaceKind
import app.gumpaper.core.model.ToolType
import app.gumpaper.text.layout.NotebookBinding
import java.io.File
import java.nio.file.Files
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNull
import kotlin.test.assertTrue

/** A deleted notebook page with something on it waits in the wastebasket whole. */
class BinnedPageTest {
    private class Sched : Scheduler {
        val queue = ArrayList<() -> Unit>()
        override fun schedule(delayMs: Long, task: () -> Unit) { queue += task }
        fun runAll() { while (queue.isNotEmpty()) queue.removeAt(0)() }
    }

    private class World(depth: Int = 100) {
        val path = File(Files.createTempDirectory("gp-bin").toFile(), "o.db").path
        val writer = Store(JdbcDb(path).also { Schema.migrator.migrate(it) { error("fresh") } })
        val bag = BibleShelf.firstBag(writer, Id::new, 1).id
        val source = Id.new()
        val book = NotebookShelf.newDraft(writer, bag, NotebookBinding(), 1, Id::new)
        val first = NotebookShelf.bind(writer, book.id, 1, Id::new)
        val sched = Sched(); val saves = SaveQueue(writer, sched)
        val doc = Document(Store(JdbcDb(path)), saves, History(book.id, depth), clock = { 1 })
        val style = writer.internStyle(BrushStyle(ToolType.PEN, 0xFF000000.toInt(), 0.5f), Id.new())
        fun does(vararg ops: Op) = doc.perform(Edit(Id.new(), book.id, ops.toList()))
        fun saved() = sched.runAll()
        fun pages() = doc.surfaces(book.id, SurfaceKind.PAGE)
        fun addPage() = Surface(Id.new(), book.id, SurfaceKind.PAGE, orderKey = OrderKeys.after(pages().last().orderKey), size = first.size, createdAt = 1, modifiedAt = 1).also { does(Op.AddSurface(it)) }
        private fun on(page: Id, kind: SurfaceKind) = Surface(Id.new(), book.id, kind, parent = page, orderKey = "", size = MmSize(40.0, 30.0), createdAt = 5, modifiedAt = 5)
        fun photo(page: Id) = PlacedObject(on(page, SurfaceKind.PHOTO), ObjectLook(picture = "aa"), 10.0, 20.0).also { does(Op.AddObject(it)) }
        fun clip(page: Id) = ScriptureClip(on(page, SurfaceKind.SCRIPTURE_CLIPPING), source, "GEN", 1, 1, 1, 2, 5.0, 60.0).also { does(Op.AddClipping(it)) }
        fun write(on: Id) { val m = Mark(Id.new(), Id.new(), style); does(Op.AddMark(m, listOf(InkPortion(Id.new(), m.id, on, MmPoint(5.0, 5.0), MmRect(5.0, 4.0, 9.0, 6.0), byteArrayOf(1, 0, 0))))) }
        fun delete(page: Id, at: Long = 9) = NotebookShelf.delete(doc, book.id, pages(), page, at)
        fun binned(): List<NotebookShelf.BinnedPage> { saved(); return NotebookShelf.binnedPages(writer, bag) }
        fun ink(id: Id) = doc.inkIn(id, NotebookShelf.EVERYWHERE).size
        fun rows(table: String) = writer.db.queryOne("SELECT COUNT(*) FROM $table") { it.long(0) }
        init { writer.insertPicture(Picture(bag, "aa", "image/jpeg", 4000, 3000, 2_000_000, 1)) }
    }

    @Test fun `AC-44 a full page outlasts undo and comes back in its place with everything, its backlink too`() = World(depth = 3).run {
        val page = addPage(); val last = addPage()
        val photo = photo(page.id); val clip = clip(page.id)
        val head = NotebookShelf.addHeading(doc, book.id, page, 1, MmRect(5.0, 5.0, 60.0, 20.0), 1)
        listOf(page.id, photo.id, clip.id, head.id).forEach(::write)
        delete(page.id)
        // At once, before anything is saved, and after.
        repeat(2) {
            assertEquals(listOf(first.id, last.id), pages().map { it.id })
            assertTrue(doc.clipsFrom(source).isEmpty()); assertTrue(doc.headings(book.id).isEmpty())
            assertTrue(doc.objectsInBook(book.id).isEmpty() && doc.clipsInBook(book.id).isEmpty())
            saved()
        }
        repeat(6) { write(first.id) }
        val b = binned().single(); assertEquals(page.id, b.page.id); assertEquals(2, b.number); assertEquals(9L, b.at)
        assertTrue(TakenOffPaper.list(writer, bag).isEmpty(), "what lies on it goes with it")
        assertTrue(writer.wastebasketBytes(bag) >= 2_000_000, "its photo counts (SAFE-10)"); assertTrue(writer.unusedPictures(bag).isEmpty())
        doc.perform(NotebookShelf.putBack(b, pages()))
        repeat(2) {
            assertEquals(listOf(first.id, page.id, last.id), pages().map { it.id })
            assertEquals(listOf(clip.id), doc.clipsFrom(source).map { it.id }); assertEquals(listOf(head.id), doc.headings(book.id).map { it.id })
            assertEquals(listOf(photo.id), doc.objectsOn(page.id).map { it.id })
            listOf(page.id, photo.id, clip.id, head.id).forEach { assertEquals(1, ink(it)) }
            saved()
        }
        assertTrue(binned().isEmpty()); assertEquals(0L, writer.wastebasketBytes(bag))
        doc.undo(); assertEquals(1, binned().size, "putting back is a step like any other")
    }

    @Test fun `a blank page is only undone, and undoing a deletion empties the wastebasket`() = World().run {
        val blank = addPage(); delete(blank.id); assertTrue(binned().isEmpty()); assertNull(writer.surfaceById(blank.id))
        doc.undo(); assertEquals(2, pages().size)
        write(first.id); delete(first.id); assertEquals(1, binned().size)
        doc.undo(); assertTrue(binned().isEmpty()); assertEquals(1, ink(first.id))
        doc.redo(); assertEquals(1, binned().size)
    }

    @Test fun `a page whose very place was taken comes back right after`() = World().run {
        val b = addPage(); val c = addPage(); write(c.id); delete(c.id)
        val d = addPage(); assertEquals(c.orderKey, d.orderKey, "the new last page took its place")
        val e = addPage()
        doc.perform(NotebookShelf.putBack(binned().single(), pages()))
        assertEquals(listOf(first.id, b.id, d.id, c.id, e.id), pages().map { it.id }); saved()
        assertEquals(listOf(first.id, b.id, d.id, c.id, e.id), pages().map { it.id })
        NotebookShelf.duplicate(doc, book.id, pages(), d.id, 5, Id::new); assertEquals(c.id, pages()[4].id, "there is still room between them")
    }

    @Test fun `SAFE-12 throwing a page away takes everything on it, but not what was taken off before`() = World(depth = 2).run {
        val page = addPage(); val lies = photo(page.id); val gone = photo(page.id)
        write(page.id); write(lies.id); write(gone.id)
        val head = NotebookShelf.addHeading(doc, book.id, page, 1, MmRect(5.0, 5.0, 60.0, 20.0), 1); write(head.id)
        does(Op.SetObject(gone, gone.copy(trashedAt = 5))); delete(page.id); saved()
        TakenOffPaper.list(writer, bag).single().let { assertEquals(gone.id, it.thing.id); assertTrue(it.homeless && it.paperWaits) }
        write(first.id); write(first.id); saved()
        assertFalse(writer.disposePage(first.id), "only from the wastebasket"); assertFalse(writer.disposePage(page.id), "its steps are long gone")
        assertTrue(binned().isEmpty()); assertNull(writer.surfaceById(page.id)); assertNull(writer.surfaceById(head.id)); assertNull(writer.objectById(lies.id))
        assertEquals(3L, rows("ink_portion"), "two strokes on the first page and one on the photo taken off earlier")
        TakenOffPaper.list(writer, bag).single().let { assertTrue(it.homeless); assertFalse(it.paperWaits) }
        delete(first.id); saved(); assertTrue(writer.disposePage(first.id)); assertEquals(0L, rows("history"))
    }

    @Test fun `with its notebook deleted it waits beside it, and is thrown away with it`() = World().run {
        write(first.id); delete(first.id); saved()
        NotebookShelf.trash(writer, book.id, 20)
        assertEquals(20L, binned().single().book.trashedAt)
        writer.disposeBook(book.id); assertTrue(binned().isEmpty()); assertEquals(0L, rows("ink_portion"))
    }

    @Test fun `the undo log keeps the deletion`() {
        val s = Surface(Id.new(), Id.new(), SurfaceKind.PAGE, orderKey = "m", size = MmSize(10.0, 20.0), createdAt = 1, modifiedAt = 2)
        val op = EditCodec.decode(EditCodec.encode(Edit(Id.new(), s.book, listOf(Op.TrashSurface(s, null, 7))))).ops.single() as Op.TrashSurface
        assertEquals(s, op.surface); assertNull(op.from); assertEquals(7L, op.to)
        (op.inverse() as Op.TrashSurface).let { assertEquals(7L, it.from); assertNull(it.to) }
    }
}
