package app.gumpaper.text.layout

import kotlin.math.max
import kotlin.math.min

/**
 * Where a note's margin clipping comes from (MARGIN-07): the Bible around its marks, padded to
 * whole lines, split into fragments where marks are more than [gapLines] lines apart (GATE-07).
 * Rectangles are in scroll millimetres. Pure geometry so it is tested without a device.
 */
object Clipping {
    /** One fragment: the text lines [firstLine]..[lastLine] between [minX] and [maxX]. */
    data class Fragment(val firstLine: Int, val lastLine: Int, val minX: Double, val top: Double, val maxX: Double, val bottom: Double) {
        val width get() = maxX - minX
        val height get() = bottom - top
    }

    /** A mark's box: (minX, minY, maxX, maxY) in scroll millimetres. */
    data class Box(val minX: Double, val minY: Double, val maxX: Double, val maxY: Double)

    fun plan(layout: FrozenLayout, marks: List<Box>, gapLines: Int = 3, padMm: Double = 1.5): List<Fragment> {
        if (marks.isEmpty() || layout.lines.isEmpty()) return emptyList()
        // Each mark covers a run of lines; a mark between lines (a margin note) takes the nearest.
        class Span(val first: Int, val last: Int, val minX: Double, val maxX: Double)
        val spans = marks.map { b ->
            val r = layout.linesIn(b.minY, b.maxY)
            val first = if (r.isEmpty()) nearestLine(layout, (b.minY + b.maxY) / 2) else r.first
            val last = if (r.isEmpty()) first else r.last
            Span(first, last, b.minX, b.maxX)
        }.sortedBy { it.first }
        val out = ArrayList<Fragment>()
        var first = spans[0].first; var last = spans[0].last; var lo = spans[0].minX; var hi = spans[0].maxX
        fun flush() {
            // Padded to whole lines vertically and whole words sideways (MARGIN-07): no word
            // the marks touch is cut, but the clipping stays as narrow as the marks.
            var tl = lo; var th = hi
            for (li in first..last) {
                val ln = layout.lines[li]
                for (ri in ln.firstRun until ln.firstRun + ln.runCount) {
                    val r = layout.runs[ri]
                    if (r.charLength <= 0 || r.x > hi || r.x + r.width < lo) continue
                    tl = min(tl, r.x); th = max(th, r.x + r.width)
                }
            }
            out += Fragment(first, last, max(0.0, tl - padMm), layout.lines[first].top, min(layout.widthMm, th + padMm), layout.lines[last].bottom)
        }
        for (s in spans.drop(1)) {
            if (s.first - last > gapLines) { flush(); first = s.first; last = s.last; lo = s.minX; hi = s.maxX }
            else { last = max(last, s.last); lo = min(lo, s.minX); hi = max(hi, s.maxX) }
        }
        flush()
        return out
    }

    private fun nearestLine(layout: FrozenLayout, y: Double): Int {
        val lines = layout.lines
        var best = 0; var d = Double.MAX_VALUE
        val near = layout.linesIn(y - 20, y + 20).let { if (it.isEmpty()) lines.indices else it }
        for (i in near) { val c = (lines[i].top + lines[i].bottom) / 2; val dd = kotlin.math.abs(c - y); if (dd < d) { d = dd; best = i } }
        return best
    }

    /**
     * Sort key for where a note's text starts (MARGIN-11): chapter, verse and character offset
     * of the first run on its first line, zero padded so keys sort as strings.
     */
    fun startKey(layout: FrozenLayout, fragments: List<Fragment>): String? {
        val f = fragments.minByOrNull { it.firstLine } ?: return null
        val line = layout.lines[f.firstLine]
        if (line.runCount == 0) return null
        val run = (line.firstRun until line.firstRun + line.runCount).map { layout.runs[it] }
            .firstOrNull { it.x + it.width >= f.minX } ?: layout.runs[line.firstRun]
        return "%04d.%04d.%08d".format(run.chapter, run.verse, run.charStart)
    }
}
