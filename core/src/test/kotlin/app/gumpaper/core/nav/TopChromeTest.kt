package app.gumpaper.core.nav

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

// Spec: CTRL-01, NAV-01, SAFE-06
class TopChromeTest {
    private class Box(val l: Float, val t: Float, val r: Float, val b: Float) {
        fun meets(o: Box) = l < o.r && o.l < r && t < o.b && o.t < b
    }

    // Sizes in dp, as on the tablet.
    private val satchel = Box(8f, 24f, 340f, 90f)
    private val clusterW = 314f; private val navW = 215f; private val h = 48f

    private fun place(screen: Float) = TopChrome.place(
        screen, satchel.r, satchel.b, clusterW, h, navW, h, restTop = 40f, edge = 16f, gap = 12f, rowGap = 4f)

    @Test fun `no control ever covers another, at any screen width`() {
        for (width in 400..1400 step 5) {
            val screen = width.toFloat(); val p = place(screen)
            val cluster = Box(p.clusterLeft, p.clusterTop, p.clusterLeft + clusterW, p.clusterTop + h)
            val nav = Box(p.navLeft, p.navTop, p.navLeft + navW, p.navTop + h)
            val at = "screen $screen"
            assertTrue(!cluster.meets(satchel), "satchel over the buttons, $at")
            assertTrue(!nav.meets(satchel), "satchel over the reference, $at")
            assertTrue(!nav.meets(cluster), "reference over the buttons, $at")
            for (b in listOf(cluster, nav)) assertTrue(b.l >= 0f && b.r <= screen, "off screen, $at")
            assertEquals(maxOf(satchel.b, cluster.b, nav.b), p.bottom, at)
        }
    }

    @Test fun `a wide screen keeps everything in one row`() {
        val p = place(1280f)
        assertEquals(40f, p.clusterTop); assertEquals(40f, p.navTop)
        assertEquals(1280f - 16f, p.clusterLeft + clusterW)
    }

    @Test fun `on a screen too narrow for one row the buttons drop below the satchel`() {
        val p = place(600f)
        assertEquals(94f, p.clusterTop)
        assertEquals(600f - 16f, p.clusterLeft + clusterW)
    }
}
