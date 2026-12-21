package app.gumpaper.store

// Spec: NOTE-03, NOTE-04, NOTE-05, CREATE-03, CREATE-05, CREATE-06, SAFE-02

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
import app.gumpaper.core.model.BrushStyle
import app.gumpaper.core.model.InkPortion
import app.gumpaper.core.model.Mark
import app.gumpaper.core.model.SurfaceKind
import app.gumpaper.core.model.ToolType
import app.gumpaper.text.layout.NotebookBinding
import app.gumpaper.text.layout.NotebookBindingJson
import app.gumpaper.text.layout.PageSize
import java.io.File
import java.nio.file.Files
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertFalse
import kotlin.test.assertNull
import kotlin.test.assertTrue

class NotebookShelfTest {
    private val dir: File = Files.createTempDirectory("gp-nb").toFile()
    private val t = 1_765_000_000_000L

    private class Sched : Scheduler {
        val queue = ArrayList<() -> Unit>()
        override fun schedule(delayMs: Long, task: () -> Unit) { queue += task }
        fun runAll() { while (queue.isNotEmpty()) queue.removeAt(0)() }
    }

    private class Setup(val writer: Store, val reader: Store, val sched: Sched, val bag: Bag, val style: Id) {
        fun doc(book: Id) = Document(reader, SaveQueue(writer, sched), History(book, 100), clock = { 0L })
    }

    private fun setup(): Setup {
        val path = File(dir, "n.db").path
        val wdb = JdbcDb(path)
        Schema.migrator.migrate(wdb) { error("fresh") }
        val writer = Store(wdb)
        val bag = Bag(Id.new(), t).also(writer::insertBag)
        val style = writer.internStyle(BrushStyle(ToolType.PEN, 0xFF203040.toInt(), 0.5f), Id.new())
        return Setup(writer, Store(JdbcDb(path)), Sched(), bag, style)
    }

    private fun stroke(doc: Document, style: Id, page: Id, before: List<Op> = emptyList()): Edit {
        val pts = StrokePoints(floatArrayOf(0f, 3f, 6f), floatArrayOf(0f, 1f, 0f), null, null)
        val mark = Mark(Id.new(), Id.new(), style)
        val p = InkPortion(Id.new(), mark.id, page, MmPoint(10.0, 10.0), pts.bounds().offset(10.0, 10.0).outset(0.5), StrokeCodec.encode(pts))
        return Edit(mark.action, doc.history.workspace, before + Op.AddMark(mark, listOf(p))).also(doc::perform)
    }

    @Test fun draftsSaveUntilBoundThenFreeze() {
        val s = setup()
        val book = NotebookShelf.newDraft(s.writer, s.bag.id, NotebookBinding(), t, Id::new)
        assertEquals(listOf(book.id), NotebookShelf.drafts(s.writer, s.bag.id).map { it.id })
        assertTrue(NotebookShelf.notebooks(s.writer, s.bag.id).isEmpty())
        NotebookShelf.saveDraft(s.writer, book.id, NotebookBinding().withSize(PageSize.A4).withLandscape(true).copy(ruling = "grid"))
        val first = NotebookShelf.bind(s.writer, book.id, t, Id::new)
        assertEquals(MmSize(297.0, 210.0), first.size, "A4 landscape")
        assertEquals("grid", NotebookShelf.binding(s.writer, book.id)!!.ruling)
        assertEquals(listOf(book.id), NotebookShelf.notebooks(s.writer, s.bag.id).map { it.id })
        assertFailsWith<IllegalArgumentException> { NotebookShelf.saveDraft(s.writer, book.id, NotebookBinding()) }
        assertFailsWith<IllegalArgumentException> { NotebookShelf.bind(s.writer, book.id, t, Id::new) }
        // Covers stay decoratable (CREATE-07).
        NotebookShelf.restyleCover(s.writer, book.id, coverArgb = 0xFF112233.toInt())
        assertEquals(0xFF112233.toInt(), NotebookShelf.binding(s.writer, book.id)!!.coverArgb)
        assertEquals("grid", NotebookShelf.binding(s.writer, book.id)!!.ruling)
    }

