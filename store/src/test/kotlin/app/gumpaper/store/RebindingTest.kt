package app.gumpaper.store

// Spec: CREATE-12, CREATE-14, SAFE-02, SAFE-05

import app.gumpaper.core.Id
import app.gumpaper.core.MmPoint
import app.gumpaper.core.MmRect
import app.gumpaper.core.StrokeCodec
import app.gumpaper.core.StrokePoints
import app.gumpaper.core.edit.Edit
import app.gumpaper.core.edit.EditCodec
import app.gumpaper.core.edit.Op
import app.gumpaper.core.model.BrushStyle
import app.gumpaper.core.model.InkPortion
import app.gumpaper.core.model.Mark
import app.gumpaper.core.model.SurfaceKind
import app.gumpaper.core.model.ToolType
import app.gumpaper.text.layout.NotebookBinding
import app.gumpaper.text.layout.NotebookBindingJson
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertFalse
import kotlin.test.assertTrue

class RebindingTest {
    private val t = 1_766_000_000_000L
    private val store = Store(JdbcDb(":memory:").also { db -> Schema.migrator.migrate(db) { error("fresh") } })
    private val bag = BibleShelf.firstBag(store, Id::new, t).id
    private val nb = NotebookShelf.newDraft(store, bag, NotebookBinding(), t, Id::new)
    private val page = NotebookShelf.bind(store, nb.id, t, Id::new)
    private val now get() = NotebookShelf.binding(store, nb.id)!!

    private class Sched : Scheduler {
        val queue = ArrayList<() -> Unit>()
        override fun schedule(delayMs: Long, task: () -> Unit) { queue += task }
        fun runAll() { while (queue.isNotEmpty()) queue.removeAt(0)() }
    }
    private val sched = Sched()
    /** The book as it is opened after each change. */
    private fun doc() = Document(store, SaveQueue(store, sched), Edits.loadHistory(store, nb.id, 100), clock = { t })

    private fun write(doc: Document, style: BrushStyle, on: Id = page.id) {
        val m = Mark(Id.new(), Id.new(), store.internStyle(style, Id.new()))
        val p = StrokeCodec.encode(StrokePoints(floatArrayOf(0f, 9f), floatArrayOf(0f, 1f), floatArrayOf(0.5f, 0.5f), intArrayOf(0, 8)))
        doc.perform(Edit(m.action, nb.id, listOf(Op.AddMark(m, listOf(InkPortion(Id.new(), m.id, on, MmPoint(20.0, 20.0), MmRect(19.0, 19.0, 30.0, 22.0), p)))))); sched.runAll()
    }
    private val navy = BrushStyle(ToolType.PEN, 0xFF1F2A44.toInt(), 0.5f)

    @Test fun aChangeIsOneStepAmongTheWriting() {
        val first = now
        write(doc(), navy)
        val dark = first.copy(paperArgb = 0xFF2A2D35.toInt(), rulingArgb = 0x55A9C2E0, inkReads = true)
        assertTrue(Rebinding.change(store, nb.id, dark, t))
        assertEquals(dark, now)
        assertEquals(1, store.inkIn(page.id, NotebookShelf.EVERYWHERE).size)
        write(doc(), navy)
        val d = doc()
        assertTrue(d.undo()); sched.runAll(); assertEquals(dark, now); assertFalse(d.lastStep!!.rebinds)
        assertTrue(d.undo()); sched.runAll(); assertEquals(first, now); assertTrue(d.lastStep!!.rebinds)
        assertEquals(1, store.inkIn(page.id, NotebookShelf.EVERYWHERE).size, "the writing from before stays")
        assertTrue(doc().redo()); sched.runAll(); assertEquals(dark, now)
    }

    @Test fun undoLeavesChoicesAloneThatWereNotPartOfIt() {
        Rebinding.change(store, nb.id, now.copy(paperArgb = 0xFFFFFFFF.toInt()), t)
        NotebookShelf.restyleCover(store, nb.id, coverArgb = 0xFF112233.toInt()); NotebookShelf.showOnePage(store, nb.id, true)
        doc().undo(); sched.runAll()
        assertEquals(NotebookBinding(onePage = true, coverArgb = 0xFF112233.toInt()), now)
    }

    @Test fun aNotebookFromAnOlderVersionComesBackAsItWas() {
        // 1.0 kept fewer choices, under names that have gone since.
        val old = """{"kind":"notebook","paged":false,"widthMm":null,"heightMm":null,"ruling":"dots"}"""
        store.putBinding(nb.id, old, t)
        val was = now
        Rebinding.change(store, nb.id, was.copy(marginLine = true, inkReads = true), t)
        assertTrue(now.marginLine && now.onePage && now.heightMm == null)
        doc().undo(); sched.runAll()
        assertEquals(was, now); assertEquals(old, store.binding(nb.id)!!.first)
    }

    @Test fun sameChoicesAreNoStepAndADraftIsNotChangedHere() {
        assertFalse(Rebinding.change(store, nb.id, now, t)); assertFalse(doc().undo())
        val draft = NotebookShelf.newDraft(store, bag, NotebookBinding(), t, Id::new)
        assertFailsWith<IllegalArgumentException> { Rebinding.change(store, draft.id, NotebookBinding(marginLine = true), t) }
        assertFailsWith<IllegalArgumentException> { Rebinding.change(store, nb.id, now.copy(widthMm = 90.0), t) }
    }

    @Test fun theStepIsKeptWhole() {
        val op = Op.SetBinding(nb.id, mapOf("a" to null, "b" to "null", "c" to "-3"), mapOf("a" to "\"x\"", "b" to "2.5", "c" to null))
        val back = EditCodec.decode(EditCodec.encode(Edit(Id.new(), nb.id, listOf(op)))).ops.single() as Op.SetBinding
        assertEquals(Triple(op.book, op.from, op.to), Triple(back.book, back.from, back.to))
    }

    @Test fun onlyInkOnThePaperItselfCounts() {
        write(doc(), navy); write(doc(), navy)
        val pencil = BrushStyle(ToolType.PENCIL, 0xFF3C3C40.toInt(), 0.6f)
        val d = doc()
        val h = NotebookShelf.addHeading(d, nb.id, page, 1, MmRect(10.0, 40.0, 90.0, 50.0), t); sched.runAll()
        write(d, pencil, on = h.id)
        assertEquals(listOf(navy), Rebinding.inks(store, nb.id, setOf(SurfaceKind.PAGE)))
        assertEquals(setOf(navy, pencil), Rebinding.inks(store, nb.id, setOf(SurfaceKind.PAGE, SurfaceKind.HEADING)).toSet())
    }

    @Test fun choicesFromBeforeReadTheSame() = assertFalse(NotebookBindingJson.decode("{}").inkReads)
}
