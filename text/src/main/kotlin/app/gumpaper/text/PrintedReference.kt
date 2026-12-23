package app.gumpaper.text

import app.gumpaper.core.xref.Books

/**
 * A reference as a Bible prints it in its own cross-reference lists ("Genesis 4:25–26",
 * "Isaiah 52:13–53:12", "Psalm 96", "Ezekiel 40–42:1", "Jude 5", "Obadiah"), read into chapters
 * and verses so it can be opened (CREATE-10, XREF-05). A [toVerse] of null is the end of [toChapter].
 */
data class PrintedReference(val bookId: String, val chapter: Int, val verse: Int, val toChapter: Int, val toVerse: Int?) {
    companion object {
        private val SHAPE = Regex("""(\d?\s*\D+?)(?:\s+(\d+)(?::(\d+))?(?:\s*[-\u2013]\s*(\d+)(?::(\d+))?)?)?""")
        /** Books with one chapter: a lone number after their name is a verse. */
        private val ONE_CHAPTER = setOf("OBA", "PHM", "2JN", "3JN", "JUD")

        /** Reads [text], or null when it isn't a reference. [bookNames] maps book ids to the names the Bible prints. */
        fun parse(text: String, bookNames: Map<String, String> = emptyMap()): PrintedReference? {
            val m = SHAPE.matchEntire(text.trim()) ?: return null
            val book = bookId(m.groupValues[1].trim(), bookNames) ?: return null
            val (a, b, c, d) = (2..5).map { i -> m.groupValues[i].ifEmpty { null }?.let { it.toIntOrNull() ?: return null } }
            val r = when {
                // "Obadiah", and "Jude 5" or "Philemon 8–9".
                a == null -> if (book in ONE_CHAPTER) PrintedReference(book, 1, 1, 1, null) else return null
                b == null && d == null && book in ONE_CHAPTER -> PrintedReference(book, 1, a, 1, c ?: a)
                // "Psalm 96", "Genesis 5–6" and "Ezekiel 40–42:1".
                b == null -> PrintedReference(book, a, 1, c ?: a, d)
                // "Genesis 5:3", "Genesis 4:25–26" and "Isaiah 52:13–53:12".
                d == null -> PrintedReference(book, a, b, a, c ?: b)
                else -> PrintedReference(book, a, b, c!!, d)
            }
            val numbers = listOf(r.chapter, r.verse, r.toChapter, r.toVerse ?: 1)
            val backwards = r.toChapter < r.chapter || r.toChapter == r.chapter && r.toVerse != null && r.toVerse < r.verse
            return r.takeIf { numbers.all { n -> n in 1..255 } && !backwards }
        }

        private fun bookId(name: String, bookNames: Map<String, String>): String? {
            // One psalm is a "Psalm", in a book called "Psalms".
            if (name.equals("Psalm", ignoreCase = true)) return "PSA"
            bookNames.entries.firstOrNull { it.value.equals(name, ignoreCase = true) && Books.number(it.key) != null }?.let { return it.key }
            return Books.names.indexOfFirst { it.equals(name, ignoreCase = true) }.takeIf { it >= 0 }?.let { Books.ids[it] }
        }
    }
}