    @Test fun sizesAndInfiniteCanvases() {
        assertEquals(MmSize(105.0, 148.0), NotebookBinding().withSize(PageSize.A6).surfaceSize)
        assertEquals(MmSize(420.0, 297.0), NotebookBinding().withLandscape(true).withSize(PageSize.A3).surfaceSize)
        assertEquals(MmSize(250.0, 160.0), NotebookBinding().withSize(PageSize.SCREEN, MmSize(160.0, 250.0)).surfaceSize, "screen is landscape")
        val infinite = NotebookBinding(paged = false, widthMm = 300.0, heightMm = null)
        assertNull(infinite.surfaceSize)
        val back = NotebookBindingJson.decode(NotebookBindingJson.encode(infinite))
        assertEquals(infinite, back, "null (infinite) survives the round trip")
        assertEquals(NotebookBinding(), NotebookBindingJson.decode("{}"), "missing keys take defaults")
        val s = setup()
        val book = NotebookShelf.newDraft(s.writer, s.bag.id, NotebookBinding(paged = false, widthMm = null, heightMm = null), t, Id::new)
        val canvas = NotebookShelf.bind(s.writer, book.id, t, Id::new)
        assertNull(canvas.size)
        val doc = s.doc(book.id)
        val pages = NotebookShelf.pages(doc, book.id, NotebookShelf.binding(s.writer, book.id)!!, null, t, Id::new)
        assertNull(pages.waiting, "a continuous notebook has no waiting page")
        assertEquals(listOf(canvas.id), pages.all.map { it.id })
    }

    @Test fun aBlankPageAlwaysWaitsAndWritingStoresIt() {
        val s = setup()
        val book = NotebookShelf.newDraft(s.writer, s.bag.id, NotebookBinding(), t, Id::new)
        val first = NotebookShelf.bind(s.writer, book.id, t, Id::new)
        val doc = s.doc(book.id)
        val b = NotebookShelf.binding(s.writer, book.id)!!
        var pages = NotebookShelf.pages(doc, book.id, b, null, t, Id::new)
        assertEquals(2, pages.all.size)
        val waiting = pages.waiting!!
        // The same waiting page is kept while it is still after the last.
        assertEquals(waiting.id, NotebookShelf.pages(doc, book.id, b, waiting, t, Id::new).waiting!!.id)
        stroke(doc, s.style, waiting.id, NotebookShelf.materialize(pages, waiting.id))
        pages = NotebookShelf.pages(doc, book.id, b, waiting, t, Id::new)
        assertEquals(listOf(first.id, waiting.id), pages.stored.map { it.id })
        assertFalse(pages.waiting!!.id == waiting.id, "a new blank page waits after it")
        // Undo takes the page and its stroke away in one step.
        doc.undo()
        assertEquals(listOf(first.id), doc.surfaces(book.id, SurfaceKind.PAGE).map { it.id })
        doc.redo()
        s.sched.runAll()
        assertEquals(listOf(first.id, waiting.id), s.reader.surfaces(book.id).map { it.id }, "saved")
        assertEquals(emptyList(), NotebookShelf.materialize(NotebookShelf.pages(doc, book.id, b, null, t, Id::new), first.id))
    }

