package app.gumpaper.app.pictures

import android.graphics.Canvas
import android.graphics.DashPathEffect
import android.graphics.LinearGradient
import android.graphics.Paint
import android.graphics.Path
import android.graphics.RectF
import android.graphics.Shader
import android.graphics.Typeface
import app.gumpaper.core.MmSize
import app.gumpaper.core.model.StickerCuts
import java.util.Random

/**
 * What is printed on the drawn stickers (SCRAP-02): old ephemera and a few cheerful shapes, in the
 * sticker's own colour. Drawn in millimetres on a canvas already cut to the sticker.
 */
object StickerArt {
    fun draw(c: Canvas, art: String, size: MmSize, argb: Int) {
        val w = size.width.toFloat(); val h = size.height.toFloat()
        val p = Paint(Paint.ANTI_ALIAS_FLAG); val base = argb or OPAQUE
        val ink = if (SheetArt.luma(base) < 0.45f) SheetArt.blend(base, 0xFFFFFFFF.toInt(), 0.72f) else SheetArt.blend(base, 0xFF2A1A12.toInt(), 0.72f)
        p.color = base; c.drawRect(-20f, -20f, w + 20f, h + 20f, p)
        when (art) {
            StickerCuts.TICKET -> ticket(c, w, h, base, ink, p)
            StickerCuts.TAG -> tag(c, w, h, base, p)
            StickerCuts.CORNER -> corner(c, w, h, base, p)
            StickerCuts.STAMP -> stamp(c, w, h, base, p)
            StickerCuts.HEART -> { shine(c, w, h, base, p); p.color = 0x59FFFFFF; c.save(); c.rotate(-38f, w * 0.27f, h * 0.26f); c.drawOval(w * 0.17f, h * 0.2f, w * 0.37f, h * 0.31f, p); c.restore() }
            StickerCuts.STAR -> { shine(c, w, h, base, p); face(c, w / 2, h * 0.53f, w * 0.1f, ink, p) }
            StickerCuts.FLOWER -> flower(c, w, h, base, p)
            StickerCuts.LEAF -> leaf(c, w, h, base, p)
        }
    }

    private fun shine(c: Canvas, w: Float, h: Float, base: Int, p: Paint) {
        p.shader = LinearGradient(0f, 0f, w * 0.6f, h, SheetArt.blend(base, 0xFFFFFFFF.toInt(), 0.2f), SheetArt.blend(base, OPAQUE, 0.1f), Shader.TileMode.CLAMP)
        c.drawRect(0f, 0f, w, h, p); p.shader = null
    }

    /** Two eyes, a smile and pink cheeks. */
    private fun face(c: Canvas, x: Float, y: Float, r: Float, ink: Int, p: Paint) {
        p.color = ink; c.drawCircle(x - r, y, r * 0.2f, p); c.drawCircle(x + r, y, r * 0.2f, p)
        p.style = Paint.Style.STROKE; p.strokeWidth = r * 0.2f; p.strokeCap = Paint.Cap.ROUND
        c.drawArc(RectF(x - r * 0.45f, y - r * 0.2f, x + r * 0.45f, y + r * 0.6f), 20f, 140f, false, p)
        p.style = Paint.Style.FILL; p.color = 0x66F07A7A; c.drawCircle(x - r * 1.45f, y + r * 0.5f, r * 0.34f, p); c.drawCircle(x + r * 1.45f, y + r * 0.5f, r * 0.34f, p)
    }

    private fun words(p: Paint, mm: Float, face: Typeface = Typeface.create(Typeface.SERIF, Typeface.BOLD)) { p.typeface = face; p.textSize = mm * 10; p.textAlign = Paint.Align.CENTER; p.letterSpacing = 0.12f }

    /** Text set at ten times its size and scaled down: small sizes in millimetres lose their hinting. */
    private fun text(c: Canvas, s: String, x: Float, y: Float, p: Paint) { c.save(); c.translate(x, y); c.scale(0.1f, 0.1f); c.drawText(s, 0f, 0f, p); c.restore() }

