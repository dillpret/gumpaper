package app.gumpaper.store

import app.gumpaper.core.Id

/**
 * What a binding workshop's sample is printed from (CREATE-04): Psalms 23 and 24 and the start of
 * Matthew 5, or the first chapters there are.
 */
object SamplePassages {
    /** Chapter [number], shown up to verse [toVerse] beside the options and whole in the try-out. */
    class Chapter(val number: Int, val toVerse: Int = 999)
    class Passage(val book: String, val name: String, val chapters: List<Chapter>)

    fun of(store: Store, source: Id): List<Passage> {
        val books = BibleImport.books(store, source)
        fun passage(id: String, vararg tries: List<Chapter>): Passage? {
            val name = books.firstOrNull { it.first == id }?.second ?: return null
            val there = BibleImport.chapterNumbers(store, source, id).toSet()
            return tries.firstNotNullOfOrNull { t -> t.filter { it.number in there }.ifEmpty { null } }?.let { Passage(id, name, it) }
        }
        val known = listOfNotNull(
            passage("PSA", listOf(Chapter(23), Chapter(24)), listOf(Chapter(1), Chapter(2))),
            passage("MAT", listOf(Chapter(5, 12)), listOf(Chapter(1, 12))),
        )
        return known.ifEmpty { listOfNotNull(books.firstOrNull()?.let { passage(it.first, listOf(Chapter(1, 12), Chapter(2, 8))) }) }
    }
}
