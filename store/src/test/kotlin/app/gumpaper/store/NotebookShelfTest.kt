package app.gumpaper.store

// Spec: NOTE-03, NOTE-04, NOTE-05, NOTE-06, NOTE-07, NOTE-08, NOTE-09, CREATE-03, CREATE-05, CREATE-06, SAFE-02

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
import app.gumpaper.core.model.Bag
import app.gumpaper.core.model.BrushStyle
import app.gumpaper.core.model.Heading
import app.gumpaper.core.model.InkPortion
import app.gumpaper.core.model.Mark
import app.gumpaper.core.model.Surface
import app.gumpaper.core.model.SurfaceKind
import app.gumpaper.core.model.ToolType
import app.gumpaper.core.notes.Contents
import app.gumpaper.text.layout.NotebookBinding
import app.gumpaper.text.layout.NotebookBindingJson
import app.gumpaper.text.layout.PageSize
import java.io.File
import java.nio.file.Files
import java.util.Random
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

    @Test fun sizesAndEndlessPages() {
        assertEquals(MmSize(105.0, 148.0), NotebookBinding().withSize(PageSize.A6).surfaceSize)
        assertEquals(MmSize(420.0, 297.0), NotebookBinding().withLandscape(true).withSize(PageSize.A3).surfaceSize)
        assertEquals(MmSize(250.0, 160.0), NotebookBinding().withSize(PageSize.SCREEN, MmSize(160.0, 250.0)).surfaceSize, "screen is landscape")
        val infinite = NotebookBinding(widthMm = 300.0, heightMm = null)
        assertNull(infinite.surfaceSize)
        val back = NotebookBindingJson.decode(NotebookBindingJson.encode(infinite))
        assertEquals(infinite, back, "null (infinite) survives the round trip")
        assertEquals(NotebookBinding(), NotebookBindingJson.decode("{}"), "missing keys take defaults")
        val s = setup()
        val book = NotebookShelf.newDraft(s.writer, s.bag.id, NotebookBinding(widthMm = null, heightMm = null), t, Id::new)
        val first = NotebookShelf.bind(s.writer, book.id, t, Id::new)
        assertNull(first.size)
        val doc = s.doc(book.id)
        val pages = NotebookShelf.pages(doc, book.id, NotebookShelf.binding(s.writer, book.id)!!, null, t, Id::new)
        assertEquals(first.id, pages.stored.single().id)
        assertNull(pages.waiting!!.size, "the blank page after it is endless too")
    }

    /** Going through pages is a way of looking: endless ones are always turned, others as chosen, also once bound (NOTE-11, NOTE-12). */
    @Test fun pagesAreTurnedOrScrolled() {
        assertFalse(NotebookBinding().turned)
        assertFalse(NotebookBinding(widthMm = null).turned, "endless only to the right")
        assertTrue(NotebookBinding(heightMm = null).turned)
        val s = setup()
        val book = NotebookShelf.newDraft(s.writer, s.bag.id, NotebookBinding(ruling = "dots"), t, Id::new)
        NotebookShelf.bind(s.writer, book.id, t, Id::new)
        NotebookShelf.showOnePage(s.writer, book.id, true)
        assertEquals(NotebookBinding(ruling = "dots", onePage = true), NotebookShelf.binding(s.writer, book.id))
        assertEquals(1, NotebookShelf.notebooks(s.writer, s.bag.id).size, "still bound")
    }

    /** Version 1.0 also made notebooks of one canvas: each opens on it alone, as its first page. */
    @Test fun aCanvasFromVersion1IsAFirstPage() {
        val endless = NotebookBindingJson.decode("""{"kind":"notebook","paged":false,"widthMm":null,"heightMm":null}""")
        assertTrue(endless.turned); assertNull(endless.surfaceSize)
        val sheet = NotebookBindingJson.decode("""{"kind":"notebook","paged":false,"widthMm":300.0,"heightMm":200.0}""")
        assertTrue(sheet.onePage); assertEquals(MmSize(300.0, 200.0), sheet.surfaceSize)
        assertFalse(NotebookBindingJson.decode("""{"kind":"notebook","paged":true}""").onePage)
        assertEquals(sheet, NotebookBindingJson.decode(NotebookBindingJson.encode(sheet)))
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

    /** Pages that were written on and emptied piled up at the end (owner, 2026-12-27): one blank page waits, never more. */
    @Test fun emptiedPagesAtTheEndLeaveOneBlankPage() {
        val s = setup()
        val book = NotebookShelf.newDraft(s.writer, s.bag.id, NotebookBinding(), t, Id::new)
        val first = NotebookShelf.bind(s.writer, book.id, t, Id::new)
        val doc = s.doc(book.id); val b = NotebookShelf.binding(s.writer, book.id)!!
        fun ids(seen: Id? = null) = NotebookShelf.pages(doc, book.id, b, null, t, Id::new, seen)
        fun writeOnNext(): Pair<Id, Edit> { val p = ids(); val w = p.waiting!!; return w.id to stroke(doc, s.style, w.id, NotebookShelf.materialize(p, w.id)) }
        fun rubOut(e: Edit) { val m = e.ops.filterIsInstance<Op.AddMark>().single(); doc.perform(Edit(Id.new(), book.id, listOf(Op.ReplacePortions(m.portions, emptyList())))) }
        val (p2, on2) = writeOnNext(); val (p3, on3) = writeOnNext(); val (p4, on4) = writeOnNext()
        assertEquals(listOf(first.id, p2, p3, p4), ids().stored.map { it.id })
        assertTrue(ids().fresh)

        // The end is emptied, saved or not: its first blank page waits, the rest are out of sight.
        for (e in listOf(on4, on3)) { rubOut(e); if (e === on4) s.sched.runAll() }
        assertEquals(listOf(first.id, p2, p3), ids().all.map { it.id })
        assertEquals(p3, ids().waiting!!.id)
        assertEquals(listOf(p4), ids().hidden.map { it.id })
        assertEquals(emptyList(), NotebookShelf.materialize(ids(), p3), "it is stored already")
        assertEquals(listOf(first.id, p2, p3, p4), ids().kept.map { it.id })
        s.sched.runAll()
        assertEquals(listOf(first.id, p2, p3), ids().all.map { it.id }, "once saved too")

        // The page a reader is on stays, with every page before it.
        assertEquals(listOf(first.id, p2, p3, p4), ids(seen = p4).all.map { it.id })
        assertTrue(ids(seen = p4).lingering); assertFalse(ids(seen = p2).lingering)

        // A blank page between written ones was left on purpose, and the first page is never a spare one.
        rubOut(on2); val again = stroke(doc, s.style, p3)
        assertEquals(listOf(first.id, p2, p3, p4), ids().all.map { it.id })
        rubOut(again)
        assertEquals(listOf(first.id, p2), ids().all.map { it.id })

        // Undo finds what was on them, and moving to the end goes before the pages out of sight.
        doc.undo(); doc.undo(); doc.undo(); doc.undo()
        assertEquals(listOf(first.id, p2, p3, p4), ids().all.map { it.id }, "page 3 is written on again, so page 4 waits")
        doc.undo()
        assertEquals(listOf(first.id, p2, p3, p4), ids().stored.map { it.id })
        doc.redo()
        NotebookShelf.move(doc, book.id, ids().kept, first.id, before = ids().kept[3].id)
        assertEquals(listOf(p2, p3, first.id, p4), ids().kept.map { it.id })
    }

    /** What lies on a page or heads it counts as well as ink; what was thrown away doesn't. */
    @Test fun aPageWithAHeadingIsNotBlank() {
        val s = setup()
        val book = NotebookShelf.newDraft(s.writer, s.bag.id, NotebookBinding(), t, Id::new)
        NotebookShelf.bind(s.writer, book.id, t, Id::new)
        val doc = s.doc(book.id); val b = NotebookShelf.binding(s.writer, book.id)!!
        val was = NotebookShelf.pages(doc, book.id, b, null, t, Id::new)
        val h = NotebookShelf.addHeading(doc, book.id, was.waiting!!, 1, MmRect(10.0, 10.0, 60.0, 20.0), t, NotebookShelf.materialize(was, was.waiting!!.id))
        assertEquals(2, NotebookShelf.pages(doc, book.id, b, null, t, Id::new).stored.size)
        NotebookShelf.removeHeading(doc, book.id, h)
        assertEquals(1, NotebookShelf.pages(doc, book.id, b, null, t, Id::new).stored.size)
    }

    @Test fun reorderDuplicateAndDeleteAreUndoable() {
        val s = setup()
        val book = NotebookShelf.newDraft(s.writer, s.bag.id, NotebookBinding(), t, Id::new)
        val p1 = NotebookShelf.bind(s.writer, book.id, t, Id::new)
        val doc = s.doc(book.id)
        fun stored() = doc.surfaces(book.id, SurfaceKind.PAGE)
        fun addPage(): Id = Id.new().also { doc.perform(Edit(Id.new(), book.id, listOf(Op.AddSurface(p1.copy(id = it, orderKey = OrderKeys.after(stored().last().orderKey)))))) }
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
        assertTrue(NotebookShelf.hasInk(doc, book.id, dup))
        assertFalse(doc.inkIn(dup, NotebookShelf.EVERYWHERE).single().portion.mark == doc.inkIn(p2, NotebookShelf.EVERYWHERE).single().portion.mark, "copies are new marks")

        // Delete takes the page with its ink as one step (SAFE-18: to the wastebasket); undo brings both back.
        assertTrue(NotebookShelf.hasInk(doc, book.id, p2))
        NotebookShelf.delete(doc, book.id, stored(), p2)
        assertEquals(listOf(p1.id, dup, p3), stored().map { it.id })
        s.sched.runAll()
        assertEquals(listOf(p2), NotebookShelf.binnedPages(s.reader, s.bag.id).map { it.page.id }, "in the wastebasket on disk")
        assertTrue(s.reader.surfaces(book.id).none { it.id == p2 })
        doc.undo()
        assertEquals(listOf(p1.id, p2, dup, p3), stored().map { it.id })
        assertTrue(NotebookShelf.hasInk(doc, book.id, p2))
        s.sched.runAll()
        assertEquals(1, s.reader.inkIn(p2, NotebookShelf.EVERYWHERE).size, "restored on disk with its ink")
        assertFalse(NotebookShelf.hasInk(doc, book.id, p3), "a blank page is deleted without asking")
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

    @Test fun headingsAreUndoablePlacedSurfacesWithTheirOwnInk() {
        val s = setup()
        val book = NotebookShelf.newDraft(s.writer, s.bag.id, NotebookBinding(), t, Id::new)
        val p1 = NotebookShelf.bind(s.writer, book.id, t, Id::new)
        val doc = s.doc(book.id)
        // NOTE-07: drawn with the heading tool; a tap still makes a usable area.
        val h = NotebookShelf.addHeading(doc, book.id, p1, 1, MmRect(20.0, 30.0, 22.0, 31.0), t)
        assertEquals(NotebookShelf.MIN_HEADING_W_MM, h.widthMm)
        assertEquals(listOf(h.id), doc.headings(book.id).map { it.id })
        assertTrue(NotebookShelf.hasInk(doc, book.id, p1.id), "a page with a heading asks before deleting")
        // NOTE-06: the title is ink on the heading's own surface.
        stroke(doc, s.style, h.id)
        val moved = NotebookShelf.setHeading(doc, book.id, h, h.placed(50.0, 80.0, 40.0, 12.0).copy(level = 2), t)!!
        assertEquals(2, doc.headings(book.id).single().level)
        assertEquals(1, doc.inkIn(h.id, NotebookShelf.EVERYWHERE).size, "the title moves with it, untouched")
        // Never smaller than its title (the stroke reaches x = 16.5 mm in its own millimetres).
        val shrunk = NotebookShelf.setHeading(doc, book.id, moved, moved.placed(50.0, 80.0, 1.0, 1.0), t)!!
        assertTrue(shrunk.widthMm >= 16.0)
        s.sched.runAll()
        assertEquals(80.0, s.reader.headings(book.id).single().yMm, "saved")
        doc.undo(); doc.undo()
        assertEquals(30.0, doc.headings(book.id).single().yMm)
        doc.redo(); doc.redo()
        NotebookShelf.removeHeading(doc, book.id, shrunk)
        assertTrue(doc.headings(book.id).isEmpty())
        assertTrue(doc.inkIn(h.id, NotebookShelf.EVERYWHERE).isEmpty())
        s.sched.runAll()
        assertTrue(s.reader.headings(book.id).isEmpty())
        doc.undo()
        assertEquals(1, doc.inkIn(h.id, NotebookShelf.EVERYWHERE).size, "undo brings the title back")
        s.sched.runAll()
        assertEquals(1, s.reader.headings(book.id).size)
        // The undo log keeps heading edits.
        val e = Edit(Id.new(), book.id, listOf(Op.AddHeading(h), Op.SetHeading(h, moved), Op.RemoveHeading(moved)))
        val back = EditCodec.decode(EditCodec.encode(e))
        assertEquals(2, (back.ops[1] as Op.SetHeading).to.level)
        assertEquals(moved.rect, (back.ops[2] as Op.RemoveHeading).heading.rect)
    }

    @Test fun duplicatingAndDeletingPagesTakeTheirHeadings() {
        val s = setup()
        val book = NotebookShelf.newDraft(s.writer, s.bag.id, NotebookBinding(), t, Id::new)
        val p1 = NotebookShelf.bind(s.writer, book.id, t, Id::new)
        val doc = s.doc(book.id)
        fun stored() = doc.surfaces(book.id, SurfaceKind.PAGE)
        val h = NotebookShelf.addHeading(doc, book.id, p1, 3, MmRect(10.0, 10.0, 60.0, 20.0), t)
        stroke(doc, s.style, h.id)
        NotebookShelf.duplicate(doc, book.id, stored(), p1.id, t, Id::new)
        val copy = stored()[1]
        val copied = doc.headings(book.id).single { it.page == copy.id }
        assertEquals(3, copied.level)
        assertEquals(1, doc.inkIn(copied.id, NotebookShelf.EVERYWHERE).size, "the title is copied too")
        NotebookShelf.delete(doc, book.id, stored(), copy.id)
        assertEquals(listOf(h.id), doc.headings(book.id).map { it.id })
        s.sched.runAll()
        assertEquals(listOf(h.id), doc.headings(book.id).map { it.id }, "saved")
        doc.undo()
        assertEquals(2, doc.headings(book.id).size)
        // Disposing the notebook leaves no heading behind.
        s.sched.runAll()
        s.writer.disposeBook(book.id)
        assertTrue(s.writer.headings(book.id).isEmpty())
    }

    @Test fun contentsReadPageThenTopThenLeftThenAge() {
        val page = listOf(Id.new(), Id.new())
        fun h(p: Int, x: Double, y: Double, at: Long, level: Int = 1) = Heading(
            Surface(Id.new(), Id.new(), SurfaceKind.HEADING, parent = page[p], orderKey = "", size = MmSize(20.0, 8.0), createdAt = at, modifiedAt = at),
            level, x, y)
        val a = h(1, 10.0, 10.0, 1); val b = h(0, 90.0, 50.0, 2, 2); val c = h(0, 20.0, 50.5, 3, 3); val d = h(0, 20.0, 20.0, 9); val e = h(0, 20.0, 20.0, 4)
        val gone = h(0, 0.0, 0.0, 0).copy(trashedAt = 5)
        val order = Contents.of(listOf(a, b, c, d, e, gone)) { page.indexOf(it).takeIf { i -> i >= 0 } }
        assertEquals(listOf(e, d, c, b, a).map { it.id }, order.map { it.heading.id }, "page, then top, then left (a row reads left to right), then age")
        assertEquals(listOf(1, 1, 3, 2, 1), order.map { it.level })
    }

    @Test fun orderKeysBetween() {
        val keys = mutableListOf("m")
        val r = Random(4)
        repeat(300) {
            val i = r.nextInt(keys.size + 1)
            val k = OrderKeys.between(keys.getOrNull(i - 1), keys.getOrNull(i))
            assertTrue((keys.getOrNull(i - 1) ?: "") < k && (keys.getOrNull(i)?.let { k < it } ?: true), "$k between ${keys.getOrNull(i - 1)} and ${keys.getOrNull(i)}")
            keys.add(i, k)
        }
        assertEquals(keys.sorted(), keys)
    }
}
