package app.gumpaper.text.layout

import kotlin.math.max

/**
 * Which words of a binding workshop's sample are marked (CREATE-04): one word, one line and a block
 * of lines, so the magic margin beside them shows a clipping of each size (owner, 2026-12-19). The
 * sample beside the options and the full-screen try-out ask here, so both mark the same words.
 */
object SampleNotes {
    enum class Kind { WORD, LINE, BLOCK }

    /** A marked place: the [runs] of [sheet]'s layout it takes in, the box round them, and how many [rows] are written about it. */
    class Pick(val sheet: Int, val kind: Kind, val runs: Set<Int>, val box: Clipping.Box, val rows: Int)

    /** Picks from [sheets], each a page's layout and the Bible book it belongs to. */
    fun pick(sheets: List<Pair<FrozenLayout, String>>): List<Pick> {
        if (sheets.isEmpty()) return emptyList()
        val first = sheets[0].first
        val lines = textLines(first)
        // A block: four lines further down the first page, so all three notes show together.
        val from = (lines.size * 0.3).toInt().coerceAtLeast(4).coerceAtMost(max(0, lines.size - 4))
        // One line: from the next chapter, on its own page or further down the scroll.
        val at = if (sheets.size >= 3 && sheets[1].second == sheets[0].second) 1 else 0
        val further = textLines(sheets[at].first)
        val line = further.getOrNull(if (at == 0) (further.size * 0.62).toInt().coerceAtLeast(from + 6) else (further.size * 0.35).toInt())
        return listOfNotNull(
            word(first, lines)?.let { pick(first, 0, Kind.WORD, listOf(it), 1) },
            pick(first, 0, Kind.BLOCK, lines.drop(from).take(4).flatMap { words(first, it) }, 3),
            line?.let { pick(sheets[at].first, at, Kind.LINE, words(sheets[at].first, it), 1) },
        )
    }

    private fun pick(l: FrozenLayout, sheet: Int, kind: Kind, runs: List<Int>, rows: Int): Pick? {
        if (runs.isEmpty()) return null
        val on = l.lines.filter { ln -> runs.any { it >= ln.firstRun && it < ln.firstRun + ln.runCount } }
        val box = Clipping.Box(runs.minOf { l.runs[it].x }, on.first().top, runs.maxOf { l.runs[it].x + l.runs[it].width }, on.last().bottom)
        return Pick(sheet, kind, runs.toSet(), box, rows)
    }

    /** "Shepherd" in Psalm 23 when it is there, else a long word near the top. */
    private fun word(l: FrozenLayout, lines: List<Int>): Int? =
        l.runs.indices.firstOrNull { l.runs[it].charLength > 0 && l.runs[it].text.trim { c -> !c.isLetter() }.equals("shepherd", true) }
            ?: lines.getOrNull(2)?.let { li -> words(l, li).maxByOrNull { l.runs[it].text.length } }

    /** Lines that hold words of Scripture, not headings. */
    private fun textLines(l: FrozenLayout): List<Int> = l.lines.indices.filter { li ->
        words(l, li).count { l.styles[l.runs[it].style].role.let { role -> role == ColorRole.BODY || role == ColorRole.CHRIST } } >= 2
    }

    private fun words(l: FrozenLayout, li: Int) = l.lines[li].let { ln -> (ln.firstRun until ln.firstRun + ln.runCount).filter { l.runs[it].charLength > 0 } }
}
