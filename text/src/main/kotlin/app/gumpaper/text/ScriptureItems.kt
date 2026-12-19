package app.gumpaper.text

import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.int
import kotlinx.serialization.json.intOrNull
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive

/**
 * A chapter's items from the `gumpaper-bible-text/1` package, parsed for typesetting. Runs are
 * whole words with layout flags; see the package schema in tools/build_esv_package.py.
 */
sealed class ScriptureItem {
    enum class HeadingKind(val code: String) {
        SECTION("section"), SUPERSCRIPTION("superscription"), ACROSTIC("acrostic"), PSALM_BOOK("psalm-book");

        companion object { fun of(code: String) = entries.firstOrNull { it.code == code } ?: SECTION }
    }

    class Heading(val kind: HeadingKind, val text: String) : ScriptureItem()

    class Verse(
        val verse: Int,
        /** 0 when whole; 1, 2, ... when a heading splits the verse. */
        val part: Int,
        val plain: String,
        val runs: List<Run>,
        val notes: List<Marker>,
        val xrefs: List<Marker>,
    ) : ScriptureItem()

    enum class Break { NONE, PARAGRAPH, LINE }
    enum class Align { START, CENTRE, END }

    class Run(
        val text: String,
        val br: Break = Break.NONE,
        /** ESV indent level: 0 none (prose), 1 poetry, 2 indented poetry. */
        val indent: Int = 0,
        val align: Align = Align.START,
        val smallCaps: Boolean = false,
        val italic: Boolean = false,
        val bold: Boolean = false,
        val red: Boolean = false,
        /** No space before this run (the previous run ends in a closed em dash). */
        val noSpace: Boolean = false,
    )

    /**
     * A footnote or cross-reference marker before or after word [word] (index into the verse's
     * words). A footnote carries its [text]; a cross-reference letter carries its [refs].
     */
    class Marker(val word: Int, val letter: String, val text: String = "", val refs: List<String> = emptyList())

    companion object {
        private val json = Json { ignoreUnknownKeys = true }

        fun parseChapter(itemsJson: String): List<ScriptureItem> = json.parseToJsonElement(itemsJson).jsonArray.map { el ->
            val o = el.jsonObject
            when (o.s("k")) {
                "h" -> Heading(HeadingKind.of(o.s("kind") ?: "section"), o.s("t") ?: "")
                "v" -> Verse(
                    o["v"]!!.jsonPrimitive.int,
                    o["part"]?.jsonPrimitive?.intOrNull ?: 0,
                    o.s("plain") ?: "",
                    o["runs"]!!.jsonArray.map { r -> run(r.jsonObject) },
                    markers(o, "notes"),
                    markers(o, "xrefs"),
                )
                else -> error("unknown item kind ${o.s("k")}")
            }
        }

        private fun run(r: JsonObject) = Run(
            text = r.s("t") ?: "",
            br = when (r.s("br")) { "p" -> Break.PARAGRAPH; "l" -> Break.LINE; else -> Break.NONE },
            indent = r.i("ind"),
            align = when (r.s("al")) { "r" -> Align.END; "c" -> Align.CENTRE; else -> Align.START },
            smallCaps = r.i("sc") == 1, italic = r.i("i") == 1, bold = r.i("b") == 1, red = r.i("red") == 1,
            noSpace = r.i("nsp") == 1,
        )

        private fun markers(o: JsonObject, key: String) = o[key]?.jsonArray?.map {
            val m = it.jsonObject
            Marker(m["w"]!!.jsonPrimitive.int, m.s("a") ?: "", m.s("t") ?: "", m["refs"]?.jsonArray?.map { r -> r.jsonPrimitive.content } ?: emptyList())
        } ?: emptyList()

        private fun JsonObject.s(k: String) = this[k]?.jsonPrimitive?.content
        private fun JsonObject.i(k: String) = this[k]?.jsonPrimitive?.intOrNull ?: 0
    }
}
