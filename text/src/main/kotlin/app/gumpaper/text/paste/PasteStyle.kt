package app.gumpaper.text.paste

import app.gumpaper.core.finiteDouble
import app.gumpaper.core.finiteFloat
import app.gumpaper.text.layout.BibleBinding
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonObject

/**
 * How a pasted text clipping is printed (PASTE-01), chosen in its preview and fixed once placed
 * (PASTE-02): typeface, size, colour, paper, wrap width and the source line under the text.
 */
data class PasteStyle(
    val family: String = "eb-garamond",
    val sizeMm: Float = 3.9f,
    val inkArgb: Int = 0xFF262320.toInt(),
    val paperArgb: Int = 0xFFFBF7EC.toInt(),
    val paperTexture: String = "vellum",
    /** The whole scrap's width, paper edge to paper edge. */
    val widthMm: Double = 90.0,
    /** Author, title or link, set small beneath the text; empty for none. */
    val source: String = "",
) {
    /**
     * The same choices as binding colours, so the clipping system prints pasted text exactly as it
     * prints scripture (PASTE-03). The source line is a paler mix of the ink and the paper.
     */
    fun look(): BibleBinding = BibleBinding(
        bodyFamily = family, headingFamily = family, bodySizeMm = sizeMm, paperArgb = paperArgb, paperTexture = paperTexture,
        bodyArgb = inkArgb, headingArgb = inkArgb, christArgb = inkArgb, chapterNumberArgb = inkArgb, verseNumberArgb = mix(inkArgb, paperArgb, 0.3),
    )

    /** Stored as JSON, so a clipping from an older app still reads: a missing key takes its default. */
    fun encode(): String = buildJsonObject {
        put("family", JsonPrimitive(family)); put("sizeMm", JsonPrimitive(sizeMm)); put("inkArgb", JsonPrimitive(inkArgb))
        put("paperArgb", JsonPrimitive(paperArgb)); put("paperTexture", JsonPrimitive(paperTexture)); put("widthMm", JsonPrimitive(widthMm))
        put("source", JsonPrimitive(source))
    }.toString()

    companion object {
        const val MIN_SIZE_MM = 2.5f
        const val MAX_SIZE_MM = 9f
        const val MIN_WIDTH_MM = 40.0
        const val MAX_WIDTH_MM = 200.0

        fun decode(s: String): PasteStyle {
            val o = Json.parseToJsonElement(s) as JsonObject
            fun str(k: String) = (o[k] as? JsonPrimitive)?.content
            val d = PasteStyle()
            return PasteStyle(
                str("family") ?: d.family, str("sizeMm")?.finiteFloat() ?: d.sizeMm, str("inkArgb")?.toIntOrNull() ?: d.inkArgb,
                str("paperArgb")?.toIntOrNull() ?: d.paperArgb, str("paperTexture") ?: d.paperTexture, str("widthMm")?.finiteDouble() ?: d.widthMm,
                str("source") ?: d.source,
            )
        }

        internal fun mix(a: Int, b: Int, t: Double): Int {
            fun ch(s: Int) = (((a shr s) and 255) * (1 - t) + ((b shr s) and 255) * t).toInt().coerceIn(0, 255)
            return (0xFF shl 24) or (ch(16) shl 16) or (ch(8) shl 8) or ch(0)
        }
    }
}
