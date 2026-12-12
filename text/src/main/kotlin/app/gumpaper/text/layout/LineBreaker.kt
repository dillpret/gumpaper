package app.gumpaper.text.layout

import kotlin.math.abs
import kotlin.math.min

/**
 * Total-fit line breaking in the manner of Knuth and Plass: a paragraph is boxes, glue and
 * penalties, and the breaker picks the set of breaks with the least total demerits, so a
 * paragraph is spaced evenly rather than greedily. Used for justified and ragged text alike
 * (ragged text measures badness against a fixed allowance instead of the glue's stretch).
 */
internal object LineBreaker {
    sealed class Item { abstract val width: Double }
    /** [tag] is whatever the caller needs back when placing the box. */
    class Box(override val width: Double, val tag: Any?) : Item()
    class Glue(override val width: Double, val stretch: Double, val shrink: Double) : Item()
    /** [width] is added only when the line breaks here (a hyphen). [cost] at or above [FORBID] never breaks. */
    class Penalty(override val width: Double, val cost: Double, val flagged: Boolean, val tag: Any? = null) : Item()

    const val FORBID = 10_000.0
    const val FORCE = -10_000.0

    /** Line [index] (0-based within the paragraph) is [width] wide. */
    fun interface Widths { fun width(index: Int): Double }

    class Options(
        val justify: Boolean,
        /** Ragged text: stretch allowance per line used to judge how ragged a line is. */
        val raggedAllowance: Double = 0.0,
        val maxRatio: Double = if (justify) 2.5 else 1.5,
        val linePenalty: Double = 10.0,
        val doubleHyphenDemerits: Double = 3000.0,
        /** Lines whose width may still differ (drop numeral, indents); later lines are all alike. */
        val distinctLines: Int = 4,
    )

    /** A chosen line: items [start, end), where end is the break item (exclusive); [ratio] scales glue. */
    class Line(val start: Int, val end: Int, val ratio: Double, val hyphenated: Boolean)

    private class Node(val index: Int, val line: Int, val demerits: Double, val prev: Node?, val flagged: Boolean, val ratio: Double)

    /** [items] must end with a forced break. */
    fun breakLines(items: List<Item>, widths: Widths, opt: Options): List<Line> =
        run(items, widths, opt, opt.maxRatio) ?: run(items, widths, opt, Double.POSITIVE_INFINITY)!!

    private fun run(items: List<Item>, widths: Widths, opt: Options, maxRatio: Double): List<Line>? {
        val n = items.size
        require(n > 0 && (items.last() as? Penalty)?.cost == FORCE) { "paragraph must end with a forced break" }
        // Prefix sums over boxes and glue.
        val sw = DoubleArray(n + 1); val sy = DoubleArray(n + 1); val sz = DoubleArray(n + 1)
        for (i in 0 until n) {
            val it = items[i]
            sw[i + 1] = sw[i] + if (it is Penalty) 0.0 else it.width
            sy[i + 1] = sy[i] + if (it is Glue) it.stretch else 0.0
            sz[i + 1] = sz[i] + if (it is Glue) it.shrink else 0.0
        }
        // After breaking at b, the next line starts at the first box at or after b (glue and penalties vanish).
        fun startAfter(b: Int): Int { var s = b; while (s < n && items[s] !is Box) s++; return s }

        var active = ArrayList<Node>().apply { add(Node(-1, 0, 0.0, null, false, 0.0)) }
        var rescue: Node? = null
        var last: Node? = null
        for (b in 0 until n) {
            val item = items[b]
            val legal = when (item) {
                is Glue -> b > 0 && items[b - 1] is Box
                is Penalty -> item.cost < FORBID
                is Box -> false
            }
            if (!legal) continue
            val forced = item is Penalty && item.cost <= FORCE
            val best = HashMap<Int, Node>()
            val keep = ArrayList<Node>(active.size)
            for (a in active) {
                val s = if (a.index < 0) 0 else startAfter(a.index + 1)
                val lineIdx = a.line
                val w = widths.width(lineIdx)
                val natural = sw[b] - sw[s] + if (item is Penalty) item.width else 0.0
                val stretch = if (opt.justify) sy[b] - sy[s] else opt.raggedAllowance
                val shrink = if (opt.justify) sz[b] - sz[s] else 0.0
                val ratio = when {
                    natural < w -> if (forced) 0.0 else if (stretch > 0) (w - natural) / stretch else Double.POSITIVE_INFINITY
                    natural > w -> if (shrink > 0) (w - natural) / shrink else Double.NEGATIVE_INFINITY
                    else -> 0.0
                }
                if (ratio < -1.0) {
                    // Too long already; it only gets longer. Keep as a rescue in case nothing fits.
                    if (rescue == null || a.demerits < rescue!!.demerits) rescue = a
                    continue
                }
                keep += a
                if (ratio > maxRatio) continue
                val badness = 100.0 * abs(ratio).let { it * it * it }
                val pen = (item as? Penalty)?.cost ?: 0.0
                var d = (opt.linePenalty + badness).let { it * it }
                if (pen > 0) d += pen * pen else if (pen > FORCE) d -= pen * pen
                val flagged = item is Penalty && item.flagged
                if (flagged && a.flagged) d += opt.doubleHyphenDemerits
                val total = a.demerits + d
                val key = min(lineIdx + 1, opt.distinctLines)
                val cur = best[key]
                if (cur == null || total < cur.demerits) best[key] = Node(b, lineIdx + 1, total, a, flagged, if (forced || !opt.justify) 0.0 else ratio)
            }
            active = keep
            if (best.isEmpty() && active.isEmpty()) {
                // Nothing fits: take an overfull line from the best rescue node rather than fail.
                // On the first pass a loose line may still be possible: try again without a limit.
                if (maxRatio.isFinite()) return null
                val r = rescue ?: return null
                best[0] = Node(b, r.line + 1, r.demerits + 1e9, r, false, -1.0)
                rescue = null
            }
            active.addAll(best.values)
            if (forced) { last = best.values.minByOrNull { it.demerits }; active = ArrayList(listOfNotNull(last)); rescue = null }
        }
        val end = last ?: return null
        val lines = ArrayList<Line>()
        var node: Node? = end
        while (node?.prev != null) {
            val a = node.prev!!
            val s = if (a.index < 0) 0 else startAfter(a.index + 1)
            lines += Line(s, node.index, node.ratio, node.flagged)
            node = a
        }
        return lines.reversed()
    }
}
