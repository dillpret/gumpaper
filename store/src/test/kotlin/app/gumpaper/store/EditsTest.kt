package app.gumpaper.store

// Spec: SAFE-04, SAFE-05

import app.gumpaper.core.Id
import app.gumpaper.core.MmPoint
import app.gumpaper.core.MmRect
import app.gumpaper.core.MmSize
import app.gumpaper.core.edit.Edit
import app.gumpaper.core.edit.Op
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

/** Undo and redo survive a restart (SAFE-05) and leave the store exactly as before. */
class EditsTest {
    private val dir: File = Files.createTempDirectory("gp-edits").toFile()
    private val path = File(dir, "e.db").path

    private fun open(): Store = Store(JdbcDb(path).also { db -> Schema.migrator.migrate(db) { File(dir, "snap-$it").path } })

    private fun ids(s: Store, surface: Id) = s.portionsIn(surface, MmRect(-1e6, -1e6, 1e6, 1e6)).map { it.id }.toSet()

    @Test fun strokeEraseUndoRedoAcrossRestart() {
        val bookId: Id
        val scroll: Id
        val style: Id
        open().let { s ->
            val bag = Bag(Id.new(), 1).also(s::insertBag)
            bookId = Id.new(); s.insertBook(Book(bookId, bag.id, BookKind.BIBLE, null, 1))
            scroll = Id.new(); s.insertSurface(Surface(scroll, bookId, SurfaceKind.BOUND_SCROLL, orderKey = "a", size = MmSize(150.0, 1000.0), createdAt = 1, modifiedAt = 1))
            style = s.internStyle(BrushStyle(ToolType.PEN, -1, 0.5f), Id.new())
            s.db.close()
        }

        fun portion(mark: Id, x: Double) = InkPortion(Id.new(), mark, scroll, MmPoint(x, 10.0), MmRect(x, 9.0, x + 5, 11.0), byteArrayOf(1, 0, 0))

        // Draw a stroke, then erase its middle: one portion replaced by two pieces.
        val mark = Mark(Id.new(), Id.new(), style)
        val whole = portion(mark.id, 10.0)
        val left = portion(mark.id, 10.0); val right = portion(mark.id, 13.0)
        val draw = Edit(mark.action, bookId, listOf(Op.AddMark(mark, listOf(whole))))
        val erase = Edit(Id.new(), bookId, listOf(Op.ReplacePortions(listOf(whole), listOf(left, right))))

        open().let { s ->
            val h = Edits.loadHistory(s, bookId, 100)
            for (e in listOf(draw, erase)) Edits.recordWrite(e, h.record(e), 2).apply(s)
            assertEquals(setOf(left.id, right.id), ids(s, scroll))
            s.db.close()
        }

        // "Restart": a new connection and a history loaded from disk.
        open().let { s ->
            val h = Edits.loadHistory(s, bookId, 100)
            assertEquals(2, h.depth)
            h.undo()!!.let { (e, c) -> Edits.stepWrite(e, c, 3).apply(s) }
            assertEquals(setOf(whole.id), ids(s, scroll), "undo of the erase restores the whole stroke")
            h.undo()!!.let { (e, c) -> Edits.stepWrite(e, c, 3).apply(s) }
            assertTrue(ids(s, scroll).isEmpty())
            assertEquals(null, s.mark(mark.id))
            s.db.close()
        }

        open().let { s ->
            val h = Edits.loadHistory(s, bookId, 100)
            assertEquals(0, h.depth); assertTrue(h.canRedo)
            h.redo()!!.let { (e, c) -> Edits.stepWrite(e, c, 4).apply(s) }
            assertEquals(setOf(whole.id), ids(s, scroll), "redo replays the stroke first")
            assertEquals(mark, s.mark(mark.id))
            s.db.close()
        }
    }

    @Test fun anUnreadableUndoStepNeverKeepsABookShut() {
        val s = open()
        val bag = Bag(Id.new(), 1).also(s::insertBag); val book = Id.new(); s.insertBook(Book(book, bag.id, BookKind.BIBLE, null, 1))
        fun step(n: Int) = Edit(Id.new(), book, listOf(Op.AddSwatch(bag.id, n, n)))
        val h = Edits.loadHistory(s, book, 100)
        repeat(4) { i -> val e = step(i); Edits.recordWrite(e, h.record(e), 2).apply(s) }
        s.db.exec("UPDATE history SET data = ? WHERE seq = 2", byteArrayOf(99, 1, 2))
        val why = ArrayList<Throwable>()
        val again = Edits.loadHistory(s, book, 100, why::add)
        assertEquals(2, again.depth, "what came after it can still be undone"); assertEquals(1, why.size)
        // Two are undone, the first of them unreadable: what is done can be undone, but redo has nothing safe to start from.
        s.db.exec("UPDATE history SET done = 0 WHERE seq >= 3"); s.db.exec("UPDATE history SET data = ? WHERE seq = 3", byteArrayOf(99))
        s.db.exec("DELETE FROM history WHERE seq = 2")
        val half = Edits.loadHistory(s, book, 100); assertEquals(1, half.depth); assertTrue(!half.canRedo)
        // The next step gets a number of its own, and the abandoned ones stay out of the way.
        val e = step(9); Edits.recordWrite(e, half.record(e), 3).apply(s)
        val last = Edits.loadHistory(s, book, 100); assertEquals(2, last.depth); assertTrue(!last.canRedo)
        assertEquals(e.action, last.undo()!!.first.action)
        // The newest step is the bad one: nothing is left to undo, and the book still opens.
        s.db.exec("UPDATE history SET data = ? WHERE done = 1", byteArrayOf(99))
        assertEquals(0, Edits.loadHistory(s, book, 100).depth)
        s.db.close()
    }
}
