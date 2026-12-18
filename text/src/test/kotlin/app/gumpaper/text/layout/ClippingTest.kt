package app.gumpaper.text.layout

// Spec: MARGIN-07, MARGIN-11

import org.junit.Test
import kotlin.test.assertEquals
import kotlin.test.assertNotNull
import kotlin.test.assertTrue

class ClippingTest {
    private val binding = BibleBinding(columnWidthMm = 90.0)
    private val layout = BibleTypesetter(binding, FixedMeasurer, fontHashes = BundledFonts.identities(binding.bodyFamily, binding.headingFamily))
        .typeset(listOf(Samples.chapter(23, Samples.psalm23), Samples.chapter(24, Samples.prose)))

    private fun underline(line: Int, x0: Double, x1: Double): Clipping.Box {
        val l = layout.lines[line]
        return Clipping.Box(x0, l.baseline + 0.3, x1, l.baseline + 1.0)
    }

    @Test fun aMarkIsPaddedToItsWholeLine() {
        val f = Clipping.plan(layout, listOf(underline(4, 20.0, 50.0))).single()
        assertEquals(4, f.firstLine); assertEquals(4, f.lastLine)
        assertEquals(layout.lines[4].top, f.top); assertEquals(layout.lines[4].bottom, f.bottom)
        assertTrue(f.minX < 20.0 && f.maxX > 50.0)
        // Padded to whole words: every word the mark touches is inside, and the clipping stays narrow.
        val ln = layout.lines[4]
        for (ri in ln.firstRun until ln.firstRun + ln.runCount) {
            val r = layout.runs[ri]
            if (r.charLength > 0 && r.x <= 50.0 && r.x + r.width >= 20.0) assertTrue(r.x >= f.minX && r.x + r.width <= f.maxX, r.text)
        }
        val lineRight = (ln.firstRun until ln.firstRun + ln.runCount).maxOf { layout.runs[it].x + layout.runs[it].width }
        assertTrue(f.maxX < lineRight, "narrower than the whole line")
    }

    @Test fun nearbyMarksShareOneFragmentAndDistantOnesSplit() {
        val near = Clipping.plan(layout, listOf(underline(2, 20.0, 40.0), underline(5, 30.0, 60.0)))
        assertEquals(1, near.size)
        assertEquals(2..5, near[0].firstLine..near[0].lastLine)
        val far = Clipping.plan(layout, listOf(underline(2, 20.0, 40.0), underline(10, 30.0, 60.0)))
        assertEquals(listOf(2 to 2, 10 to 10), far.map { it.firstLine to it.lastLine })
    }

    @Test fun startKeysSortInReadingOrder() {
        val a = Clipping.startKey(layout, Clipping.plan(layout, listOf(underline(1, 15.0, 40.0))))
        val b = Clipping.startKey(layout, Clipping.plan(layout, listOf(underline(8, 15.0, 40.0))))
        assertNotNull(a); assertNotNull(b)
        assertTrue(a < b, "$a before $b")
    }
}
