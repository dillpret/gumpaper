package app.gumpaper.core.nav

// Spec: MARGIN-03, AC-05

import kotlin.math.abs
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

class DividerFollowTest {
    private val gap = 10.0
    private val textW = 400.0

    /** A Bible panel whose clear part is [l]..[r], with the text column starting at [x]. */
    private class Panel(var l: Double, var r: Double, var x: Double)

    /** Moves the right edge (right-handed: the divider is on the panel's right) in small steps. */
    private fun Panel.dragRight(to: Double, step: Double = 3.0, check: (Double, Double) -> Unit = { _, _ -> }) {
        while (abs(r - to) > 1e-9) {
            val d = (to - r).coerceIn(-step, step)
            r += d
            val m = DividerFollow.shift(d, x, x + textW, l, r, gap)
            check(d, m)
            x += m
        }
    }

    /** Moves the left edge (left-handed: the divider is on the panel's left). */
    private fun Panel.dragLeft(to: Double, step: Double = 3.0) {
        while (abs(l - to) > 1e-9) {
            val d = (to - l).coerceIn(-step, step)
            l += d
            x += DividerFollow.shift(d, x, x + textW, l, r, gap)
        }
    }

    private fun Panel.covered() = maxOf(0.0, (x + textW) - (r - gap)) + maxOf(0.0, (l + gap) - x)

    @Test fun paperIsTrimmedBeforeTextIsCovered() {
        // Centred with 200 px of paper either side of the text.
        val p = Panel(0.0, 820.0, 210.0)
        p.dragRight(420.0) { d, m ->
            assertTrue(m * d >= 0, "the page only moves the way the divider moves")
            assertTrue(abs(m) <= abs(d) + 1e-9, "never faster than the divider")
        }
        assertEquals(0.0, p.covered(), 1e-6, "text still whole when exactly the paper is gone")
        assertEquals(gap, p.x, 1e-6)
        // Narrower still: line starts stay put, line ends run under the divider.
        p.dragRight(300.0)
        assertEquals(gap, p.x, 1e-6)
        assertEquals(120.0, p.covered(), 1e-6)
    }

    @Test fun wideningRetracesTheSamePositions() {
        val p = Panel(0.0, 820.0, 210.0)
        val path = HashMap<Double, Double>()
        p.dragRight(300.0) { _, _ -> }
        p.dragRight(820.0) { _, _ -> path[p.r] = p.x }
        assertEquals(210.0, p.x, 1e-6, "back where it started, no snap")
        // Text comes back before paper: at 420 the text is whole and still against the left.
        val q = Panel(0.0, 300.0, gap)
        q.dragRight(420.0)
        assertEquals(gap, q.x, 1e-6)
        assertEquals(0.0, q.covered(), 1e-6)
    }

    @Test fun aPannedPageIsNotPulledBack() {
        // The reader panned the text hard against the right edge of a wide panel.
        val p = Panel(0.0, 820.0, 410.0)
        p.dragRight(620.0)
        assertEquals(0.0, p.covered(), 1e-6, "the page moved with the divider, no text hidden")
        assertEquals(210.0, p.x, 1e-6)
        // Panned towards the left instead: the page stays still until its paper runs out.
        val q = Panel(0.0, 820.0, gap)
        q.dragRight(420.0)
        assertEquals(gap, q.x, 1e-6)
        assertEquals(0.0, q.covered(), 1e-6)
    }

    @Test fun leftHandedMirrors() {
        val p = Panel(0.0, 820.0, 210.0)
        p.dragLeft(400.0)
        assertEquals(0.0, p.covered(), 1e-6)
        assertEquals(410.0, p.x, 1e-6, "line starts kept clear of the divider")
        p.dragLeft(0.0)
        assertEquals(210.0, p.x, 1e-6)
    }

    @Test fun oneBigStepActsLikeManySmallOnes() {
        val small = Panel(0.0, 820.0, 210.0).apply { dragRight(500.0) }
        val big = Panel(0.0, 820.0, 210.0).apply { dragRight(500.0, step = 1e9) }
        assertEquals(small.x, big.x, 1e-6)
        assertEquals(0.0, DividerFollow.shift(0.0, 0.0, 10.0, 0.0, 5.0, 1.0))
    }
}
