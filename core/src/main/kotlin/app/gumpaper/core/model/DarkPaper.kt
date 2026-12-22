package app.gumpaper.core.model

import kotlin.math.pow
import kotlin.math.roundToInt

/**
 * Tints on dark paper. Highlighter and wax lie beneath the words (ADR 0017), which keeps dark
 * print readable on light paper; under the pale print of a dark paper a bright tint hides the
 * words instead. There a tint keeps its hue but is no brighter than pale print can stand out from.
 */
object DarkPaper {
    /** The brightest a tint may be on dark paper (WCAG relative luminance): pale print keeps about 4.5 to 1 against it. */
    const val BRIGHTEST = 0.125

    fun isDark(paperArgb: Int): Boolean =
        0.299 * ((paperArgb shr 16) and 255) + 0.587 * ((paperArgb shr 8) and 255) + 0.114 * (paperArgb and 255) < 110

    /** How [s] looks drawn on [paperArgb] (null: paper of no known colour, drawn as it is). */
    fun on(paperArgb: Int?, s: BrushStyle): BrushStyle {
        if (!s.isTint || paperArgb == null || !isDark(paperArgb)) return s
        val c = dimmed(s.argb)
        if (c == s.argb) return s
        // Never below the paper in any channel: wet tints can only lighten dark paper, and must be the colour they dry to.
        fun ch(shift: Int) = maxOf((c shr shift) and 255, (paperArgb shr shift) and 255) shl shift
        return s.copy(argb = (c and 0xFF000000.toInt()) or ch(16) or ch(8) or ch(0))
    }

    /** [argb] brought down to [BRIGHTEST] with its hue and opacity kept; darker colours stay as they are. */
    fun dimmed(argb: Int): Int {
        val l = luminance(argb)
        if (l <= BRIGHTEST) return argb
        val k = BRIGHTEST / l
        fun ch(shift: Int) = encode(decode((argb shr shift) and 255) * k)
        return (argb and 0xFF000000.toInt()) or (ch(16) shl 16) or (ch(8) shl 8) or ch(0)
    }

    fun luminance(argb: Int): Double =
        0.2126 * decode((argb shr 16) and 255) + 0.7152 * decode((argb shr 8) and 255) + 0.0722 * decode(argb and 255)

    private fun decode(v: Int): Double { val c = v / 255.0; return if (c <= 0.04045) c / 12.92 else ((c + 0.055) / 1.055).pow(2.4) }
    private fun encode(v: Double): Int = ((if (v <= 0.0031308) v * 12.92 else 1.055 * v.pow(1 / 2.4) - 0.055) * 255).roundToInt().coerceIn(0, 255)
}
