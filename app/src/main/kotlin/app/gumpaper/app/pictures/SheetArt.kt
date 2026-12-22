package app.gumpaper.app.pictures

import android.graphics.Bitmap
import android.graphics.BitmapShader
import android.graphics.Canvas
import android.graphics.LinearGradient
import android.graphics.Matrix
import android.graphics.Paint
import android.graphics.Path
import android.graphics.RectF
import android.graphics.Shader
import app.gumpaper.core.MmRect
import app.gumpaper.core.model.Material
import app.gumpaper.core.model.ObjectLook
import app.gumpaper.core.model.SheetPattern
import app.gumpaper.core.model.SheetRuling
import kotlin.math.floor
import kotlin.math.max
import kotlin.math.min

/**
 * What is printed on a piece of paper and what it is made of (Section 9.2): patterns, ruling,
 * texture, and the look of plastic film. Everything is ink on the material, so it never lets
 * anything through (OBJECT-23). Drawn in the piece's own millimetres, on a canvas already clipped
 * to it, over [region] only; nothing is kept between calls, so tile threads can share it.
 */
object SheetArt {
    /** Pattern, ruling and texture of [look] on [sheet]. [tile] gives a pattern's picture for a width in millimetres. */
    fun draw(c: Canvas, look: ObjectLook, sheet: MmRect, region: MmRect, k: Double, tile: (String, Double) -> Bitmap?) {
        val r = MmRect(max(sheet.minX, region.minX), max(sheet.minY, region.minY), min(sheet.maxX, region.maxX), min(sheet.maxY, region.maxY))
        if (r.isEmpty || r.width <= 0 || r.height <= 0) return
        pattern(c, look, r, k, tile)
        ruling(c, look, sheet, r, k)
        if (look.texture > 0.01f && k > 1.5) texture(c, look, r, k)
    }

    private inline fun steps(from: Double, to: Double, step: Double, each: (Float, Int) -> Unit) {
        var i = floor(from / step).toInt()
        while (i * step <= to) { each((i * step).toFloat(), i); i++ }
    }

