package app.gumpaper.core.model

import java.util.concurrent.ConcurrentHashMap

/**
 * How ink written on a book's own paper [paperArgb] shows (CREATE-14). Ink is stored in the colour
 * it was written in, always. When a book was given another paper and its owner chose to keep the
 * writing readable ([adjusts]), ink too close to the paper to be made out is drawn darker or
 * lighter, with its hue kept: on a paper it reads on it is its own colour again. Tints lie under
 * the words and have a rule of their own ([DarkPaper]).
 */
class InkOnPaper(val paperArgb: Int, val adjusts: Boolean) {
    private val shown = ConcurrentHashMap<BrushStyle, BrushStyle>()

    fun of(s: BrushStyle): BrushStyle = if (!adjusts || !isLost(s, paperArgb)) s else shown.getOrPut(s) { s.copy(argb = Legible.readable(s.argb, paperArgb, SHOWN)) }

    /** The same for what is marked in the colour [argb], such as a note's label. */
    fun of(argb: Int): Int = if (adjusts && !Legible.reads(argb, paperArgb, LEAST)) Legible.readable(argb, paperArgb, SHOWN) else argb

    companion object {
        /** Handwriting is larger than print, and a soft pencil is meant to be faint. */
        const val LEAST = Legible.MARKS

        /** What is changed is made as clear as print, so that it needn't be hunted for. */
        const val SHOWN = Legible.WORDS

        /** Whether writing in [s] is hard to see on [paperArgb]. */
        fun isLost(s: BrushStyle, paperArgb: Int): Boolean = !s.isTint && !Legible.reads(s.argb, paperArgb, LEAST)
    }
}
