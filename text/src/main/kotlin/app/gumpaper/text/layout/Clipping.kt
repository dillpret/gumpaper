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
     * How far each printed word in [f] fades (MARGIN-07; owner 2026-12-19: the mockup's faded
     * print). Words the note marks ([marked], from [emphasis]) keep full strength. Every other word
     * fades more the further it is, in reading order, from the nearest marked word, like the last
     * copies of a print run thinning out, but never vanishes. A word the fragment's edge would cut
     * is gone entirely, so a clipping never shows a sliver of a word. Returns run index to level,
     * 0 (full strength) to 1 (gone); runs not listed are not in the fragment.
     */
    fun fadeLevels(layout: FrozenLayout, f: Fragment, marked: Set<Int>): Map<Int, Double> {
        val order = ArrayList<Int>()
        for (li in f.firstLine..f.lastLine) {
            val ln = layout.lines[li]
            for (ri in ln.firstRun until ln.firstRun + ln.runCount) {
                val r = layout.runs[ri]
                if (r.charLength > 0 && r.x <= f.maxX && r.x + r.width >= f.minX) order += ri
            }
        }
        val marks = order.indices.filter { order[it] in marked }
        val out = HashMap<Int, Double>()
        for ((i, ri) in order.withIndex()) {
            val r = layout.runs[ri]
            out[ri] = when {
                r.x < f.minX - 1e-6 || r.x + r.width > f.maxX + 1e-6 -> 1.0
                ri in marked -> 0.0
                marks.isEmpty() -> FADE_FIRST
                else -> {
                    val d = marks.minOf { kotlin.math.abs(it - i) }
                    min(FADE_MAX, FADE_FIRST + FADE_STEP * (d - 1))
                }
            }
        }
        return out
    }

    /** The fade of an unmarked word next to a marked one, the extra fade per word further away, and the most an uncut word fades. */
    const val FADE_FIRST = 0.55
    const val FADE_STEP = 0.05
    const val FADE_MAX = 0.88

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
            val bracket = !closed && (y1 - y0) > lineH * 1.5 && (x1 - x0) < (y1 - y0) * 0.3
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
                // Beside a bracket: the lines it spans, on the text side of it.
                if (!hit && bracket && cy in y0..y1) {
                    val textLeft = runs.minOf { layout.runs[it].x }; val textRight = runs.maxOf { layout.runs[it].x + layout.runs[it].width }
                    hit = if ((x0 + x1) / 2 < (textLeft + textRight) / 2) r.x >= x0 else r.x + r.width <= x1
                }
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
