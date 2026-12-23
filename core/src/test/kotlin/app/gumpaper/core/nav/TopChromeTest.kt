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

    private fun place(screen: Float, panelRight: Float) = TopChrome.place(
        screen, 0f, panelRight, satchel.r, satchel.b, clusterW, h, navW, h, restTop = 40f, edge = 16f, gap = 12f, rowGap = 4f)

    @Test fun `no control ever covers another, at any panel width`() {
        for (screen in listOf(600f, 800f, 1280f)) for (panel in 60..screen.toInt() step 5) {
            val p = place(screen, panel.toFloat())
            val cluster = Box(p.clusterLeft, p.clusterTop, p.clusterLeft + clusterW, p.clusterTop + h)
            val nav = Box(p.navLeft, p.navTop, p.navLeft + navW, p.navTop + h)
            val at = "screen $screen panel $panel"
            assertTrue(!cluster.meets(satchel), "satchel over the buttons, $at")
            assertTrue(!nav.meets(satchel), "satchel over the reference, $at")
            assertTrue(!nav.meets(cluster), "reference over the buttons, $at")
            for (b in listOf(cluster, nav)) assertTrue(b.l >= 0f && b.r <= screen, "off screen, $at")
            assertEquals(maxOf(satchel.b, cluster.b, nav.b), p.bottom, at)
        }
    }

    @Test fun `a wide panel keeps everything in one row`() {
        val p = place(1280f, 1262f)
        assertEquals(40f, p.clusterTop); assertEquals(40f, p.navTop)
        assertEquals(1262f - 16f, p.clusterLeft + clusterW)
    }

    @Test fun `beside the margin at its default width the buttons drop below the satchel`() {
        val p = place(1280f, 409f)
        assertEquals(94f, p.clusterTop)
        assertEquals(409f - 16f, p.clusterLeft + clusterW)
    }
}
