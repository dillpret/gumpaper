package app.gumpaper.core.input

// Spec: RULER-01, RULER-02, RULER-03

import kotlin.math.abs
import kotlin.math.cos
import kotlin.math.hypot
import kotlin.math.sin
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

class StraightedgeTest {
    private val level = Straightedge(500f, 400f, 0f, length = 1000f, width = 200f)
    private fun near(a: Float, b: Float, by: Float = 0.01f) = assertTrue(abs(a - b) <= by, "$a is not $b")

    @Test fun edgeSitsUnderTheNib() {
        val r = level.following(520f, 100f, 6f)
        near(r.x, 500f); near(r.y, 106f)
        assertFalse(r.contains(520f, 100f)); assertTrue(r.contains(520f, 107f))
    }

    @Test fun slidesAlongOnlyNearAnEnd() {
        assertEquals(500f, level.following(899f, 400f, 0f).x)
        near(level.following(950f, 400f, 0f).x, 550f)
        near(level.following(0f, 400f, 0f).x, 400f)
    }

    @Test fun followsAtAnyTurn() {
        for (deg in listOf(30f, 90f, -135f, 180f)) {
            val r = level.copy(deg = deg).following(210f, 330f, 8f)
            assertFalse(r.contains(210f, 330f), "$deg")
            assertTrue(r.contains(210f, 330f, slop = 8.1f), "$deg")
        }
    }

    @Test fun linesRunThroughWhereThePenLanded() {
        val r = level.copy(deg = 30f)
        val l = r.line(100f, 50f, 5f, fromEdge = true)
        near(l.xAt(0f), 100f); near(l.yAt(0f), 50f)
        val s = l.along(400f, 60f)
        // The nearest point on the line: the way back to the pen is square to the ruler.
        val dx = 400f - l.xAt(s); val dy = 60f - l.yAt(s)
        near(dx * cos(Math.toRadians(30.0)).toFloat() + dy * sin(Math.toRadians(30.0)).toFloat(), 0f)
        near((l.yAt(s) - 50f) / (l.xAt(s) - 100f), Math.tan(Math.toRadians(30.0)).toFloat(), 0.001f)
    }

    @Test fun levelAndUprightLinesAreExact() {
        for (d in listOf(0f, 180f, -180f)) { val l = level.copy(deg = d).line(13f, 17f, 0f, false); assertEquals(17f, l.yAt(l.along(900f, 300f))); near(l.xAt(l.along(900f, 300f)), 900f) }
        for (d in listOf(90f, -90f)) { val l = level.copy(deg = d).line(13f, 17f, 0f, false); assertEquals(13f, l.xAt(l.along(900f, 300f))); near(l.yAt(l.along(900f, 300f)), 300f) }
    }

    @Test fun aPenOnTheRulerDrawsAlongItsNearerEdge() {
        assertEquals(395f, level.line(300f, 450f, 5f, fromEdge = true).y)
        assertEquals(605f, level.line(300f, 580f, 5f, fromEdge = true).y)
        assertEquals(450f, level.line(300f, 450f, 5f, fromEdge = false).y)
        // Past its end is not on it.
        assertEquals(450f, level.line(1100f, 450f, 5f, fromEdge = true).y)
    }

    @Test fun turnsAboutTheFingers() {
        val r = level.turned(90f, 700f, 400f)
        near(r.x, 700f); near(r.y, 200f); assertEquals(90f, r.deg)
        near(hypot(r.midX - 700f, r.midY - 400f), hypot(level.midX - 700f, level.midY - 400f))
    }

    @Test fun snapsSlightlyToLevelAndUpright() {
        assertEquals(0f, Straightedge.snapped(3.5f)); assertEquals(-90f, Straightedge.snapped(-87f)); assertEquals(180f, Straightedge.snapped(177f))
        assertEquals(5f, Straightedge.snapped(5f)); assertEquals(45f, Straightedge.snapped(45f))
        assertEquals(-170f, Straightedge.norm(190f)); assertEquals(180f, Straightedge.norm(-180f))
    }

    @Test fun staysInReach() {
        val r = level.moved(5000f, -900f).within(1600f, 1000f)
        near(r.midX, 1600f); near(r.midY, 0f)
        assertEquals(level, level.within(1600f, 1000f))
    }
}
