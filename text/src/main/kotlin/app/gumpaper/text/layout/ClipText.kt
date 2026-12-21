package app.gumpaper.text.layout

import app.gumpaper.text.ScriptureItem

/**
 * What a scripture clipping prints (CLIP-03, CLIP-06, XREF-06): the verses of its range from its
 * source Bible, in that Bible's font, size and verse formatting, without marks, notes or labels.
 * Pure, so a clipping's text is tested without a device.
 */
object ClipText {
    /** Paper showing around the text inside the scrap's cut edge. */
    const val PAD_MM = 2.0

    /**
     * The source binding narrowed to a clipping [widthMm] wide: same type and verse formatting,
     * no page margins, no drop numerals (a chapter starting inside a clipping gets its inline
     * number), no footnote or cross-reference letters (clean scripture, CLIP-03).
     */
    fun binding(source: BibleBinding, widthMm: Double) = source.copy(
        columnWidthMm = (widthMm - 2 * PAD_MM).coerceAtLeast(20.0), marginLeftMm = PAD_MM, marginRightMm = PAD_MM,
        topMm = PAD_MM, bottomMm = PAD_MM, dropChapterNumeral = false, chapterPages = false,
        footnoteMarkers = false, xrefLetters = false, chapterGapMm = source.bodySizeMm * 0.8,
    )

    /**
     * The chapters of [fromChapter]:[fromVerse] to [toChapter]:[toVerse], cut to those verses.
     * A heading inside the range stays; headings before its first verse are left out.
     * [items] parses a chapter of the source Bible (null when it has none).
     */
    fun chapters(fromChapter: Int, fromVerse: Int, toChapter: Int, toVerse: Int, items: (Int) -> List<ScriptureItem>?): List<BibleTypesetter.Chapter> {
        val out = ArrayList<BibleTypesetter.Chapter>()
        for (ch in fromChapter..toChapter) {
            val all = items(ch) ?: continue
            val lo = if (ch == fromChapter) fromVerse else 1
            val hi = if (ch == toChapter) toVerse else Int.MAX_VALUE
            val kept = ArrayList<ScriptureItem>()
            var started = false
            for (it in all) when (it) {
                is ScriptureItem.Verse -> if (it.verse in lo..hi) { kept += it; started = true }
                is ScriptureItem.Heading -> if (started) kept += it
            }
            // A heading after the last verse belongs to what follows.
            while (kept.lastOrNull() is ScriptureItem.Heading) kept.removeAt(kept.lastIndex)
            if (kept.isNotEmpty()) out += BibleTypesetter.Chapter(ch, kept)
        }
        return out
    }
}
