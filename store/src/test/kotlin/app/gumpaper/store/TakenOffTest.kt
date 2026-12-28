package app.gumpaper.store

// Spec: SAFE-08, SAFE-09, SAFE-10, SAFE-12, SAFE-16, IMPORT-04, IMPORT-05, AC-43

import app.gumpaper.core.Id
import app.gumpaper.core.MmPoint
import app.gumpaper.core.MmRect
import app.gumpaper.core.MmSize
import app.gumpaper.core.bag.BagInk
import app.gumpaper.core.bag.Kept
import app.gumpaper.core.bag.KeptOn
import app.gumpaper.core.bag.LabelInk
import app.gumpaper.core.edit.Edit
import app.gumpaper.core.edit.History
import app.gumpaper.core.edit.Op
import app.gumpaper.core.model.Annotation
import app.gumpaper.core.model.Book
import app.gumpaper.core.model.BookKind
import app.gumpaper.core.model.BrushStyle
import app.gumpaper.core.model.InkPortion
import app.gumpaper.core.model.Mark
import app.gumpaper.core.model.ObjectLook
import app.gumpaper.core.model.Picture
import app.gumpaper.core.model.Placed
import app.gumpaper.core.model.PlacedObject
import app.gumpaper.core.model.Surface
import app.gumpaper.core.model.SurfaceKind
import app.gumpaper.core.model.ToolType
import app.gumpaper.text.decor.Decor
import app.gumpaper.text.layout.NotebookBinding
import java.io.File
import java.nio.file.Files
import kotlin.test.Test
import kotlin.test.assertContentEquals
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNull
import kotlin.test.assertTrue

/** What was taken off pages, notes and covers waits in the wastebasket when it means something. */
class TakenOffTest {
    private class Sched : Scheduler {
        val queue = ArrayList<() -> Unit>()
        override fun schedule(delayMs: Long, task: () -> Unit) { queue += task }
        fun runAll() { while (queue.isNotEmpty()) queue.removeAt(0)() }
    }

    private inner class World(depth: Int = 100) {
        val path = File(Files.createTempDirectory("gp-off").toFile(), "o.db").path
        val writer = Store(JdbcDb(path).also { Schema.migrator.migrate(it) { error("fresh") } })
        val bag = BibleShelf.firstBag(writer, Id::new, 1).id
        val book = NotebookShelf.newDraft(writer, bag, NotebookBinding(), 1, Id::new)
        val page = NotebookShelf.bind(writer, book.id, 1, Id::new)
        val sched = Sched(); val saves = SaveQueue(writer, sched)
        val history = History(book.id, depth)
        val doc = Document(Store(JdbcDb(path)), saves, history, clock = { 1 })
        val style = writer.internStyle(BrushStyle(ToolType.PEN, 0xFF000000.toInt(), 0.5f), Id.new())
        val everywhere = NotebookShelf.EVERYWHERE
        fun picture(hash: String, bytes: Long = 2_000_000) = writer.insertPicture(Picture(bag, hash, "image/jpeg", 4000, 3000, bytes, 1))
        fun thing(kind: SurfaceKind, look: ObjectLook = ObjectLook(), on: Id = page.id, keepsake: Id? = null) =
            PlacedObject(Surface(Id.new(), book.id, kind, parent = on, orderKey = "", size = MmSize(40.0, 30.0), createdAt = 5, modifiedAt = 5), look, 10.0, 20.0, keepsake = keepsake)
        fun does(vararg ops: Op) { doc.perform(Edit(Id.new(), book.id, ops.toList())); sched.runAll() }
        fun write(on: Id) { val m = Mark(Id.new(), Id.new(), style); does(Op.AddMark(m, listOf(InkPortion(Id.new(), m.id, on, MmPoint(5.0, 5.0), MmRect(5.0, 4.0, 9.0, 6.0), byteArrayOf(1, 0, 0))))) }
        fun takeOff(o: PlacedObject, at: Long = 9) = does(Op.SetObject(o, o.copy(trashedAt = at)))
        fun basket(): List<Placed> { sched.runAll(); return TakenOffPaper.list(writer, bag).map { it.thing } }
        fun rows(table: String) = writer.db.queryOne("SELECT COUNT(*) FROM $table") { it.long(0) }
    }

    @Test fun `AC-43 a written photo outlasts undo and comes back in place with its ink, a blank note does not`() = World(depth = 3).run {
        picture("aa")
        val photo = thing(SurfaceKind.PHOTO, ObjectLook(picture = "aa")); val blank = thing(SurfaceKind.STICKY_NOTE)
        does(Op.AddObject(photo)); does(Op.AddObject(blank)); write(photo.id)
        takeOff(photo); takeOff(blank)
        repeat(6) { write(page.id) }
        assertFalse(history.canUndo && generateSequence { doc.undo().takeIf { it } }.count() > 3); sched.runAll()
        assertEquals(listOf(photo.id), basket().map { it.id })
        assertTrue(writer.unusedPictures(bag).isEmpty())
        doc.perform(TakenOffPaper.putBack(basket().single())); sched.runAll()
        assertEquals(photo, writer.objectById(photo.id)); assertEquals(1, doc.inkIn(photo.id, everywhere).size)
        assertTrue(basket().isEmpty())
        doc.undo(); assertEquals(listOf(photo.id), basket().map { it.id }, "putting back is a step like any other")
    }

