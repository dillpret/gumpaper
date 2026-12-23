package app.gumpaper.text.layout

/**
 * Which verses ink on a Bible page belongs to (TAG-10), worked out from where it lies: the verses
 * whose words it covers, underlines or goes round, or, for a mark in the margin beside the text,
 * the verses of the lines at its height. Nobody is ever asked.
 */
object VerseMarks {
    data class Verse(val chapter: Int, val verse: Int) : Comparable<Verse> {
        override fun compareTo(other: Verse) = compareValuesBy(this, other, { it.chapter }, { it.verse })
    }

    /** One piece of ink: its [box] and its centre [line] as x, y pairs, or no line for something laid on the page. */
    class Use(val box: Clipping.Box, val line: DoubleArray? = null)

    fun verses(layout: FrozenLayout, uses: List<Use>): List<Verse> = uses.flatMapTo(sortedSetOf()) { versesOf(layout, it) }.toList()

    /**
     * [thing], where a sticker or anything else is laid on the page, grown to hold all of the verses
     * it is on or beside (TAG-07): it stands for those verses, as a bracket beside them does.
     */
    fun withVerses(layout: FrozenLayout, thing: Clipping.Box): Clipping.Box =
        verses(layout, listOf(Use(thing))).flatMap { VerseHit.boxes(layout, it.chapter, it.verse) }.fold(thing) { a, b ->
            Clipping.Box(minOf(a.minX, b.left), minOf(a.minY, b.top), maxOf(a.maxX, b.right), maxOf(a.maxY, b.bottom))
        }

    private fun versesOf(layout: FrozenLayout, u: Use): Set<Verse> {
        if (layout.lines.isEmpty()) return emptySet()
        val beside = layout.linesIn(u.box.minY, u.box.maxY).toList().ifEmpty { listOf(nearestLine(layout, (u.box.minY + u.box.maxY) / 2)) }
        val f = Clipping.Fragment(beside.first(), beside.last(), 0.0, layout.lines[beside.first()].top, layout.widthMm, layout.lines[beside.last()].bottom)
        val marked = u.line?.let { Clipping.emphasis(layout, f, listOf(it)) }
            ?: beside.flatMap { runs(layout, it) }.filter { layout.runs[it].let { r -> r.x < u.box.maxX && r.x + r.width > u.box.minX } }
        verses(layout, marked).ifEmpty { null }?.let { return it }
        // In the margin: the lines at its height, whole. A heading or a gap takes the next line with a verse.
        verses(layout, beside.flatMap { runs(layout, it) }).ifEmpty { null }?.let { return it }
        for (d in 1..REACH_LINES) for (li in listOf(beside.last() + d, beside.first() - d))
            if (li in layout.lines.indices) verses(layout, runs(layout, li).toList()).ifEmpty { null }?.let { return setOf(if (li > beside.last()) it.min() else it.max()) }
        return emptySet()
    }

    private fun runs(layout: FrozenLayout, line: Int) = layout.lines[line].let { it.firstRun until it.firstRun + it.runCount }

    private fun verses(layout: FrozenLayout, runs: Collection<Int>): Set<Verse> =
        runs.mapNotNullTo(HashSet()) { i -> layout.runs[i].takeIf { it.chapter > 0 && it.verse > 0 && it.charLength > 0 }?.let { Verse(it.chapter, it.verse) } }

    private fun nearestLine(layout: FrozenLayout, y: Double): Int =
        layout.lines.indices.minBy { i -> layout.lines[i].let { maxOf(it.top - y, y - it.bottom) } }

    /**
     * How [verses] (in order) are written after [bookName]: "Psalm 23:1-3", "Psalm 23:1, 4",
     * "Genesis 1:31, 2:2". Null for none.
     */
    fun reference(verses: List<Verse>, bookName: String): String? {
        if (verses.isEmpty()) return null
        val s = StringBuilder(bookName).append(' ')
        var chapter = -1; var i = 0
        while (i < verses.size) {
            val a = verses[i]; var j = i
            while (j + 1 < verses.size && verses[j + 1].chapter == a.chapter && verses[j + 1].verse == verses[j].verse + 1) j++
            if (i > 0) s.append(", ")
            if (a.chapter != chapter) { s.append(a.chapter).append(':'); chapter = a.chapter }
            s.append(a.verse)
            if (j > i) s.append('-').append(verses[j].verse)
            i = j + 1
        }
        return s.toString()
    }

    private const val REACH_LINES = 6
}
