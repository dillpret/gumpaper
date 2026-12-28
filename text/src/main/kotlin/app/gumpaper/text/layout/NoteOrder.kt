package app.gumpaper.text.layout

import kotlin.math.max
import kotlin.math.min

/**
 * Where in the text a note begins, which is the order of notes in the magic margin (MARGIN-11):
 * down the page, and along a line by the first word each note marks.
 */
object NoteOrder {
    /** How much of a word a mark must cover to start on it: a stroke often begins a little early, over the end of the word before. */
    private const val WORD_SHARE = 0.35
    private const val WORD_MM = 1.0

    /**
     * A key for the first word [marks] mark, or null when there are none. Keys sort as strings in
     * the order of the printed words. The layout of a bound book never changes, so neither do they.
     */
    fun startKey(layout: FrozenLayout, marks: List<Clipping.Box>): String? {
        if (marks.isEmpty() || layout.lines.isEmpty()) return null
        val from = marks.map { startOf(layout, it) }
        val line = from.minOf { it.line }
        return "%08d".format(wordAt(layout, line, from.filter { it.line == line }))
    }

    /** A mark's first line, and what it covers of it from side to side. */
    private class Start(val line: Int, val minX: Double, val maxX: Double)

    private fun startOf(layout: FrozenLayout, b: Clipping.Box): Start {
        val touched = layout.linesIn(b.minY, b.maxY)
        // A line down the side marks every line beside it whole, so its note starts where the first does.
        if (!touched.isEmpty() && Clipping.isVerticalMark(layout, b, touched.first, touched.last)) return Start(touched.first, -1e9, layout.widthMm)
        // The first line whose letters it runs through. One it only pokes into, as a highlight pokes
        // into the line above, doesn't count; an underline runs through none and belongs to the line it is under.
        val y = (b.minY + b.maxY) / 2
        val through = touched.firstOrNull { li -> layout.lines[li].let { (it.top + it.baseline) / 2 in b.minY..b.maxY } }
        return Start(through ?: lineOver(layout, y), b.minX, b.maxX)
    }

    /** The line a thin mark at [y] is meant for: the one it is in, or the one above when it runs over the tops of its letters. */
    private fun lineOver(layout: FrozenLayout, y: Double): Int {
        val li = layout.linesIn(y, y + 1e-6).firstOrNull() ?: return Clipping.nearestLine(layout, y)
        return if (li > 0 && y < layout.lines[li].let { (it.top + it.baseline) / 2 }) li - 1 else li
    }

    /** The first run of [line] that one of [marks] covers enough of, or else the one nearest their start. */
    private fun wordAt(layout: FrozenLayout, line: Int, marks: List<Start>): Int {
        val ln = layout.lines[line]
        val runs = (ln.firstRun until ln.firstRun + ln.runCount).filter { layout.runs[it].width > 0 }
        if (runs.isEmpty()) return ln.firstRun
        fun covered(ri: Int) = layout.runs[ri].let { r -> marks.maxOf { min(it.maxX, r.x + r.width) - max(it.minX, r.x) } }
        return runs.firstOrNull { covered(it) >= min(WORD_SHARE * layout.runs[it].width, WORD_MM) }
            // Beside the text or between two words: the largest overlap, which is the smallest gap when there is none.
            ?: runs.maxBy { covered(it) }
    }
}
