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
            // Owner 2026-12-19: a long thin vertical mark (a bracket or a line down the side)
            // marks every line beside it, so its clipping takes those lines whole.
            if (isVerticalMark(layout, b, first, last)) {
                val (a, z) = lineExtent(layout, first, last)
                Span(first, last, min(a, b.minX), max(z, b.maxX))
            } else Span(first, last, b.minX, b.maxX)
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

    /**
     * The small reference line beneath a fragment (MARGIN-07): the verses it shows, such as
     * "Psalm 23:1-3", "John 3:16" or "Genesis 1:31–2:2". Null when it shows no verse text.
     */
    fun reference(layout: FrozenLayout, f: Fragment, bookName: String): String? {
        var first: FrozenLayout.PlacedRun? = null; var last: FrozenLayout.PlacedRun? = null
        for (li in f.firstLine..f.lastLine) {
            val ln = layout.lines[li]
            for (ri in ln.firstRun until ln.firstRun + ln.runCount) {
                val r = layout.runs[ri]
                if (r.chapter <= 0 || r.verse <= 0 || r.charLength <= 0 || r.x > f.maxX || r.x + r.width < f.minX) continue
                if (first == null) first = r
                last = r
            }
        }
        val a = first ?: return null; val b = last!!
        return when {
            a.chapter != b.chapter -> "$bookName ${a.chapter}:${a.verse}\u2013${b.chapter}:${b.verse}"
            a.verse != b.verse -> "$bookName ${a.chapter}:${a.verse}-${b.verse}"
            else -> "$bookName ${a.chapter}:${a.verse}"
        }
    }

    /**
     * How far each printed word in [f] fades (MARGIN-07; owner 2026-12-19: "a radius from any ink
     * so that ink is never faded; the fading can be faster up and down than left and right").
     * Words the note marks ([marked], from [emphasis]) keep full strength. Every other word fades
     * with its distance from the nearest ink in the fragment ([ink], centre lines as x, y pairs in
     * scroll millimetres), counting vertical distance [VERTICAL_WEIGHT] times, like the last
     * copies of a print run thinning out, but never vanishes. A word the fragment's edge would cut
     * is gone entirely, so a clipping never shows a sliver of a word. Ink itself is drawn on top of
     * the faded print and never fades. Returns run index to level, 0 (full strength) to 1 (gone);
     * runs not listed are not in the fragment.
     */
    fun fadeLevels(layout: FrozenLayout, f: Fragment, marked: Set<Int>, ink: List<DoubleArray> = emptyList()): Map<Int, Double> {
        val out = HashMap<Int, Double>()
        for (li in f.firstLine..f.lastLine) {
            val ln = layout.lines[li]
            for (ri in ln.firstRun until ln.firstRun + ln.runCount) {
                val r = layout.runs[ri]
                if (r.charLength <= 0 || r.x > f.maxX || r.x + r.width < f.minX) continue
                out[ri] = when {
                    r.x < f.minX - 1e-6 || r.x + r.width > f.maxX + 1e-6 -> 1.0
                    ri in marked -> 0.0
                    ink.isEmpty() -> FADE_NO_INK
                    else -> {
                        val d = inkDistance(ink, r.x, ln.top, r.x + r.width, ln.baseline)
                        min(FADE_MAX, FADE_FIRST + FADE_PER_MM * d)
                    }
                }
            }
        }
        return out
    }

    /** Distance from the box to the nearest ink point, vertical distance weighted (0 when ink touches it). */
    internal fun inkDistance(ink: List<DoubleArray>, x0: Double, y0: Double, x1: Double, y1: Double): Double {
        var best = Double.MAX_VALUE
        for (st in ink) {
            var i = 0
            while (i + 1 < st.size) {
                val dx = max(0.0, max(x0 - st[i], st[i] - x1))
                val dy = max(0.0, max(y0 - st[i + 1], st[i + 1] - y1)) * VERTICAL_WEIGHT
                best = min(best, kotlin.math.hypot(dx, dy))
                i += 2
            }
        }
        return best
    }

    /** The fade of an unmarked word touching ink, the extra fade per millimetre away, and the most an uncut word fades. */
    const val FADE_FIRST = 0.3
    const val FADE_PER_MM = 0.06
    const val FADE_MAX = 0.88
    /** The even fade of unmarked words when no ink positions are given (the binding workshop's samples). */
    const val FADE_NO_INK = 0.6
    /** Fading runs this many times faster up and down than sideways. */
    const val VERTICAL_WEIGHT = 2.5

    /**
     * A long thin vertical mark (owner 2026-12-19): taller than one and a half lines and much
     * narrower than tall. It marks every line beside it rather than the words it touches.
     */
    fun isVerticalMark(layout: FrozenLayout, b: Box, first: Int, last: Int): Boolean {
        val lineH = layout.lines[first].let { it.bottom - it.top }
        val h = b.maxY - b.minY; val w = b.maxX - b.minX
        return last > first && h > lineH * 1.5 && w < h * 0.35
    }

    /** The left and right ends of the printed text on lines [first]..[last]. */
    private fun lineExtent(layout: FrozenLayout, first: Int, last: Int): Pair<Double, Double> {
        var a = Double.MAX_VALUE; var z = -Double.MAX_VALUE
        for (li in first..last) {
            val ln = layout.lines[li]
            for (ri in ln.firstRun until ln.firstRun + ln.runCount) {
                val r = layout.runs[ri]
                if (r.charLength <= 0) continue
                a = min(a, r.x); z = max(z, r.x + r.width)
            }
        }
        return if (a > z) 0.0 to layout.widthMm else a to z
    }

    /**
     * Which printed words a note's ink marks (MARGIN-07, GATE-09), worked out from the ink's
     * footprint rather than its bounding box: words the ink covers or underlines, words inside a
     * loop or box drawn around them (even one that touches neighbouring lines), and the lines
     * beside a bracket. [strokes] are centre lines as x, y pairs in scroll millimetres. Returns the
     * indices of the marked runs in [f]; every other word there fades.
     */
    fun emphasis(layout: FrozenLayout, f: Fragment, strokes: List<DoubleArray>): Set<Int> {
        val out = HashSet<Int>()
        val runs = ArrayList<Int>()
        for (li in f.firstLine..f.lastLine) {
            val ln = layout.lines[li]
            for (ri in ln.firstRun until ln.firstRun + ln.runCount) {
                val r = layout.runs[ri]
                if (r.charLength > 0 && r.x <= f.maxX && r.x + r.width >= f.minX) runs += ri
            }
        }
        fun lineOf(ri: Int) = layout.lines[(f.firstLine..f.lastLine).first { li -> val ln = layout.lines[li]; ri >= ln.firstRun && ri < ln.firstRun + ln.runCount }]
        for (st in strokes) {
            if (st.size < 2) continue
            var x0 = Double.MAX_VALUE; var y0 = Double.MAX_VALUE; var x1 = -Double.MAX_VALUE; var y1 = -Double.MAX_VALUE
            for (i in st.indices step 2) { x0 = min(x0, st[i]); x1 = max(x1, st[i]); y0 = min(y0, st[i + 1]); y1 = max(y1, st[i + 1]) }
            val n = st.size / 2
            val gap = kotlin.math.hypot(st[0] - st[st.size - 2], st[1] - st[st.size - 1])
            val diag = kotlin.math.hypot(x1 - x0, y1 - y0)
            val closed = n >= 8 && diag > 2.0 && gap < diag * 0.3
            val lineH = layout.lines[f.firstLine].let { it.bottom - it.top }
            // Owner 2026-12-19: long thin horizontal marks pick the words they mark, long thin
            // vertical ones every line beside them, and wider shapes (circlings, borders, a
            // bracket round a phrase) the text they go around.
            val bracket = !closed && (y1 - y0) > lineH * 1.5 && (x1 - x0) < (y1 - y0) * 0.35
            val around = !closed && !bracket && (y1 - y0) > lineH * 1.2 && (x1 - x0) > lineH * 1.2 && n >= 8
            for (ri in runs) {
                if (ri in out) continue
                val r = layout.runs[ri]; val ln = lineOf(ri)
                val cx = r.x + r.width / 2; val cy = (ln.top + ln.baseline) / 2
                // Covered or underlined: ink passes over the word or just beneath its baseline.
                val zx0 = r.x - 0.3; val zx1 = r.x + r.width + 0.3
                val zy0 = ln.top; val zy1 = ln.bottom + (ln.bottom - ln.baseline) * 0.5
                // A loop or box marks what it encloses, never the neighbouring words it brushes.
                var hit = false
                var i = if (closed) st.size else 0
                while (i < st.size - 2 && !hit) {
                    // Sample each segment about every 0.5 mm.
                    val ax = st[i]; val ay = st[i + 1]; val bx = st[i + 2]; val by = st[i + 3]
                    val steps = (kotlin.math.hypot(bx - ax, by - ay) / 0.5).toInt().coerceAtLeast(1)
                    for (k in 0..steps) {
                        val t = k.toDouble() / steps
                        val px = ax + (bx - ax) * t; val py = ay + (by - ay) * t
                        if (px in zx0..zx1 && py in zy0..zy1 && !inOtherLetters(layout, ln, py)) { hit = true; break }
                    }
                    i += 2
                }
                if (!hit && n == 1 && !closed) hit = st[0] in zx0..zx1 && st[1] in zy0..zy1
                // Enclosed by a loop or box.
                if (!hit && closed && cx in x0..x1 && cy in y0..y1) hit = inside(st, cx, cy)
                // An open shape that goes around text (a C, a border with a gap) marks what it encloses.
                if (!hit && around && cx in x0..x1 && cy in y0..y1) hit = inside(st, cx, cy)
                // Beside a bracket or a line down the side: every word of the lines it spans.
                if (!hit && bracket && cy in y0..y1) hit = true
                if (hit) out += ri
            }
        }
        return out
    }

    /**
     * True when [y] is inside the letters (top to baseline) of a line other than [ln]: ink there
     * marks that line's words, so a highlight across the next line never counts as underlining
     * this one (owner screenshots, 2026-12-19).
     */
    private fun inOtherLetters(layout: FrozenLayout, ln: FrozenLayout.PlacedLine, y: Double): Boolean =
        layout.linesIn(y, y + 1e-6).any { li -> val o = layout.lines[li]; o !== ln && y >= o.top && y <= o.baseline }

    /** Even-odd point-in-polygon over a stroke's centre line, closed from its end to its start. */
    private fun inside(st: DoubleArray, x: Double, y: Double): Boolean {
        var c = false
        val n = st.size / 2
        var j = n - 1
        for (i in 0 until n) {
            val xi = st[i * 2]; val yi = st[i * 2 + 1]; val xj = st[j * 2]; val yj = st[j * 2 + 1]
            if ((yi > y) != (yj > y) && x < (xj - xi) * (y - yi) / (yj - yi) + xi) c = !c
            j = i
        }
        return c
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
