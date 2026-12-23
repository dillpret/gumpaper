package app.gumpaper.text.layout

// Spec: TAG-08, TAG-10

import app.gumpaper.text.layout.VerseMarks.Verse
import kotlin.test.assertEquals
import kotlin.test.assertNull
import kotlin.test.assertTrue
import org.junit.Test

class VerseMarksTest {
    private val binding = BibleBinding(columnWidthMm = 90.0)
    private val layout = BibleTypesetter(binding, FixedMeasurer, fontHashes = BundledFonts.identities(binding.bodyFamily, binding.headingFamily))
        .typeset(listOf(Samples.chapter(23, Samples.psalm23), Samples.chapter(24, Samples.prose)))

    private class Word(val line: FrozenLayout.PlacedLine, val run: FrozenLayout.PlacedRun)
    private val words = layout.lines.flatMap { l -> (l.firstRun until l.firstRun + l.runCount).map { Word(l, layout.runs[it]) } }.filter { it.run.verse > 0 && it.run.charLength > 0 }
    private fun stroke(vararg xy: Double): VerseMarks.Use {
        val xs = xy.filterIndexed { i, _ -> i % 2 == 0 }; val ys = xy.filterIndexed { i, _ -> i % 2 == 1 }
        return VerseMarks.Use(Clipping.Box(xs.min(), ys.min(), xs.max(), ys.max()), xy)
    }
    private fun underline(w: Word) = stroke(w.run.x + 0.4, w.line.baseline + 0.4, w.run.x + w.run.width - 0.4, w.line.baseline + 0.5)

    @Test fun anUnderlineBelongsToTheVerseItsWordsAreIn() {
        for (v in listOf(1, 3, 4)) assertEquals(listOf(Verse(23, v)), VerseMarks.verses(layout, listOf(underline(words.last { it.run.chapter == 23 && it.run.verse == v }))), "verse $v")
    }

    @Test fun aMarkInTheMarginBelongsToTheLinesBesideIt() {
        val on = words.first { it.run.chapter == 23 && it.run.verse == 4 }.line
        val beside = VerseMarks.verses(layout, listOf(stroke(layout.widthMm + 1, on.top + 0.5, layout.widthMm + 3, on.baseline - 0.5)))
        val there = words.filter { it.line === on }.map { Verse(it.run.chapter, it.run.verse) }.distinct()
        assertEquals(there, beside)
        // Beside the space before the first verse, the verse that follows.
        assertEquals(listOf(Verse(23, 1)), VerseMarks.verses(layout, listOf(stroke(2.0, layout.lines[0].top, 3.0, layout.lines[0].top + 0.2))))
    }

    @Test fun aStickerCoversTheWordsUnderIt() {
        val w = words.first { it.run.chapter == 24 }
        val use = VerseMarks.Use(Clipping.Box(w.run.x, w.line.top + 0.1, w.run.x + 1.0, w.line.baseline))
        assertEquals(listOf(Verse(24, w.run.verse)), VerseMarks.verses(layout, listOf(use)))
    }

    @Test fun aStickerInTheMarginStandsForAllOfTheVersesBesideIt() {
        fun lines(c: Int, v: Int) = words.filter { it.run.chapter == c && it.run.verse == v }
        val verse = (1..6).map { lines(23, it) }.first { w -> w.map { it.line }.distinct().size > 1 }
        val last = verse.last().line
        // Small, beside the last line only: the verse's first line comes along.
        val thing = Clipping.Box(layout.widthMm - 3, last.top + 0.5, layout.widthMm, last.baseline - 0.5)
        val b = VerseMarks.withVerses(layout, thing)
        assertTrue(b.minY <= verse.first().line.top && b.maxY >= last.bottom)
        assertTrue(b.minX <= verse.minOf { it.run.x } && b.maxX >= thing.maxX)
        // Tall, it brings the whole of the verse at each end.
        val first = lines(23, 1).last().line; val end = lines(23, 3).first().line
        val tall = VerseMarks.withVerses(layout, Clipping.Box(0.0, first.top + 0.5, 3.0, end.bottom - 0.5))
        assertTrue(tall.minY <= lines(23, 1).first().line.top && tall.maxY >= lines(23, 3).last().line.bottom)
    }

    @Test fun referencesReadAsRanges() {
        fun ref(vararg v: Pair<Int, Int>) = VerseMarks.reference(v.map { Verse(it.first, it.second) }, "Psalm")
        assertNull(ref())
        assertEquals("Psalm 23:4", ref(23 to 4))
        assertEquals("Psalm 23:1-3", ref(23 to 1, 23 to 2, 23 to 3))
        assertEquals("Psalm 23:1, 4-5, 24:1", ref(23 to 1, 23 to 4, 23 to 5, 24 to 1))
        assertTrue(VerseMarks.verses(layout, emptyList()).isEmpty())
    }
}