    private fun ticket(c: Canvas, w: Float, h: Float, base: Int, ink: Int, p: Paint) {
        val x = w * 0.72f
        p.color = SheetArt.blend(base, 0xFFFFFFFF.toInt(), 0.18f); c.drawRect(0f, 0f, w, h, p)
        p.color = ink; p.style = Paint.Style.STROKE; p.strokeWidth = 0.45f
        c.drawRoundRect(4.6f, 2.2f, x - 1.8f, h - 2.2f, 1.2f, 1.2f, p); p.strokeWidth = 0.2f; c.drawRoundRect(5.5f, 3.1f, x - 2.7f, h - 3.1f, 0.8f, 0.8f, p)
        p.strokeWidth = 0.35f; p.pathEffect = DashPathEffect(floatArrayOf(0.9f, 0.8f), 0f); c.drawLine(x, 1.6f, x, h - 1.6f, p); p.pathEffect = null
        p.style = Paint.Style.FILL
        val mid = (4.6f + x - 1.8f) / 2
        words(p, 5.2f); text(c, "ADMIT", mid, h * 0.44f, p); text(c, "ONE", mid, h * 0.7f, p)
        words(p, 1.9f); text(c, "GOOD FOR THIS DAY ONLY", mid, h * 0.82f, p.apply { textSize = 12.5f; letterSpacing = 0.06f })
        // The number runs up the stub.
        c.save(); c.translate(w * 0.855f, h / 2); c.rotate(-90f); words(p, 3.6f, Typeface.MONOSPACE); p.color = 0xFFB23A2E.toInt(); text(c, "041772", 0f, 1.2f, p); c.restore()
    }

    private fun tag(c: Canvas, w: Float, h: Float, base: Int, p: Paint) {
        fibres(c, w, h, base, p)
        // The reinforcing ring round the hole, and a line to write on.
        p.color = SheetArt.blend(base, 0xFFFFFFFF.toInt(), 0.55f); c.drawCircle(w / 2, 7.2f, 4.1f, p)
        p.style = Paint.Style.STROKE; p.strokeWidth = 0.22f; p.color = SheetArt.blend(base, OPAQUE, 0.3f); c.drawCircle(w / 2, 7.2f, 4.1f, p)
        p.strokeWidth = 0.25f; p.color = SheetArt.blend(base, OPAQUE, 0.35f)
        var y = h * 0.42f; while (y < h - 6) { c.drawLine(3.6f, y, w - 3.6f, y, p); y += 7.5f }
        p.style = Paint.Style.FILL
    }

    private fun fibres(c: Canvas, w: Float, h: Float, base: Int, p: Paint) {
        val rnd = Random(11)
        p.strokeWidth = 0.14f
        repeat((w * h / 7).toInt()) { i ->
            p.color = SheetArt.blend(base, if (i % 3 == 0) 0xFFFFFFFF.toInt() else 0xFF4A2E18.toInt(), 0.3f) and 0xFFFFFF or 0x70000000
            val x = rnd.nextFloat() * w; val y = rnd.nextFloat() * h; val a = rnd.nextFloat() * 6.28
            c.drawLine(x, y, x + (Math.cos(a) * 0.8).toFloat(), y + (Math.sin(a) * 0.8).toFloat(), p)
        }
    }

    private fun corner(c: Canvas, w: Float, h: Float, base: Int, p: Paint) {
        // Folded card: a lighter fold along the two outer sides, the slit's shade on the long one.
        p.color = SheetArt.blend(base, 0xFFFFFFFF.toInt(), 0.16f)
        c.drawPath(Path().apply { moveTo(0f, 0f); lineTo(w, 0f); lineTo(w - 1.4f, 1.4f); lineTo(1.4f, 1.4f); lineTo(1.4f, h - 1.4f); lineTo(0f, h); close() }, p)
        p.style = Paint.Style.STROKE; p.strokeWidth = 0.5f; p.color = SheetArt.blend(base, OPAQUE, 0.4f); c.drawLine(w - 1f, 1f, 1f, h - 1f, p)
        p.strokeWidth = 0.3f; p.color = SheetArt.blend(base, if (SheetArt.luma(base) < 0.4f) 0xFFE8D9A8.toInt() else OPAQUE, 0.45f)
        c.drawLine(w - 5.4f, 2.8f, 2.8f, h - 5.4f, p)
        p.style = Paint.Style.FILL
    }

