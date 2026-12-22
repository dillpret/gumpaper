package app.gumpaper.text.layout

/**
 * What a screen reader says for a page of a frozen layout: each verse once with its reference,
 * and each printed heading, in reading order. Pure text over the layout, tested without a device.
 */
object SpokenPage {
    /** Verse [verse] of [chapter], or a heading when both are 0; [boxes] are its lines, in scroll millimetres. */
    class Part(val chapter: Int, val verse: Int, val text: String, val boxes: List<VerseHit.Box>) {
        val isVerse get() = verse > 0
    }

    /** Everything with a line in the band [top]..[bottom]. A verse running past the band is still given whole. */
    fun parts(layout: FrozenLayout, top: Double, bottom: Double): List<Part> {
        val out = ArrayList<Part>()
        val seen = HashSet<Pair<Int, Int>>()
        var heading: Pair<StringBuilder, ArrayList<VerseHit.Box>>? = null
        fun endHeading() { heading?.let { (t, b) -> out += Part(0, 0, t.toString(), b) }; heading = null }
        for (li in layout.linesIn(top, bottom)) {
            val ln = layout.lines[li]
            val runs = (ln.firstRun until ln.firstRun + ln.runCount).map { layout.runs[it] }
            val verses = runs.filter { it.chapter > 0 && it.verse > 0 }
            if (verses.isEmpty()) {
                val words = runs.filter { r -> r.chapter <= 0 && r.text.any { it.isLetter() } }
                if (words.isEmpty()) continue
                val (t, b) = heading ?: (StringBuilder() to ArrayList<VerseHit.Box>()).also { heading = it }
                if (t.isNotEmpty()) t.append(' ')
                t.append(words.joinToString(" ") { it.text.trim() })
                b += VerseHit.Box(words.minOf { it.x }, ln.top, words.maxOf { it.x + it.width }, ln.bottom)
                continue
            }
            endHeading()
            for (r in verses) if (seen.add(r.chapter to r.verse)) {
                val text = verse(layout, r.chapter, r.verse)
                if (text.isNotEmpty()) out += Part(r.chapter, r.verse, text, VerseHit.boxes(layout, r.chapter, r.verse))
            }
        }
        endHeading()
        return out
    }

    /** The words of one verse as printed, without its number or note letters. */
    fun verse(layout: FrozenLayout, chapter: Int, verse: Int): String {
        val a = layout.verses.firstOrNull { it.chapter == chapter && it.verse == verse } ?: return ""
        val b = StringBuilder()
        var end = -1
        for (i in a.firstRun until layout.runs.size) {
            val r = layout.runs[i]
            if (r.chapter > 0 && r.verse > 0 && (r.chapter != chapter || r.verse != verse)) break
            if (r.chapter != chapter || r.verse != verse || r.charLength <= 0) continue
            // A word broken over runs carries straight on; anything else was a space or a new line.
            if (b.isNotEmpty() && r.charStart != end) b.append(' ')
            // The hyphen a line break added is not part of the word.
            val t = r.text.trim()
            b.append(if (t.length > r.charLength && t.endsWith('-')) t.dropLast(1) else t)
            end = r.charStart + r.charLength
        }
        return b.toString()
    }

    /** All the words of a clipping's or pasted text's layout, in order. */
    fun all(layout: FrozenLayout): String =
        if (layout.verses.isNotEmpty()) layout.verses.joinToString(" ") { verse(layout, it.chapter, it.verse) }
        else layout.runs.joinToString(" ") { it.text.trim() }.trim()
}
