package app.gumpaper.text

import app.gumpaper.core.Id

/**
 * A division scheme names how a bound text is divided (ENG-13, ADR 0019). The Bible is one
 * scheme among several, so nothing that points into text hard-codes versification.
 */
enum class DivisionScheme(val code: String, val depth: Int) {
    /** Book id (glossanotum/USFM style, e.g. "PSA"), chapter, verse. */
    BIBLE("bible", 3),
    /** Heading path of a reflowable book (Markdown, EPUB): chapter, section, paragraph indices. */
    REFLOWABLE("reflow", 3),
    /** Fixed pages of a PDF: page index. */
    PDF_PAGE("pdf-page", 1);

    companion object {
        fun ofCode(code: String) = entries.firstOrNull { it.code == code } ?: error("unknown division scheme $code")
    }
}

/**
 * A path down a scheme's divisions, outermost first, e.g. ["PSA", "23", "4"]. It may be
 * shorter than the scheme's depth to name a whole chapter or book.
 */
data class DivisionPath(val scheme: DivisionScheme, val parts: List<String>) {
    init {
        require(parts.size in 1..scheme.depth) { "path depth ${parts.size} out of range for ${scheme.code}" }
        require(parts.none { it.isEmpty() || '/' in it }) { "empty or slashed path part" }
    }

    /** Stable text form for storage, e.g. "bible:PSA/23/4". */
    fun encode(): String = scheme.code + ":" + parts.joinToString("/")

    fun isWithin(outer: DivisionPath) = scheme == outer.scheme && parts.size >= outer.parts.size &&
        parts.subList(0, outer.parts.size) == outer.parts

    companion object {
        fun bible(book: String, chapter: Int? = null, verse: Int? = null) =
            DivisionPath(DivisionScheme.BIBLE, listOfNotNull(book, chapter?.toString(), verse?.toString()))

        fun decode(s: String): DivisionPath {
            val colon = s.indexOf(':')
            require(colon > 0) { "malformed division path $s" }
            return DivisionPath(DivisionScheme.ofCode(s.substring(0, colon)), s.substring(colon + 1).split('/'))
        }
    }
}

/**
 * A point in one bound book's text: the book (a specific bound copy, so a clipping remembers
 * its source Bible), the division, and a character offset into that division's frozen text.
 * Because layout is frozen at binding (ADR 0007), the offset maps to the same glyph forever.
 */
data class TextLocator(val book: Id, val division: DivisionPath, val charOffset: Int = 0) {
    init {
        require(charOffset >= 0) { "negative offset" }
    }
}

/** A range of text in one bound book, start inclusive, end exclusive. */
data class TextRange(val start: TextLocator, val end: TextLocator) {
    init {
        require(start.book == end.book) { "a range stays in one book" }
        require(start.division.scheme == end.division.scheme) { "a range stays in one scheme" }
    }
}