    private fun stamp(c: Canvas, w: Float, h: Float, base: Int, p: Paint) {
        p.color = 0xFFFBF7EC.toInt(); c.drawRect(0f, 0f, w, h, p)
        val l = 2.7f; val t = 2.7f; val r = w - 2.7f; val b = h - 2.7f
        c.save(); c.clipRect(l, t, r, b)
        p.shader = LinearGradient(0f, t, 0f, b, SheetArt.blend(base, 0xFFFFFFFF.toInt(), 0.7f), SheetArt.blend(base, 0xFFFFFFFF.toInt(), 0.3f), Shader.TileMode.CLAMP); c.drawRect(l, t, r, b, p); p.shader = null
        p.color = 0xFFFFF3D0.toInt(); c.drawCircle(w * 0.64f, h * 0.36f, 2.9f, p)
        p.color = SheetArt.blend(base, 0xFFFFFFFF.toInt(), 0.12f); c.drawOval(-w * 0.35f, h * 0.5f, w * 0.72f, h * 1.3f, p)
        p.color = SheetArt.blend(base, OPAQUE, 0.22f); c.drawOval(w * 0.2f, h * 0.61f, w * 1.4f, h * 1.4f, p)
        // Engraver's lines over the sky.
        p.color = base and 0xFFFFFF or 0x55000000; p.strokeWidth = 0.12f; var y = t + 0.6f; while (y < h * 0.5f) { c.drawLine(l, y, r, y, p); y += 0.75f }
        c.restore()
        p.color = 0xFFFFFFFF.toInt(); words(p, 3.4f); text(c, "5c", r - 3.2f, b - 1.4f, p)
        p.style = Paint.Style.STROKE; p.strokeWidth = 0.25f; p.color = SheetArt.blend(base, OPAQUE, 0.3f); c.drawRect(l, t, r, b, p); p.style = Paint.Style.FILL
    }

    private fun flower(c: Canvas, w: Float, h: Float, base: Int, p: Paint) {
        val x = w / 2; val y = h / 2
        shine(c, w, h, base, p)
        p.style = Paint.Style.STROKE; p.strokeCap = Paint.Cap.ROUND; p.strokeWidth = 0.35f; p.color = SheetArt.blend(base, OPAQUE, 0.2f)
        for (i in 0 until 6) for (d in floatArrayOf(-9f, 0f, 9f)) {
            c.save(); c.rotate(i * 60f + d, x, y); c.drawLine(x, y - w * 0.2f, x, y - w * (if (d == 0f) 0.36f else 0.31f), p); c.restore()
            if (d == 0f) { c.save(); c.rotate(i * 60f + 30f, x, y); c.drawLine(x, y - w * 0.17f, x, y - w * 0.36f, p); c.restore() }
        }
        p.style = Paint.Style.FILL; p.color = 0xFFF2C14E.toInt(); c.drawCircle(x, y, w * 0.155f, p)
        p.color = 0xFFC98A2B.toInt(); for (i in 0 until 14) { val a = i * 2.4; val r = w * 0.032 * Math.sqrt(i + 0.4); c.drawCircle(x + (Math.cos(a) * r).toFloat(), y + (Math.sin(a) * r).toFloat(), 0.32f, p) }
    }

    private fun leaf(c: Canvas, w: Float, h: Float, base: Int, p: Paint) {
        shine(c, w, h, base, p)
        p.style = Paint.Style.STROKE; p.strokeCap = Paint.Cap.ROUND; p.color = SheetArt.blend(base, 0xFFFFFFFF.toInt(), 0.45f)
        p.strokeWidth = 0.55f; c.drawLine(w / 2, h * 0.06f, w / 2, h, p)
        p.strokeWidth = 0.3f
        for (i in 1..6) { val y = h * (0.16f + 0.105f * i); for (s in floatArrayOf(-1f, 1f)) c.drawPath(Path().apply { moveTo(w / 2, y); quadTo(w / 2 + s * w * 0.2f, y - h * 0.03f, w / 2 + s * w * 0.42f, y - h * 0.1f) }, p) }
        p.style = Paint.Style.FILL
    }

    private const val OPAQUE = 0xFF000000.toInt()
}
