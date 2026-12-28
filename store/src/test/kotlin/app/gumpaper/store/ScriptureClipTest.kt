package app.gumpaper.store

// Spec: XREF-05, CLIP-01, CLIP-04, CLIP-05, CLIP-08, CLIP-09, CLIP-10, CLIP-11, OBJECT-09, SAFE-09, SAFE-12, CLIP-14, PASTE-01, PASTE-02, PASTE-03, PASTE-05, ENG-16, OBJECT-17, OBJECT-18, OBJECT-19, OBJECT-20

import app.gumpaper.core.Id
import app.gumpaper.core.MmPoint
import app.gumpaper.core.MmSize
import app.gumpaper.core.StrokeCodec
import app.gumpaper.core.StrokePoints
import app.gumpaper.core.edit.Edit
import app.gumpaper.core.edit.EditCodec
import app.gumpaper.core.edit.History
import app.gumpaper.core.edit.Op
import app.gumpaper.core.model.Bag
import app.gumpaper.core.model.Book
import app.gumpaper.core.model.BookKind
import app.gumpaper.core.model.BrushStyle
import app.gumpaper.core.model.CutEdge
import app.gumpaper.core.model.CutShape
import app.gumpaper.core.model.FrameStyle
import app.gumpaper.core.model.InkPortion
import app.gumpaper.core.model.Mark
import app.gumpaper.core.model.ObjectLook
import app.gumpaper.core.model.PastedText
import app.gumpaper.core.model.PrintedClip
import app.gumpaper.core.model.ScriptureClip
import app.gumpaper.core.model.Surface
import app.gumpaper.core.model.SurfaceKind
import app.gumpaper.core.model.ToolType
import app.gumpaper.text.layout.BibleBinding
import app.gumpaper.text.layout.BibleBindingJson
import app.gumpaper.text.layout.NotebookBinding
import java.io.File
import java.nio.file.Files
import kotlin.test.Test
import kotlin.test.assertContentEquals
import kotlin.test.assertEquals
import kotlin.test.assertNotNull
import kotlin.test.assertNull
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

    @Test fun `OBJECT-20 a clipping's shape, edge and frame are saved, follow its size and undo in one step`() {
        val path = File(dir, "look.db").path
        val wdb = JdbcDb(path)
        Schema.migrator.migrate(wdb) { error("fresh") }
        val writer = Store(wdb)
        val bag = Bag(Id.new(), t).also(writer::insertBag)
        val book = Book(Id.new(), bag.id, BookKind.BIBLE, null, t).also(writer::insertBook)
        val scroll = Surface(Id.new(), book.id, SurfaceKind.BOUND_SCROLL, orderKey = "b", size = MmSize(150.0, 2000.0), createdAt = t, modifiedAt = t)
        writer.insertSurface(scroll)
        val reader = Store(JdbcDb(path)); val sched = Sched()
        val doc = Document(reader, SaveQueue(writer, sched), History(book.id, 100), clock = { t })
        val plain = clipOn(book.id, scroll.id)
        doc.perform(Edit(Id.new(), book.id, listOf(Op.AddClipping(plain))))

        val look = ObjectLook(shape = CutShape.ROUNDED, edge = CutEdge.TORN, frame = FrameStyle.MAT, frameMm = 6.0, frameArgb = 0xFF2B2A28.toInt(), seed = 7)
        val framed = plain.looking(look)
        assertEquals(plain.xMm, framed.xMm); assertEquals(plain.surface.size, framed.surface.size)
        assertTrue(framed.visible.minX < 0 && framed.visible.width > plain.widthMm + 8, "the frame lies outside the words")
        val edit = Edit(Id.new(), book.id, listOf(Op.SetClipping(plain, framed)))
        assertEquals(framed, (EditCodec.decode(EditCodec.encode(edit)).ops.single() as Op.SetClipping).to)
        doc.perform(edit); sched.runAll()
        assertEquals(framed, reader.clipById(plain.id))

        // Its text set again at another width: the frame follows the new size.
        val wider = framed.sized(MmSize(80.0, 14.0))
        assertEquals(look, wider.look); assertEquals(framed.visible.width + 20, wider.visible.width, 2.5)

        assertTrue(doc.undo()); sched.runAll()
        assertEquals(plain, reader.clipById(plain.id), "one undo takes the whole look off")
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

    @Test fun `WU-25 page copies and deletes, notebook trash and Bible disposal keep clippings honest`() {
        val path = File(dir, "life.db").path
        val wdb = JdbcDb(path)
        Schema.migrator.migrate(wdb) { error("fresh") }
        val writer = Store(wdb)
        val bag = Bag(Id.new(), t).also(writer::insertBag)
        val source = Id.new()
        val bible = Book(Id.new(), bag.id, BookKind.BIBLE, source, t).also(writer::insertBook)
        writer.putBinding(bible.id, BibleBindingJson.encode(BibleBinding()), t)
        val draft = NotebookShelf.newDraft(writer, bag.id, NotebookBinding(), t, Id::new)
        val p1 = NotebookShelf.bind(writer, draft.id, t, Id::new)
        val reader = Store(JdbcDb(path))
        val sched = Sched()
        val doc = Document(reader, SaveQueue(writer, sched), History(draft.id, 100), clock = { t })
        val clip = ScriptureClip(
            Surface(Id.new(), draft.id, SurfaceKind.SCRIPTURE_CLIPPING, parent = p1.id, orderKey = "", size = MmSize(60.0, 18.5), createdAt = t, modifiedAt = t),
            sourceBook = bible.id, bookCode = "PSA", fromChapter = 23, fromVerse = 1, toChapter = 23, toVerse = 6, xMm = 4.0, yMm = 12.5, taped = true,
        )
        doc.perform(Edit(Id.new(), draft.id, listOf(Op.AddClipping(clip))))
        // Handwriting on the clipping.
        val style = writer.internStyle(BrushStyle(ToolType.PEN, 0xFF203040.toInt(), 0.5f), Id.new())
        val pts = StrokePoints(floatArrayOf(0f, 3f), floatArrayOf(0f, 1f), null, null)
        val mark = Mark(Id.new(), Id.new(), style)
        doc.perform(Edit(mark.action, draft.id, listOf(Op.AddMark(mark, listOf(InkPortion(Id.new(), mark.id, clip.id, MmPoint(2.0, 2.0), pts.bounds().offset(2.0, 2.0).outset(0.5), StrokeCodec.encode(pts)))))))
        fun stored() = doc.surfaces(draft.id, SurfaceKind.PAGE)
        assertTrue(NotebookShelf.hasInk(doc, draft.id, p1.id), "a page with a clipping asks before deleting")

        // CLIP-10: a duplicated page's clipping is its own copy, with its own label and handwriting.
        NotebookShelf.duplicate(doc, draft.id, stored(), p1.id, t, Id::new)
        val p2 = stored()[1]
        val copy = doc.clipsOn(p2.id).single()
        assertTrue(copy.id != clip.id)
        assertEquals(1, doc.inkIn(copy.id, NotebookShelf.EVERYWHERE).size)
        assertEquals(2, doc.clipsFrom(bible.id).size, "two backlinks")

        // CLIP-09: deleting the page takes its clipping off; undo brings the label back.
        NotebookShelf.delete(doc, draft.id, stored(), p2.id)
        assertEquals(listOf(clip.id), doc.clipsFrom(bible.id).map { it.id })
        doc.undo()
        assertEquals(2, doc.clipsFrom(bible.id).size)
        sched.runAll()

        // Trashing the notebook hides its backlinks (StudyScreen filters by the book); restore and dispose.
        NotebookShelf.trash(writer, draft.id, t + 1)
        assertEquals(listOf(draft.id), NotebookShelf.trashed(writer, bag.id).map { it.id })
        assertTrue(NotebookShelf.notebooks(writer, bag.id).isEmpty())
        NotebookShelf.restore(writer, draft.id)
        assertTrue(NotebookShelf.trashed(writer, bag.id).isEmpty())
        assertEquals(2, BibleShelf.clippingsElsewhere(writer, bible.id), "the Bible's delete warning counts them")

        // CLIP-11: the source Bible thrown away leaves standalone text with its look and reference.
        writer.setBookTrashed(bible.id, t + 2)
        BibleShelf.dispose(writer, writer.books(bag.id).first { it.id == bible.id })
        val ghost = BibleShelf.ghost(writer, bible.id)!!
        assertEquals(source, ghost.first)
        assertEquals(2, writer.clipsFrom(bible.id).size, "the clippings stay")

        NotebookShelf.trash(writer, draft.id, t + 3)
        NotebookShelf.dispose(writer, writer.books(bag.id).first { it.id == draft.id })
        assertTrue(writer.clipsFrom(bible.id).isEmpty(), "disposal removes them")
    }

    @Test fun `OBJECT-09 the last placed or moved clipping lies on top and send to back puts one beneath, saved and undoable`() {
        val path = File(dir, "z.db").path
        val wdb = JdbcDb(path)
        Schema.migrator.migrate(wdb) { error("fresh") }
        val writer = Store(wdb)
        val bag = Bag(Id.new(), t).also(writer::insertBag)
        val book = Book(Id.new(), bag.id, BookKind.NOTEBOOK, null, t).also(writer::insertBook)
        val page = Surface(Id.new(), book.id, SurfaceKind.PAGE, orderKey = "a", size = MmSize(148.0, 210.0), createdAt = t, modifiedAt = t).also(writer::insertSurface)
        val reader = Store(JdbcDb(path))
        val sched = Sched()
        val doc = Document(reader, SaveQueue(writer, sched), History(book.id, 100), clock = { t })
        fun at(ms: Long) = clipOn(book.id, page.id).let { c -> c.copy(surface = c.surface.copy(createdAt = ms, modifiedAt = ms)) }
        val a = at(t); val b = at(t + 1); val c = at(t + 2)
        for (x in listOf(a, b, c)) doc.perform(Edit(Id.new(), book.id, listOf(Op.AddClipping(x))))
        sched.runAll()
        assertEquals(listOf(a, b, c).map { it.id }, doc.clipsOn(page.id).map { it.id }, "placed in order, the last on top")

        // Moving a brings it to the top.
        val aMoved = a.copy(surface = a.surface.copy(orderKey = ScriptureClip.stackKeyOf(t + 10)), xMm = 30.0)
        doc.perform(Edit(Id.new(), book.id, listOf(Op.SetClipping(a, aMoved)))); sched.runAll()
        assertEquals(listOf(b, c, a).map { it.id }, reader.clipsOn(page.id).sortedWith(ScriptureClip.STACK).map { it.id })

        // Send c to the back: beneath b, the lowest.
        val low = doc.clipsOn(page.id).minOf { ScriptureClip.stackValue(it.stackKey) }
        val cBack = c.copy(surface = c.surface.copy(orderKey = ScriptureClip.stackKeyOf(low - 1)))
        doc.perform(Edit(Id.new(), book.id, listOf(Op.SetClipping(c, cBack)))); sched.runAll()
        assertEquals(listOf(c, b, a).map { it.id }, doc.clipsOn(page.id).map { it.id })
        assertEquals(cBack.surface.orderKey, reader.clipById(c.id)!!.surface.orderKey, "saved")
        assertTrue(doc.undo()); sched.runAll()
        assertEquals(listOf(b, c, a).map { it.id }, doc.clipsOn(page.id).map { it.id }, "undo puts it back")
    }

    @Test fun `SetClipping round-trips through the undo log with the taped flag`() {
        val clip = clipOn(Id.new(), Id.new())
        val to = clip.copy(taped = true, xMm = 3.0)
        val back = EditCodec.decode(EditCodec.encode(Edit(Id.new(), Id.new(), listOf(Op.SetClipping(clip, to)))))
        val op = back.ops.single() as Op.SetClipping
        assertEquals(clip, op.from); assertEquals(to, op.to)
        assertEquals(setOf(clip.parent, clip.id), Edit(Id.new(), Id.new(), listOf(Op.SetClipping(clip, to))).touchedSurfaces())
    }

    @Test fun `PASTE-05 pasted text keeps its own frozen layout, links to no Bible, is shared by copies and goes with its notebook`() {
        val path = File(dir, "paste.db").path
        val wdb = JdbcDb(path)
        Schema.migrator.migrate(wdb) { error("fresh") }
        val writer = Store(wdb)
        val bag = Bag(Id.new(), t).also(writer::insertBag)
        val draft = NotebookShelf.newDraft(writer, bag.id, NotebookBinding(), t, Id::new)
        val p1 = NotebookShelf.bind(writer, draft.id, t, Id::new)
        val reader = Store(JdbcDb(path))
        val sched = Sched()
        val saves = SaveQueue(writer, sched)
        val doc = Document(reader, saves, History(draft.id, 100), clock = { t })

        val text = PastedText(Id.new(), draft.id, byteArrayOf(1, 2), byteArrayOf(3, 4, 5), """{"family":"literata"}""")
        val clip = ScriptureClip.ofPasted(
            Surface(Id.new(), draft.id, SurfaceKind.TEXT_CLIPPING, parent = p1.id, orderKey = "", size = MmSize(90.0, 300.0), createdAt = t, modifiedAt = t), text.id, 5.0, 6.0)
        saves.submit(PendingWrite("pasted text") { it.insertPastedText(text) })
        doc.perform(Edit(Id.new(), draft.id, listOf(Op.AddClipping(clip))))
        sched.runAll()
        assertEquals(listOf(clip), reader.clipsOn(p1.id))
        val back = assertNotNull(reader.pastedText(text.id))
        assertContentEquals(text.content, back.content); assertContentEquals(text.layout, back.layout); assertEquals(text.look, back.look)

        // It moves and scales like any clipping, and undo and redo leave its words alone.
        val moved = clip.copy(xMm = 30.0, rotDeg = 5f, scale = 0.7f, taped = true)
        doc.perform(Edit(Id.new(), draft.id, listOf(Op.SetClipping(clip, moved)))); sched.runAll()
        assertEquals(listOf(moved), reader.clipsOn(p1.id))
        doc.undo(); doc.undo(); sched.runAll()
        assertTrue(reader.clipsOn(p1.id).isEmpty())
        doc.redo(); sched.runAll()
        assertEquals(listOf(clip), reader.clipsOn(p1.id))
        assertNotNull(reader.pastedText(text.id))

        val pages = doc.surfaces(draft.id, SurfaceKind.PAGE)
        NotebookShelf.duplicate(doc, draft.id, pages, p1.id, t, Id::new); sched.runAll()
        val copy = doc.clipsOn(doc.surfaces(draft.id, SurfaceKind.PAGE)[1].id).single()
        assertEquals(text.id, copy.pasted)

        val before = writer.wastebasketBytes(bag.id)
        NotebookShelf.trash(writer, draft.id, t + 1)
        assertTrue(writer.wastebasketBytes(bag.id) >= before + 5, "the wastebasket counts its words")
        NotebookShelf.dispose(writer, writer.books(bag.id).first { it.id == draft.id })
        assertNull(writer.pastedText(text.id))
    }

    @Test fun `CLIP-14 PASTE-03 rewording and finishing a clipping are saved, one undo step each`() {
        val path = File(dir, "finish.db").path
        val wdb = JdbcDb(path)
        Schema.migrator.migrate(wdb) { error("fresh") }
        val writer = Store(wdb)
        val bag = Bag(Id.new(), t).also(writer::insertBag)
        val draft = NotebookShelf.newDraft(writer, bag.id, NotebookBinding(), t, Id::new)
        val p1 = NotebookShelf.bind(writer, draft.id, t, Id::new)
        val reader = Store(JdbcDb(path))
        val sched = Sched()
        val saves = SaveQueue(writer, sched)
        val doc = Document(reader, saves, History(draft.id, 100), clock = { t })
        fun step(from: ScriptureClip, to: ScriptureClip) { doc.perform(Edit(Id.new(), draft.id, listOf(Op.SetClipping(from, to)))); sched.runAll() }

        val passage = clipOn(draft.id, p1.id).copy(unfinished = true)
        doc.perform(Edit(Id.new(), draft.id, listOf(Op.AddClipping(passage))))
        // Another book's verses: the whole of what it says is saved, not only the verse numbers.
        val psalm = passage.copy(bookCode = "PSA", fromChapter = 23, fromVerse = 1, toChapter = 23, toVerse = 6)
        step(passage, psalm)
        assertEquals(listOf(psalm), reader.clipsOn(p1.id))
        val finished = psalm.copy(unfinished = false)
        step(psalm, finished)
        assertEquals(listOf(finished), reader.clipsOn(p1.id))
        doc.undo(); sched.runAll()
        assertEquals(listOf(psalm), reader.clipsOn(p1.id), "undo makes it loose again")
        doc.redo(); sched.runAll()
        assertEquals(listOf(finished), reader.clipsOn(p1.id))

        // Rewording pasted text points it at another row; undo finds the one it had.
        val words = listOf(byteArrayOf(1), byteArrayOf(2)).map { PastedText(Id.new(), draft.id, it, it, "{}") }
        words.forEach { w -> saves.submit(PendingWrite("pasted text") { it.insertPastedText(w) }) }
        val quote = ScriptureClip.ofPasted(
            Surface(Id.new(), draft.id, SurfaceKind.TEXT_CLIPPING, parent = p1.id, orderKey = "", size = MmSize(90.0, 30.0), createdAt = t, modifiedAt = t), words[0].id, 5.0, 6.0).copy(unfinished = true)
        doc.perform(Edit(Id.new(), draft.id, listOf(Op.AddClipping(quote))))
        step(quote, quote.copy(pasted = words[1].id))
        assertEquals(words[1].id, reader.clipsOn(p1.id).first { it.id == quote.id }.pasted)
        doc.undo(); sched.runAll()
        assertEquals(quote, reader.clipsOn(p1.id).first { it.id == quote.id })
    }

    @Test fun `ENG-01 a finished clipping keeps the lines it was printed with, and undo makes it loose again`() {
        val path = File(dir, "printed.db").path
        val db = JdbcDb(path); db.exec("PRAGMA foreign_keys = ON"); Schema.migrator.migrate(db) { error("fresh") }
        val writer = Store(db)
        val bag = Bag(Id.new(), t).also(writer::insertBag)
        val bible = Book(Id.new(), bag.id, BookKind.BIBLE, null, t).also(writer::insertBook)
        val book = Book(Id.new(), bag.id, BookKind.NOTEBOOK, null, t).also(writer::insertBook)
        val page = Surface(Id.new(), book.id, SurfaceKind.PAGE, orderKey = "a", size = MmSize(148.0, 210.0), createdAt = t, modifiedAt = t).also(writer::insertSurface)
        val reader = Store(JdbcDb(path)); val sched = Sched(); val saves = SaveQueue(writer, sched)
        val doc = Document(reader, saves, History(book.id, 100), clock = { t })
        val loose = clipOn(book.id, page.id).copy(sourceBook = bible.id, unfinished = true)
        doc.perform(Edit(Id.new(), book.id, listOf(Op.AddClipping(loose))))
        val row = PrintedClip(Id.new(), book.id, byteArrayOf(4, 5, 6))
        saves.submit(PendingWrite("printed clipping") { it.insertPrintedClip(row) })
        val done = loose.copy(unfinished = false, printed = row.id)
        doc.perform(Edit(Id.new(), book.id, listOf(Op.SetClipping(loose, done)))); sched.runAll()

        assertEquals(done, reader.clipsOn(page.id).single())
        assertTrue(row.layout.contentEquals(reader.printedClip(row.id)!!.layout))
        assertEquals(listOf(done), reader.clipsFrom(bible.id))
        doc.undo(); sched.runAll()
        assertEquals(loose, reader.clipsOn(page.id).single())
        doc.redo(); sched.runAll()
        assertEquals(done, reader.clipsOn(page.id).single())
        // Its lines go with the book it lies in, not with the Bible it was cut from.
        writer.disposeBook(bible.id)
        assertEquals(done, reader.clipsOn(page.id).single())
        writer.disposeBook(book.id)
        assertNull(reader.printedClip(row.id))
        assertEquals(0L, db.queryOne("SELECT COUNT(*) FROM passage") { it.long(0) })
        reader.db.close(); db.close()
    }

    @Test fun `CLIP-14 clippings on pages from before finishing count as finished`() {
        val path = File(dir, "old.db").path
        JdbcDb(path).use { db ->
            Migrator(Schema.migrations.filter { it.to <= 16 }).migrate(db) { error("unused") }
            db.exec("PRAGMA foreign_keys = OFF")
            db.exec("INSERT INTO scripture_clip(surface_id, parent_id, source_book_id, book_code, from_chapter, from_verse, to_chapter, to_verse, x_mm, y_mm, rot_deg, scale) VALUES (?, ?, ?, 'JOB', 1, 1, 1, 2, 0, 0, 0, 1)", byteArrayOf(1), byteArrayOf(3), byteArrayOf(2))
        }
        JdbcDb(path).use { db ->
            Schema.migrator.migrate(db) { File(dir, "snap-old.db").path }
            assertEquals(listOf(0L), db.query("SELECT unfinished FROM clipping") { it.long(0) })
        }
    }

    @Test fun `edits written before pasted text still decode`() {
        val clip = clipOn(Id.new(), Id.new()).copy(taped = true)
        val eight = EditCodec.encode(Edit(Id.new(), Id.new(), listOf(Op.AddClipping(clip))))
        assertEquals(clip, (EditCodec.decode(eight).ops.single() as Op.AddClipping).clip)
        // Format 8 says whether the text was pasted before the verses, not after the taped flag, and adds its printed lines.
        val lies = eight.size - LYING; val verses = lies - 1 - VERSES
        val now = eight.copyOfRange(0, verses - 1) + eight.copyOfRange(verses, lies - 1) + eight.copyOfRange(lies, eight.size - 1 - EMPTY_BLOB) + 0 + eight.copyOfRange(eight.size - 1 - EMPTY_BLOB, eight.size)
        now[0] = 7
        // Format 3 ended a clipping at its taped flag; format 4 adds one "no pasted text" byte,
        // format 5 its look (an empty text for a plain one: just its length), and format 7 whether
        // it is unfinished, so everything from before that is finished.
        val six = now.copyOf(now.size - 1).also { it[0] = 6 }
        assertEquals(clip, (EditCodec.decode(six).ops.single() as Op.AddClipping).clip)
        val four = now.copyOf(six.size - EMPTY_BLOB).also { it[0] = 4 }
        val old = now.copyOf(four.size - 1).also { it[0] = 3 }
        assertEquals(clip, (EditCodec.decode(four).ops.single() as Op.AddClipping).clip)
        assertEquals(clip, (EditCodec.decode(old).ops.single() as Op.AddClipping).clip)
        assertEquals(clip, (EditCodec.decode(now).ops.single() as Op.AddClipping).clip)
        val pasted = ScriptureClip.ofPasted(clip.surface.copy(kind = SurfaceKind.TEXT_CLIPPING), Id.new(), 1.0, 2.0)
        assertEquals(pasted, (EditCodec.decode(EditCodec.encode(Edit(Id.new(), Id.new(), listOf(Op.RemoveClipping(pasted))))).ops.single() as Op.RemoveClipping).clip)
    }

    private companion object { const val EMPTY_BLOB = 4
        /** Bytes of where a clipping lies, its taped flag, an empty look and whether it is unfinished; and of its Bible and verses in JOB. */
        const val LYING = 31; const val VERSES = 29
    }
}
