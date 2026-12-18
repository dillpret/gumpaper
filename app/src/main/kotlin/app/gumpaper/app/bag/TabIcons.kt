package app.gumpaper.app.bag

import android.graphics.Canvas
import android.graphics.Paint
import android.graphics.Path
import android.graphics.RectF

/**
 * The small drawn icons on divider tabs (BAG-03), in place of words (UX-13). Drawn in face
 * millimetres around a centre, about [s] across, as stitched-on cut-outs in a pale thread colour.
 */
object TabIcons {
    /** Icons a divider can cycle through. "book" is the Bibles divider's own and is never offered. */
    val CHOICES = listOf("notebook", "pen", "pencil", "highlighter", "wax", "tape", "sticker", "star", "heart", "leaf")

    private val line = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.STROKE; strokeCap = Paint.Cap.ROUND; strokeJoin = Paint.Join.ROUND }
    private val fill = Paint(Paint.ANTI_ALIAS_FLAG)
    private val path = Path()
    private val r = RectF()

    /** The next icon after [icon] in [CHOICES]. */
    fun next(icon: String): String = CHOICES[(CHOICES.indexOf(icon) + 1).mod(CHOICES.size)]

    fun draw(canvas: Canvas, icon: String, cx: Float, cy: Float, s: Float, argb: Int) {
        line.color = argb; fill.color = argb; line.strokeWidth = s * 0.09f
        val h = s / 2
        canvas.save(); canvas.translate(cx, cy)
        path.reset()
        when (icon) {
            "book" -> {
                // An open book: two pages bowing from the spine.
                path.moveTo(0f, -h * 0.55f); path.quadTo(-h * 0.5f, -h * 0.8f, -h, -h * 0.55f); path.lineTo(-h, h * 0.6f); path.quadTo(-h * 0.5f, h * 0.35f, 0f, h * 0.6f); path.close()
                path.moveTo(0f, -h * 0.55f); path.quadTo(h * 0.5f, -h * 0.8f, h, -h * 0.55f); path.lineTo(h, h * 0.6f); path.quadTo(h * 0.5f, h * 0.35f, 0f, h * 0.6f); path.close()
                canvas.drawPath(path, line)
            }
            "notebook" -> {
                r.set(-h * 0.7f, -h, h * 0.7f, h); canvas.drawRoundRect(r, s * 0.08f, s * 0.08f, line)
                for (i in 0..3) canvas.drawCircle(-h * 0.7f, -h * 0.65f + i * h * 0.43f, s * 0.05f, fill)
                canvas.drawLine(-h * 0.3f, -h * 0.3f, h * 0.45f, -h * 0.3f, line); canvas.drawLine(-h * 0.3f, h * 0.1f, h * 0.45f, h * 0.1f, line)
            }
            "pen", "pencil", "highlighter", "wax" -> {
                canvas.rotate(-40f)
                val w = when (icon) { "highlighter" -> h * 0.42f; "wax" -> h * 0.36f; else -> h * 0.26f }
                r.set(-w, -h * 1.05f, w, h * 0.45f); canvas.drawRoundRect(r, w * 0.5f, w * 0.5f, line)
                path.moveTo(-w, h * 0.45f)
                // Tips bend in and end round, never a sharp point (owner, 2026-12-18).
                if (icon == "highlighter") { path.lineTo(-w * 0.6f, h * 0.95f); path.quadTo(-w * 0.6f, h * 1.02f, -w * 0.4f, h * 1.0f); path.lineTo(w * 0.45f, h * 0.84f); path.quadTo(w * 0.6f, h * 0.8f, w * 0.6f, h * 0.72f); path.lineTo(w, h * 0.45f) }
                else { path.cubicTo(-w, h * 0.75f, -w * 0.3f, h * 1.05f, 0f, h * 1.05f); path.cubicTo(w * 0.3f, h * 1.05f, w, h * 0.75f, w, h * 0.45f) }
                canvas.drawPath(path, line)
                if (icon == "pen") canvas.drawLine(w, -h * 0.9f, w * 1.6f, -h * 0.2f, line)
                if (icon == "pencil") canvas.drawLine(-w, h * 0.45f, w, h * 0.45f, line)
            }
            "tape" -> { canvas.drawCircle(0f, 0f, h * 0.85f, line); canvas.drawCircle(0f, 0f, h * 0.38f, line); canvas.drawLine(h * 0.85f, 0f, h * 0.85f, h * 0.95f, line) }
            "sticker" -> {
                path.moveTo(-h * 0.8f, -h * 0.8f); path.lineTo(h * 0.8f, -h * 0.8f); path.lineTo(h * 0.8f, h * 0.2f); path.lineTo(h * 0.2f, h * 0.8f); path.lineTo(-h * 0.8f, h * 0.8f); path.close()
                canvas.drawPath(path, line)
                path.reset(); path.moveTo(h * 0.8f, h * 0.2f); path.lineTo(h * 0.2f, h * 0.2f); path.lineTo(h * 0.2f, h * 0.8f); canvas.drawPath(path, line)
            }
            "heart" -> {
                path.moveTo(0f, h * 0.85f); path.cubicTo(-h * 1.2f, 0f, -h * 0.6f, -h * 1.1f, 0f, -h * 0.35f); path.cubicTo(h * 0.6f, -h * 1.1f, h * 1.2f, 0f, 0f, h * 0.85f); path.close()
                canvas.drawPath(path, line)
            }
            "leaf" -> {
                path.moveTo(-h * 0.8f, h * 0.8f); path.quadTo(-h * 0.9f, -h * 0.7f, h * 0.85f, -h * 0.85f); path.quadTo(h * 0.7f, h * 0.9f, -h * 0.8f, h * 0.8f); path.close()
                canvas.drawPath(path, line); canvas.drawLine(-h * 0.8f, h * 0.8f, h * 0.3f, -h * 0.3f, line)
            }
            "+" -> { canvas.drawLine(-h * 0.6f, 0f, h * 0.6f, 0f, line); canvas.drawLine(0f, -h * 0.6f, 0f, h * 0.6f, line) }
            else -> {
                // "star", and any older label: a five-pointed star.
                for (i in 0 until 10) {
                    val a = Math.toRadians(-90.0 + i * 36.0); val rr = if (i % 2 == 0) h else h * 0.45f
                    val px = (Math.cos(a) * rr).toFloat(); val py = (Math.sin(a) * rr).toFloat()
                    if (i == 0) path.moveTo(px, py) else path.lineTo(px, py)
                }
                path.close(); canvas.drawPath(path, line)
            }
        }
        canvas.restore()
    }
}
