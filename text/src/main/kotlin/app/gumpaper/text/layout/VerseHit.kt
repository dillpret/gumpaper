package app.gumpaper.text.layout

import kotlin.math.max
import kotlin.math.min

/**
 * Which verse a finger presses in a frozen layout, and where that verse lies, for cross
 * references (XREF-01, XREF-10). Pure geometry over the layout, tested without a device.
 */
object VerseHit {
    /** One line's share of a verse: [left]..[right] between [top] and [bottom], in scroll millimetres. */
    data class Box(val left: Double, val top: Double, val right: Double, val bottom: Double)

    /**
     * The chapter and verse of the text or verse number under ([x], [y]), or null over headings,
     * blank paper or the page margins. A finger is wider than a word space, so a press within
     * [reachMm] of a verse's run still counts, the nearest run winning.
     */
    fun at(layout: FrozenLayout, x: Double, y: Double, reachMm: Double = 1.5): Pair<Int, Int>? {
        var best: FrozenLayout.PlacedRun? = null; var bestD = Double.MAX_VALUE
        for (li in layout.linesIn(y - reachMm, y + reachMm)) {
            val ln = layout.lines[li]
            val dy = when { y < ln.top -> ln.top - y; y > ln.bottom -> y - ln.bottom; else -> 0.0 }
            for (ri in ln.firstRun until ln.firstRun + ln.runCount) {
                val r = layout.runs[ri]
                if (r.chapter <= 0 || r.verse <= 0) continue
                val dx = when { x < r.x -> r.x - x; x > r.x + r.width -> x - r.x - r.width; else -> 0.0 }
                val d = dx + dy
                if (d < bestD) { bestD = d; best = r }
            }
        }
        return best?.takeIf { bestD <= reachMm }?.let { it.chapter to it.verse }
    }

    /**
     * The verse's boxes, one per line it runs over, top to bottom (empty if the layout lacks it).
     * A heading inside a verse ends the boxes there: the slip and the light only need the start.
     */
    fun boxes(layout: FrozenLayout, chapter: Int, verse: Int): List<Box> {
        val anchor = layout.verses.firstOrNull { it.chapter == chapter && it.verse == verse } ?: return emptyList()
        val first = layout.linesIn(anchor.top, anchor.top + 0.01).firstOrNull() ?: return emptyList()
        val out = ArrayList<Box>()
        for (li in first until layout.lines.size) {
            val ln = layout.lines[li]
            var l = Double.MAX_VALUE; var r = -Double.MAX_VALUE
            for (ri in ln.firstRun until ln.firstRun + ln.runCount) {
                val run = layout.runs[ri]
                if (run.chapter == chapter && run.verse == verse) { l = min(l, run.x); r = max(r, run.x + run.width) }
            }
            if (l <= r) out += Box(l, ln.top, r, ln.bottom)
            else if (out.isNotEmpty() || li - first > 3) break
        }
        return out
    }
}
