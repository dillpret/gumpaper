package app.gumpaper.core.keepsake

import app.gumpaper.core.MmRect
import kotlin.math.abs

/**
 * What a Keepsake's sticker or mark stands for on paper without printed words (TAG-17): the title
 * it lies on or touches, or the lines of handwriting it is beside, under or round. It goes only by
 * where ink lies, never by reading it (SCOPE-07). All distances are [Gate] TAG-17: tune on real pages.
 */
class WrittenNear(strokes: List<MmRect>, private val titles: List<Title> = emptyList()) {
    /** A heading: its [area] on the page and the [words] written in it, the whole area while there are none. */
    class Title(val area: MmRect, val words: MmRect = area)

    /** Each line of handwriting and each title, whole. */
    val lines: List<MmRect> = lines(strokes) + titles.map { it.words }

    /** The whole of what a use at [use] stands for; empty when nothing is near. */
    fun of(use: MmRect): MmRect {
        titles.filter { it.area.outset(TOUCH_MM).intersects(use) }.let { t -> if (t.isNotEmpty()) return t.fold(MmRect.EMPTY) { a, b -> a.union(b.words) } }
        if (use.height <= FLAT_MM && use.width >= UNDERLINE_MM) return underlined(use)
        val beside = lines.filter { acrossGap(it, use) <= BESIDE_MM }
        // The lines it reaches down along: more than one when it is tall enough.
        val rows = beside.filter { middle(it) in use.minY..use.maxY || middle(use) in it.minY..it.maxY }
        if (rows.isNotEmpty()) return rows.reduce(MmRect::union)
        beside.filter { shared(it, use) > 0 }.maxByOrNull { shared(it, use) }?.let { return it }
        // Under the writing, or over it when there is nothing above.
        val near = lines.filter { acrossGap(it, use) <= 0 && downGap(it, use) <= UNDER_MM }
        return near.filter { it.maxY <= use.minY }.maxByOrNull { it.maxY } ?: near.minByOrNull { it.minY } ?: MmRect.EMPTY
    }

    /** The line that the flat stroke [use] runs under or through: the lowest one that starts above it. */
    private fun underlined(use: MmRect): MmRect = lines.filter { acrossGap(it, use) <= TOUCH_MM && middle(it) <= middle(use) + THROUGH_MM && middle(use) <= it.maxY + UNDER_MM }
        .minByOrNull { abs(it.maxY - middle(use)) } ?: MmRect.EMPTY

    /** A line while its strokes are gathered from left to right; [top] and [bottom] follow writing that climbs or sinks. */
    private class Row(var box: MmRect) {
        var top = box.minY; var bottom = box.maxY
        fun add(s: MmRect) { box = box.union(s); top += (s.minY - top) * FOLLOW; bottom += (s.maxY - bottom) * FOLLOW }
        /** How much of [s], or of the line where that is lower, is level with the line: 0 to 1. */
        fun level(s: MmRect) = (minOf(bottom, s.maxY) - maxOf(top, s.minY)) / minOf(bottom - top, s.height).coerceAtLeast(0.1)
    }

    companion object {
        /** On a heading, or this near to it, is touching it. */
        const val TOUCH_MM = 1.5
        /** Something this far left or right of a line is still beside it. */
        const val BESIDE_MM = 20.0
        /** Something this far below a line is still under it. */
        const val UNDER_MM = 6.0
        /** A mark at most this high and at least this wide is a line drawn under words or through them. */
        const val FLAT_MM = 3.0
        const val UNDERLINE_MM = 7.0
        /** A line drawn through words may lie this much above their middle. */
        const val THROUGH_MM = 1.0
        /** Words further apart than this along a line are not one line: two columns, or a note in the corner. */
        const val WORDS_MM = 18.0
        /** Ink taller than this is a drawing or a bracket, not a word. */
        const val TALLEST_MM = 22.0
        /** Dots, commas and the bar of a t: they go with the line they are nearest to. */
        const val SMALL_MM = 1.2
        const val SMALL_REACH_MM = 3.0
        /** How much of a stroke must be level with a line to be written on it. */
        const val LEVEL = 0.4
        const val FOLLOW = 0.3

        private fun middle(r: MmRect) = (r.minY + r.maxY) / 2
        private fun shared(a: MmRect, b: MmRect) = minOf(a.maxY, b.maxY) - maxOf(a.minY, b.minY)
        private fun acrossGap(a: MmRect, b: MmRect) = maxOf(a.minX - b.maxX, b.minX - a.maxX)
        private fun downGap(a: MmRect, b: MmRect) = maxOf(a.minY - b.maxY, b.minY - a.maxY)

        /** The lines that [strokes] make, from the top down. */
        fun lines(strokes: List<MmRect>): List<MmRect> {
            val rows = ArrayList<Row>()
            val (small, body) = strokes.filter { it.height <= TALLEST_MM }.partition { it.height <= SMALL_MM }
            for (s in body.sortedWith(compareBy({ it.minX }, { it.minY }))) {
                val row = rows.filter { s.minX - it.box.maxX <= WORDS_MM && it.level(s) >= LEVEL }.maxByOrNull { it.level(s) - (s.minX - it.box.maxX).coerceAtLeast(0.0) / WORDS_MM }
                if (row != null) row.add(s) else rows += Row(s)
            }
            val lines = rows.mapTo(ArrayList()) { it.box }
            // A long flat stroke is a rule or an underline, not part of the words.
            for (s in small) if (s.width <= UNDERLINE_MM) {
                val at = lines.indices.filter { UseClusters.gap(rows[it].box, s) <= SMALL_REACH_MM }.minByOrNull { UseClusters.gap(rows[it].box, s) }
                if (at != null) lines[at] = lines[at].union(s)
            }
            return lines.sortedWith(compareBy({ it.minY }, { it.minX }))
        }
    }
}
