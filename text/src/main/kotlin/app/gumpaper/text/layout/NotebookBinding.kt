package app.gumpaper.text.layout

import app.gumpaper.core.MmRect
import app.gumpaper.core.MmSize
import app.gumpaper.core.finiteDouble
import app.gumpaper.core.model.InkOnPaper
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive

/** Notebook page sizes (NOTE-04), portrait millimetres. */
enum class PageSize(val code: String, val widthMm: Double, val heightMm: Double, val label: String) {
    A6("a6", 105.0, 148.0, "A6"),
    A5("a5", 148.0, 210.0, "A5"),
    A4("a4", 210.0, 297.0, "A4"),
    A3("a3", 297.0, 420.0, "A3"),
    /** The tablet's landscape screen, converted to millimetres when chosen. */
    SCREEN("screen", 0.0, 0.0, "Screen"),
    CUSTOM("custom", 0.0, 0.0, "Custom"),
}

/**
 * A notebook's binding options (CREATE-08 "Extra notebook options", NOTE-03, NOTE-04). All of
 * it can be changed after binding, with pages never smaller than what is on them (CREATE-12).
 *
 * Every page is [widthMm] wide and [heightMm] tall, where a null is endless to the right or
 * downwards: every page has a top and a left edge.
 */
data class NotebookBinding(
    /** Pages are shown one at a time instead of one under another; a way of looking, so it can change (NOTE-11). */
    val onePage: Boolean = false,
    val sizeCode: String = PageSize.A5.code,
    val landscape: Boolean = false,
    val widthMm: Double? = PageSize.A5.widthMm,
    val heightMm: Double? = PageSize.A5.heightMm,
    val paperArgb: Int = 0xFFFBF7EC.toInt(),
    val paperTexture: String = "vellum",
    /** "blank", "lines", "guides" (lines with a broken one halfway between), "grid", "dots" or "slanted" (dots of which every other row is shifted). */
    val ruling: String = "lines",
    val rulingSpacingMm: Double = 7.0,
    val rulingArgb: Int = 0x553A6EA5,
    /** An optional ruled margin line down the left of each page. */
    val marginLine: Boolean = false,
    val marginLineArgb: Int = 0x66C0504D,
    /** How far the margin line stands in from the page's left edge. */
    val marginLineMm: Double = 22.0,
    /** Paper left blank round the ruling (CREATE-13): [blankLeftMm] on every side while [blankEven]. */
    val blankEven: Boolean = true,
    val blankLeftMm: Double = 0.0,
    val blankRightMm: Double = 0.0,
    val blankTopMm: Double = 0.0,
    val blankFootMm: Double = 0.0,
    /** A rule across the head or the foot of each page, and the ruling in two columns. */
    val headRule: Boolean = false,
    val footRule: Boolean = false,
    val twoColumns: Boolean = false,
    val pageNumbers: Boolean = true,
    val coverArgb: Int = 0xFF3A4E6B.toInt(),
    val coverMaterial: String = "cloth",
    /** Writing that would be lost on the paper is shown darker or lighter (CREATE-14): offered when a bound book gets another paper. */
    val inkReads: Boolean = false,
) {
    /** Pages are turned one at a time: by choice, or because an endless one has no foot for the next to follow (NOTE-12). */
    val turned: Boolean get() = onePage || heightMm == null

    /** The stored page size: null where a page is endless (Surface.size is all or nothing). */
    val surfaceSize: MmSize? get() = if (widthMm != null && heightMm != null) MmSize(widthMm, heightMm) else null

    /** A page's paper in its own millimetres; an endless side runs further than anyone can write. */
    val paperArea: MmRect get() = MmRect(0.0, 0.0, widthMm ?: ENDLESS_MM, heightMm ?: ENDLESS_MM)

    /** Paper dark enough to need light ink. */
    val night: Boolean get() = BibleBinding.dark(paperArgb)

    /** How writing on the pages shows. */
    val ink: InkOnPaper get() = InkOnPaper(paperArgb, inkReads)

    /** The same binding with page size [s] (portrait or landscape kept); [screen] is the tablet's landscape screen in mm. */
    fun withSize(s: PageSize, screen: MmSize? = null): NotebookBinding = when (s) {
        PageSize.CUSTOM -> copy(sizeCode = s.code)
        PageSize.SCREEN -> {
            val w = screen?.width ?: 250.0; val h = screen?.height ?: 156.0
            copy(sizeCode = s.code, landscape = true, widthMm = maxOf(w, h), heightMm = minOf(w, h))
        }
        else -> copy(sizeCode = s.code, widthMm = if (landscape) s.heightMm else s.widthMm, heightMm = if (landscape) s.widthMm else s.heightMm)
    }

    /** Turns pages between portrait and landscape. */
    fun withLandscape(on: Boolean): NotebookBinding {
        if (on == landscape) return this
        return copy(landscape = on, widthMm = heightMm, heightMm = widthMm)
    }

    companion object {
        private const val ENDLESS_MM = 1e7

        /** The dark look: grey paper with soft light ruling (CREATE-09). */
        fun dark() = NotebookBinding(paperArgb = 0xFF2A2D35.toInt(), rulingArgb = 0x55A9C2E0, marginLineArgb = 0x66E08C86)
    }
}

