package app.gumpaper.app.bag

import android.graphics.Canvas
import android.graphics.Paint
import android.graphics.Path
import android.graphics.RectF
import app.gumpaper.core.model.BrushStyle
import app.gumpaper.core.model.Finish
import app.gumpaper.core.model.ToolType

/**
 * Artwork for bag tools, drawn at roughly life size in millimetres (BAG-03) with soft lighting
 * from the upper left (WU-19). A tool stands upright: its top at y = 0, centred on x = 0.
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
    private val shade = Paint(Paint.ANTI_ALIAS_FLAG)
    private val edge = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.STROKE; strokeWidth = 0.3f; color = 0x38000000 }
    private val r = RectF()
    private val path = Path()
    private const val WHITE = 0xFFFFFFFF.toInt()
    private const val BLACK = 0xFF000000.toInt()

    /**
     * A round part lit from the upper left: darker at both edges, a soft highlight a third of the
     * way across. Drawn over [left]..[right] in x, [top]..[bottom] in y.
     */
    private fun cylinder(canvas: Canvas, left: Float, top: Float, right: Float, bottom: Float, c: Int, radius: Float = 1.5f, gloss: Float = 0.45f) {
        shade.shader = android.graphics.LinearGradient(left, 0f, right, 0f,
            intArrayOf(mix(c, BLACK, 0.28f), mix(c, WHITE, gloss * 0.6f), mix(c, WHITE, gloss), c, mix(c, BLACK, 0.12f), mix(c, BLACK, 0.32f)),
            floatArrayOf(0f, 0.2f, 0.32f, 0.55f, 0.82f, 1f), android.graphics.Shader.TileMode.CLAMP)
        r.set(left, top, right, bottom); canvas.drawRoundRect(r, radius, radius, shade); canvas.drawRoundRect(r, radius, radius, edge)
        shade.shader = null
    }

    /** Draws in millimetre units; the caller scales and places the canvas. */
    fun draw(canvas: Canvas, tool: ToolType, style: BrushStyle?) {
        val s = size(tool); val w = s.widthMm; val l = s.lengthMm; val hw = w / 2
        val ink = (style?.argb ?: 0xFF888888.toInt()) or BLACK
        when (tool) {
            ToolType.PEN -> {
                val glitter = style?.finish == Finish.GLITTER
                // A clear barrel with the ink-coloured refill showing through, grip, cap with clip, metal tip.
                cylinder(canvas, -hw, 0f, hw, l - 14, if (glitter) mix(ink, WHITE, 0.35f) else 0xFFF4F0E8.toInt(), 2f, 0.6f)
                paint.color = (ink and 0x00FFFFFF) or 0x66000000; r.set(-1.1f, 30f, 1.1f, l - 22); canvas.drawRoundRect(r, 1f, 1f, paint)
                cylinder(canvas, -hw - 0.3f, l - 34, hw + 0.3f, l - 15, mix(ink, 0xFF3A3A3A.toInt(), 0.55f), 1.5f, 0.25f)
                for (i in 0..5) { paint.color = 0x22000000; canvas.drawRect(-hw - 0.3f, l - 32 + i * 3f, hw + 0.3f, l - 31.2f + i * 3f, paint) }
                cylinder(canvas, -hw - 0.5f, 0f, hw + 0.5f, 30f, ink, 2.5f)
                cylinder(canvas, hw - 1.6f, 3f, hw + 1.2f, 27f, mix(ink, 0xFFDDDDDD.toInt(), 0.55f), 1f, 0.7f)
                cone(canvas, hw, l - 14, l, 0xFFCFCAC0.toInt(), ink, 0.25f)
                if (glitter) sparkle(canvas, hw, l - 34)
            }
            ToolType.PENCIL -> {
                // Hexagonal barrel as three faces, ferrule with ridges, eraser, sharpened wood and lead.
                val body = mix(ink, WHITE, 0.12f)
                val third = w / 3
                paint.color = mix(body, BLACK, 0.18f); canvas.drawRect(-hw, 11f, -hw + third, l - 16, paint)
                paint.color = mix(body, WHITE, 0.18f); canvas.drawRect(-hw + third, 11f, hw - third, l - 16, paint)
                paint.color = body; canvas.drawRect(hw - third, 11f, hw, l - 16, paint)
                r.set(-hw, 11f, hw, l - 16); canvas.drawRect(r, edge)
                cylinder(canvas, -hw, 0f, hw, 7.5f, 0xFFE9A9A2.toInt(), 1.2f, 0.3f)
                cylinder(canvas, -hw - 0.2f, 7f, hw + 0.2f, 12f, 0xFFBDB9B0.toInt(), 0.4f, 0.8f)
                paint.color = 0x33000000; for (y in listOf(8.3f, 9.6f, 10.9f)) canvas.drawRect(-hw - 0.2f, y, hw + 0.2f, y + 0.35f, paint)
                cone(canvas, hw, l - 16, l, 0xFFE6C99B.toInt(), mix(ink, 0xFF3A3A3A.toInt(), 0.5f), 0.3f)
                paint.color = 0x22603A10; for (i in -1..1) canvas.drawLine(i * hw * 0.5f, l - 16, i * hw * 0.15f, l - 8, paint)
            }
            ToolType.HIGHLIGHTER -> {
                // Chunky barrel with a printed band, cap in the ink colour, chisel tip.
                cylinder(canvas, -hw, 18f, hw, l - 10, 0xFFF6F2EA.toInt(), 3f, 0.5f)
                paint.color = (ink and 0x00FFFFFF) or 0x99000000.toInt(); r.set(-hw, 40f, hw, 58f); canvas.drawRect(r, paint)
                cylinder(canvas, -hw - 0.6f, 0f, hw + 0.6f, 24f, ink, 3f, 0.4f)
                cylinder(canvas, -hw * 0.7f, l - 12, hw * 0.7f, l - 7, mix(ink, BLACK, 0.2f), 1f, 0.3f)
                path.reset(); path.moveTo(-hw * 0.45f, l - 7); path.lineTo(hw * 0.45f, l - 7); path.lineTo(hw * 0.45f, l - 2.5f); path.lineTo(-hw * 0.45f, l); path.close()
                paint.color = mix(ink, WHITE, 0.15f); canvas.drawPath(path, paint)
            }
            ToolType.WAX -> {
                // A crayon in a paper wrapper with two stripes, its rounded tip worn a little.
                cylinder(canvas, -hw, 0f, hw, l - 8, ink, hw, 0.35f)
                cylinder(canvas, -hw - 0.2f, 14f, hw + 0.2f, l - 26, 0xFFF3ECDD.toInt(), 0.5f, 0.3f)
                paint.color = mix(ink, BLACK, 0.1f)
                canvas.drawRect(-hw - 0.2f, 18f, hw + 0.2f, 20f, paint); canvas.drawRect(-hw - 0.2f, l - 32, hw + 0.2f, l - 30, paint)
                path.reset(); path.moveTo(-hw, l - 9); path.quadTo(-hw * 0.6f, l - 1, 0f, l); path.quadTo(hw * 0.7f, l - 2, hw, l - 9); path.close()
                paint.color = mix(ink, WHITE, 0.08f); canvas.drawPath(path, paint)
            }
            ToolType.ERASER -> {
                // A white block in a blue card sleeve, one end worn round.
                paint.color = 0xFFF5F2EC.toInt(); r.set(-hw, 0f, hw, l); canvas.drawRoundRect(r, 4f, 4f, paint); canvas.drawRoundRect(r, 4f, 4f, edge)
                paint.color = 0x14000000; r.set(hw - 3f, 2f, hw, l - 2f); canvas.drawRoundRect(r, 2f, 2f, paint)
                paint.color = 0xFF4F7CC4.toInt(); r.set(-hw - 0.3f, l * 0.3f, hw + 0.3f, l * 0.78f); canvas.drawRect(r, paint)
                paint.color = 0x40FFFFFF; canvas.drawRect(-hw - 0.3f, l * 0.3f, -hw + 3f, l * 0.78f, paint)
                paint.color = 0xCCFFFFFF.toInt(); r.set(-hw * 0.6f, l * 0.46f, hw * 0.6f, l * 0.62f); canvas.drawRoundRect(r, 1.5f, 1.5f, paint)
            }
            else -> cylinder(canvas, -hw, 0f, hw, l, ink, 2f)
        }
    }

    private fun cone(canvas: Canvas, hw: Float, top: Float, bottom: Float, wood: Int, tip: Int, tipFrac: Float) {
        path.reset(); path.moveTo(-hw, top); path.lineTo(hw, top); path.lineTo(0f, bottom); path.close()
        shade.shader = android.graphics.LinearGradient(-hw, 0f, hw, 0f, intArrayOf(mix(wood, BLACK, 0.2f), mix(wood, WHITE, 0.25f), mix(wood, BLACK, 0.15f)), null, android.graphics.Shader.TileMode.CLAMP)
        canvas.drawPath(path, shade); shade.shader = null
        val ty = bottom - (bottom - top) * tipFrac
        path.reset(); val k = (bottom - ty) / (bottom - top)
        path.moveTo(-hw * k, ty); path.lineTo(hw * k, ty); path.lineTo(0f, bottom); path.close()
        paint.color = tip; canvas.drawPath(path, paint)
    }

    private fun sparkle(canvas: Canvas, hw: Float, len: Float) {
        var y = 33f; var i = 0
        while (y < len - 2) {
            paint.color = if (i % 3 == 0) 0xEEFFFFFF.toInt() else 0x99FFF6D8.toInt()
            canvas.drawCircle(((i * 37) % 7 - 3) / 3f * hw * 0.75f, y, if (i % 4 == 0) 0.6f else 0.38f, paint); y += 2.3f; i++
        }
    }

    fun mix(a: Int, b: Int, t: Float): Int {
        fun ch(s: Int) = (((a shr s) and 0xFF) * (1 - t) + ((b shr s) and 0xFF) * t).toInt().coerceIn(0, 255)
        return (0xFF shl 24) or (ch(16) shl 16) or (ch(8) shl 8) or ch(0)
    }
}
