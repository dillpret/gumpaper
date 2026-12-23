package app.gumpaper.text.layout

// Spec: MARGIN-07, MARGIN-11, GATE-09

import kotlin.test.assertEquals
import kotlin.test.assertNotNull
import kotlin.test.assertTrue
import org.junit.Test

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

    private fun runsOn(line: Int) = layout.lines[line].let { ln -> (ln.firstRun until ln.firstRun + ln.runCount).filter { layout.runs[it].charLength > 0 } }
    private val whole get() = Clipping.Fragment(0, 12, 0.0, layout.lines[0].top, layout.widthMm, layout.lines[12].bottom)

    @Test fun theReferenceLineNamesTheVersesShown() {
        val f = Clipping.plan(layout, listOf(underline(4, 20.0, 50.0))).single()
        val ref = Clipping.reference(layout, f, "Psalm")!!
        assertTrue(Regex("""Psalm 23:\d+(-\d+)?""").matches(ref), ref)
        val both = Clipping.Fragment(0, layout.lines.lastIndex, 0.0, layout.lines[0].top, layout.widthMm, layout.lines.last().bottom)
        assertTrue(Regex("""Psalm 23:1\u201324:\d+""").matches(Clipping.reference(layout, both, "Psalm")!!), Clipping.reference(layout, both, "Psalm"))
    }

    @Test fun anUnderlineMarksOnlyTheWordsAboveIt() {
        val y = layout.lines[4].baseline + 0.6
        val marked = Clipping.emphasis(layout, whole, listOf(doubleArrayOf(20.0, y, 35.0, y, 50.0, y)))
        assertTrue(marked.isNotEmpty())
        for (ri in marked) {
            val r = layout.runs[ri]
            assertTrue(ri in runsOn(4), "only line 4: ${r.text}")
            assertTrue(r.x <= 50.3 && r.x + r.width >= 19.7, r.text)
        }
        // Words on line 4 well away from the underline fade.
        assertTrue(runsOn(4).any { it !in marked } || layout.runs[runsOn(4).last()].x < 50.0)
    }

    @Test fun aHighlightAcrossTheNextLineDoesNotMarkTheLineAbove() {
        // A broad highlighter stroke drawn high across line 5's letters, just under line 4.
        val l4 = layout.lines[4]; val l5 = layout.lines[5]
        val y = l4.bottom + (l4.bottom - l4.baseline) * 0.25
        assertTrue(y >= l5.top && y <= l5.baseline, "inside line 5's letters")
        val marked = Clipping.emphasis(layout, whole, listOf(doubleArrayOf(20.0, y, 35.0, y, 50.0, y)))
        assertTrue(marked.isNotEmpty())
        assertTrue(marked.none { it in runsOn(4) }, "line 4 is not underlined by line 5's highlight")
    }

    @Test fun aGenerousCircleMarksWhatItEnclosesNotTheLinesItTouches() {
        val ri = runsOn(6)[1]; val r = layout.runs[ri]; val ln = layout.lines[6]
        val cx = r.x + r.width / 2; val cy = (ln.top + ln.baseline) / 2
        val rx = r.width / 2 + 1.0; val ry = (ln.bottom - ln.top) * 0.95
        val pts = DoubleArray(80) { i -> val a = (i / 2) * Math.PI * 2 / 39; if (i % 2 == 0) cx + rx * Math.cos(a) else cy + ry * Math.sin(a) }
        val marked = Clipping.emphasis(layout, whole, listOf(pts))
        assertTrue(ri in marked)
        assertTrue(marked.none { it in runsOn(5) || it in runsOn(7) }, "neighbouring lines stay faded")
    }

    @Test fun aBracketMarksTheLinesBesideIt() {
        val top = layout.lines[2].top; val bottom = layout.lines[4].bottom
        val x = layout.runs[runsOn(2).first()].x - 1.0
        val marked = Clipping.emphasis(layout, whole, listOf(doubleArrayOf(x + 1, top, x, top + 1, x, bottom - 1, x + 1, bottom)))
        assertTrue(runsOn(3).all { it in marked })
        assertTrue(runsOn(6).none { it in marked })
    }

    @Test fun unmarkedWordsFadeWithDistanceFromInkFasterUpAndDownAndCutWordsVanish() {
        // Marks on line 4 and line 6 make a fragment wider than line 5's middle words.
        val f = Clipping.plan(layout, listOf(underline(4, 30.0, 40.0), underline(6, 30.0, 40.0))).single()
        val ink = listOf(doubleArrayOf(30.0, layout.lines[4].baseline + 0.5, 40.0, layout.lines[4].baseline + 0.5))
        val marked = Clipping.emphasis(layout, f, ink)
        assertTrue(marked.isNotEmpty())
        val levels = Clipping.fadeLevels(layout, f, marked, ink)
        for (ri in marked) assertEquals(0.0, levels[ri])
        val faded = levels.filter { it.value in 0.01..0.99 }
        assertTrue(faded.isNotEmpty())
        assertTrue(faded.values.all { it >= Clipping.FADE_FIRST && it <= Clipping.FADE_MAX })
        // Owner 2026-12-19: a radius from the ink, faster up and down than sideways. A word the
        // same distance below the ink as another is beside it fades more.
        val d = 4.0
        val side = Clipping.inkDistance(ink, 40.0 + d, 0.0, 50.0, layout.lines[4].baseline + 0.5)
        val below = Clipping.inkDistance(ink, 30.0, layout.lines[4].baseline + 0.5 + d, 40.0, 1000.0)
        assertTrue(below > side * 2, "vertical distance counts more: $below vs $side")
        // Words on the line two below the ink fade more than the nearest unmarked word on its own line.
        val sameLine = runsOn(4).filter { levels[it] != null && it !in marked && levels[it]!! < 1.0 }.minOfOrNull { levels[it]!! }
        val farLine = runsOn(6).filter { levels[it] != null && levels[it]!! < 1.0 }.minOfOrNull { levels[it]!! }
        if (sameLine != null && farLine != null) assertTrue(farLine > sameLine, "$farLine vs $sameLine")
        // A word that crosses the fragment's edge is gone, never shown as a sliver.
        for ((ri, lv) in levels) {
            val r = layout.runs[ri]
            if (r.x < f.minX || r.x + r.width > f.maxX) assertEquals(1.0, lv, r.text)
        }
    }

    @Test fun aLongVerticalMarkBesideTheTextClipsAndMarksWholeLines() {
        // Owner screenshot 2026-12-19: a wavy bracket right of the text picked only the last word of each line.
        val (a, z) = (2..5).flatMap { runsOn(it) }.let { rs -> rs.minOf { layout.runs[it].x } to rs.maxOf { layout.runs[it].x + layout.runs[it].width } }
        val top = layout.lines[2].top + 0.5; val bottom = layout.lines[5].bottom - 0.5
        val x = z + 3.0
        val squiggle = DoubleArray(24) { i -> val k = i / 2; if (i % 2 == 0) x + if (k % 2 == 0) 0.0 else 1.5 else top + (bottom - top) * k / 11 }
        val f = Clipping.plan(layout, listOf(Clipping.Box(x, top, x + 1.5, bottom))).single()
        assertTrue(f.minX <= a + 1e-6, "the clipping takes the lines whole: ${f.minX} vs $a")
        val marked = Clipping.emphasis(layout, f, listOf(squiggle))
        for (li in 2..5) assertTrue(runsOn(li).all { it in marked }, "line $li is marked whole")
    }

    @Test fun anOpenShapeAroundAPhraseMarksWhatItGoesAround() {
        // A "C" drawn around a word, open on the right: thicker than a line, so it marks what it surrounds.
        val ri = runsOn(6)[1]; val r = layout.runs[ri]; val ln = layout.lines[6]
        val cx = r.x + r.width / 2; val cy = (ln.top + ln.baseline) / 2
        val rx = r.width / 2 + 1.5; val ry = (ln.bottom - ln.top) * 0.9
        val pts = DoubleArray(60) { i -> val a = Math.PI * 0.3 + (i / 2) * Math.PI * 1.4 / 29; if (i % 2 == 0) cx + rx * Math.cos(a) else cy + ry * Math.sin(a) }
        val marked = Clipping.emphasis(layout, whole, listOf(pts))
        assertTrue(ri in marked)
    }

    @Test fun withNoMarkedWordsEveryWholeWordFadesEvenly() {
        val f = Clipping.plan(layout, listOf(underline(4, 20.0, 50.0))).single()
        val levels = Clipping.fadeLevels(layout, f, emptySet())
        assertTrue(levels.values.filter { it < 1.0 }.all { it == Clipping.FADE_NO_INK })
    }
}
