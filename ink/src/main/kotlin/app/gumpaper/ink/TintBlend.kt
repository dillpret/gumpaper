package app.gumpaper.ink

import android.graphics.BlendMode
import android.graphics.Canvas
import android.graphics.ColorMatrix
import android.graphics.ColorMatrixColorFilter
import android.graphics.Paint

/**
 * Draws tints (highlighters, wax) on top of something already holding paper, print and ink so
 * they come out exactly as they do when painted onto the bare paper beneath the print, as the
 * tiles do (owner 2026-12-20: wet and dry highlighter were different colours).
 *
 * Per channel, with paper P and ink c at alpha a, the tile gives P + a(c - P). On top we use two
 * passes: a multiply with c/P, which lowers every channel where the ink is darker than the paper,
 * and a screen with (c - P)/(1 - P), which raises every channel where it is lighter. Over paper
 * each gives exactly P + a(c - P); over dark print the print stays dark. Colour clamping does the
 * min and max, so each pass leaves the other's channels alone. Main thread only.
 */
class TintBlend(paperArgb: Int = 0xFFFFFFFF.toInt()) {
    // BlendMode, not PorterDuff.Mode.MULTIPLY: the latter multiplies alpha too, so the empty parts
    // of the layer blacked out the whole page while a highlighter or wax stroke was wet.
    private val darken = Paint().apply { blendMode = BlendMode.MULTIPLY }
    private val lighten = Paint().apply { blendMode = BlendMode.SCREEN }
    private var lifts = false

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
        lifts = p.any { it < 1f - 0.5f / 255f }
    }

    /** Runs [draw] (plain tint drawing, as onto paper) so it lands on [canvas] matched to the paper. */
    inline fun draw(canvas: Canvas, draw: () -> Unit) {
        canvas.saveLayer(null, darkenPaint()); draw(); canvas.restore()
        if (liftsAny()) { canvas.saveLayer(null, lightenPaint()); draw(); canvas.restore() }
    }

    @PublishedApi internal fun darkenPaint() = darken
    @PublishedApi internal fun lightenPaint() = lighten
    @PublishedApi internal fun liftsAny() = lifts
}
