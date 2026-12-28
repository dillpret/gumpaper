package app.gumpaper.app.bag

import android.graphics.Bitmap
import android.graphics.BlurMaskFilter
import android.graphics.Canvas
import android.graphics.LinearGradient
import android.graphics.Paint
import android.graphics.Path
import android.graphics.RectF
import android.graphics.Shader
import app.gumpaper.app.pictures.SheetArt
import app.gumpaper.app.ui.Shade
import app.gumpaper.core.MmRect
import app.gumpaper.core.model.EraserKind
import app.gumpaper.core.model.EraserStyle
import app.gumpaper.core.model.ObjectLook
import app.gumpaper.core.model.SheetPattern
import app.gumpaper.core.model.ToolType

/**
 * How the eraser looks (TOOL-01, Section 9.2), standing up in millimetres as every bag tool does:
 * its top at y = 0, centred on x = 0, its worn end down. For software canvases only.
 */
object EraserArt {
    private val W = ToolSize.of(ToolType.ERASER).widthMm
    private val L = ToolSize.of(ToolType.ERASER).lengthMm
    private const val BLACK = 0xFF000000.toInt()
    private const val WHITE = 0xFFFFFFFF.toInt()
    /** Room round a [picture] for its shadow. */
    const val PAD_MM = 4f

    /** The eraser with its soft shadow, at [k] pixels a millimetre, [PAD_MM] of room all round. */
    fun picture(style: EraserStyle, k: Float): Bitmap {
        val b = Bitmap.createBitmap(((W + 2 * PAD_MM) * k).toInt().coerceAtLeast(1), ((L + 2 * PAD_MM) * k).toInt().coerceAtLeast(1), Bitmap.Config.ARGB_8888)
        val c = Canvas(b); c.scale(k, k); c.translate(W / 2 + PAD_MM, PAD_MM)
        c.save(); c.translate(0.9f, 1.4f)
        c.drawPath(outline(style.kind), Paint(Paint.ANTI_ALIAS_FLAG).apply { color = 0x55000000; maskFilter = BlurMaskFilter(1.3f, BlurMaskFilter.Blur.NORMAL) })
        c.restore(); draw(c, style, k)
        return b
    }

    private fun outline(kind: EraserKind): Path = when (kind) {
        // Rubbed down at one corner of its end.
        EraserKind.SLEEVE -> worn(W / 2, 4.2f)
        EraserKind.BLOCK -> block()
        EraserKind.PENCIL_TOP -> cap()
    }

    /** Draws it at [k] pixels a millimetre. */
    fun draw(c: Canvas, style: EraserStyle, k: Float) {
        val rubber = style.argb or BLACK
        when (style.kind) {
            EraserKind.SLEEVE -> sleeved(c, style, rubber, k)
            EraserKind.BLOCK -> bare(c, rubber)
            EraserKind.PENCIL_TOP -> pencilTop(c, rubber)
        }
    }

    private fun worn(hw: Float, r: Float) = Path().apply {
        moveTo(-hw + r, 0f); lineTo(hw - r, 0f); quadTo(hw, 0f, hw, r); lineTo(hw, L - 9f)
        cubicTo(hw, L - 3.4f, hw - 3f, L - 1.4f, hw - 8f, L - 0.6f); lineTo(-hw + 5.5f, L); quadTo(-hw, L, -hw, L - 5f)
        lineTo(-hw, r); quadTo(-hw, 0f, -hw + r, 0f); close()
    }

    /** The rubber itself: lit from the upper left, chalky, a little darker round its edge. */
    private fun rubber(c: Canvas, shape: Path, hw: Float, argb: Int) {
        val p = Paint(Paint.ANTI_ALIAS_FLAG)
        p.shader = LinearGradient(-hw, 0f, hw, 0f, intArrayOf(Shade.mix(argb, WHITE, 0.24f), argb, Shade.mix(argb, BLACK, 0.1f)), floatArrayOf(0f, 0.5f, 1f), Shader.TileMode.CLAMP)
        c.drawPath(shape, p); p.shader = null
        p.style = Paint.Style.STROKE
        c.save(); c.clipPath(shape)
        p.color = 0x34000000; p.strokeWidth = 2f; p.maskFilter = BlurMaskFilter(1.1f, BlurMaskFilter.Blur.NORMAL); c.drawPath(shape, p); p.maskFilter = null
        c.restore()
        p.color = 0x38000000; p.strokeWidth = 0.2f; c.drawPath(shape, p)
    }

