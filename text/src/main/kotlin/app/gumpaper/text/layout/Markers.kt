package app.gumpaper.text.layout

import app.gumpaper.text.ScriptureItem
import kotlin.math.hypot

/**
 * Footnote markers and cross-reference letters in a frozen layout, so a press on one can show
 * what it stands for (owner, 2026-12-19: a marker with nothing behind it is odd). Markers are the
 * small raised italic letters the typesetter adds; verse numbers are never markers.
 */
object Markers {
    /** What a marker stands for: a footnote's text, or a cross-reference letter's references. */
    class Found(val chapter: Int, val verse: Int, val letter: String, val footnote: String?, val refs: List<String>)

    fun isMarker(layout: FrozenLayout, r: FrozenLayout.PlacedRun): Boolean {
        val st = layout.styles[r.style]
        return r.charLength == 0 && st.superscript && st.font.italic && st.role == ColorRole.VERSE_NUMBER && r.text.isNotEmpty()
    }

    /** The marker run nearest ([x], [y]) in millimetres, within [reachMm] of its box, or null. */
    fun at(layout: FrozenLayout, x: Double, y: Double, reachMm: Double = 3.0): FrozenLayout.PlacedRun? {
        var best: FrozenLayout.PlacedRun? = null; var bestD = Double.MAX_VALUE
        for (li in layout.linesIn(y - reachMm - 4.0, y + reachMm + 4.0)) {
            val ln = layout.lines[li]
            for (ri in ln.firstRun until ln.firstRun + ln.runCount) {
                val r = layout.runs[ri]
                if (!isMarker(layout, r)) continue
                val cx = r.x + r.width / 2; val cy = ln.top + (ln.baseline - ln.top) * 0.4
                val d = hypot(cx - x, cy - y)
                if (d < bestD) { bestD = d; best = r }
            }
        }
        return best?.takeIf { bestD <= reachMm + it.width / 2 }
    }

    /** Looks marker [run] up in the [items] of its chapter. */
    fun find(run: FrozenLayout.PlacedRun, items: List<ScriptureItem>): Found? {
        for (it in items) {
            if (it !is ScriptureItem.Verse || it.verse != run.verse) continue
            it.notes.firstOrNull { m -> m.letter == run.text }?.let { m -> return Found(run.chapter, run.verse, m.letter, m.text, emptyList()) }
            it.xrefs.firstOrNull { m -> m.letter == run.text }?.let { m -> return Found(run.chapter, run.verse, m.letter, null, m.refs) }
        }
        return null
    }
}
