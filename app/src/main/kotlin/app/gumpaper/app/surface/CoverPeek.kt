package app.gumpaper.app.surface

import android.graphics.Canvas
import android.graphics.Paint
import android.graphics.RectF

/** The cover of a bound book peeking out a little behind an open page (CREATE-08). */
object CoverPeek {
    const val COVER_MM = 1.5f

    /** Behind [page], in pixels at [k] per millimetre. What is drawn of the page goes over it. */
    fun draw(c: Canvas, page: RectF, k: Float, coverArgb: Int, paint: Paint) {
        val o = COVER_MM * k
        paint.color = coverArgb
        c.drawRoundRect(page.left - o, page.top - o, page.right + o, page.bottom + o, o, o, paint)
    }

    val COLOURS = listOf(0xFF5A3A2A, 0xFF2F2A26, 0xFF7A2E2A, 0xFF2D4A3E, 0xFF2D3E5A, 0xFF6B5B4A, 0xFF8C6A4F, 0xFFC9A27A, 0xFF4A3B5C, 0xFFB8860B, 0xFFD9C7A7, 0xFF9DB89A).map { it.toInt() }
}
