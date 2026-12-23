package app.gumpaper.text

import app.gumpaper.core.xref.Books
import app.gumpaper.core.xref.Verse
import app.gumpaper.core.xref.XrefIndex

/**
 * The rows of a cross-reference slip (XREF-02, XREF-03, XREF-08): the bundled index supplies
 * which verses, the Bible copy supplies every word (XREF-09). Pure, so it is tested without a
 * device against a tiny package or the real one.
 *
 * [chapterItems] returns a chapter's packaged items JSON from the source Bible (null when the
 * Bible has no such chapter); [bookNames] maps package ids to the names that Bible prints.
 */
class CrossReferences(
    private val index: XrefIndex,
    private val bookNames: Map<String, String>,
    private val chapterItems: (String, Int) -> String?,
) {
    /**
     * One reference as the slip shows it. [first]..[last] are the verses a clipping of it would
     * hold (a range that runs past its book is cut at the book's end, CLIP-06). [omitted] is true
     * when the Bible has none of those verses in its main text (XREF-08): such a row is listed,
     * labelled and cannot be clipped.
     */
    class Row(
        val target: XrefIndex.Target,
        val label: String,
        val first: Verse,
        val last: Verse,
        val preview: String,
        /** Verses in the range after the ones the preview shows ("+N verses"), 0 for none. */
        val moreVerses: Int,
        val omitted: Boolean,
        /**
         * The Bible has no such book or chapter at all (a partial text package): reported as
         * missing (XREF-09), never fetched or substituted, and not clippable.
         */
        val missing: Boolean = false,
    )

    fun count(verse: Verse) = index.count(verse)

    /** Rows [from] until [from] + [limit] of [verse]'s references, in vote order. */
    fun rows(verse: Verse, from: Int = 0, limit: Int = Int.MAX_VALUE): List<Row> =
        index.from(verse).drop(from).take(limit).map(::row)

    /**
     * The row for a reference the Bible itself prints (CREATE-10), named just as it is printed, or
     * null when [text] can't be read as a reference.
     */
    fun printed(text: String): Row? {
        val p = PrintedReference.parse(text, bookNames) ?: return null
        val start = Verse.of(p.bookId, p.chapter, p.verse) ?: return null
        val toVerse = p.toVerse ?: chapter(p.bookId, p.toChapter)?.keys?.maxOrNull() ?: p.verse
        val end = Verse.of(p.bookId, p.toChapter, toVerse) ?: return null
        return row(XrefIndex.Target(start, end.takeIf { it > start }), text)
    }

    /** [t] as a row, under [label] or else its full reference. */
    fun row(t: XrefIndex.Target, label: String? = null): Row {
        val start = t.start
        // CLIP-06: a clipping stays within one book.
        val end = t.end?.let { e -> if (e.book != start.book) lastVerseOf(start) ?: start else e } ?: start
        val verses = versesBetween(start, end)
        val shown = verses.take(PREVIEW_VERSES)
        val preview = shown.joinToString(" ") { (v, text) -> if (verses.size > 1) "${v.verse} $text" else text }
        return Row(
            t, label ?: label(start, end),
            verses.firstOrNull()?.first ?: start, verses.lastOrNull()?.first ?: end,
            preview, (verses.size - shown.size).coerceAtLeast(0), omitted = verses.isEmpty(),
            missing = verses.isEmpty() && chapter(start.bookId, start.chapter) == null,
        )
    }

    /** "John 3:16", "Job 38:4-7", "Genesis 1:31–2:2": the full reference (XREF-03). */
    fun label(start: Verse, end: Verse = start): String {
        val name = bookNames[start.bookId] ?: Books.names[start.book - 1]
        return when {
            end == start -> "$name ${start.chapter}:${start.verse}"
            end.chapter == start.chapter -> "$name ${start.chapter}:${start.verse}-${end.verse}"
            else -> "$name ${start.chapter}:${start.verse}\u2013${end.chapter}:${end.verse}"
        }
    }

    /** Whether the Bible prints [v] in its main text (XREF-08, TEXT-05). */
    fun exists(v: Verse) = chapter(v.bookId, v.chapter)?.containsKey(v.verse) == true

    /** Verse numbers and plain text from [start] to [end] inclusive that the Bible has, in order. */
    fun versesBetween(start: Verse, end: Verse): List<Pair<Verse, String>> {
        val out = ArrayList<Pair<Verse, String>>()
        var ch = start.chapter
        while (ch <= end.chapter) {
            val verses = chapter(start.bookId, ch) ?: break
            for ((n, text) in verses) {
                val v = Verse.of(start.book, ch, n)
                if (v >= start && v <= end) out += v to text
            }
            ch++
        }
        return out
    }

    private fun lastVerseOf(v: Verse): Verse? {
        var ch = v.chapter
        while (chapter(v.bookId, ch + 1) != null) ch++
        return chapter(v.bookId, ch)?.keys?.maxOrNull()?.let { Verse.of(v.book, ch, it) }
    }

    /** Parsed chapters (verse number to plain text), the most recent few kept. */
    private val chapters = object : LinkedHashMap<Pair<String, Int>, Map<Int, String>?>(16, 0.75f, true) {
        override fun removeEldestEntry(eldest: MutableMap.MutableEntry<Pair<String, Int>, Map<Int, String>?>) = size > 48
    }

    @Synchronized
    private fun chapter(book: String, ch: Int): Map<Int, String>? = chapters.getOrPut(book to ch) {
        chapterItems(book, ch)?.let { json ->
            val m = LinkedHashMap<Int, String>()
            // A verse split by a heading comes in parts; the preview joins them.
            for (item in ScriptureItem.parseChapter(json)) if (item is ScriptureItem.Verse)
                m[item.verse] = m[item.verse]?.let { "$it ${item.plain}" } ?: item.plain
            m
        }
    }

    companion object {
        /** A long range previews its first verses, then "+N verses" (XREF-03). */
        const val PREVIEW_VERSES = 2
        /** The date of the OpenBible snapshot bundled with this release (About, XREF-09); a test pins it to the asset. */
        const val BUNDLED_SNAPSHOT = "2026-12-14"
    }
}
