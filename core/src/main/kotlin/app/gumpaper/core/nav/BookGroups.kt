package app.gumpaper.core.nav

/**
 * The book grid's grouping (NAV-01): Old and New Testament, and the genre each book is
 * colour-coded by. Books are keyed by their package codes ("GEN", "1CO"); an unknown code
 * (an apocryphal or imported book) gets no genre and sorts with the testament it follows.
 */
object BookGroups {
    enum class Genre(val newTestament: Boolean) {
        LAW(false), HISTORY(false), WISDOM(false), MAJOR_PROPHETS(false), MINOR_PROPHETS(false),
        GOSPELS(true), ACTS(true), PAUL(true), GENERAL_LETTERS(true), REVELATION(true),
    }

    private val genres: Map<String, Genre> = buildMap {
        fun put(g: Genre, codes: String) = codes.split(' ').forEach { put(it, g) }
        put(Genre.LAW, "GEN EXO LEV NUM DEU")
        put(Genre.HISTORY, "JOS JDG RUT 1SA 2SA 1KI 2KI 1CH 2CH EZR NEH EST")
        put(Genre.WISDOM, "JOB PSA PRO ECC SNG")
        put(Genre.MAJOR_PROPHETS, "ISA JER LAM EZK DAN")
        put(Genre.MINOR_PROPHETS, "HOS JOL AMO OBA JON MIC NAM HAB ZEP HAG ZEC MAL")
        put(Genre.GOSPELS, "MAT MRK LUK JHN")
        put(Genre.ACTS, "ACT")
        put(Genre.PAUL, "ROM 1CO 2CO GAL EPH PHP COL 1TH 2TH 1TI 2TI TIT PHM")
        put(Genre.GENERAL_LETTERS, "HEB JAS 1PE 2PE 1JN 2JN 3JN JUD")
        put(Genre.REVELATION, "REV")
    }

    fun genre(code: String): Genre? = genres[code.uppercase()]

    /**
     * Splits books (in canonical order, as bound) into the Old and New Testament. A book with
     * no known genre stays with the books before it, so the order is never changed.
     */
    fun <T> testaments(books: List<T>, code: (T) -> String): Pair<List<T>, List<T>> {
        val old = ArrayList<T>(); val new = ArrayList<T>()
        var inNew = false
        for (b in books) {
            genre(code(b))?.let { inNew = it.newTestament }
            (if (inNew) new else old) += b
        }
        return old to new
    }
}
