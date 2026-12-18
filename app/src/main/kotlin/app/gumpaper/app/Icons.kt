package app.gumpaper.app

import android.graphics.Canvas
import android.graphics.ColorFilter
import android.graphics.Paint
import android.graphics.Path
import android.graphics.PixelFormat
import android.graphics.RectF
import android.graphics.drawable.Drawable

/**
 * Small hand-drawn-feeling icons for controls, so controls show an object instead of an English
 * word (UX-13). Drawn on a 24-unit grid with round ends, like ink lines.
 */
class IconDrawable(private val icon: Icon, private val sizePx: Int, var ink: Int = Ui.INK, var fill: Int = 0) : Drawable() {
    enum class Icon { UNDO, REDO, NOTE, CLOSE, DONE, THEME_SYSTEM, THEME_LIGHT, THEME_DARK }

    private val stroke = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.STROKE; strokeCap = Paint.Cap.ROUND; strokeJoin = Paint.Join.ROUND }
    private val solid = Paint(Paint.ANTI_ALIAS_FLAG)
    private val path = Path()
    private val r = RectF()

    override fun getIntrinsicWidth() = sizePx
    override fun getIntrinsicHeight() = sizePx

    override fun draw(canvas: Canvas) {
        val k = bounds.width() / 24f
        canvas.save(); canvas.translate(bounds.left.toFloat(), bounds.top.toFloat()); canvas.scale(k, k)
        stroke.color = ink; stroke.strokeWidth = 2.2f
        path.reset()
        when (icon) {
            Icon.UNDO, Icon.REDO -> {
                if (icon == Icon.REDO) canvas.scale(-1f, 1f, 12f, 12f)
                // A curling arrow back to the left, like a stroke being taken back.
                path.moveTo(8f, 6f); path.lineTo(4f, 10f); path.lineTo(8f, 14f)
                canvas.drawPath(path, stroke)
                path.reset(); path.moveTo(4.5f, 10f); path.lineTo(14f, 10f); path.cubicTo(18.5f, 10f, 20.5f, 13f, 20.5f, 15.5f); path.cubicTo(20.5f, 18.5f, 18f, 20f, 15f, 20f); path.lineTo(11f, 20f)
                canvas.drawPath(path, stroke)
            }
            Icon.NOTE -> {
                // A sticky bookmark tab: pointed end stuck down, flat end lifted, in the next note's colour.
                path.moveTo(3f, 8f); path.lineTo(17f, 8f); path.lineTo(21f, 12f); path.lineTo(17f, 16f); path.lineTo(3f, 16f); path.close()
                solid.color = if (fill != 0) fill else 0xFFF3D36B.toInt(); canvas.drawPath(path, solid)
                stroke.strokeWidth = 1.4f; stroke.color = 0x55000000; canvas.drawPath(path, stroke)
                solid.color = 0x33FFFFFF; r.set(3f, 8f, 7f, 16f); canvas.drawRect(r, solid)
                // A small plus: a new one.
                stroke.color = ink; stroke.strokeWidth = 1.8f
                canvas.drawLine(10f, 12f, 15f, 12f, stroke); canvas.drawLine(12.5f, 9.5f, 12.5f, 14.5f, stroke)
            }
            Icon.CLOSE -> { canvas.drawLine(6f, 6f, 18f, 18f, stroke); canvas.drawLine(18f, 6f, 6f, 18f, stroke) }
            Icon.DONE -> { path.moveTo(5f, 12.5f); path.lineTo(10f, 17.5f); path.lineTo(19.5f, 7f); canvas.drawPath(path, stroke) }
            // UX-10 theme: half-filled moon (follow the system), a sun (light), a crescent (dark).
            Icon.THEME_SYSTEM -> {
                stroke.strokeWidth = 1.8f; canvas.drawCircle(12f, 12f, 7.5f, stroke)
                r.set(4.5f, 4.5f, 19.5f, 19.5f); solid.color = ink; canvas.drawArc(r, 90f, 180f, true, solid)
            }
            Icon.THEME_LIGHT -> {
                stroke.strokeWidth = 1.8f; canvas.drawCircle(12f, 12f, 4.5f, stroke)
                for (i in 0 until 8) {
                    val a = Math.toRadians(i * 45.0); val c = Math.cos(a).toFloat(); val s = Math.sin(a).toFloat()
                    canvas.drawLine(12f + c * 7.5f, 12f + s * 7.5f, 12f + c * 9.8f, 12f + s * 9.8f, stroke)
                }
            }
            Icon.THEME_DARK -> {
                path.addCircle(12f, 12f, 8f, Path.Direction.CW)
                val cut = Path().apply { addCircle(16f, 9f, 6.5f, Path.Direction.CW) }
                path.op(cut, Path.Op.DIFFERENCE); solid.color = ink; canvas.drawPath(path, solid)
            }
        }
        canvas.restore()
    }

    override fun setAlpha(alpha: Int) { stroke.alpha = alpha; solid.alpha = alpha }
    override fun setColorFilter(colorFilter: ColorFilter?) { stroke.colorFilter = colorFilter; solid.colorFilter = colorFilter }
    @Deprecated("Deprecated in Java") override fun getOpacity() = PixelFormat.TRANSLUCENT
}
