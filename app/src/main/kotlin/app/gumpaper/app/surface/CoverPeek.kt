package app.gumpaper.app.surface

import android.graphics.Canvas
import android.graphics.Paint
import android.graphics.RectF

/** The cover of a bound book peeking out a little behind an open page, with the edges of its pages down the side (CREATE-08). */
object CoverPeek {
    const val COVER_MM = 1.5f

    /** The colour of the page edges of a binding that has them [kind], coloured in [argb]. */
    fun edge(kind: String, argb: Int): Int = when (kind) { "gilt" -> 0xFFC9A54A.toInt(); "coloured" -> argb; else -> 0xFFE7DFCF.toInt() }

    /** Behind [page], in pixels at [k] per millimetre. What is drawn of the page goes over it. */
    fun draw(c: Canvas, page: RectF, k: Float, coverArgb: Int, edgeArgb: Int, paint: Paint) {
        val o = COVER_MM * k
        paint.color = coverArgb
        c.drawRoundRect(page.left - o, page.top - o, page.right + o, page.bottom + o, o, o, paint)
        paint.color = edgeArgb
        c.drawRect(page.right - 0.2f * k, page.top - 0.6f * k, page.right + 0.8f * k, page.bottom + 0.6f * k, paint)
    }

    val COLOURS = listOf(0xFF5A3A2A, 0xFF2F2A26, 0xFF7A2E2A, 0xFF2D4A3E, 0xFF2D3E5A, 0xFF6B5B4A, 0xFF8C6A4F, 0xFFC9A27A, 0xFF4A3B5C, 0xFFB8860B, 0xFFD9C7A7, 0xFF9DB89A).map { it.toInt() }
}