    /** Graphite rubbed into the end that is used. */
    private fun smudge(c: Canvas, shape: Path, hw: Float, argb: Int) {
        val p = Paint(Paint.ANTI_ALIAS_FLAG)
        val grey = if (Shade.luma(argb) > 0.4f) 0x404048 else 0xE8E4DA
        p.shader = LinearGradient(0f, L - 5.5f, 0f, L, grey, grey or (0x3A shl 24), Shader.TileMode.CLAMP)
        c.save(); c.clipPath(shape); c.drawRect(-hw, L - 5.5f, hw, L, p); c.restore()
    }

    private fun sleeved(c: Canvas, st: EraserStyle, argb: Int, k: Float) {
        val hw = W / 2; val body = worn(hw - 0.3f, 4.2f)
        rubber(c, body, hw, argb); smudge(c, body, hw, argb)
        // The card sleeve, open at both ends, with its shadow on the rubber below it.
        val card = st.sleeveArgb or BLACK; val t = 9f; val b = 35f
        val p = Paint(Paint.ANTI_ALIAS_FLAG)
        c.save(); c.clipPath(body)
        p.shader = LinearGradient(0f, b, 0f, b + 2.4f, 0x40000000, 0, Shader.TileMode.CLAMP); c.drawRect(-hw, b, hw, b + 2.4f, p)
        p.shader = null; c.restore()
        val r = RectF(-hw, t, hw, b)
        p.color = card; c.drawRect(r, p)
        if (st.pattern != SheetPattern.PLAIN) {
            c.save(); c.clipRect(r); c.translate(-hw, t)
            val all = MmRect(0.0, 0.0, W.toDouble(), (b - t).toDouble())
            SheetArt.draw(c, ObjectLook(paperArgb = card, pattern = st.pattern, patternArgb = st.patternArgb, patternMm = PATTERN_MM), all, all, k.toDouble()) { _, _ -> null }
            c.restore()
        } else {
            // A plain sleeve has the two bands of the classic ones, and a blank label between them.
            p.color = Shade.mix(card, if (Shade.luma(card) > 0.45f) BLACK else WHITE, 0.24f)
            c.drawRect(-hw, t + 2.4f, hw, t + 4.4f, p); c.drawRect(-hw, b - 4.4f, hw, b - 2.4f, p)
            p.color = 0xD8FFFFFF.toInt(); c.drawRoundRect(RectF(-hw * 0.62f, t + 8f, hw * 0.62f, b - 8f), 1.4f, 1.4f, p)
        }
        // Folded round the block: light along its left fold, shade along the right one.
        p.shader = LinearGradient(-hw, 0f, hw, 0f, intArrayOf(0x4CFFFFFF, 0x10FFFFFF, 0, 0x2E000000), floatArrayOf(0f, 0.14f, 0.7f, 1f), Shader.TileMode.CLAMP)
        c.drawRect(r, p); p.shader = null
        p.color = 0x55FFFFFF; c.drawRect(-hw, t, hw, t + 0.3f, p)
        p.style = Paint.Style.STROKE; p.strokeWidth = 0.2f; p.color = 0x40000000; c.drawRect(r, p)
    }

    private const val SLANT = 7f

