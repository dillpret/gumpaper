package app.gumpaper.core.edit

// Spec: OBJECT-02, SAFE-03, SAFE-04, SAFE-05

import app.gumpaper.core.Id
import app.gumpaper.core.MmPoint
import app.gumpaper.core.MmRect
import app.gumpaper.core.model.InkPortion
import app.gumpaper.core.model.Mark
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertIs
import kotlin.test.assertNull
import kotlin.test.assertTrue

class HistoryTest {
    private val ws = Id.new()

    private fun stroke(): Edit {
        val action = Id.new()
        val mark = Mark(Id.new(), action, Id.new())
        val paper = InkPortion(Id.new(), mark.id, Id.new(), MmPoint(1.0, 2.0), MmRect(0.0, 0.0, 5.0, 5.0), byteArrayOf(1, 0, 0))
        val photo = InkPortion(Id.new(), mark.id, Id.new(), MmPoint(-3.0, 9.5), MmRect(-4.0, 9.0, 0.0, 11.0), byteArrayOf(1, 0, 0))
        return Edit(action, ws, listOf(Op.AddMark(mark, listOf(paper, photo))))
    }

    @Test fun crossingStrokeIsOneStepTouchingBothSurfaces() {
        val e = stroke()
        assertEquals(2, e.touchedSurfaces().size)
        val h = History(ws, 10)
        h.record(e)
        val (undo, _) = h.undo()!!
        assertIs<Op.RemoveMark>(undo.ops.single())
        assertFalse(h.canUndo)
    }

    @Test fun newEditClearsRedo() {
        val h = History(ws, 10)
        h.record(stroke()); h.record(stroke())
        h.undo()
        assertTrue(h.canRedo)
        val change = h.record(stroke())
        assertEquals(listOf(2L), change.droppedRedo)
        assertFalse(h.canRedo)
        assertEquals(3L, change.entry.seq, "sequence numbers never repeat")
    }

    @Test fun depthIsBounded() {
        val h = History(ws, 3)
        val trimmed = (1..5).flatMap { h.record(stroke()).trimmed }
        assertEquals(listOf(1L, 2L), trimmed)
        assertEquals(3, h.depth)
    }

    @Test fun undoRedoRoundTrip() {
        val h = History(ws, 10)
        val e = stroke()
        h.record(e)
        h.undo()
        val (redo, flip) = h.redo()!!
        assertTrue(redo === e)
        assertTrue(flip.done)
        assertNull(h.redo())
    }

    @Test fun restoresFromStoredEntries() {
        val a = stroke(); val b = stroke(); val c = stroke()
        val h = History(ws, 10, listOf(History.Entry(3, c, false), History.Entry(1, a, true), History.Entry(2, b, false)))
        assertEquals(1, h.depth)
        assertTrue(h.redo()!!.first === b, "redo order follows sequence")
        assertEquals(4L, h.record(stroke()).entry.seq)
    }

    @Test fun inverseOfInverseIsOriginalShape() {
        val e = stroke()
        val back = e.inverse().inverse()
        assertIs<Op.AddMark>(back.ops.single())
    }

    @Test fun codecRoundTrips() {
        val mark = Id.new()
        val p = InkPortion(Id.new(), mark, Id.new(), MmPoint(1.5, 2.5), MmRect(1.0, 2.0, 3.0, 4.0), byteArrayOf(1, 3, 2, 9))
        val e = Edit(Id.new(), ws, listOf(stroke().ops.single(), Op.ReplacePortions(listOf(p), emptyList()), Op.SetMarkAnnotation(mark, null, Id.new())))
        val d = EditCodec.decode(EditCodec.encode(e))
        assertEquals(e.action, d.action); assertEquals(e.workspace, d.workspace)
        assertTrue(EditCodec.encode(d).contentEquals(EditCodec.encode(e)))
        val r = d.ops[1] as Op.ReplacePortions
        assertTrue(r.removed.single().points.contentEquals(p.points))
        assertEquals(p.origin, r.removed.single().origin)
    }
}
