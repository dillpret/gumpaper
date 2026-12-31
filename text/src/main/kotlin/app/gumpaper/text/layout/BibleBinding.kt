package app.gumpaper.text.layout

import app.gumpaper.core.finiteDouble
import app.gumpaper.core.model.DarkPaper
import app.gumpaper.core.model.InkOnPaper
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive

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
    /** BIBLE-03: each chapter on its own page instead of one scroll per book. */
    val chapterPages: Boolean = false,
    // Appearance (CREATE-08). These never change the layout, so they are not frozen into it.
    val paperArgb: Int = 0xFFFBF7EC.toInt(),
    val paperTexture: String = "vellum",
    val bodyArgb: Int = 0xFF262320.toInt(),
    val verseNumberArgb: Int = 0xFF8A7A62.toInt(),
    val headingArgb: Int = 0xFF2F3A48.toInt(),
    val christArgb: Int = 0xFF9E2B22.toInt(),
    val chapterNumberArgb: Int = 0xFF7A3B2E.toInt(),
    val coverArgb: Int = 0xFF2D4A3E.toInt(),
    val coverMaterial: String = "cloth",
    val marginPaperArgb: Int = 0xFFFDFBF5.toInt(),
    /** Magic margin ruling: "blank", "dots" or "lines" (MARGIN-15). */
    val marginRuling: String = "lines",
    val marginTexture: String = "smooth",
    /** The magic margin takes the page's colour and texture, whatever they become (CREATE-08). */
    val marginLikePage: Boolean = false,
    /** Writing that would be lost on the page or the margin is shown darker or lighter (CREATE-14): offered when a bound Bible gets another paper. */
    val inkReads: Boolean = false,
    /** Blank paper left and right of the text since the Bible was bound, or null while as it was set ([marginLeftMm], [marginRightMm]; CREATE-12). */
    val pageLeftMm: Double? = null,
    val pageRightMm: Double? = null,
) {
    enum class VerseNumbers { SUPERSCRIPT, MARGIN }

    companion object {
        /** The dark look: cool grey paper and margin, light print (owner, 2026-12-18: light inks on greys and dark blues). */
        val NIGHT = BibleBinding(
            paperArgb = 0xFF2A2D35.toInt(), marginPaperArgb = 0xFF34363C.toInt(), bodyArgb = 0xFFECE6DA.toInt(),
            verseNumberArgb = 0xFFC9B48E.toInt(), headingArgb = 0xFFDCE3EE.toInt(), christArgb = 0xFFF0938A.toInt(), chapterNumberArgb = 0xFFE2C28A.toInt(),
        )

        /** True for a paper or ink dark enough to need light marks on it. */
        fun dark(argb: Int): Boolean = DarkPaper.isDark(argb)
    }
    enum class VerseLayout { PARAGRAPHS, VERSE_PER_LINE }

    /** True when the paper is dark enough to need light print (the dark look). */
    val night: Boolean get() = dark(paperArgb)

    /**
     * The light or dark starting look chosen at the top of the binding workshop (owner,
     * 2026-12-19): only paper and print colours change, never the layout, cover or ruling, and
     * every colour can still be changed and mixed afterwards.
     */
    fun withLook(night: Boolean): BibleBinding {
        val d = if (night) NIGHT else BibleBinding()
        return copy(paperArgb = d.paperArgb, marginPaperArgb = d.marginPaperArgb, bodyArgb = d.bodyArgb, verseNumberArgb = d.verseNumberArgb,
            headingArgb = d.headingArgb, christArgb = d.christArgb, chapterNumberArgb = d.chapterNumberArgb).matched()
    }

    /** With the magic margin's paper brought in line with the page's, when it is to be the same. */
    fun matched(): BibleBinding = if (marginLikePage) copy(marginPaperArgb = paperArgb, marginTexture = paperTexture) else this

    /** The same binding with only what the typesetter uses, for comparing layouts. */
    fun layoutOnly() = copy(
        paperArgb = 0, paperTexture = "", bodyArgb = 0, verseNumberArgb = 0, headingArgb = 0, christArgb = 0, chapterNumberArgb = 0,
        coverArgb = 0, coverMaterial = "", marginPaperArgb = 0, marginRuling = "",
        marginTexture = "", marginLikePage = false, inkReads = false, pageLeftMm = null, pageRightMm = null,
    )

    /** How writing on the pages shows, and in the magic margin. */
    val ink: InkOnPaper get() = InkOnPaper(paperArgb, inkReads)
    val marginInk: InkOnPaper get() = InkOnPaper(marginPaperArgb, inkReads)

    /** Page width: the Bible's own margins plus the text column (not the magic margin). */
    val pageWidthMm get() = marginLeftMm + columnWidthMm + marginRightMm
}

