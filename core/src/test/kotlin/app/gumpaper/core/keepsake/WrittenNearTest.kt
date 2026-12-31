package app.gumpaper.core.keepsake

// Spec: TAG-17, AC-54

import app.gumpaper.core.MmRect
import kotlin.test.assertEquals
import kotlin.test.assertTrue
import kotlin.test.Test

class WrittenNearTest {
    /** Letters [n] of them from ([x], [y]) on the line, every fourth tall, every fifth hanging, sinking [slope] per letter; plus a dot now and then. */
    private fun write(x: Double, y: Double, n: Int, slope: Double = 0.0, gapAfter: Int = -1, gap: Double = 0.0) = (0 until n).flatMap { i ->
        val l = x + i * 3 + if (gapAfter in 0..i) gap else 0.0; val b = y + i * slope
        listOf(MmRect(l, b - if (i % 4 == 0) 5.0 else 2.8, l + 2.4, b + if (i % 5 == 2) 2.0 else 0.0)) +
            if (i % 7 == 3) listOf(MmRect(l + 1, b - 4.2, l + 1.3, b - 3.9)) else emptyList()
    }
    private fun box(s: List<MmRect>) = s.reduce(MmRect::union)

    private val first = write(30.0, 40.0, 25)
    private val second = write(30.0, 48.0, 18)
    private val third = write(30.0, 56.0, 28)
    private val page = WrittenNear(first + second + third)

    @Test fun strokesMakeLines() {
        assertEquals(listOf(box(first), box(second), box(third)), WrittenNear.lines((first + third + second).shuffled(java.util.Random(1))))
        assertTrue(WrittenNear.lines(emptyList()).isEmpty())
    }

    @Test fun aLineThatClimbsStaysOneLine() {
        val a = write(20.0, 60.0, 40, -0.15); val b = write(20.0, 70.0, 40, -0.15)
        assertEquals(2, WrittenNear.lines(a + b).size)
    }

    @Test fun columnsAreLinesOfTheirOwn() = assertEquals(2, WrittenNear.lines(write(10.0, 40.0, 20, gapAfter = 10, gap = 25.0)).size)

    @Test fun drawingsAndRulesAreNotWriting() =
        assertEquals(emptyList<MmRect>(), WrittenNear.lines(listOf(MmRect(0.0, 0.0, 40.0, 50.0), MmRect(0.0, 60.0, 100.0, 60.6))))

    @Test fun aStickerBesideStandsForItsLines() {
        assertEquals(box(first + second), page.of(MmRect(10.0, 33.0, 26.0, 49.0)))
        assertEquals(box(second), page.of(MmRect(88.0, 44.5, 92.0, 48.5)), "a small one after a short line")
        assertEquals(MmRect.EMPTY, page.of(MmRect(200.0, 40.0, 210.0, 50.0)), "too far off")
    }

    @Test fun anUnderlineStandsForTheLineAboveIt() {
        assertEquals(box(first), page.of(MmRect(40.0, 41.0, 60.0, 41.5)))
        // Through the hanging letters, touching the tall ones of the next line.
        assertEquals(box(second), page.of(MmRect(35.0, 50.6, 70.0, 51.4)))
        assertEquals(box(third), page.of(MmRect(35.0, 59.0, 100.0, 60.0)))
        assertEquals(box(third), page.of(MmRect(35.0, 54.4, 100.0, 54.9)), "struck through")
    }

    @Test fun aRingOrAHighlightStandsForWhatItIsRound() {
        assertEquals(box(second), page.of(MmRect(38.0, 43.0, 60.0, 51.5)))
        assertEquals(box(first + second + third), page.of(MmRect(40.0, 33.0, 70.0, 59.0)))
        assertEquals(box(third), page.of(MmRect(40.0, 52.0, 70.0, 56.5)))
    }

    @Test fun aStickerUnderTheWritingStandsForTheLineAbove() {
        assertEquals(box(third), page.of(MmRect(40.0, 61.0, 55.0, 76.0)))
        assertEquals(box(first), page.of(MmRect(40.0, 18.0, 55.0, 33.0)), "nothing above it, so the line below")
        assertEquals(MmRect.EMPTY, page.of(MmRect(40.0, 80.0, 55.0, 95.0)))
    }

    @Test fun aTitleShowsWhole() {
        val words = MmRect(12.0, 10.0, 70.0, 19.0)
        val p = WrittenNear(first, listOf(WrittenNear.Title(MmRect(10.0, 8.0, 138.0, 22.0), words)))
        assertEquals(words, p.of(MmRect(100.0, 15.0, 115.0, 30.0)), "on its band")
        assertEquals(words, p.of(MmRect(20.0, 23.0, 60.0, 23.5)), "touching it")
        assertEquals(words, WrittenNear(emptyList(), listOf(WrittenNear.Title(words))).of(MmRect(80.0, 8.0, 90.0, 18.0)), "beside it")
    }
}
