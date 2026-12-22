package app.gumpaper.core.bag

// Spec: BAG-04

import kotlin.math.abs
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

class TabRowTest {
    private fun gap(x: Float, taken: List<Float>) = taken.minOf { abs(it - x) }

    @Test fun aNewTabLandsClearOfTheStarterOnes() {
        val starter = listOf(0.15f, 0.32f, 0.49f, 0.66f, 0.83f)
        val x = TabRow.freeSpot(starter)
        // A tab is 28 mm of the 222 mm it slides along: nearer than that and one covers the other.
        assertTrue(gap(x, starter) >= 28f / 222f, "at $x")
    }

    @Test fun everyNewTabKeepsAsFarFromTheRestAsItCan() {
        val tabs = arrayListOf(0.15f, 0.32f, 0.49f, 0.66f, 0.83f)
        repeat(6) {
            val x = TabRow.freeSpot(tabs)
            assertTrue(x in 0f..TabRow.LAST)
            val best = (0..860).maxOf { i -> gap(i / 1000f, tabs) }
            assertEquals(best, gap(x, tabs), 0.002f)
            tabs += x
        }
    }

    @Test fun theFirstTabHasTheWholeRow() { assertTrue(TabRow.freeSpot(emptyList()) in 0f..TabRow.LAST) }
}
