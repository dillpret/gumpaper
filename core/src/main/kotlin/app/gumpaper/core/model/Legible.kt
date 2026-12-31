package app.gumpaper.core.model

import kotlin.math.roundToInt

/**
 * Whether print and ruling can be made out on their paper. Any colour may be chosen and nothing is
 * ever refused (Dillon, 2026-12-31): this only says when to warn, and what would read well instead.
 */
object Legible {
    /** The least contrast for words that are read at length (WCAG asks the same of body text). */
    const val WORDS = 4.5
    /** For headings and the numbers beside the words, which are meant to be quieter. */
    const val MARKS = 2.8
    /** For ruling, which is meant to be faint but not lost. */
    const val RULING = 1.25

    /** The contrast between two opaque colours, from 1 (none) to 21. */
    fun contrast(a: Int, b: Int): Double {
        val x = DarkPaper.luminance(a); val y = DarkPaper.luminance(b)
        return (maxOf(x, y) + 0.05) / (minOf(x, y) + 0.05)
    }

    /** [argb], see-through as it may be, as it looks on [paper]. */
    fun laid(argb: Int, paper: Int): Int = mix(paper, argb, (argb ushr 24) / 255.0)

    fun reads(argb: Int, paper: Int, least: Double): Boolean = contrast(laid(argb, paper), paper) >= least

    /**
     * [argb] made darker or lighter, whichever way [paper] leaves more room, until it stands out
     * well: comfortably over [least], or as far as it goes. Its hue and see-through are kept.
     */
    fun readable(argb: Int, paper: Int, least: Double): Int {
        val alpha = argb and OPAQUE
        val end = if (contrast(OPAQUE, paper) >= contrast(WHITE, paper)) OPAQUE else WHITE
        for (i in 0..STEPS) {
            val c = alpha or (mix(argb, end, i / STEPS.toDouble()) and 0xFFFFFF)
            if (reads(c, paper, least * COMFORT)) return c
        }
        return alpha or (end and 0xFFFFFF)
    }

    private fun mix(a: Int, b: Int, t: Double): Int {
        fun ch(s: Int) = (((a shr s) and 255) * (1 - t) + ((b shr s) and 255) * t).roundToInt() shl s
        return OPAQUE or ch(16) or ch(8) or ch(0)
    }

    private const val OPAQUE = 0xFF000000.toInt()
    private const val WHITE = 0xFFFFFFFF.toInt()
    private const val STEPS = 40
    private const val COMFORT = 1.3
}