/**
 * Binding options as stored in `binding.options` (JSON, so drafts written by an older app still
 * read: a missing key takes its default).
 */
object BibleBindingJson {
    private val json = Json { ignoreUnknownKeys = true }

    fun encode(b: BibleBinding): String = kotlinx.serialization.json.buildJsonObject {
        fun p(k: String, v: Number) = put(k, JsonPrimitive(v))
        fun p(k: String, v: Boolean) = put(k, JsonPrimitive(v))
        fun p(k: String, v: String) = put(k, JsonPrimitive(v))
        p("columnWidthMm", b.columnWidthMm); p("marginLeftMm", b.marginLeftMm); p("marginRightMm", b.marginRightMm); p("topMm", b.topMm)
        p("bodyFamily", b.bodyFamily); p("headingFamily", b.headingFamily); p("bodySizeMm", b.bodySizeMm); p("lineSpacing", b.lineSpacing)
        p("justify", b.justify); p("hyphenate", b.hyphenate); p("paragraphIndent", b.paragraphIndent); p("indentMm", b.indentMm)
        p("paragraphGapMm", b.paragraphGapMm); p("verseNumbers", b.verseNumbers.name); p("dropChapterNumeral", b.dropChapterNumeral)
        p("verseLayout", b.verseLayout.name); p("verseGapMm", b.verseGapMm); p("showHeadings", b.showHeadings); p("smallCapsLord", b.smallCapsLord)
        p("redLetters", b.redLetters); p("footnoteMarkers", b.footnoteMarkers); p("xrefLetters", b.xrefLetters)
        p("poetryIndentMm", b.poetryIndentMm); p("chapterGapMm", b.chapterGapMm); p("bottomMm", b.bottomMm); p("chapterPages", b.chapterPages)
        p("paperArgb", b.paperArgb); p("paperTexture", b.paperTexture); p("bodyArgb", b.bodyArgb); p("verseNumberArgb", b.verseNumberArgb)
        p("headingArgb", b.headingArgb); p("christArgb", b.christArgb); p("chapterNumberArgb", b.chapterNumberArgb)
        p("coverArgb", b.coverArgb); p("coverMaterial", b.coverMaterial)
        p("marginPaperArgb", b.marginPaperArgb); p("marginRuling", b.marginRuling)
        p("marginTexture", b.marginTexture); p("marginLikePage", b.marginLikePage); p("inkReads", b.inkReads)
        b.pageLeftMm?.let { p("pageLeftMm", it) }; b.pageRightMm?.let { p("pageRightMm", it) }
    }.toString()

    fun decode(s: String): BibleBinding {
        val o = json.parseToJsonElement(s) as JsonObject
        val d = BibleBinding()
        fun str(k: String) = (o[k] as? JsonPrimitive)?.content
        fun str(k: String, def: String) = str(k) ?: def
        fun dbl(k: String, def: Double) = str(k)?.finiteDouble() ?: def
        fun bool(k: String, def: Boolean) = str(k)?.toBooleanStrictOrNull() ?: def
        fun int(k: String, def: Int) = str(k)?.toLongOrNull()?.toInt() ?: def
        return BibleBinding(
            columnWidthMm = dbl("columnWidthMm", d.columnWidthMm), marginLeftMm = dbl("marginLeftMm", d.marginLeftMm),
            marginRightMm = dbl("marginRightMm", d.marginRightMm), topMm = dbl("topMm", d.topMm),
            bodyFamily = str("bodyFamily", d.bodyFamily), headingFamily = str("headingFamily", d.headingFamily),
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
            bottomMm = dbl("bottomMm", d.bottomMm), chapterPages = bool("chapterPages", d.chapterPages),
            paperArgb = int("paperArgb", d.paperArgb), paperTexture = str("paperTexture", d.paperTexture),
            bodyArgb = int("bodyArgb", d.bodyArgb), verseNumberArgb = int("verseNumberArgb", d.verseNumberArgb),
            headingArgb = int("headingArgb", d.headingArgb), christArgb = int("christArgb", d.christArgb),
            chapterNumberArgb = int("chapterNumberArgb", d.chapterNumberArgb), coverArgb = int("coverArgb", d.coverArgb),
            coverMaterial = str("coverMaterial", d.coverMaterial), marginPaperArgb = int("marginPaperArgb", d.marginPaperArgb),
            marginRuling = str("marginRuling", d.marginRuling), marginTexture = str("marginTexture", d.marginTexture),
            marginLikePage = bool("marginLikePage", d.marginLikePage), inkReads = bool("inkReads", d.inkReads),
            pageLeftMm = str("pageLeftMm", "").finiteDouble(), pageRightMm = str("pageRightMm", "").finiteDouble(),
        )
    }
}
