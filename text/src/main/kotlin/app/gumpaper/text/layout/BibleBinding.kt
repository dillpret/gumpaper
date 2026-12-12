package app.gumpaper.text.layout

/**
 * The binding choices that decide where every glyph goes (CREATE-08). Frozen at binding with the
 * layout (ADR 0007); colours, paper and ruling are not here because they never move text.
 * All lengths are millimetres.
 */
data class BibleBinding(
    val columnWidthMm: Double = 120.0,
    val marginLeftMm: Double = 22.0,
    val marginRightMm: Double = 22.0,
    val topMm: Double = 18.0,
    val bodyFamily: String = "eb-garamond",
    val headingFamily: String = "eb-garamond",
    /** 10 pt is about 3.53 mm. */
    val bodySizeMm: Float = 3.53f,
    val lineSpacing: Double = 1.38,
    val justify: Boolean = true,
    val hyphenate: Boolean = true,
    /** First-line indent (true) or a space between paragraphs (false). */
    val paragraphIndent: Boolean = true,
    val indentMm: Double = 4.0,
    val paragraphGapMm: Double = 2.0,
    val verseNumbers: VerseNumbers = VerseNumbers.SUPERSCRIPT,
    val dropChapterNumeral: Boolean = true,
    val verseLayout: VerseLayout = VerseLayout.PARAGRAPHS,
    val verseGapMm: Double = 1.0,
    val showHeadings: Boolean = true,
    val smallCapsLord: Boolean = true,
    val redLetters: Boolean = false,
    /** Footnote markers and ESV cross-reference letters: available, off by default (CREATE-08). */
    val footnoteMarkers: Boolean = false,
    val xrefLetters: Boolean = false,
    /** Poetry indent per ESV indent level. */
    val poetryIndentMm: Double = 5.0,
    val chapterGapMm: Double = 8.0,
    val bottomMm: Double = 40.0,
) {
    enum class VerseNumbers { SUPERSCRIPT, MARGIN }
    enum class VerseLayout { PARAGRAPHS, VERSE_PER_LINE }

    /** Page width: the Bible's own margins plus the text column (not the magic margin). */
    val pageWidthMm get() = marginLeftMm + columnWidthMm + marginRightMm
}

/**
 * Binding options as stored in `binding.options` (JSON, so drafts written by an older app still
 * read: a missing key takes its default).
 */
object BibleBindingJson {
    private val json = kotlinx.serialization.json.Json { ignoreUnknownKeys = true }

    fun encode(b: BibleBinding): String = kotlinx.serialization.json.buildJsonObject {
        fun p(k: String, v: Number) = put(k, kotlinx.serialization.json.JsonPrimitive(v))
        fun p(k: String, v: Boolean) = put(k, kotlinx.serialization.json.JsonPrimitive(v))
        fun p(k: String, v: String) = put(k, kotlinx.serialization.json.JsonPrimitive(v))
        p("columnWidthMm", b.columnWidthMm); p("marginLeftMm", b.marginLeftMm); p("marginRightMm", b.marginRightMm); p("topMm", b.topMm)
        p("bodyFamily", b.bodyFamily); p("headingFamily", b.headingFamily); p("bodySizeMm", b.bodySizeMm); p("lineSpacing", b.lineSpacing)
        p("justify", b.justify); p("hyphenate", b.hyphenate); p("paragraphIndent", b.paragraphIndent); p("indentMm", b.indentMm)
        p("paragraphGapMm", b.paragraphGapMm); p("verseNumbers", b.verseNumbers.name); p("dropChapterNumeral", b.dropChapterNumeral)
        p("verseLayout", b.verseLayout.name); p("verseGapMm", b.verseGapMm); p("showHeadings", b.showHeadings); p("smallCapsLord", b.smallCapsLord)
        p("redLetters", b.redLetters); p("footnoteMarkers", b.footnoteMarkers); p("xrefLetters", b.xrefLetters)
        p("poetryIndentMm", b.poetryIndentMm); p("chapterGapMm", b.chapterGapMm); p("bottomMm", b.bottomMm)
    }.toString()

    fun decode(s: String): BibleBinding {
        val o = json.parseToJsonElement(s) as kotlinx.serialization.json.JsonObject
        val d = BibleBinding()
        fun str(k: String) = (o[k] as? kotlinx.serialization.json.JsonPrimitive)?.content
        fun dbl(k: String, def: Double) = str(k)?.toDoubleOrNull() ?: def
        fun bool(k: String, def: Boolean) = str(k)?.toBooleanStrictOrNull() ?: def
        return BibleBinding(
            columnWidthMm = dbl("columnWidthMm", d.columnWidthMm), marginLeftMm = dbl("marginLeftMm", d.marginLeftMm),
            marginRightMm = dbl("marginRightMm", d.marginRightMm), topMm = dbl("topMm", d.topMm),
            bodyFamily = str("bodyFamily") ?: d.bodyFamily, headingFamily = str("headingFamily") ?: d.headingFamily,
            bodySizeMm = dbl("bodySizeMm", d.bodySizeMm.toDouble()).toFloat(), lineSpacing = dbl("lineSpacing", d.lineSpacing),
            justify = bool("justify", d.justify), hyphenate = bool("hyphenate", d.hyphenate),
            paragraphIndent = bool("paragraphIndent", d.paragraphIndent), indentMm = dbl("indentMm", d.indentMm),
            paragraphGapMm = dbl("paragraphGapMm", d.paragraphGapMm),
            verseNumbers = str("verseNumbers")?.let { v -> BibleBinding.VerseNumbers.entries.firstOrNull { it.name == v } } ?: d.verseNumbers,
            dropChapterNumeral = bool("dropChapterNumeral", d.dropChapterNumeral),
            verseLayout = str("verseLayout")?.let { v -> BibleBinding.VerseLayout.entries.firstOrNull { it.name == v } } ?: d.verseLayout,
            verseGapMm = dbl("verseGapMm", d.verseGapMm), showHeadings = bool("showHeadings", d.showHeadings),
            smallCapsLord = bool("smallCapsLord", d.smallCapsLord), redLetters = bool("redLetters", d.redLetters),
            footnoteMarkers = bool("footnoteMarkers", d.footnoteMarkers), xrefLetters = bool("xrefLetters", d.xrefLetters),
            poetryIndentMm = dbl("poetryIndentMm", d.poetryIndentMm), chapterGapMm = dbl("chapterGapMm", d.chapterGapMm),
            bottomMm = dbl("bottomMm", d.bottomMm),
        )
    }
}
