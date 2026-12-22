package app.gumpaper.text

import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.int
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import java.security.MessageDigest

/**
 * Reader for the `gumpaper-bible-text/1` package (TEXT-02, TEXT-03, ADR 0010): `manifest.json`
 * plus one `<BOOK>.json` per book. The package is never part of this repository (TEXT-04); the
 * owner imports it once at first launch.
 *
 * Chapters keep their items as the package's own JSON, untouched, so nothing in the text or its
 * layout flags (paragraphs, poetry lines, small caps, red letters, notes) is lost on import.
 */
class BiblePackage(
    val id: String,
    val name: String,
    val abbrev: String,
    val edition: String,
    val books: List<Book>,
    /** SHA-256 of the manifest and every book file, in canonical order. */
    val contentHash: String,
) {
    class Book(val id: String, val name: String, val chapters: List<Chapter>)

    /** [itemsJson] is the chapter's `items` array exactly as packaged. */
    class Chapter(val number: Int, val verses: List<Int>, val itemsJson: String)

    val verseCount get() = books.sumOf { b -> b.chapters.sumOf { it.verses.size } }

    companion object {
        const val SCHEMA = "gumpaper-bible-text/1"
        const val MANIFEST_SCHEMA = "gumpaper-bible-manifest/1"
        private val json = Json { ignoreUnknownKeys = true }

        /** [read] returns a package file's bytes by name, or null if it is missing. */
        fun read(read: (String) -> ByteArray?): BiblePackage {
            val digest = MessageDigest.getInstance("SHA-256")
            // TEXT-06: the manifest's own schema is what tells a Bible package from any other file.
            val manifestBytes = read("manifest.json") ?: throw NotABiblePackageException("manifest.json is missing")
            digest.update(manifestBytes)
            val manifest = try { parse(manifestBytes, "manifest.json") } catch (e: PackageException) { throw NotABiblePackageException(e.message!!) }
            if ((manifest["schema"] as? JsonPrimitive)?.content != MANIFEST_SCHEMA) throw NotABiblePackageException("manifest.json is not $MANIFEST_SCHEMA")
            val books = manifest.arr("books").map { entry ->
                val bookId = entry.jsonObject.str("id")
                val bytes = read("$bookId.json") ?: throw PackageException("$bookId.json is missing")
                digest.update(bytes)
                val doc = parse(bytes, "$bookId.json")
                if (doc.str("schema") != SCHEMA) throw PackageException("$bookId.json is not $SCHEMA")
                if (doc.str("id") != bookId) throw PackageException("$bookId.json holds book ${doc.str("id")}")
                val chapters = doc.arr("chapters").map { ch ->
                    val o = ch.jsonObject
                    val items = o.arr("items")
                    val verses = items.mapNotNull { it.jsonObject }
                        .filter { it.str("k") == "v" }
                        .map { it["v"]!!.jsonPrimitive.int }
                        .distinct()
                    Chapter(o["n"]!!.jsonPrimitive.int, verses, items.toString())
                }
                if (chapters.map { it.number } != (1..chapters.size).toList()) throw PackageException("$bookId chapters are not numbered 1..${chapters.size}")
                Book(bookId, doc.str("name"), chapters)
            }
            if (books.isEmpty()) throw PackageException("the package has no books")
            return BiblePackage(
                manifest.str("id"), manifest.str("name"), manifest.str("abbrev"), manifest.str("edition"), books,
                digest.digest().joinToString("") { "%02x".format(it) },
            )
        }

        private fun parse(bytes: ByteArray, name: String): JsonObject =
            try { json.parseToJsonElement(bytes.decodeToString()).jsonObject } catch (e: Exception) { throw PackageException("$name is not valid JSON: ${e.message}") }

        private fun JsonObject.str(k: String) = this[k]?.jsonPrimitive?.content ?: throw PackageException("missing \"$k\"")
        private fun JsonObject.arr(k: String): JsonArray = this[k]?.jsonArray ?: throw PackageException("missing \"$k\"")
    }
}

/** A Bible package that is broken: a book is missing, unreadable or not what it says it is. */
open class PackageException(message: String) : Exception(message)

/** The chosen file is not a Bible package at all (TEXT-06), as opposed to a broken one. */
class NotABiblePackageException(message: String) : PackageException(message)