    private fun pattern(c: Canvas, look: ObjectLook, r: MmRect, k: Double, tile: (String, Double) -> Bitmap?) {
        if (look.pattern == SheetPattern.PLAIN) return
        val m = look.patternMm; val u = m.toFloat()
        val p = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = look.patternArgb or OPAQUE }
        val l = r.minX.toFloat(); val t = r.minY.toFloat(); val rt = r.maxX.toFloat(); val b = r.maxY.toFloat()
        // Too fine to see: its average colour, as the eye would mix it.
        if (m * k < 3) { p.alpha = 80; c.drawRect(l, t, rt, b, p); return }
        when (look.pattern) {
            SheetPattern.STRIPES -> steps(r.minX - m, r.maxX, m) { x, _ -> c.drawRect(x, t, x + u / 2, b, p) }
            SheetPattern.GRID -> { p.strokeWidth = u * 0.06f; steps(r.minX, r.maxX, m) { x, _ -> c.drawLine(x, t, x, b, p) }; steps(r.minY, r.maxY, m) { y, _ -> c.drawLine(l, y, rt, y, p) } }
            SheetPattern.DOTS -> steps(r.minY - m, r.maxY + m, m / 2) { y, j -> steps(r.minX - m, r.maxX + m, m) { x, _ -> c.drawCircle(x + (if (j % 2 == 0) 0f else u / 2), y, u * 0.13f, p) } }
            SheetPattern.GINGHAM -> {
                // Two washes crossing, darker where they meet, as woven checks are.
                p.alpha = 110
                steps(r.minX - m, r.maxX, m) { x, _ -> c.drawRect(x, t, x + u / 2, b, p) }
                steps(r.minY - m, r.maxY, m) { y, _ -> c.drawRect(l, y, rt, y + u / 2, p) }
            }
            SheetPattern.FLORAL -> steps(r.minY - m, r.maxY + m, m / 2) { y, j -> steps(r.minX - m, r.maxX + m, m) { x, i ->
                flower(c, x + (if (j % 2 == 0) 0f else u / 2), y, u * 0.17f, (i * 37 + j * 71) % 360f, p, look.patternArgb)
            } }
            SheetPattern.PICTURE -> look.picture?.let { tile(it, m) }?.let { bmp ->
                val s = u / bmp.width
                p.shader = BitmapShader(bmp, Shader.TileMode.REPEAT, Shader.TileMode.REPEAT).apply { setLocalMatrix(Matrix().apply { setScale(s, s) }) }
                p.isFilterBitmap = true
                c.drawRect(l, t, rt, b, p)
            }
            SheetPattern.PLAIN -> Unit
        }
    }

    /** A little five-petalled flower with two leaves. */
    private fun flower(c: Canvas, x: Float, y: Float, r: Float, turn: Float, p: Paint, argb: Int) {
        c.save(); c.translate(x, y); c.rotate(turn)
        p.color = blend(argb, 0xFF5E7F55.toInt(), 0.65f)
        for (s in floatArrayOf(-1f, 1f)) { c.save(); c.rotate(s * 38f); c.drawOval(RectF(-r * 0.28f, r * 0.9f, r * 0.28f, r * 2.1f), p); c.restore() }
        p.color = argb or OPAQUE
        for (i in 0 until 5) { c.save(); c.rotate(i * 72f); c.drawOval(RectF(-r * 0.42f, -r * 1.25f, r * 0.42f, -r * 0.15f), p); c.restore() }
        p.color = blend(argb, 0xFFFFE08A.toInt(), 0.8f); c.drawCircle(0f, 0f, r * 0.3f, p)
        c.restore()
    }

    private fun ruling(c: Canvas, look: ObjectLook, sheet: MmRect, r: MmRect, k: Double) {
        if (look.ruling == SheetRuling.BLANK) return
        val m = look.rulingMm
        if (m * k < 2.5) return
        val p = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            // Printed a little darker than the paper, or lighter on dark paper.
            color = blend(look.paperArgb, if (luma(look.paperArgb) < 0.45f) 0xFFFFFFFF.toInt() else 0xFF2E4A66.toInt(), 0.34f)
            strokeWidth = max(0.13f, (0.8 / k).toFloat())
        }
        val l = r.minX.toFloat(); val rt = r.maxX.toFloat(); val t = r.minY.toFloat(); val b = r.maxY.toFloat()
        // Counted from the sheet's own top and side, so it stays put when the piece is cut down.
        when (look.ruling) {
            SheetRuling.LINES -> steps(max(r.minY, m * 1.3), min(r.maxY, sheet.maxY - m * 0.35), m) { y, _ -> if (y >= m * 1.3) c.drawLine(l, y, rt, y, p) }
            SheetRuling.GRID -> { steps(r.minY, r.maxY, m) { y, _ -> c.drawLine(l, y, rt, y, p) }; steps(r.minX, r.maxX, m) { x, _ -> c.drawLine(x, t, x, b, p) } }
            SheetRuling.DOTS -> { val d = max(0.24f, (0.8 / k).toFloat()); steps(r.minY, r.maxY, m) { y, _ -> steps(r.minX, r.maxX, m) { x, _ -> c.drawCircle(x, y, d, p) } } }
            SheetRuling.BLANK -> Unit
        }
    }

    /** Fibres and flecks, the same ones at every zoom and across tiles: each square centimetre has its own. */
    private fun texture(c: Canvas, look: ObjectLook, r: MmRect, k: Double) {
        val p = Paint(Paint.ANTI_ALIAS_FLAG).apply { strokeCap = Paint.Cap.ROUND; style = Paint.Style.STROKE }
        val dark = luma(look.paperArgb) < 0.4f
        val a = (look.texture * 62).toInt()
        val shade = (a shl 24) or (if (dark) 0 else 0x4A3826); val light = ((a * 1.5f).toInt().coerceAtMost(120) shl 24) or 0xFFFFFF
        val n = if (k < 4) 10 else 26
        for (cy in floor((r.minY - 3) / 10).toInt()..floor((r.maxY + 3) / 10).toInt()) for (cx in floor((r.minX - 3) / 10).toInt()..floor((r.maxX + 3) / 10).toInt()) {
            val rnd = java.util.Random(cx * 73_856_093L xor cy * 19_349_663L xor 0x5DEECE66DL); rnd.nextInt()
            for (i in 0 until n) {
                val x = cx * 10 + rnd.nextFloat() * 10; val y = cy * 10 + rnd.nextFloat() * 10
                val ang = rnd.nextFloat() * 6.283f; val len = 0.3f + rnd.nextFloat() * rnd.nextFloat() * 3.4f
                p.color = if (i % 2 == 0) shade else light; p.strokeWidth = 0.09f + rnd.nextFloat() * 0.1f
                val dx = Math.cos(ang.toDouble()).toFloat() * len / 2; val dy = Math.sin(ang.toDouble()).toFloat() * len / 2
                val bend = (rnd.nextFloat() - 0.5f) * len * 0.5f
                if (k < 6) c.drawLine(x - dx, y - dy, x + dx, y + dy, p)
                else c.drawPath(Path().apply { moveTo(x - dx, y - dy); quadTo(x - dy / len * bend * 2, y + dx / len * bend * 2, x + dx, y + dy) }, p)
            }
        }
    }

    /** A plastic film's faint edge line and sheen; vellum shows its cloudy fibres instead (OBJECT-23). */
    fun film(c: Canvas, look: ObjectLook, path: Path, k: Double) {
        val p = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.STROKE }
        if (look.material.plastic) {
            p.strokeWidth = max(0.7f, (2 / k).toFloat()); p.color = 0x4DFFFFFF; c.drawPath(path, p)
            p.strokeWidth = max(0.22f, (1.2 / k).toFloat()); p.color = blend(look.paperArgb, OPAQUE, 0.55f) and 0xFFFFFF or 0x55000000; c.drawPath(path, p)
        } else if (look.material == Material.VELLUM) { p.strokeWidth = max(0.5f, (1.5 / k).toFloat()); p.color = 0x40FFFFFF; c.drawPath(path, p) }
    }

    /** Coated paper's still sheen; the moving gleam comes with the finishes (WU-32). */
    fun gloss(c: Canvas, b: MmRect) {
        val p = Paint(Paint.ANTI_ALIAS_FLAG)
        p.shader = LinearGradient(b.minX.toFloat(), b.minY.toFloat(), b.maxX.toFloat(), b.maxY.toFloat(),
            intArrayOf(0x2EFFFFFF, 0x0AFFFFFF, 0x30FFFFFF, 0x00FFFFFF, 0x0A000000), floatArrayOf(0f, 0.28f, 0.36f, 0.5f, 1f), Shader.TileMode.CLAMP)
        c.drawRect(b.minX.toFloat(), b.minY.toFloat(), b.maxX.toFloat(), b.maxY.toFloat(), p)
    }

    internal fun blend(a: Int, b: Int, t: Float): Int {
        fun m(s: Int) = ((a shr s and 255) * (1 - t) + (b shr s and 255) * t).toInt()
        return OPAQUE or (m(16) shl 16) or (m(8) shl 8) or m(0)
    }
    internal fun luma(c: Int) = ((c shr 16 and 255) * 0.299f + (c shr 8 and 255) * 0.587f + (c and 255) * 0.114f) / 255f
    private const val OPAQUE = 0xFF000000.toInt()
}
