package app.gumpaper.app.bible

import android.content.Context
import android.graphics.Canvas
import android.graphics.Paint
import app.gumpaper.app.ui.Ui
import app.gumpaper.ink.text.PaperTexture
import app.gumpaper.text.layout.BibleBinding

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

/**
 * An empty margin says what it is for (critique 2026-12-19: a blank panel with no clue): two
 * faint lines in the middle, gone as soon as the first note is made.
 */
class EmptyMarginHint(context: Context) {
    private val metrics = context.resources.displayMetrics
    private val paint = Paint(Paint.ANTI_ALIAS_FLAG).apply { typeface = Ui.font(context); textAlign = Paint.Align.CENTER }

    /** In the middle of a margin of [width] by [height] pixels, on [paper]. */
    fun draw(canvas: Canvas, width: Int, height: Int, paper: Int) {
        paint.color = if (BibleBinding.dark(paper)) 0x99E6E1D6.toInt() else 0x885C5F77.toInt()
        val cx = width / 2f; val cy = height * 0.42f
        val room = width - 2 * metrics.density * 24
        line(canvas, "Your notes gather here", cx, cy, 18 * metrics.scaledDensity, room)
        line(canvas, "Tap the note button, then write on or beside a verse", cx, cy + 30 * metrics.density, 14 * metrics.scaledDensity, room)
    }

    private fun line(canvas: Canvas, words: String, cx: Float, y: Float, size: Float, room: Float) {
        var s = size; paint.textSize = s
        while (paint.measureText(words) > room && s > 8f) { s -= 1f; paint.textSize = s }
        canvas.drawText(words, cx, y, paint)
    }
}
