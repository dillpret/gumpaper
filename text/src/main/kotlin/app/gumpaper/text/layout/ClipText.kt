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
     * The strip under the last verse where the reference is printed (CLIP-13). It is added below
     * the text at one height for every type size, so no verse, and no ink on one, ever moves for it.
     */
    const val REFERENCE_MM = 4.0
    /** The reference's type size: small print beside any body size. */
    const val REFERENCE_SIZE_MM = 2.6

    /**
     * The source binding narrowed to a clipping [widthMm] wide: same type and verse formatting,
     * no page margins, no drop numerals (a chapter starting inside a clipping gets its inline
     * number), no footnote or cross-reference letters (clean scripture, CLIP-03). A Bible that
     * hangs its verse numbers in the margin keeps room for them inside the scrap (owner
     * 2026-12-21: the scissors cut them off).
     */
    fun binding(source: BibleBinding, widthMm: Double): BibleBinding {
        val left = PAD_MM + numberRoomMm(source)
        return source.copy(
            columnWidthMm = (widthMm - left - PAD_MM).coerceAtLeast(20.0), marginLeftMm = left, marginRightMm = PAD_MM,
            topMm = PAD_MM, bottomMm = PAD_MM + REFERENCE_MM, dropChapterNumeral = false, chapterPages = false,
            footnoteMarkers = false, xrefLetters = false, chapterGapMm = source.bodySizeMm * 0.8,
        )
    }

    /**
     * Room for verse numbers hung in the margin: the typesetter sets them 1.6 mm left of the text
     * at 0.7 of the body size; three digits of an old-style face fit in about 0.6 em each.
     */
    fun numberRoomMm(source: BibleBinding): Double =
        if (source.verseNumbers != BibleBinding.VerseNumbers.MARGIN) 0.0 else MARGIN_NUMBER_GAP_MM + 3 * 0.6 * source.bodySizeMm * 0.7

    /** How far left of the text the typesetter hangs margin verse numbers. */
    const val MARGIN_NUMBER_GAP_MM = 1.6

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
