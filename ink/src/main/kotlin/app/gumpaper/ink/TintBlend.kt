package app.gumpaper.ink

import android.graphics.BlendMode
import android.graphics.Canvas
import android.graphics.ColorMatrix
import android.graphics.ColorMatrixColorFilter
import android.graphics.Paint
import android.graphics.RectF

/**
 * Draws tints (highlighters, wax) on top of something already holding paper, print and ink so
 * they come out exactly as they do when painted onto the bare paper beneath the print, as the
 * tiles do (owner 2026-12-20: wet and dry highlighter were different colours).
 *
 * Per channel, with paper P and ink c at alpha a, the tile gives P + a(c - P). On light paper we
 * multiply with c/P and on dark paper screen with (c - P)/(1 - P): over paper each gives exactly
 * P + a(c - P), and the print keeps its colour (dark print under a multiply, light print under a
 * screen). Only a channel where the ink is on the far side of the paper (a yellow's red above
 * cream) is clamped, an error of at most a(c - P), which is tiny because such paper is near white
 * or black. Using both passes everywhere would be exact on paper but tinted the print itself
 * (black text went red under a wet yellow). Main thread only.
 */
class TintBlend(paperArgb: Int = 0xFFFFFFFF.toInt()) {
    // BlendMode, not PorterDuff.Mode.MULTIPLY: the latter multiplies alpha too, so the empty parts
    // of the layer blacked out the whole page while a highlighter or wax stroke was wet.
    private val darken = Paint().apply { blendMode = BlendMode.MULTIPLY }
    private val lighten = Paint().apply { blendMode = BlendMode.SCREEN }
    private var dark = false

    /** The paper beneath (opaque ARGB). */
    var paperArgb = 0
        set(v) { if (field != v) { field = v; match() } }

    init { this.paperArgb = paperArgb or 0xFF000000.toInt() }

    private fun match() {
        val p = floatArrayOf(((paperArgb shr 16) and 255) / 255f, ((paperArgb shr 8) and 255) / 255f, (paperArgb and 255) / 255f)
        val d = FloatArray(20); val l = FloatArray(20)
        for (i in 0..2) {
            d[i * 6] = 1f / p[i].coerceAtLeast(1f / 255f)
            val room = 1f - p[i]
            if (room > 0.5f / 255f) { l[i * 6] = 1f / room; l[i * 5 + 4] = -255f * p[i] / room }
        }
        d[18] = 1f; l[18] = 1f
        darken.colorFilter = ColorMatrixColorFilter(ColorMatrix(d))
        lighten.colorFilter = ColorMatrixColorFilter(ColorMatrix(l))
        dark = 0.299f * p[0] + 0.587f * p[1] + 0.114f * p[2] < 0.5f
    }

    /**
     * Runs [draw] (plain tint drawing, as onto paper) so it lands on [canvas] matched to the paper.
     * [area] is what it may touch, in canvas units (null: anywhere): the layer is no larger.
     */
    inline fun draw(canvas: Canvas, area: RectF? = null, draw: () -> Unit) {
        canvas.saveLayer(area, passPaint()); draw(); canvas.restore()
    }

    @PublishedApi internal fun passPaint() = if (dark) lighten else darken
}

/**
 * A layer for everything that may still be drawn on. Android takes "no bounds" to mean the clip in
 * whole units, rounded: in millimetres that cut up to half of one off the sides, where highlighter
 * went missing beside the eraser.
 */
fun Canvas.saveWholeLayer(paint: Paint?): Int {
    val r = RectF(clipBounds); r.inset(-1f, -1f)
    return saveLayer(r, paint)
}
