package app.gumpaper.text.layout

// Spec: CLIP-03, CLIP-06, CLIP-13, XREF-06

import app.gumpaper.text.ScriptureItem
import kotlin.test.assertEquals
import kotlin.test.assertTrue
import org.junit.Test

class ClipTextTest {
    private val ps23 = ScriptureItem.parseChapter(Samples.psalm23)
    private val prose = ScriptureItem.parseChapter(Samples.prose)
    private fun items(ch: Int) = when (ch) { 23 -> ps23; 24 -> prose; else -> null }

    @Test fun `a clipping holds only its range, across chapters`() {
        val lastOf23 = ps23.filterIsInstance<ScriptureItem.Verse>().maxOf { it.verse }
        val chs = ClipText.chapters(23, 2, 24, 2, ::items)
        assertEquals(listOf(23, 24), chs.map { it.number })
        val v23 = chs[0].items.filterIsInstance<ScriptureItem.Verse>().map { it.verse }.distinct()
        assertEquals((2..lastOf23).toList(), v23)
        assertEquals(listOf(1, 2), chs[1].items.filterIsInstance<ScriptureItem.Verse>().map { it.verse }.distinct())
        assertTrue(chs.all { it.items.first() is ScriptureItem.Verse }, "no heading before the first verse")
    }

    @Test fun `typeset at the clipping's width in the source Bible's type, clean of markers`() {
        val source = BibleBinding(columnWidthMm = 120.0, footnoteMarkers = true, xrefLetters = true)
        val b = ClipText.binding(source, 60.0)
        val l = BibleTypesetter(b, FixedMeasurer).typeset(ClipText.chapters(23, 1, 23, 3, ::items))
        assertEquals(60.0, l.widthMm, 1e-9)
        assertTrue(l.runs.all { it.x >= ClipText.PAD_MM - 1e-6 && it.x + it.width <= 60.0 - ClipText.PAD_MM + 1e-6 })
        assertTrue(l.runs.none { Markers.isMarker(l, it) })
        assertEquals(source.bodySizeMm, b.bodySizeMm)
        assertEquals(setOf(1, 2, 3), l.runs.filter { it.verse > 0 }.map { it.verse }.toSet())
    }

    @Test fun `the reference has its own strip beneath, and no verse moves for it`() {
        val b = ClipText.binding(BibleBinding(columnWidthMm = 120.0), 60.0)
        val chs = ClipText.chapters(23, 1, 23, 3, ::items)
        val l = BibleTypesetter(b, FixedMeasurer).typeset(chs)
        val without = BibleTypesetter(b.copy(bottomMm = ClipText.PAD_MM), FixedMeasurer).typeset(chs)
        assertEquals(without.heightMm + ClipText.REFERENCE_MM, l.heightMm, 1e-9)
        assertEquals(without.runs.map { Triple(it.text, it.x, it.baseline) }, l.runs.map { Triple(it.text, it.x, it.baseline) })
        assertTrue(l.lines.maxOf { it.bottom } <= l.heightMm - ClipText.PAD_MM - ClipText.REFERENCE_MM + 1e-6)
    }

    @Test fun `verse numbers hung in the margin stay inside the scrap`() {
        val source = BibleBinding(columnWidthMm = 120.0, verseNumbers = BibleBinding.VerseNumbers.MARGIN)
        val b = ClipText.binding(source, 60.0)
        val l = BibleTypesetter(b, FixedMeasurer).typeset(ClipText.chapters(23, 1, 23, 6, ::items))
        assertEquals(60.0, l.widthMm, 1e-9)
        val numbers = l.runs.filter { it.x < b.marginLeftMm - 1e-6 }
        assertTrue(numbers.isNotEmpty(), "the numbers hang left of the text")
        assertTrue(l.runs.all { it.x >= 0.5 && it.x + it.width <= 60.0 - ClipText.PAD_MM + 1e-6 }, "nothing is cut off at either edge")
    }
}
