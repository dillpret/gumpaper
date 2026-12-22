package app.gumpaper.core.bag

import app.gumpaper.core.model.BrushStyle
import app.gumpaper.core.model.ToolType
import kotlin.math.pow

/** Which pen to write on a book's cover with, so what is written there can be read (CREATE-11). */
object CoverPen {
    /** The least contrast at which a pen's line stands out on a cover (as WCAG asks of large text and shapes). */
    const val ENOUGH = 3.0

    private const val LIGHT = 0xFFF7F4EC.toInt()
    private const val DARK = 0xFF1F2A44.toInt()

    /** The contrast between two opaque colours, from 1 (none) to 21. */
    fun contrast(a: Int, b: Int): Double {
        val x = luminance(a); val y = luminance(b)
        return (maxOf(x, y) + 0.05) / (minOf(x, y) + 0.05)
    }

    private fun luminance(argb: Int): Double {
        fun ch(shift: Int): Double { val v = ((argb shr shift) and 0xFF) / 255.0; return if (v <= 0.04045) v / 12.92 else ((v + 0.055) / 1.055).pow(2.4) }
        return 0.2126 * ch(16) + 0.7152 * ch(8) + 0.0722 * ch(0)
    }

    /** [pen]'s ink as it looks laid on [cover]. */
    private fun laid(pen: BrushStyle, cover: Int): Int {
        fun ch(s: Int) = (((pen.argb shr s) and 0xFF) * pen.opacity + ((cover shr s) and 0xFF) * (1 - pen.opacity)).toInt()
        return (0xFF shl 24) or (ch(16) shl 16) or (ch(8) shl 8) or ch(0)
    }

    /** Whether [pen] is a pen whose line stands out on [cover]. */
    fun shows(pen: BrushStyle, cover: Int): Boolean = pen.tool == ToolType.PEN && contrast(laid(pen, cover), cover) >= ENOUGH

    /** A pen for [cover] when no pen in the bag shows up on it: white gel on dark covers, navy on light ones. */
    fun spare(cover: Int): BrushStyle =
        BrushStyle(ToolType.PEN, if (contrast(LIGHT, cover) >= contrast(DARK, cover)) LIGHT else DARK, 0.7f)
}