    @Test fun reorderDuplicateAndDeleteAreUndoable() {
        val s = setup()
        val book = NotebookShelf.newDraft(s.writer, s.bag.id, NotebookBinding(), t, Id::new)
        val p1 = NotebookShelf.bind(s.writer, book.id, t, Id::new)
        val doc = s.doc(book.id)
        val b = NotebookShelf.binding(s.writer, book.id)!!
        fun stored() = doc.surfaces(book.id, SurfaceKind.PAGE)
        fun addPage(): Id { val w = NotebookShelf.pages(doc, book.id, b, null, t, Id::new); doc.perform(Edit(Id.new(), book.id, NotebookShelf.materialize(w, w.waiting!!.id))); return w.waiting!!.id }
        val p2 = addPage(); val p3 = addPage()
        stroke(doc, s.style, p2)
        assertEquals(listOf(p1.id, p2, p3), stored().map { it.id })

        NotebookShelf.move(doc, book.id, stored(), p3, before = p1.id)
        assertEquals(listOf(p3, p1.id, p2), stored().map { it.id })
        NotebookShelf.move(doc, book.id, stored(), p3, before = null)
        assertEquals(listOf(p1.id, p2, p3), stored().map { it.id })
        doc.undo()
        assertEquals(listOf(p3, p1.id, p2), stored().map { it.id })
        doc.redo()

        // Duplicate copies the page with its ink, right after it.
        NotebookShelf.duplicate(doc, book.id, stored(), p2, t, Id::new)
        val dup = stored()[2].id
        assertEquals(listOf(p1.id, p2, dup, p3), stored().map { it.id })
        assertTrue(NotebookShelf.hasInk(doc, dup))
        assertFalse(doc.inkIn(dup, NotebookShelf.EVERYWHERE).single().portion.mark == doc.inkIn(p2, NotebookShelf.EVERYWHERE).single().portion.mark, "copies are new marks")

        // Delete takes the ink and the page as one step; undo brings both back.
        assertTrue(NotebookShelf.hasInk(doc, p2))
        NotebookShelf.delete(doc, book.id, stored(), p2)
        assertEquals(listOf(p1.id, dup, p3), stored().map { it.id })
        assertFalse(NotebookShelf.hasInk(doc, p2))
        s.sched.runAll()
        assertNull(s.reader.surfaceById(p2), "deleted on disk")
        doc.undo()
        assertEquals(listOf(p1.id, p2, dup, p3), stored().map { it.id })
        assertTrue(NotebookShelf.hasInk(doc, p2))
        s.sched.runAll()
        assertEquals(1, s.reader.inkIn(p2, NotebookShelf.EVERYWHERE).size, "restored on disk with its ink")
        assertFalse(NotebookShelf.hasInk(doc, p3), "a blank page is deleted without asking")
    }

    @Test fun pageEditsSurviveTheUndoLog() {
        val s = setup()
        val book = NotebookShelf.newDraft(s.writer, s.bag.id, NotebookBinding(), t, Id::new)
        val p1 = NotebookShelf.bind(s.writer, book.id, t, Id::new)
        val e = Edit(Id.new(), book.id, listOf(Op.AddSurface(p1.copy(id = Id.new(), orderKey = "n")), Op.SetSurfaceOrder(p1.id, "m", "a"), Op.RemoveSurface(p1)))
        val back = EditCodec.decode(EditCodec.encode(e))
        assertEquals(3, back.ops.size)
        assertEquals("a", (back.ops[1] as Op.SetSurfaceOrder).to)
        assertEquals(p1.size, (back.ops[2] as Op.RemoveSurface).surface.size)
    }

    @Test fun duplicatingANotebookCopiesSettingsNotContent() {
        val s = setup()
        val book = NotebookShelf.newDraft(s.writer, s.bag.id, NotebookBinding(ruling = "dots"), t, Id::new)
        NotebookShelf.bind(s.writer, book.id, t, Id::new)
        val copy = NotebookShelf.draftLike(s.writer, s.writer.books(s.bag.id).first { it.id == book.id }, t, Id::new)
        assertEquals("dots", NotebookShelf.binding(s.writer, copy.id)!!.ruling)
        assertTrue(s.writer.surfaces(copy.id).isEmpty())
        assertEquals(listOf(copy.id), NotebookShelf.drafts(s.writer, s.bag.id).map { it.id })
    }

    @Test fun orderKeysBetween() {
        val keys = mutableListOf("m")
        val r = java.util.Random(4)
        repeat(300) {
            val i = r.nextInt(keys.size + 1)
            val k = OrderKeys.between(keys.getOrNull(i - 1), keys.getOrNull(i))
            assertTrue((keys.getOrNull(i - 1) ?: "") < k && (keys.getOrNull(i)?.let { k < it } ?: true), "$k between ${keys.getOrNull(i - 1)} and ${keys.getOrNull(i)}")
            keys.add(i, k)
        }
        assertEquals(keys.sorted(), keys)
    }
}
