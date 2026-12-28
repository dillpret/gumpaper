package app.gumpaper.text.layout

// Spec: MARGIN-11

import kotlin.test.assertEquals
import kotlin.test.assertNull
import kotlin.test.assertTrue
import org.junit.Test

/** Notes lie in the margin in the order of the words they mark (owner, 2026-12-27: not so along a line). */
class NoteOrderTest {
    private val binding = BibleBinding(columnWidthMm = 90.0)
    private val layout = BibleTypesetter(binding, FixedMeasurer, fontHashes = BundledFonts.identities(binding.bodyFamily, binding.headingFamily))
        .typeset(listOf(Samples.chapter(23, Samples.psalm23), Samples.chapter(24, Samples.prose)))

    private fun words(line: Int) = layout.lines[line].let { ln -> (ln.firstRun until ln.firstRun + ln.runCount).map { layout.runs[it] }.filter { it.charLength > 0 } }
    private fun lineH(line: Int) = layout.lines[line].let { it.bottom - it.top }

    /** An underline from [early] mm before word [from] to the end of word [to] of [line], as thick as a pen. */
    private fun under(line: Int, from: Int, to: Int = from, early: Double = 0.4, dy: Double = 0.3): Clipping.Box {
        val l = layout.lines[line]; val w = words(line)
        return Clipping.Box(w[from].x - early, l.baseline + dy, w[to].x + w[to].width + 0.4, l.baseline + dy + 0.7)
    }
    /** A highlight over the letters of words [from] to [to] of [line], reaching [up] of the line's height into the line above. */
    private fun over(line: Int, from: Int, to: Int = from, up: Double = 0.15): Clipping.Box {
        val l = layout.lines[line]; val w = words(line)
        return Clipping.Box(w[from].x - 0.5, l.top - up * lineH(line), w[to].x + w[to].width + 0.5, l.baseline + 0.6)
    }

    private fun assertOrder(what: String, vararg notes: List<Clipping.Box>) {
        val keys = notes.map { NoteOrder.startKey(layout, it)!! }
        for (i in 1 until keys.size) assertTrue(keys[i - 1] < keys[i], "$what: ${keys[i - 1]} before ${keys[i]}")
    }

    /** Lines of plain words, with enough of them to mark three. */
    private val lines = layout.lines.indices.filter { words(it).size >= 6 }

    @Test fun downThePage() = assertOrder("down", listOf(under(lines[0], 3)), listOf(under(lines[1], 0)), listOf(under(lines[5], 1)))

    @Test fun alongALineEachWordHasItsOwnPlace() {
        for (li in lines) for (i in 1 until words(li).size) assertOrder("line $li, word $i", listOf(under(li, i - 1)), listOf(under(li, i)))
    }

    /** The owner's own words: after the underline before it, and before the one after it or below it. */
    @Test fun aLaterWordOnTheLineComesBetween() {
        val (a, b) = lines.zipWithNext().first { (a, b) -> b == a + 1 }
        assertOrder("between", listOf(under(a, 0, 1)), listOf(under(a, 3)), listOf(under(a, 5)), listOf(under(b, 0)))
    }

    @Test fun aHighlightThatPokesIntoTheLineAboveStaysOnItsOwn() {
        val (a, b) = lines.zipWithNext().first { (a, b) -> b == a + 1 }
        assertOrder("poking up", listOf(under(a, 4)), listOf(over(b, 0)), listOf(under(b, 2)))
    }

    @Test fun anUnderlineDrawnLowBelongsToTheWordsOverIt() {
        val (a, b) = lines.zipWithNext().first { (a, b) -> b == a + 1 }
        val low = layout.lines[b].top - layout.lines[a].baseline
        assertEquals(NoteOrder.startKey(layout, listOf(under(a, 2))), NoteOrder.startKey(layout, listOf(under(a, 2, dy = low))))
    }

    @Test fun aNoteOfSeveralLinesStartsWhereItsFirstLineDoes() {
        val (a, b) = lines.zipWithNext().first { (a, b) -> b == a + 1 }
        // Its second line begins far to the left, which must not pull it before the word in between.
        assertOrder("wrapped", listOf(under(a, 1)), listOf(under(b, 0, 4), under(a, 3, 5)), listOf(under(a, 4)))
    }

    @Test fun aLineDownTheSideStartsWithItsFirstLine() {
        val a = lines[1]
        val side = Clipping.Box(layout.widthMm - 1.5, layout.lines[a].top + 0.2, layout.widthMm - 0.5, layout.lines[a + 3].baseline)
        assertOrder("beside", listOf(under(lines[0], 5)), listOf(side), listOf(under(a, 2)))
    }

    /** Headings have no verse, but they stand in the text all the same. */
    @Test fun aMarkedHeadingKeepsItsPlaceInTheText() {
        val head = layout.lines.indices.first { li -> li > lines[0] && layout.lines[li].runCount > 0 && layout.lines[li].let { ln -> (ln.firstRun until ln.firstRun + ln.runCount).all { layout.runs[it].verse == 0 } } }
        val r = layout.runs[layout.lines[head].firstRun]; val l = layout.lines[head]
        assertOrder("heading", listOf(under(lines[0], 0)), listOf(Clipping.Box(r.x, l.baseline + 0.3, r.x + r.width, l.baseline + 1.0)), listOf(under(lines.last { it > head }, 0)))
    }

    @Test fun aNoteWithoutMarksHasNoPlace() = assertNull(NoteOrder.startKey(layout, emptyList()))
}
