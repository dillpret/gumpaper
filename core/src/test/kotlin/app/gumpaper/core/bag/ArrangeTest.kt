package app.gumpaper.core.bag

import app.gumpaper.core.MmRect
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

// Spec: BAG-03, BAG-20
class ArrangeTest {
    private fun pen(x: Double, y: Double) = MmRect(x - 5, y, x + 5, y + 100)

    @Test fun aPenDroppedNearARowLinesUpWithItsTops() {
        val s = Arrange.snap(pen(80.0, 21.4), listOf(pen(20.0, 20.0), pen(40.0, 20.0)), 2.0)
        assertEquals(-1.4, s.dy, 1e-9)
        assertTrue(s.guides.any { !it.vertical && it.atMm == 20.0 })
    }

    @Test fun farAwayItStaysWhereItWasPut() {
        val s = Arrange.snap(pen(80.0, 30.0), listOf(pen(20.0, 20.0)), 2.0)
        assertEquals(0.0, s.dy); assertFalse(s.snapped)
    }

    @Test fun inARowTheGapMatchesTheNeighbours() {
        // Pens 20 mm apart (10 mm gaps); the third dropped at 61.2 is pulled to 60.
        val s = Arrange.snap(pen(61.2, 20.0), listOf(pen(20.0, 20.0), pen(40.0, 20.0)), 2.0)
        assertEquals(-1.2, s.dx, 1e-9)
    }

    @Test fun anglesPullGentlyToQuarterTurns() {
        assertEquals(90f, Arrange.snapAngle(93f))
        assertEquals(0f, Arrange.snapAngle(-4f))
        assertEquals(0f, Arrange.snapAngle(358f))
        assertEquals(30f, Arrange.snapAngle(30f))
        assertEquals(280f, Arrange.snapAngle(-80f))
    }

    @Test fun aSidewaysPenHasASidewaysBox() {
        val b = Arrange.turnedBox(50.0, 50.0, 10.0, 100.0, 90f)
        assertEquals(-50.0, b.minX, 1e-6); assertEquals(50.0, b.maxX, 1e-6)
        assertEquals(45.0, b.minY, 1e-6); assertEquals(55.0, b.maxY, 1e-6)
        val (lx, ly) = Arrange.toLocal(50.0, 50.0, 90f, 0.0, 50.0)
        assertEquals(0.0, lx, 1e-6); assertEquals(50.0, ly, 1e-6)
    }
}
