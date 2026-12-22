package app.gumpaper.store

// Spec: OBJECT-09, OBJECT-20, OBJECT-21, SAFE-08, IMPORT-02, IMPORT-04, NOTE-05

import app.gumpaper.core.Id
import app.gumpaper.core.MmPoint
import app.gumpaper.core.MmRect
import app.gumpaper.core.MmSize
import app.gumpaper.core.edit.Edit
import app.gumpaper.core.edit.History
import app.gumpaper.core.edit.Op
import app.gumpaper.core.model.BrushStyle
import app.gumpaper.core.model.InkPortion
import app.gumpaper.core.model.Mark
import app.gumpaper.core.model.ObjectLook
import app.gumpaper.core.model.Picture
import app.gumpaper.core.model.PlacedObject
import app.gumpaper.core.model.Surface
import app.gumpaper.core.model.SurfaceKind
import app.gumpaper.core.model.ToolType
import app.gumpaper.text.layout.NotebookBinding
import java.io.File
import java.nio.file.Files
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

class PlacedObjectTest {
    private class Sched : Scheduler {
        val queue = ArrayList<() -> Unit>()
        override fun schedule(delayMs: Long, task: () -> Unit) { queue += task }
        fun runAll() { while (queue.isNotEmpty()) queue.removeAt(0)() }
    }

    private val hash = "cd".repeat(32)

    private inner class World(depth: Int = 100) {
        val path = File(Files.createTempDirectory("gp-obj").toFile(), "o.db").path
        val writer = Store(JdbcDb(path).also { Schema.migrator.migrate(it) { error("fresh") } })
        val bag = BibleShelf.firstBag(writer, Id::new, 1).id
        val book = NotebookShelf.newDraft(writer, bag, NotebookBinding(), 1, Id::new)
        val page = NotebookShelf.bind(writer, book.id, 1, Id::new)
        /** Run once, after the next read of the database and before its result is used. */
        var afterRead: (() -> Unit)? = null
        private val readDb = JdbcDb(path)
        val reader = Store(object : Db by readDb {
            override fun <T> query(sql: String, vararg args: Any?, read: (Row) -> T): List<T> =
                readDb.query(sql, *args, read = read).also { afterRead?.let { f -> afterRead = null; f() } }
        })
        val sched = Sched()
        val doc = Document(reader, SaveQueue(writer, sched), History(book.id, depth), clock = { 1 })
        init { writer.insertPicture(Picture(bag, hash, "image/jpeg", 4000, 3000, 2_000_000, 1)) }
        fun photo(on: Id = page.id) = PlacedObject(
            Surface(Id.new(), book.id, SurfaceKind.PHOTO, parent = on, orderKey = "", size = MmSize(120.0, 90.0), createdAt = 5, modifiedAt = 5), ObjectLook(picture = hash), 10.0, 20.0)
        fun does(vararg ops: Op) = doc.perform(Edit(Id.new(), book.id, ops.toList()))
        fun unused() = writer.unusedPictures(bag).map { it.hash }
        val everywhere = NotebookShelf.EVERYWHERE
    }

    @Test fun `an object saved while the page is being read is still found`() {
        for (read in listOf<Pair<String, World.() -> List<PlacedObject>>>("page" to { doc.objectsOn(page.id) }, "book" to { doc.objectsInBook(book.id)[page.id].orEmpty() })) World().run {
            val p = photo()
            does(Op.AddObject(p))
            afterRead = { sched.runAll() }
            assertEquals(listOf(p), read.second(this), read.first)
        }
    }

    @Test fun `placing, cropping and undoing never touch the ink on a photo`() = World().run {
        val p = photo()
        does(Op.AddObject(p))
        assertEquals(listOf(p), doc.objectsOn(page.id), "shown before it is saved")
        sched.runAll()
        assertEquals(listOf(p), reader.objectsOn(page.id))
        val style = writer.internStyle(BrushStyle(ToolType.PEN, 0xFF000000.toInt(), 0.5f), Id.new())
        val mark = Mark(Id.new(), Id.new(), style)
        does(Op.AddMark(mark, listOf(InkPortion(Id.new(), mark.id, p.id, MmPoint(100.0, 80.0), MmRect(100.0, 79.0, 110.0, 81.0), byteArrayOf(1, 0, 0)))))
        val cropped = p.looking(p.look.copy(crop = MmRect(0.0, 0.0, 50.0, 50.0)))
        does(Op.SetObject(p, cropped)); sched.runAll()
        assertEquals(cropped, reader.objectById(p.id))
        assertEquals(1, doc.inkIn(p.id, everywhere).size, "ink outside the crop is hidden, never deleted")
        assertEquals(MmPoint(100.0, 80.0), doc.inkIn(p.id, everywhere).single().portion.origin)
        doc.undo(); sched.runAll()
        assertEquals(p, reader.objectById(p.id)); assertEquals(p, doc.placedObject(p.id))
    }

    @Test fun `a picture is kept while a page, undo or the wastebasket can still show it`() = World(depth = 2).run {
        assertEquals(listOf(hash), unused())
        val a = photo(); does(Op.AddObject(a)); sched.runAll()
        assertTrue(unused().isEmpty())
        does(Op.SetObject(a, a.copy(trashedAt = 9))); sched.runAll()
        assertTrue(doc.objectsOn(page.id).isEmpty())
        assertTrue(unused().isEmpty(), "undo can still bring it back")
        // Two later edits push both steps out of a history two deep.
        val b = photo().let { it.copy(look = ObjectLook()) }
        does(Op.AddObject(b)); does(Op.SetObject(b, b.copy(xMm = 1.0))); sched.runAll()
        assertTrue(unused().isEmpty(), "the wastebasket can still bring it back")
        writer.disposeThings(writer.trashedThings(bag)); assertEquals(listOf(hash), unused())
        // In a notebook in the wastebasket it is kept; throwing the notebook away frees it.
        does(Op.AddObject(photo())); sched.runAll()
        NotebookShelf.trash(writer, book.id, 10)
        assertTrue(unused().isEmpty())
        NotebookShelf.dispose(writer, writer.books(bag).single { it.id == book.id })
        assertEquals(listOf(hash), unused())
        assertEquals(0L, writer.db.queryOne("SELECT COUNT(*) FROM placed_object") { it.long(0) })
    }

    @Test fun `NOTE-05 a copied page has its own objects, a deleted one takes them along and undo brings them back`() = World().run {
        val low = photo(); val top = photo().let { it.withSurface(it.surface.copy(createdAt = 8)) }
        does(Op.AddObject(low), Op.AddObject(top)); sched.runAll()
        assertTrue(NotebookShelf.hasInk(doc, book.id, page.id))
        val stored = doc.surfaces(book.id, SurfaceKind.PAGE)
        NotebookShelf.duplicate(doc, book.id, stored, page.id, 50, Id::new)!!
        val copy = doc.surfaces(book.id, SurfaceKind.PAGE)[1]
        val copies = doc.objectsOn(copy.id)
        assertEquals(2, copies.size); assertTrue(copies.none { it.id == low.id || it.id == top.id })
        assertEquals(listOf(low.stackKey, top.stackKey), copies.map { it.stackKey }, "they lie in the same order")
        NotebookShelf.delete(doc, book.id, doc.surfaces(book.id, SurfaceKind.PAGE), page.id); sched.runAll()
        assertEquals(setOf(copy.id), doc.objectsInBook(book.id).keys)
        doc.undo(); sched.runAll()
        assertEquals(listOf(low, top), doc.objectsOn(page.id))
    }
}
