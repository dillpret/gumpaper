package app.gumpaper.store

import app.gumpaper.core.model.Body
import app.gumpaper.core.model.BrushStyle
import app.gumpaper.core.model.EraserStyle
import app.gumpaper.core.model.Finish
import app.gumpaper.core.model.InkTexture
import app.gumpaper.core.model.LetterStyle
import app.gumpaper.core.model.LookCodec
import app.gumpaper.core.model.Nib
import app.gumpaper.core.model.RulerStyle
import app.gumpaper.core.model.ToolLook
import app.gumpaper.core.model.ToolType
import app.gumpaper.core.model.codeOf
import java.security.MessageDigest

/**
 * Canonical text form of a brush style: sorted `key=value` pairs. Unknown keys from a newer app
 * never occur because newer files are refused; new keys get defaults when read by this version.
 */
object BrushStyleCodec {
    fun encode(s: BrushStyle): String = sortedMapOf(
        "tool" to s.tool.code,
        "argb" to s.argb.toUInt().toString(16).padStart(8, '0'),
        "size" to s.sizeMm.toString(),
        "opacity" to s.opacity.toString(),
        "nib" to s.nib.code,
        "nibAngle" to s.nibAngleDeg.toString(),
        "pressureWidth" to s.pressureWidth.toString(),
        "hardness" to s.hardness.toString(),
        "grain" to s.grain.toString(),
        "cap" to s.saturationCap.toString(),
        "finish" to s.finish.code,
    ).apply {
        // Written only when not the default, so styles saved before body looks keep their hash.
        if (s.body != Body.SOFT) put("body", s.body.code)
        if (s.texture != InkTexture.TOOTH) put("texture", s.texture.code)
        if (s.smoothing != BrushStyle.LIGHT_SMOOTHING) put("smoothing", s.smoothing.toString())
    }.entries.joinToString(";") { "${it.key}=${it.value}" }

    fun decode(text: String): BrushStyle {
        val m = text.split(';').associate { it.substringBefore('=') to it.substringAfter('=') }
        fun f(k: String, d: Float) = m[k]?.toFloat() ?: d
        return BrushStyle(
            tool = codeOf<ToolType>(m.getValue("tool")),
            argb = m.getValue("argb").toUInt(16).toInt(),
            sizeMm = f("size", 1f),
            opacity = f("opacity", 1f),
            nib = m["nib"]?.let { codeOf<Nib>(it) } ?: Nib.ROUND,
            nibAngleDeg = f("nibAngle", 0f),
            pressureWidth = m["pressureWidth"]?.toBooleanStrict() ?: false,
            hardness = f("hardness", 0.5f),
            grain = f("grain", 0f),
            saturationCap = f("cap", 0.7f),
            finish = m["finish"]?.let { codeOf<Finish>(it) } ?: Finish.MATTE,
            body = m["body"]?.let { codeOf<Body>(it) } ?: Body.SOFT,
            texture = m["texture"]?.let { codeOf<InkTexture>(it) } ?: InkTexture.TOOTH,
            smoothing = f("smoothing", BrushStyle.LIGHT_SMOOTHING),
        )
    }

    fun hash(text: String): ByteArray = MessageDigest.getInstance("SHA-256").digest(text.toByteArray())
}

/** The look written in [text]: of pieces, lettering, the ruler or the eraser, or else ink. */
internal fun lookFrom(text: String): ToolLook? =
    LookCodec.sheet(text) ?: LetterStyle.decode(text) ?: RulerStyle.decode(text) ?: EraserStyle.decode(text) ?: BrushStyleCodec.decode(text)
