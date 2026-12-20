package app.gumpaper.core.xref

/**
 * A Bible verse packed into one int for the cross-reference index (ADR 0027): canonical book
 * number (1 = Genesis .. 66 = Revelation) in bits 16+, chapter in bits 8-15, verse in bits 0-7.
 * Packed verses sort in canonical reading order. No chapter or verse in the Protestant canon
 * passes 176, so eight bits each is enough.
 */
@JvmInline
value class Verse(val packed: Int) : Comparable<Verse> {
    val book: Int get() = packed ushr 16
    val chapter: Int get() = (packed ushr 8) and 0xFF
    val verse: Int get() = packed and 0xFF
    /** The book's package id ("GEN"), as text packages and divisions name it. */
    val bookId: String get() = Books.ids[book - 1]

    override fun compareTo(other: Verse) = packed.compareTo(other.packed)
    override fun toString() = "$bookId $chapter:$verse"

    companion object {
        fun of(book: Int, chapter: Int, verse: Int): Verse {
            require(book in 1..Books.ids.size && chapter in 1..255 && verse in 1..255) { "verse out of range: $book $chapter:$verse" }
            return Verse((book shl 16) or (chapter shl 8) or verse)
        }

        fun of(bookId: String, chapter: Int, verse: Int): Verse? = Books.number(bookId)?.let { of(it, chapter, verse) }
    }
}

/** The 66 books in canonical order (NAV-01), by text-package id, and OpenBible's OSIS names. */
object Books {
    val ids = listOf(
        "GEN", "EXO", "LEV", "NUM", "DEU", "JOS", "JDG", "RUT", "1SA", "2SA", "1KI", "2KI", "1CH", "2CH",
        "EZR", "NEH", "EST", "JOB", "PSA", "PRO", "ECC", "SNG", "ISA", "JER", "LAM", "EZK", "DAN", "HOS",
        "JOL", "AMO", "OBA", "JON", "MIC", "NAM", "HAB", "ZEP", "HAG", "ZEC", "MAL",
        "MAT", "MRK", "LUK", "JHN", "ACT", "ROM", "1CO", "2CO", "GAL", "EPH", "PHP", "COL", "1TH", "2TH",
        "1TI", "2TI", "TIT", "PHM", "HEB", "JAS", "1PE", "2PE", "1JN", "2JN", "3JN", "JUD", "REV",
    )

    /** OpenBible.info's OSIS book names, in the same order as [ids]. */
    val osis = listOf(
        "Gen", "Exod", "Lev", "Num", "Deut", "Josh", "Judg", "Ruth", "1Sam", "2Sam", "1Kgs", "2Kgs", "1Chr", "2Chr",
        "Ezra", "Neh", "Esth", "Job", "Ps", "Prov", "Eccl", "Song", "Isa", "Jer", "Lam", "Ezek", "Dan", "Hos",
        "Joel", "Amos", "Obad", "Jonah", "Mic", "Nah", "Hab", "Zeph", "Hag", "Zech", "Mal",
        "Matt", "Mark", "Luke", "John", "Acts", "Rom", "1Cor", "2Cor", "Gal", "Eph", "Phil", "Col", "1Thess", "2Thess",
        "1Tim", "2Tim", "Titus", "Phlm", "Heb", "Jas", "1Pet", "2Pet", "1John", "2John", "3John", "Jude", "Rev",
    )

    /** English names, for references to a book the Bible copy itself lacks (its own names win). */
    val names = listOf(
        "Genesis", "Exodus", "Leviticus", "Numbers", "Deuteronomy", "Joshua", "Judges", "Ruth", "1 Samuel", "2 Samuel", "1 Kings", "2 Kings",
        "1 Chronicles", "2 Chronicles", "Ezra", "Nehemiah", "Esther", "Job", "Psalms", "Proverbs", "Ecclesiastes", "Song of Solomon",
        "Isaiah", "Jeremiah", "Lamentations", "Ezekiel", "Daniel", "Hosea", "Joel", "Amos", "Obadiah", "Jonah", "Micah", "Nahum",
        "Habakkuk", "Zephaniah", "Haggai", "Zechariah", "Malachi", "Matthew", "Mark", "Luke", "John", "Acts", "Romans",
        "1 Corinthians", "2 Corinthians", "Galatians", "Ephesians", "Philippians", "Colossians", "1 Thessalonians", "2 Thessalonians",
        "1 Timothy", "2 Timothy", "Titus", "Philemon", "Hebrews", "James", "1 Peter", "2 Peter", "1 John", "2 John", "3 John", "Jude", "Revelation",
    )

    private val byId = ids.withIndex().associate { (i, id) -> id to i + 1 }
    private val byOsis = osis.withIndex().associate { (i, o) -> o to i + 1 }

    fun number(id: String): Int? = byId[id]
    fun numberOsis(osisName: String): Int? = byOsis[osisName]
}