    @Test fun `SAFE-08 only what means something or was written on is kept`() = World().run {
        val keepsake = Id.new(); writer.db.exec("INSERT INTO keepsake(id, bag_id, created_at) VALUES (?, ?, 1)", keepsake.toBytes(), bag.toBytes())
        val kept = listOf(thing(SurfaceKind.PHOTO), thing(SurfaceKind.LETTERING), thing(SurfaceKind.STICKER, keepsake = keepsake), thing(SurfaceKind.TAPE), thing(SurfaceKind.SCRAP))
        val blank = listOf(SurfaceKind.STICKER, SurfaceKind.STICKY_NOTE, SurfaceKind.SCRAP, SurfaceKind.TAPE).map { thing(it) }
        (kept + blank).forEach { does(Op.AddObject(it)) }
        write(kept[3].id); write(kept[4].id)
        (kept + blank).forEachIndexed { i, o -> takeOff(o, 10L + i) }
        assertEquals(kept.map { it.id }.reversed(), basket().map { it.id }, "newest first")
        // Undoing the deletion takes it out again.
        repeat(blank.size + 1) { doc.undo() }
        assertEquals(kept.dropLast(1).map { it.id }.reversed(), basket().map { it.id })
        // In a deleted notebook they go, and come back, with it.
        NotebookShelf.trash(writer, book.id, 99); assertTrue(basket().isEmpty())
        NotebookShelf.restore(writer, book.id); assertEquals(4, basket().size)
    }

    @Test fun `SAFE-12 throwing away frees ink and picture, and drops undo only when it knows the thing`() = World(depth = 2).run {
        picture("aa"); picture("bb")
        val old = thing(SurfaceKind.PHOTO, ObjectLook(picture = "aa")); val fresh = thing(SurfaceKind.PHOTO, ObjectLook(picture = "bb"))
        does(Op.AddObject(old)); write(old.id); takeOff(old)
        assertTrue(writer.wastebasketBytes(bag) >= 2_000_000, "the picture counts (SAFE-10)")
        does(Op.AddObject(fresh)); takeOff(fresh, 20)
        assertEquals(emptySet(), writer.disposeThings(basket().filter { it.id == old.id }), "its steps are long gone")
        assertEquals(listOf("aa"), writer.unusedPictures(bag).map { it.hash })
        assertEquals(0L, rows("ink_portion")); assertEquals(0L, rows("mark")); assertNull(writer.surfaceById(old.id))
        assertEquals(setOf(book.id), writer.disposeThings(basket())); assertEquals(0L, rows("history")); assertEquals(0L, rows("placed_object"))
        assertEquals(0L, writer.wastebasketBytes(bag))
    }

    @Test fun `SAFE-16 a thing whose page is gone cannot go back until its page does`() = World().run {
        val photo = thing(SurfaceKind.PHOTO); does(Op.AddObject(photo)); write(photo.id); takeOff(photo)
        fun entry() = TakenOffPaper.list(also { sched.runAll() }.writer, bag).single()
        assertFalse(entry().homeless); assertEquals(1, entry().page)
        NotebookShelf.delete(doc, book.id, doc.surfaces(book.id, SurfaceKind.PAGE), page.id)
        assertTrue(entry().homeless); assertFalse(entry().paperWaits)
        doc.undo(); assertFalse(entry().homeless)
        does(*TakenOffPaper.putBack(entry().thing).ops.toTypedArray())
        assertEquals(listOf(photo.id), doc.objectsOn(page.id).map { it.id }); assertEquals(1, doc.inkIn(photo.id, everywhere).size)
    }

    /** What still lies in a note goes with it; what was taken off it earlier stays in the wastebasket. */
    @Test fun `a thing taken off a note outlives the note`() = World().run {
        fun surface(kind: SurfaceKind) = Surface(Id.new(), book.id, kind, orderKey = "z", size = MmSize(50.0, 50.0), createdAt = 1, modifiedAt = 1)
        val section = surface(SurfaceKind.MARGIN_SECTION); val note = Annotation(Id.new(), book.id, page.id, section.id, null, 0, 1)
        does(Op.AddAnnotation(note, section))
        val lies = thing(SurfaceKind.PHOTO, on = section.id); val gone = thing(SurfaceKind.PHOTO, on = section.id)
        does(Op.AddObject(lies), Op.AddObject(gone)); takeOff(gone)
        does(Op.TrashAnnotation(note.id, null, 30)); assertEquals(listOf(gone.id), basket().map { it.id }, "the other went with its note")
        writer.disposeNote(note.id)
        assertEquals(listOf(gone.id), basket().map { it.id }); assertNull(writer.objectById(lies.id))
    }

