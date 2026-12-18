package app.gumpaper.app.bag

import android.graphics.Canvas
import android.graphics.Paint
import android.graphics.Path
import android.graphics.RectF
import app.gumpaper.core.bag.LabelInk

/**
 * Draws handwriting labels (TOOL-05, BAG-02, BAG-17): the label strip fitted into a rectangle,
 * strokes smoothed through their midpoints with round ends, so it reads as ink, never type.
 */
object LabelArt {
    private val ink = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.STROKE; strokeCap = Paint.Cap.ROUND; strokeJoin = Paint.Join.ROUND }
    private val dot = Paint(Paint.ANTI_ALIAS_FLAG)
    private val path = Path()
    private val tape = Paint(Paint.ANTI_ALIAS_FLAG)
    private val r = RectF()

    /** Masking-tape cream: the name tape on a tool. */
    const val TAPE = 0xFFEDE2C6.toInt()

    /** Draws [label] fitted into [into], keeping the strip's proportions and centring it. */
    fun draw(canvas: Canvas, label: LabelInk, into: RectF) {
        if (label.isEmpty) return
        val k = minOf(into.width() / LabelInk.W, into.height() / LabelInk.H)
        canvas.save()
        canvas.translate(into.centerX() - LabelInk.W * k / 2, into.centerY() - LabelInk.H * k / 2)
        canvas.scale(k, k)
        for (s in label.strokes) stroke(canvas, s)
        canvas.restore()
    }

    /** One stroke in label millimetres on a canvas already scaled to them. */
    fun stroke(canvas: Canvas, s: LabelInk.Stroke) {
        val xy = s.xy
        if (s.points == 1) { dot.color = s.argb; canvas.drawCircle(xy[0], xy[1], s.widthMm / 2, dot); return }
        path.reset(); path.moveTo(xy[0], xy[1])
        for (i in 1 until s.points - 1) {
            val mx = (xy[i * 2] + xy[i * 2 + 2]) / 2; val my = (xy[i * 2 + 1] + xy[i * 2 + 3]) / 2
            path.quadTo(xy[i * 2], xy[i * 2 + 1], mx, my)
        }
        path.lineTo(xy[xy.size - 2], xy[xy.size - 1])
        ink.color = s.argb; ink.strokeWidth = s.widthMm
        canvas.drawPath(path, ink)
    }

    /**
     * A tool's name tape (TOOL-05): a strip of masking tape wrapped across the barrel, with the
     * label written along it. Drawn in the tool's own millimetres, tip at the top.
     */
    fun nameTape(canvas: Canvas, label: LabelInk, widthMm: Float, lengthMm: Float) {
        if (label.isEmpty) return
        val tw = widthMm * 0.92f; val tl = lengthMm * 0.34f
        val top = lengthMm * 0.46f
        r.set(-tw / 2, top, tw / 2, top + tl)
        tape.color = 0x33000000; canvas.drawRoundRect(r.left + 0.3f, r.top + 0.4f, r.right + 0.3f, r.bottom + 0.4f, 1f, 1f, tape)
        tape.color = TAPE; canvas.drawRoundRect(r, 1f, 1f, tape)
        // Written along the barrel: the strip turned a quarter so its length runs down the tool.
        canvas.save(); canvas.rotate(-90f, r.centerX(), r.centerY())
        val w = r.height(); val h = r.width()
        draw(canvas, label, RectF(r.centerX() - w / 2 + 0.6f, r.centerY() - h / 2 + 0.4f, r.centerX() + w / 2 - 0.6f, r.centerY() + h / 2 - 0.4f))
        canvas.restore()
    }
}
