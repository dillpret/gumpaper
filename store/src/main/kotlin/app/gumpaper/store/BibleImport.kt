package app.gumpaper.store

import app.gumpaper.core.Id
import app.gumpaper.text.BiblePackage
import app.gumpaper.text.DivisionPath
import app.gumpaper.text.DivisionScheme

/**
 * Imports a Bible text package into the store once (TEXT-04, WU-07). Importing the same package
 * again is a no-op that returns the existing source. Books are stored as divisions `bible:GEN`
 * (title = book name) and chapters as `bible:GEN/1` (body = the packaged items JSON), ordered
 * canonically.
 */
object BibleImport {
    fun import(store: Store, pkg: BiblePackage, newId: Id, now: Long): Id {
        val db = store.db
        db.queryOne("SELECT id FROM text_source WHERE content_hash = ?", pkg.contentHash) { Id.fromBytes(it.bytes(0)) }?.let { return it }
        db.transaction {
            db.exec(
                "INSERT INTO text_source(id, scheme, title, package_schema, content_hash, imported_at) VALUES (?, ?, ?, ?, ?, ?)",
                newId.toBytes(), DivisionScheme.BIBLE.code, "${pkg.name} (${pkg.edition})", BiblePackage.SCHEMA, pkg.contentHash, now,
            )
            var ord = 0
            for (book in pkg.books) {
                db.exec(
                    "INSERT INTO text_division(source_id, path, ord, title, body) VALUES (?, ?, ?, ?, NULL)",
                    newId.toBytes(), DivisionPath.bible(book.id).encode(), ord++, book.name,
                )
                for (ch in book.chapters) {
                    db.exec(
                        "INSERT INTO text_division(source_id, path, ord, title, body) VALUES (?, ?, ?, NULL, ?)",
                        newId.toBytes(), DivisionPath.bible(book.id, ch.number).encode(), ord++, ch.itemsJson,
                    )
                }
            }
        }
        return newId
    }

    /** The packaged items JSON of one chapter, or null if the source has no such chapter. */
    fun chapterItems(store: Store, source: Id, book: String, chapter: Int): String? =
        store.db.queryOne("SELECT body FROM text_division WHERE source_id = ? AND path = ?", source.toBytes(), DivisionPath.bible(book, chapter).encode()) { it.stringOrNull(0) }

    /** The chapter numbers of [book], in order, without reading their text. */
    fun chapterNumbers(store: Store, source: Id, book: String): List<Int> {
        val prefix = DivisionPath.bible(book).encode() + "/"
        // '0' follows '/', so this is every path that starts with the prefix, straight from the index.
        return store.db.query("SELECT path FROM text_division WHERE source_id = ? AND path > ? AND path < ? ORDER BY ord",
            source.toBytes(), prefix, prefix.dropLast(1) + "0") { it.string(0).removePrefix(prefix).toInt() }
    }

    /** Book ids and names in canonical order. */
    fun books(store: Store, source: Id): List<Pair<String, String>> = store.db.query(
        "SELECT path, title FROM text_division WHERE source_id = ? AND title IS NOT NULL ORDER BY ord", source.toBytes(),
    ) { DivisionPath.decode(it.string(0)).parts[0] to it.string(1) }

    /**
     * The translation's abbreviation ("ESV"), for labels such as "not in the ESV main text"
     * (XREF-08): the capitals of the package name the source was imported from.
     */
    fun abbrevOf(store: Store, source: Id?): String? {
        source ?: return null
        val title = store.db.queryOne("SELECT title FROM text_source WHERE id = ?", source.toBytes()) { it.string(0) } ?: return null
        return title.substringBefore(" (").filter { it.isUpperCase() }.takeIf { it.length in 2..8 }
    }
}
