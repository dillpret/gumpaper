package app.gumpaper.app.notebook

import app.gumpaper.core.MmRect
import app.gumpaper.text.layout.NotebookBinding
import kotlin.math.max
import kotlin.math.sqrt

/**
 * What a page's thumbnail shows (NOTE-05): the whole page, or of an endless one a sheet's worth
 * where its writing begins, so a title at the top can be read however long the page is (NOTE-12).
 */
object PageThumbs {
    /** Height for a width of 1. An endless side is counted as on an upright sheet of paper. */
    fun shape(b: NotebookBinding): Double {
        val w = b.widthMm; val h = b.heightMm
        return if (w != null && h != null) h / w else UPRIGHT
    }

    /** The part of a page shown, in its millimetres; [written] is what its writing takes up, asked only for endless pages. */
    fun region(b: NotebookBinding, written: () -> MmRect): MmRect {
        val w = b.widthMm; val h = b.heightMm
        if (w != null && h != null) return MmRect(0.0, 0.0, w, h)
        val ink = written()
        // As wide as the writing where the width is endless, but never so wide that it can't be made out.
        val across = w ?: if (h != null) h / UPRIGHT else if (ink.isEmpty) SHEET_MM else (ink.maxX - from(ink.minX, SHEET_MM) + PAD_MM).coerceIn(SHEET_MM, 2 * SHEET_MM)
        val down = across * UPRIGHT
        val x = if (w != null || ink.isEmpty) 0.0 else from(ink.minX, across)
        val y = if (h != null || ink.isEmpty) 0.0 else from(ink.minY, down)
        return MmRect(x, y, x + across, y + down)
    }

    /** Where to start showing writing that begins at [min]: the paper's own edge unless that is half of [far] away. */
    private fun from(min: Double, far: Double) = if (min < far / 2) 0.0 else max(0.0, min - PAD_MM)

    private val UPRIGHT = sqrt(2.0)
    private const val SHEET_MM = 148.0
    private const val PAD_MM = 10.0
}