    /** A block whose two ends slant the same way, its corners worn round. */
    private fun block(): Path {
        val hw = W / 2 - 0.5f; val r = 2.6f
        // Round the corners by walking the four sides and turning at each through its corner.
        val pts = listOf(-hw to SLANT, hw to 0f, hw to L - SLANT, -hw to L)
        fun along(a: Pair<Float, Float>, b: Pair<Float, Float>): Pair<Float, Float> {
            val d = kotlin.math.hypot(b.first - a.first, b.second - a.second)
            return a.first + (b.first - a.first) * r / d to a.second + (b.second - a.second) * r / d
        }
        return Path().apply {
            for (i in pts.indices) {
                val at = pts[i]; val from = along(at, pts[(i + 3) % 4]); val to = along(at, pts[(i + 1) % 4])
                if (i == 0) moveTo(from.first, from.second) else lineTo(from.first, from.second)
                quadTo(at.first, at.second, to.first, to.second)
            }
            close()
        }
    }

    private fun bare(c: Canvas, argb: Int) {
        val shape = block(); val hw = W / 2 - 0.5f
        rubber(c, shape, hw, argb); smudge(c, shape, hw, argb)
        val p = Paint(Paint.ANTI_ALIAS_FLAG)
        // The top slants towards the light, and the bottom away from it.
        c.save(); c.clipPath(shape)
        fun slope(y: Float, h: Float, tint: Int) { p.color = tint; c.drawPath(Path().apply { moveTo(-hw, y + SLANT); lineTo(hw, y); lineTo(hw, y + h); lineTo(-hw, y + SLANT + h); close() }, p) }
        slope(0f, 5f, 0x38FFFFFF); slope(L - SLANT - 6.5f, 8f, 0x12000000)
        c.restore()
        // An oval pressed into it.
        p.style = Paint.Style.STROKE; p.strokeWidth = 0.35f; val o = RectF(-hw * 0.6f, 17f, hw * 0.6f, 29f)
        p.color = 0x4A000000; c.drawOval(o, p); o.offset(0.25f, 0.3f); p.color = 0x55FFFFFF; c.drawOval(o, p)
    }

    /** A collar that slips over a pencil, and a wedge below it. */
    private fun cap() = Path().apply {
        val a = 7.4f; val hw = 9f
        moveTo(-a + 1.5f, 0f); lineTo(a - 1.5f, 0f); quadTo(a, 0f, a, 1.5f); lineTo(a, 15f)
        cubicTo(a, 17.5f, hw, 18f, hw, 21f)
        cubicTo(hw, 31f, 5.4f, 38f, 4f, L - 2.4f); quadTo(3.4f, L, 1f, L); lineTo(-1f, L); quadTo(-3.4f, L, -4f, L - 2.4f)
        cubicTo(-5.4f, 38f, -hw, 31f, -hw, 21f); cubicTo(-hw, 18f, -a, 17.5f, -a, 15f); lineTo(-a, 1.5f); quadTo(-a, 0f, -a + 1.5f, 0f); close()
    }

    private fun pencilTop(c: Canvas, argb: Int) {
        val shape = cap(); val hw = 9f
        rubber(c, shape, hw, argb); smudge(c, shape, hw, argb)
        val p = Paint(Paint.ANTI_ALIAS_FLAG)
        c.save(); c.clipPath(shape)
        // Rings to grip on the collar, and the flat of the wedge catching the light.
        for (i in 0..3) { val y = 3.4f + i * 3.2f; p.color = 0x30000000; c.drawRect(-hw, y, hw, y + 0.5f, p); p.color = 0x50FFFFFF; c.drawRect(-hw, y + 0.5f, hw, y + 1f, p) }
        p.color = 0x26000000; c.drawRect(-hw, 16.6f, hw, 17.2f, p)
        p.shader = LinearGradient(-5f, 0f, 5f, 0f, 0x48FFFFFF, 0x08FFFFFF, Shader.TileMode.CLAMP)
        c.drawPath(Path().apply { moveTo(-5.6f, 21.5f); lineTo(5.6f, 21.5f); lineTo(2.4f, L); lineTo(-2.4f, L); close() }, p)
        c.restore()
    }

    private const val PATTERN_MM = 6.0
}
