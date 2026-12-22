package app.gumpaper.text.layout

/** Which binding colour a piece of text takes (CREATE-08: body, verse numbers, headings, words of Christ). */
enum class ColorRole(val code: String) {
    BODY("body"), VERSE_NUMBER("verse"), HEADING("heading"), CHRIST("christ"), CHAPTER_NUMBER("chapter");

    companion object { fun of(code: String) = entries.first { it.code == code } }
}

/**
 * A bundled font face: [family] is a stable id of a bundled, openly licensed font file
 * (ENG-10), never a system font. A family id always means the same file: a changed font gets a
 * new id, so bound books never shift (ENG-01).
 */
data class FontRef(val family: String, val weight: Int = 400, val italic: Boolean = false)

/** How one placed word is drawn. Sizes are millimetres of em height. */
data class TextStyle(val font: FontRef, val sizeMm: Float, val role: ColorRole, val smallCaps: Boolean = false, val superscript: Boolean = false,
    /** A colour of its own instead of its [role]'s (lettering), or null. */
    val argb: Int? = null,
    /** Extra room after each letter, as a share of the size (lettering). */
    val spacing: Float = 0f,
)

/**
 * Measures text in millimetres. The Android implementation uses the bundled font files with
 * hinting off, so widths scale exactly with size; tests use a fixed-width fake.
 */
interface TextMeasurer {
    /** Advance width of [text] in [style] (small caps already applied by [SmallCaps]). */
    fun advance(text: String, font: FontRef, sizeMm: Float): Double
    /** Distance from baseline to the top of capitals, for drop numerals. */
    fun capHeight(font: FontRef, sizeMm: Float): Double = sizeMm * 0.68
}

/**
 * Small caps drawn the same way everywhere (measurement, tiles, clippings): capitals stay full
 * size, lower-case letters become capitals at [RATIO] of the size. "Lord" -> L + ORD.
 */
object SmallCaps {
    const val RATIO = 0.78f

    class Segment(val text: String, val scale: Float)

    fun segments(text: String): List<Segment> {
        val out = ArrayList<Segment>()
        val sb = StringBuilder()
        var small: Boolean? = null
        for (ch in text) {
            val isSmall = ch.isLowerCase()
            if (small != null && isSmall != small) { out += Segment(sb.toString(), if (small) RATIO else 1f); sb.clear() }
            sb.append(if (isSmall) ch.uppercaseChar() else ch)
            small = isSmall
        }
        if (sb.isNotEmpty()) out += Segment(sb.toString(), if (small == true) RATIO else 1f)
        return out
    }

    fun advance(m: TextMeasurer, text: String, font: FontRef, sizeMm: Float): Double =
        segments(text).sumOf { m.advance(it.text, font, sizeMm * it.scale) }
}

/** Measures a styled string, applying small caps. Cached per typesetting run. */
internal class StyledMeasurer(private val m: TextMeasurer) {
    private val cache = HashMap<Pair<String, TextStyle>, Double>()
    fun width(text: String, style: TextStyle): Double = cache.getOrPut(text to style) {
        val w = if (style.smallCaps) SmallCaps.advance(m, text, style.font, style.sizeMm) else m.advance(text, style.font, style.sizeMm)
        if (style.spacing == 0f) w else w + text.codePointCount(0, text.length) * style.spacing.toDouble() * style.sizeMm
    }
    fun capHeight(style: TextStyle) = m.capHeight(style.font, style.sizeMm)
}
