package app.gumpaper.app.bag

import android.graphics.Canvas
import android.graphics.Paint
import android.graphics.Path
import android.graphics.RectF
import app.gumpaper.core.model.BrushStyle
import app.gumpaper.core.model.Finish
import app.gumpaper.core.model.ToolType

/**
 * Stand-in artwork for bag tools, drawn at roughly life size in millimetres (BAG-03) until the
 * GATE-06 artwork arrives. A tool stands upright: its top at y = 0, centred on x = 0.
 */
object ToolArt {
    class Size(val widthMm: Float, val lengthMm: Float)

    fun size(tool: ToolType): Size = when (tool) {
        ToolType.PEN -> Size(10f, 100f)
        ToolType.PENCIL -> Size(8f, 100f)
        ToolType.HIGHLIGHTER -> Size(15f, 92f)
        ToolType.WAX -> Size(9f, 88f)
        ToolType.ERASER -> Size(22f, 46f)
        else -> Size(12f, 60f)
    }

    private val paint = Paint(Paint.ANTI_ALIAS_FLAG)
    private val edge = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.STROKE; strokeWidth = 0.35f; color = 0x40000000 }
    private val r = RectF()
    private val path = Path()

    /** Draws in millimetre units; the caller scales and places the canvas. */
    fun draw(canvas: Canvas, tool: ToolType, style: BrushStyle?) {
        val s = size(tool); val w = s.widthMm; val l = s.lengthMm; val hw = w / 2
        val ink = (style?.argb ?: 0xFF888888.toInt()) or 0xFF000000.toInt()
        when (tool) {
            ToolType.PEN -> {
                // Cap in the ink colour, a pale barrel, a cone and the tip.
                paint.color = if (style?.finish == Finish.GLITTER) mix(ink, 0xFFFFFFFF.toInt(), 0.25f) else 0xFFF3EEE4.toInt()
                r.set(-hw, 0f, hw, l - 14); canvas.drawRoundRect(r, 2f, 2f, paint); canvas.drawRoundRect(r, 2f, 2f, edge)
                paint.color = ink; r.set(-hw - 0.4f, 0f, hw + 0.4f, 30f); canvas.drawRoundRect(r, 2.5f, 2.5f, paint)
                r.set(hw - 1.2f, 4f, hw + 1.6f, 26f); paint.color = mix(ink, 0xFF000000.toInt(), 0.3f); canvas.drawRoundRect(r, 1f, 1f, paint)
                cone(canvas, hw, l - 14, l, 0xFFD8D2C6.toInt(), ink, 0.6f)
                if (style?.finish == Finish.GLITTER) sparkle(canvas, hw, l - 14)
            }
            ToolType.PENCIL -> {
                paint.color = mix(ink, 0xFFFFFFFF.toInt(), 0.15f)
                r.set(-hw, 0f, hw, l - 16); canvas.drawRect(r, paint); canvas.drawRect(r, edge)
                paint.color = 0xFFE9B7B0.toInt(); r.set(-hw, 0f, hw, 7f); canvas.drawRect(r, paint)
                paint.color = 0xFFB8B8B8.toInt(); r.set(-hw, 7f, hw, 11f); canvas.drawRect(r, paint)
                cone(canvas, hw, l - 16, l, 0xFFE8CFA6.toInt(), ink, 0.35f)
            }
            ToolType.HIGHLIGHTER -> {
                paint.color = 0xFFF7F4EC.toInt()
                r.set(-hw, 18f, hw, l - 10); canvas.drawRoundRect(r, 3f, 3f, paint); canvas.drawRoundRect(r, 3f, 3f, edge)
                paint.color = ink; r.set(-hw - 0.5f, 0f, hw + 0.5f, 24f); canvas.drawRoundRect(r, 3f, 3f, paint)
                r.set(-hw * 0.55f, l - 10, hw * 0.55f, l); canvas.drawRect(r, paint)
            }
            ToolType.WAX -> {
                paint.color = ink
                r.set(-hw, 0f, hw, l - 8); canvas.drawRoundRect(r, hw, hw, paint)
                paint.color = 0xFFF5EFE2.toInt(); r.set(-hw, 16f, hw, l - 30); canvas.drawRect(r, paint); canvas.drawRect(r, edge)
                cone(canvas, hw, l - 8, l, ink, ink, 0.9f)
            }
            ToolType.ERASER -> {
                paint.color = 0xFFF2EFE8.toInt(); r.set(-hw, 0f, hw, l); canvas.drawRoundRect(r, 3f, 3f, paint); canvas.drawRoundRect(r, 3f, 3f, edge)
                paint.color = 0xFF4F7CC4.toInt(); r.set(-hw, l * 0.35f, hw, l * 0.75f); canvas.drawRect(r, paint)
            }
            else -> { paint.color = ink; r.set(-hw, 0f, hw, l); canvas.drawRoundRect(r, 2f, 2f, paint) }
        }
    }

    private fun cone(canvas: Canvas, hw: Float, top: Float, bottom: Float, wood: Int, tip: Int, tipFrac: Float) {
        path.reset(); path.moveTo(-hw, top); path.lineTo(hw, top); path.lineTo(0f, bottom); path.close()
        paint.color = wood; canvas.drawPath(path, paint)
        val ty = bottom - (bottom - top) * (1 - tipFrac) * 0.5f
        path.reset(); val k = (bottom - ty) / (bottom - top)
        path.moveTo(-hw * k, ty); path.lineTo(hw * k, ty); path.lineTo(0f, bottom); path.close()
        paint.color = tip; canvas.drawPath(path, paint)
    }

    private fun sparkle(canvas: Canvas, hw: Float, len: Float) {
        paint.color = 0xCCFFFFFF.toInt()
        var y = 34f; var i = 0
        while (y < len - 2) { canvas.drawCircle(((i * 37) % 7 - 3) / 3f * hw * 0.8f, y, 0.45f, paint); y += 3.1f; i++ }
    }

    fun mix(a: Int, b: Int, t: Float): Int {
        fun ch(s: Int) = (((a shr s) and 0xFF) * (1 - t) + ((b shr s) and 0xFF) * t).toInt().coerceIn(0, 255)
        return (0xFF shl 24) or (ch(16) shl 16) or (ch(8) shl 8) or ch(0)
    }
}
