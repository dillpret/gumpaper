package app.gumpaper.app.surface

import android.graphics.Bitmap
import android.graphics.BlurMaskFilter
import android.graphics.Canvas
import android.graphics.LinearGradient
import android.graphics.Paint
import android.graphics.Path
import android.graphics.RectF
import android.graphics.Shader
import android.graphics.Typeface
import app.gumpaper.app.bag.ToolArt
import app.gumpaper.app.pictures.SheetArt
import app.gumpaper.core.MmRect
import app.gumpaper.core.model.Finish
import app.gumpaper.core.model.ObjectLook
import app.gumpaper.core.model.RulerMaterial
import app.gumpaper.core.model.RulerStyle
import app.gumpaper.ink.Flecks
import app.gumpaper.ink.Shine
import app.gumpaper.ink.ShineArt
import java.util.Random
import kotlin.math.sin

/**
 * How a ruler looks (RULER-05), lying level with its drawing edge along y = 0 and its left end at
 * x = 0, in millimetres. For software canvases only: draw it into a bitmap once and place that.
 */
object RulerArt {
    const val W = RulerStyle.WIDTH_MM
    private const val BLACK = 0xFF000000.toInt()
    private const val WHITE = 0xFFFFFFFF.toInt()

    /** The whole ruler from end to end, blank ends and all. */
    fun lengthMm(style: RulerStyle) = style.lengthMm + 2 * RulerStyle.END_MM

    /** The ruler as a picture at [k] pixels a millimetre. */
    fun picture(style: RulerStyle, k: Float): Bitmap {
        val l = lengthMm(style)
        return Bitmap.createBitmap((l * k).toInt().coerceAtLeast(1), (W * k).toInt().coerceAtLeast(1), Bitmap.Config.ARGB_8888).also { b ->
            val c = Canvas(b); c.scale(k, k); draw(c, style, l, k)
        }
    }

    /** The soft shadow of a ruler, [SHADOW_MM] wider all round, at [k] pixels a millimetre. */
    fun shadow(style: RulerStyle, k: Float): Bitmap {
        val l = lengthMm(style)
        return Bitmap.createBitmap(((l + 2 * SHADOW_MM) * k).toInt().coerceAtLeast(1), ((W + 2 * SHADOW_MM) * k).toInt().coerceAtLeast(1), Bitmap.Config.ALPHA_8).also { b ->
            val c = Canvas(b); c.scale(k, k)
            c.translate(SHADOW_MM, SHADOW_MM)
            val shape = Path().apply { addRoundRect(RectF(0f, 0f, l, W), 1.5f, 1.5f, Path.Direction.CW) }
            hole(style, l)?.let { shape.op(it, Path.Op.DIFFERENCE) }
            // Light passes through clear plastic: its shadow lies round its edges, and hardly under the print it lies on.
            if (style.material == RulerMaterial.ACRYLIC) shape.op(Path().apply { addRoundRect(RectF(1.4f, 1.4f, l - 1.4f, W - 1.4f), 1f, 1f, Path.Direction.CW) }, Path.Op.DIFFERENCE)
            c.drawPath(shape, Paint(Paint.ANTI_ALIAS_FLAG).apply { color = BLACK; maskFilter = BlurMaskFilter(SHADOW_MM * 0.4f, BlurMaskFilter.Blur.NORMAL) })
        }
    }
    /** The hole it hangs by; printed card has none. */
    private fun hole(style: RulerStyle, l: Float) = if (style.material == RulerMaterial.PATTERN) null else Path().apply { addCircle(l - 5.2f, W - 6.2f, HOLE_MM, Path.Direction.CW) }
    const val SHADOW_MM = 3f

    /** A ruler [l] millimetres from end to end, on a canvas in millimetres at [k] pixels each. */
    fun draw(c: Canvas, style: RulerStyle, l: Float, k: Float) {
        val body = RectF(0f, 0f, l, W); val base = style.argb or BLACK
        val rad = if (style.material == RulerMaterial.WOOD) 0.8f else 1.6f
        // The drawing edge is a true line: only the corners at its ends are eased.
        val shape = Path().apply { addRoundRect(body, floatArrayOf(rad * 0.6f, rad * 0.6f, rad * 0.6f, rad * 0.6f, rad, rad, rad, rad), Path.Direction.CW) }
        val hole = hole(style, l)
        hole?.let { shape.op(it, Path.Op.DIFFERENCE) }
        val p = Paint(Paint.ANTI_ALIAS_FLAG)
        when (style.material) {
            RulerMaterial.WOOD -> wood(c, shape, l, base, p)
            RulerMaterial.ACRYLIC -> acrylic(c, shape, l, base, p)
            RulerMaterial.BRASS -> brass(c, shape, l, base, p)
            RulerMaterial.PATTERN -> printed(c, shape, l, base, style, p, k)
        }
        if (style.finish != Finish.MATTE) {
            c.save(); c.clipPath(shape)
            if (style.finish == Finish.GLOSSY) SheetArt.gloss(c, MmRect(0.0, 0.0, l.toDouble(), W.toDouble())) else Flecks.surface(c, finished(style, l), style.finish, k.toDouble())
            c.restore()
        }
        if (style.ticks) ticks(c, style, l, base)
        // Where it turns down at its sides: light along the drawing edge, shade along the far one.
        p.shader = null; p.style = Paint.Style.STROKE
        c.save(); c.clipPath(shape)
        p.strokeWidth = 0.5f; p.color = if (style.material == RulerMaterial.ACRYLIC) 0xB0FFFFFF.toInt() else 0x66FFFFFF; c.drawLine(0f, 0.2f, l, 0.2f, p)
        p.strokeWidth = 0.7f; p.color = 0x40000000; c.drawLine(0f, W - 0.2f, l, W - 0.2f, p)
        c.restore()
        p.strokeWidth = 0.22f; p.color = 0x55000000; c.drawPath(shape, p)
        // The hole's far wall catches the light.
        hole?.let { p.strokeWidth = 0.35f; p.color = 0x66000000; c.drawCircle(l - 5.2f, W - 6.2f, HOLE_MM, p); p.color = 0x66FFFFFF; c.drawArc(l - 5.2f - HOLE_MM, W - 6.2f - HOLE_MM, l - 5.2f + HOLE_MM, W - 6.2f + HOLE_MM, 20f, 120f, false, p) }
    }

