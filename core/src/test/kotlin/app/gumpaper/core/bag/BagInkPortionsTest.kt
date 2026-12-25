package app.gumpaper.core.bag

import app.gumpaper.core.Id
import app.gumpaper.core.MmRect
import app.gumpaper.core.ink.EraseSession
import app.gumpaper.core.ink.Placement2D
import app.gumpaper.core.ink.Region
import app.gumpaper.core.ink.SurfacePlacement
import app.gumpaper.core.ink.SurfaceStack
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertSame
import kotlin.test.assertTrue

// Spec: BAG-19, TOOL-05
class BagInkPortionsTest {
    private val owner = Id.new()
    private val style = Id.new()

    private fun line(n: Int = 101) = LabelInk.Stroke(0xFF223344.toInt(), 0.6f, FloatArray(n * 2) { i -> if (i % 2 == 0) 10f + (i / 2) * 0.5f else 5f },
        style, FloatArray(n) { 0.5f }, IntArray(n) { it * 8 })

    @Test fun erasingTheMiddleOfABagStrokeLeavesTwoPiecesWithItsLook() {
        val ink = LabelInk(listOf(line()), LabelInk.Space.OBJECT)
        val bag = BagInkPortions(owner, ink)
        val stack = SurfaceStack(listOf(SurfaceStack.Layer(SurfacePlacement(owner, Placement2D.at(0.0, 0.0), Region.rect(MmRect(-1e4, -1e4, 1e4, 1e4))))))
        val session = EraseSession(stack, 1.0, bag.source, bag::halfWidth, Id::new)
        assertTrue(session.sweep(35.0, 0.0, 35.0, 10.0))
        val op = session.finish()!!
        val after = bag.replaced(op.removed, op.added)
        assertEquals(2, after.strokes.size, "cut in two like on a page, not rubbed out whole")
        assertTrue(after.strokes.all { it.style == style && it.argb == 0xFF223344.toInt() && it.widthMm == 0.6f })
        assertTrue(after.strokes.all { s -> (0 until s.points).none { s.xy[it * 2] in 34.5f..35.5f } })
        assertEquals(LabelInk.Space.OBJECT, after.space)
    }

    @Test fun aPieceLeftAloneStaysTheSameStroke() {
        val bag = BagInkPortions(owner, LabelInk(listOf(line()), LabelInk.Space.OBJECT))
        val stack = SurfaceStack(listOf(SurfaceStack.Layer(SurfacePlacement(owner, Placement2D.at(0.0, 0.0), Region.EVERYWHERE))))
        val session = EraseSession(stack, 1.0, bag.source, bag::halfWidth, Id::new)
        session.sweep(25.0, 0.0, 25.0, 10.0)
        val first = bag.replaced(session.removedSoFar, session.addedSoFar).strokes
        session.sweep(45.0, 0.0, 45.0, 10.0)
        val then = bag.replaced(session.removedSoFar, session.addedSoFar).strokes
        assertEquals(3, then.size)
        assertSame(first[0], then[0], "drawn from what was made for it before")
    }

    @Test fun untouchedStrokesStayAsTheyWere() {
        val far = LabelInk.Stroke(0xFF000000.toInt(), 0.4f, floatArrayOf(10f, 40f, 30f, 40f))
        val bag = BagInkPortions(owner, LabelInk(listOf(line(), far), LabelInk.Space.OBJECT))
        val after = bag.replaced(listOf(bag.portions[0]), emptyList())
        assertEquals(listOf(far), after.strokes)
    }
}