/** Notebook binding options as JSON in `binding.options`; a missing key takes its default. */
object NotebookBindingJson {
    private val json = Json { ignoreUnknownKeys = true }

    fun encode(b: NotebookBinding): String = kotlinx.serialization.json.buildJsonObject {
        fun p(k: String, v: Number?) = put(k, JsonPrimitive(v))
        fun p(k: String, v: Boolean) = put(k, JsonPrimitive(v))
        fun p(k: String, v: String) = put(k, JsonPrimitive(v))
        p("kind", "notebook")
        p("onePage", b.onePage); p("sizeCode", b.sizeCode); p("landscape", b.landscape); p("widthMm", b.widthMm); p("heightMm", b.heightMm)
        p("paperArgb", b.paperArgb); p("paperTexture", b.paperTexture); p("ruling", b.ruling); p("rulingSpacingMm", b.rulingSpacingMm)
        p("rulingArgb", b.rulingArgb); p("marginLine", b.marginLine); p("marginLineArgb", b.marginLineArgb); p("pageNumbers", b.pageNumbers)
        p("coverArgb", b.coverArgb); p("coverMaterial", b.coverMaterial); p("inkReads", b.inkReads)
        p("marginLineMm", b.marginLineMm); p("blankEven", b.blankEven); p("blankLeftMm", b.blankLeftMm); p("blankRightMm", b.blankRightMm)
        p("blankTopMm", b.blankTopMm); p("blankFootMm", b.blankFootMm); p("headRule", b.headRule); p("footRule", b.footRule); p("twoColumns", b.twoColumns)
    }.toString()

    fun decode(s: String): NotebookBinding {
        val o = json.parseToJsonElement(s) as JsonObject
        val d = NotebookBinding()
        fun prim(k: String) = o[k] as? JsonPrimitive
        fun str(k: String) = prim(k)?.takeIf { it !is JsonNull }?.content
        fun dbl(k: String, def: Double) = str(k)?.finiteDouble() ?: def
        // A key present as null means infinite; an absent key takes the default.
        fun dblOrNull(k: String, def: Double?) = if (k !in o) def else str(k)?.finiteDouble()
        fun bool(k: String, def: Boolean) = str(k)?.toBooleanStrictOrNull() ?: def
        fun int(k: String, def: Int) = str(k)?.toLongOrNull()?.toInt() ?: def
        return NotebookBinding(
            // Before pages could be endless a notebook could be one canvas ("paged" false): it opens on it as it was, as its first page.
            onePage = bool("onePage", !bool("paged", true)), sizeCode = str("sizeCode") ?: d.sizeCode, landscape = bool("landscape", d.landscape),
            widthMm = dblOrNull("widthMm", d.widthMm), heightMm = dblOrNull("heightMm", d.heightMm),
            paperArgb = int("paperArgb", d.paperArgb), paperTexture = str("paperTexture") ?: d.paperTexture,
            ruling = str("ruling") ?: d.ruling, rulingSpacingMm = dbl("rulingSpacingMm", d.rulingSpacingMm),
            rulingArgb = int("rulingArgb", d.rulingArgb), marginLine = bool("marginLine", d.marginLine),
            marginLineArgb = int("marginLineArgb", d.marginLineArgb), pageNumbers = bool("pageNumbers", d.pageNumbers),
            coverArgb = int("coverArgb", d.coverArgb), coverMaterial = str("coverMaterial") ?: d.coverMaterial,
            inkReads = bool("inkReads", d.inkReads),
            marginLineMm = dbl("marginLineMm", d.marginLineMm), blankEven = bool("blankEven", d.blankEven),
            blankLeftMm = dbl("blankLeftMm", 0.0), blankRightMm = dbl("blankRightMm", 0.0), blankTopMm = dbl("blankTopMm", 0.0), blankFootMm = dbl("blankFootMm", 0.0),
            headRule = bool("headRule", false), footRule = bool("footRule", false), twoColumns = bool("twoColumns", false),
        )
    }
}