    /** Where its finish lies: glitter keeps off the marks, so they stay easy to read. */
    private fun finished(style: RulerStyle, l: Float) = RectF(0f, if (style.finish == Finish.GLITTER && style.ticks) BAND_MM else 0f, l, W)

    /** How the ruler catches the light, for its [picture] at [k] pixels a millimetre; null when it is matte. */
    fun shine(style: RulerStyle, k: Float, art: ShineArt): Shine? {
        if (style.finish == Finish.MATTE) return null
        val l = lengthMm(style); val all = MmRect(0.0, 0.0, l.toDouble(), W.toDouble())
        return art.within(all, all, k.toDouble()) { c, _, _ ->
            val shape = Path().apply { addRect(finished(style, l), Path.Direction.CW) }
            hole(style, l)?.let { shape.op(it, Path.Op.DIFFERENCE) }
            art.surface(c, shape, style.finish)
        }
    }

    private fun wood(c: Canvas, shape: Path, l: Float, base: Int, p: Paint) {
        p.shader = LinearGradient(0f, 0f, 0f, W, intArrayOf(ToolArt.mix(base, WHITE, 0.2f), base, ToolArt.mix(base, BLACK, 0.1f)), floatArrayOf(0f, 0.35f, 1f), Shader.TileMode.CLAMP)
        c.drawPath(shape, p); p.shader = null
        c.save(); c.clipPath(shape)
        // Long grain, a little wavy, never crossing itself.
        val rnd = Random(19); p.style = Paint.Style.STROKE
        var y = 0.6f
        while (y < W) {
            val a = 0.15f + rnd.nextFloat() * 0.35f; val f = 0.012f + rnd.nextFloat() * 0.01f; val at = rnd.nextFloat() * 6f
            val g = Path().apply { moveTo(-1f, y + a * sin(at)); var x = 4f; while (x < l + 6f) { lineTo(x, y + a * sin(at + x * f * 6.28f)); x += 5f } }
            p.strokeWidth = 0.12f + rnd.nextFloat() * 0.3f
            p.color = (ToolArt.mix(base, 0xFF5A3413.toInt(), 0.75f) and 0xFFFFFF) or ((22 + rnd.nextInt(48)) shl 24)
            c.drawPath(g, p); y += 0.45f + rnd.nextFloat() * 0.95f
        }
        p.style = Paint.Style.FILL
        // The strip of brass let into the drawing edge, as good wooden rulers have.
        p.shader = LinearGradient(0f, 0f, 0f, 0.9f, 0xFFF0D58A.toInt(), 0xFFA87F33.toInt(), Shader.TileMode.CLAMP)
        c.drawRect(0f, 0f, l, 0.9f, p); p.shader = null
        c.restore()
    }

    private fun acrylic(c: Canvas, shape: Path, l: Float, base: Int, p: Paint) {
        // Clear all through, with just enough of its colour to be seen on white paper and on black.
        p.color = (base and 0xFFFFFF) or (0x44 shl 24); c.drawPath(shape, p)
        c.save(); c.clipPath(shape)
        // Its edges gather its colour, as cut plastic does.
        val deep = ToolArt.mix(base, BLACK, 0.28f) and 0xFFFFFF
        p.shader = LinearGradient(0f, 0f, 0f, W, intArrayOf(deep or (0x70 shl 24), deep, deep, deep or (0x90 shl 24)), floatArrayOf(0f, 0.07f, 0.9f, 1f), Shader.TileMode.CLAMP)
        c.drawRect(0f, 0f, l, W, p)
        for ((from, to) in listOf(0f to 2.2f, l to l - 2.2f)) {
            p.shader = LinearGradient(from, 0f, to, 0f, deep or (0x70 shl 24), deep, Shader.TileMode.CLAMP)
            c.drawRect(minOf(from, to), 0f, maxOf(from, to), W, p)
        }
        // A window's light lying across it.
        p.shader = null; p.color = 0x24FFFFFF
        for ((x, w) in listOf(l * 0.16f to 16f, l * 0.16f + 20f to 4f, l * 0.68f to 11f)) c.drawPath(Path().apply { moveTo(x + 12f, 0f); lineTo(x + 12f + w, 0f); lineTo(x + w, W); lineTo(x, W); close() }, p)
        c.restore()
    }

