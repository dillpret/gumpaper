package app.gumpaper.text.layout

// Spec: MARGIN-07, MARGIN-11, GATE-09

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

    @Test fun unmarkedWordsFadeMoreWithDistanceAndCutWordsVanish() {
        // Marks on line 4 and line 6 make a fragment wider than line 5's middle words.
        val f = Clipping.plan(layout, listOf(underline(4, 30.0, 40.0), underline(6, 30.0, 40.0))).single()
        val marked = Clipping.emphasis(layout, f, listOf(doubleArrayOf(30.0, layout.lines[4].baseline + 0.5, 40.0, layout.lines[4].baseline + 0.5)))
        assertTrue(marked.isNotEmpty())
        val levels = Clipping.fadeLevels(layout, f, marked)
        for (ri in marked) assertEquals(0.0, levels[ri])
        val faded = levels.filter { it.value in 0.01..0.99 }
        assertTrue(faded.isNotEmpty())
        assertTrue(faded.values.all { it >= Clipping.FADE_FIRST && it <= Clipping.FADE_MAX })
        // Further from the marks is fainter: the last word of the fragment fades at least as much as the first unmarked one after the marks.
        val order = levels.keys.sorted()
        val afterMarks = order.filter { it > marked.max() && levels[it]!! < 1.0 }
        if (afterMarks.size >= 2) assertTrue(levels[afterMarks.last()]!! >= levels[afterMarks.first()]!!)
        // A word that crosses the fragment's edge is gone, never shown as a sliver.
        for ((ri, lv) in levels) {
            val r = layout.runs[ri]
            if (r.x < f.minX || r.x + r.width > f.maxX) assertEquals(1.0, lv, r.text)
        }
    }

    @Test fun withNoMarkedWordsEveryWholeWordFadesEvenly() {
        val f = Clipping.plan(layout, listOf(underline(4, 20.0, 50.0))).single()
        val levels = Clipping.fadeLevels(layout, f, emptySet())
        assertTrue(levels.values.filter { it < 1.0 }.all { it == Clipping.FADE_FIRST })
    }
}
