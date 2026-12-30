package app.gumpaper.app.bible

import android.graphics.Canvas
import android.graphics.Paint
import app.gumpaper.ink.text.PaperTexture

/** The magic margin's bare paper: its colour and the grain chosen for it at binding (MARGIN-15). One for each thread. */
class MarginSheet(argb: Int, val texture: String) {
    private val fill = Paint().apply { color = argb }
    private val grain = PaperTexture.paint(texture)

    /** Covers [w] by [h] pixels from ([x], [y]) of [c]. The corner is ([ox], [oy]) of the paper, in millimetres, so its grain moves with the notes. */
    fun draw(c: Canvas, x: Float, y: Float, w: Float, h: Float, ox: Double, oy: Double, pxPerMm: Float) {
        c.drawRect(x, y, x + w, y + h, fill)
        if (grain == null || pxPerMm <= 0f) return
        c.save()
        c.translate(x, y); c.scale(pxPerMm, pxPerMm); c.translate(-ox.toFloat(), -oy.toFloat())
        c.drawRect(ox.toFloat(), oy.toFloat(), ox.toFloat() + w / pxPerMm, oy.toFloat() + h / pxPerMm, grain)
        c.restore()
    }
}
