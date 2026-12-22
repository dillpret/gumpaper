package app.gumpaper.core.clip

// Spec: CLIP-02, CLIP-12

import app.gumpaper.core.MmRect
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNull

class ClipLandingTest {
    private val page = MmRect(0.0, 0.0, 148.0, 210.0)
    private val inf = 1e6
    private fun line(y: Double, x: Double = 20.0) = MmRect(x, y, x + 90, y + 6)

    @Test fun liesUnderTheLastLineAndInLineWithIt() {
        val p = ClipLanding.below(listOf(line(10.0), line(20.0), line(30.0, x = 24.0)), page, page, 90.0, 40.0)!!
        assertEquals(40.0, p.y, 1e-9)
        assertEquals(20.0, p.x, 1e-9)
    }

    @Test fun onAnEmptyPageItStartsAtTheTopOfWhatIsInView() {
        val p = ClipLanding.below(emptyList(), MmRect(0.0, 60.0, 148.0, 160.0), page, 90.0, 40.0)!!
        assertEquals(64.0, p.y, 1e-9)
        assertEquals(8.0, p.x, 1e-9)
    }

    @Test fun writingFurtherDownThePageIsNotCovered() {
        val view = MmRect(0.0, 0.0, 148.0, 80.0)
        // Room between the two: it goes there.
        assertEquals(20.0, ClipLanding.below(listOf(line(10.0), line(90.0)), view, page, 90.0, 40.0)!!.y, 1e-9)
        // No room between them: under the lower one.
        assertEquals(105.0, ClipLanding.below(listOf(line(10.0), line(50.0 + 45.0)), MmRect(0.0, 0.0, 148.0, 60.0), page, 90.0, 80.0)!!.y, 1e-9)
    }

    @Test fun aFullPageHasNoRoom() {
        assertNull(ClipLanding.below(listOf(line(180.0)), page, page, 90.0, 40.0))
        val foot = ClipLanding.atFoot(page, page, 90.0, 40.0)
        assertEquals(168.0, foot.y, 1e-9)
        // Taller than the page: its top still shows.
        assertEquals(2.0, ClipLanding.atFoot(page, page, 90.0, 400.0).y, 1e-9)
    }

    @Test fun itStaysOnThePaperAndInView() {
        assertEquals(148.0 - 90 - 2, ClipLanding.below(listOf(line(10.0, x = 100.0)), page, page, 90.0, 20.0)!!.x, 1e-9)
        // An endless canvas scrolled away from its origin.
        val endless = MmRect(-inf, -inf, inf, inf)
        val view = MmRect(500.0, 300.0, 700.0, 420.0)
        val p = ClipLanding.below(emptyList(), view, endless, 90.0, 40.0)!!
        assertEquals(508.0, p.x, 1e-9); assertEquals(304.0, p.y, 1e-9)
        assertEquals(502.0, ClipLanding.below(listOf(MmRect(400.0, 310.0, 600.0, 316.0)), view, endless, 90.0, 40.0)!!.x, 1e-9)
    }
}