    private fun brass(c: Canvas, shape: Path, l: Float, base: Int, p: Paint) {
        p.shader = LinearGradient(0f, 0f, 0f, W, intArrayOf(ToolArt.mix(base, WHITE, 0.42f), base, ToolArt.mix(base, WHITE, 0.16f), ToolArt.mix(base, BLACK, 0.16f)), floatArrayOf(0f, 0.3f, 0.6f, 1f), Shader.TileMode.CLAMP)
        c.drawPath(shape, p); p.shader = null
        c.save(); c.clipPath(shape)
        // Brushed along its length, and a little worn where it is held.
        val rnd = Random(5); p.strokeWidth = 0.1f
        repeat((l * 1.6f).toInt()) {
            val x = rnd.nextFloat() * l; val y = rnd.nextFloat() * W
            p.color = if (it % 2 == 0) 0x20FFFFFF else 0x163A2404; c.drawLine(x, y, x + 6f + rnd.nextFloat() * 26f, y, p)
        }
        c.restore()
    }

    private fun printed(c: Canvas, shape: Path, l: Float, base: Int, style: RulerStyle, p: Paint, k: Float) {
        p.color = base; c.drawPath(shape, p)
        c.save(); c.clipPath(shape)
        val r = MmRect(0.0, 0.0, l.toDouble(), W.toDouble())
        SheetArt.draw(c, ObjectLook(paperArgb = base, pattern = style.pattern, patternArgb = style.patternArgb, patternMm = PATTERN_MM), r, r, k.toDouble()) { _, _ -> null }
        // The marks stand on a plain band, so the print never muddles them.
        if (style.ticks) { p.color = base; c.drawRect(0f, 0f, l, BAND_MM, p); p.color = ToolArt.mix(base, style.patternArgb or BLACK, 0.7f); c.drawRect(0f, BAND_MM, l, BAND_MM + 0.35f, p) }
        // Laminated: a faint sheen along the top.
        p.shader = LinearGradient(0f, 0f, 0f, W, intArrayOf(0x3CFFFFFF, 0x00FFFFFF, 0x12000000), floatArrayOf(0f, 0.4f, 1f), Shader.TileMode.CLAMP)
        c.drawRect(0f, 0f, l, W, p); p.shader = null
        c.restore()
    }

    /** Millimetres along the drawing edge, longer at every fifth and tenth, with the centimetres numbered. */
    private fun ticks(c: Canvas, style: RulerStyle, l: Float, base: Int) {
        val dark = ToolArt.luma(base) < 0.35f && style.material != RulerMaterial.ACRYLIC
        val ink = if (dark) ToolArt.mix(base, WHITE, 0.85f) else when (style.material) {
            RulerMaterial.WOOD -> 0xFF3A2413.toInt(); RulerMaterial.BRASS -> 0xFF3B2A0C.toInt()
            RulerMaterial.ACRYLIC -> 0xFF24333B.toInt(); RulerMaterial.PATTERN -> 0xFF3A3436.toInt()
        }
        val p = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = ink }
        val t = Paint(Paint.ANTI_ALIAS_FLAG).apply { textSize = 34f; textAlign = Paint.Align.CENTER; typeface = Typeface.create(Typeface.SANS_SERIF, Typeface.NORMAL) }
        // On clear plastic the marks have a pale rim, so they show over dark paper too.
        val rim = if (style.material == RulerMaterial.ACRYLIC) Paint(Paint.ANTI_ALIAS_FLAG).apply { color = 0x99FFFFFF.toInt() } else null
        val n = (l - 2 * RulerStyle.END_MM + 0.01f).toInt()
        for (under in listOfNotNull(rim, p)) for (i in 0..n) {
            val x = RulerStyle.END_MM + i; val long = if (i % 10 == 0) 5f else if (i % 5 == 0) 3.8f else 2.5f
            val w = (if (i % 5 == 0) 0.2f else 0.15f) + if (under === rim) 0.24f else 0f
            c.drawRect(x - w / 2, 0f, x + w / 2, long + if (under === rim) 0.12f else 0f, under)
        }
        for (i in 0..n step 10) {
            c.save(); c.translate(RulerStyle.END_MM + i, 8.9f); c.scale(0.1f, 0.1f)
            if (rim != null) { t.style = Paint.Style.STROKE; t.strokeWidth = 4f; t.color = rim.color; c.drawText("${i / 10}", 0f, 0f, t); t.style = Paint.Style.FILL }
            t.color = ink; c.drawText("${i / 10}", 0f, 0f, t); c.restore()
        }
    }

    private const val HOLE_MM = 2.1f
    private const val BAND_MM = 10.4f
    private const val PATTERN_MM = 7.0
}
