package app.gumpaper.text.layout

// Spec: XREF-01, XREF-10

import kotlin.test.assertEquals
import kotlin.test.assertNull
import kotlin.test.assertTrue
import org.junit.Test

class VerseHitTest {
    private val binding = BibleBinding(columnWidthMm = 90.0)
    private val l = BibleTypesetter(binding, FixedMeasurer, fontHashes = BundledFonts.identities(binding.bodyFamily, binding.headingFamily))
        .typeset(listOf(Samples.chapter(23, Samples.psalm23), Samples.chapter(24, Samples.prose)))

    private fun lineOf(ri: Int) = l.lines.first { ri >= it.firstRun && ri < it.firstRun + it.runCount }

    @Test fun `XREF-01 a press on a verse's word or number finds that verse`() {
        for (target in listOf(23 to 2, 24 to 3)) {
            val ri = l.runs.indexOfFirst { it.chapter == target.first && it.verse == target.second && it.charLength > 0 }
            val r = l.runs[ri]; val ln = lineOf(ri)
            assertEquals(target, VerseHit.at(l, r.x + r.width / 2, (ln.top + ln.bottom) / 2))
        }
    }

    @Test fun `a press on a heading or blank paper finds nothing`() {
        val h = l.runs.indexOfFirst { it.chapter == 0 && it.text.isNotBlank() }
        if (h >= 0) { val ln = lineOf(h); val r = l.runs[h]; assertNull(VerseHit.at(l, r.x + r.width / 2, (ln.top + ln.bottom) / 2)) }
        assertNull(VerseHit.at(l, l.widthMm + 20.0, l.lines[3].top))
        assertNull(VerseHit.at(l, 1.0, l.heightMm + 50.0))
    }

    @Test fun `XREF-10 a verse's boxes cover each of its lines, top to bottom, and only its own`() {
        val boxes = VerseHit.boxes(l, 24, 1)
        assertTrue(boxes.isNotEmpty())
        assertTrue(boxes.zipWithNext().all { (a, b) -> a.top < b.top })
        for (b in boxes) {
            val hit = VerseHit.at(l, (b.left + b.right) / 2, (b.top + b.bottom) / 2)
            assertEquals(24, hit?.first)
        }
        assertTrue(VerseHit.boxes(l, 99, 1).isEmpty())
    }
}