    @Test fun `SAFE-16 a thing whose note waits in the wastebasket can go back once the note has`() = World().run {
        val bible = Book(Id.new(), bag, BookKind.BIBLE, null, 1); writer.insertBook(bible)
        fun surface(kind: SurfaceKind) = Surface(Id.new(), bible.id, kind, orderKey = "z", size = MmSize(50.0, 50.0), createdAt = 1, modifiedAt = 1)
        val scroll = surface(SurfaceKind.BOUND_SCROLL); val section = surface(SurfaceKind.MARGIN_SECTION); writer.insertSurface(scroll)
        val note = Annotation(Id.new(), bible.id, scroll.id, section.id, null, 0, 1); writer.insertAnnotation(note, section)
        val photo = thing(SurfaceKind.PHOTO, on = section.id).let { it.copy(surface = it.surface.copy(book = bible.id), trashedAt = 5) }; writer.insertObject(photo)
        fun state() = TakenOffPaper.list(writer, bag).single().let { it.homeless to it.paperWaits }
        assertEquals(false to false, state())
        writer.setAnnotationTrashed(note.id, 9); assertEquals(true to true, state())
        writer.disposeNote(note.id); assertEquals(true to false, state())
    }

    @Test fun `things taken off a cover wait too, with their ink, until undone, put back or thrown away`() = World().run {
        picture("cafe")
        StarterBag.seedIfEmpty(writer, bag, Id::new, 1)
        val w = Workshop.load(writer, bag, saves) { writer.internStyle(it, Id.new()) }
        val line = LabelInk.BLANK.plus(LabelInk.Stroke(0xFF102030.toInt(), 0.5f, floatArrayOf(1f, 2f, 5f, 2f)))
        val spine = BagInk.spineOf(book.id)
        fun piece(on: Id, kind: SurfaceKind, look: ObjectLook = ObjectLook(), ink: LabelInk = LabelInk.BLANK) = Decor.Piece(Decor.item(Id.new(), on, kind, look, MmSize(10.0, 8.0), 3.0, 4.0, 15f), ink)
        val photo = piece(book.id, SurfaceKind.PHOTO, ObjectLook(picture = "cafe"), line); val plain = piece(book.id, SurfaceKind.STICKER); val note = piece(spine, SurfaceKind.STICKY_NOTE, ink = line)
        val cover = Decor.NONE.plus(photo).plus(plain)
        w.setDecor(book.id, cover); w.setDecor(spine, Decor.NONE.plus(note))
        fun off() = w.takenOff(listOf(book.id))
        assertTrue(off().isEmpty())
        w.setDecor(book.id, Decor.NONE); assertEquals(listOf(photo.id), off().map { it.piece.id }, "not the plain sticker")
        w.undo(); assertTrue(off().isEmpty()); assertContentEquals(cover.encode(), w.contents.decorOn(book.id)?.bytes); w.redo()
        w.setDecor(spine, Decor.NONE); assertEquals(listOf(book.id, spine), off().map { it.wearer })
        assertTrue(w.takenOff(emptyList()).isEmpty(), "a deleted book keeps its own")
        // Long after undo has forgotten it, and in the next session.
        repeat(Workshop.HISTORY_DEPTH) { i -> w.standSpineOut(book.id, i % 2 == 0) }; sched.runAll()
        assertTrue(writer.unusedPictures(bag).isEmpty()); assertTrue(writer.wastebasketBytes(bag) >= 2_000_000)
        val next = Workshop.load(writer, bag, saves) { error("read only") }
        val back = next.takenOff(listOf(book.id)).first { it.wearer == book.id }
        assertContentEquals(Decor.NONE.plus(photo).encode(), Decor.NONE.plus(back.piece).encode(), "as it lay")
        assertEquals(line.strokes.map { it.id }, back.piece.ink.strokes.map { it.id }, "ink and all")
        next.putBack(back); next.putBack(back)
        assertEquals(listOf(photo.id), Decor.decode(next.contents.decorOn(book.id), book.id).pieces.map { it.id }); assertEquals(listOf(spine), next.takenOff(listOf(book.id)).map { it.wearer })
        next.disposeTakenOff(next.takenOff(listOf(book.id))); sched.runAll()
        assertTrue(next.takenOff(listOf(book.id)).isEmpty()); assertFalse(next.history.canUndo); assertNull(writer.kept(bag)[KeptOn(spine, Kept.TAKEN_OFF)])
        assertEquals(setOf(book.id), writer.db.query("SELECT DISTINCT wearer_id FROM bag_stroke WHERE surface_id <> wearer_id") { Id.fromBytes(it.bytes(0)) }.toSet(), "the ink on the note went with it")
    }
}
