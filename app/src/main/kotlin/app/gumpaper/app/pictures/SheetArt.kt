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
import java.util.Random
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
        if (look.texture > 0.01f && k > 1.5) when (look.material) {
            Material.WASHI -> { grain(c, look, r, k, WASHI_GRAIN); texture(c, look, r, k) }
            Material.MASKING -> grain(c, look, r, k, CREPE)
            Material.FABRIC -> grain(c, look, r, k, WEAVE)
            else -> texture(c, look, r, k)
        }
    }

    /** What tape is made of, as a small seamless picture of its light and shade laid over its colour. */
    private fun grain(c: Canvas, look: ObjectLook, r: MmRect, k: Double, tile: Lazy<Bitmap>) {
        val p = Paint(Paint.FILTER_BITMAP_FLAG)
        val s = GRAIN_MM / GRAIN_PX
        p.shader = BitmapShader(tile.value, Shader.TileMode.REPEAT, Shader.TileMode.REPEAT).apply { setLocalMatrix(Matrix().apply { setScale(s, s) }) }
        // Seen from far off it evens out.
        p.alpha = (255 * look.texture * ((k - 1.5) / 3).coerceIn(0.0, 1.0)).toInt()
        c.drawRect(r.minX.toFloat(), r.minY.toFloat(), r.maxX.toFloat(), r.maxY.toFloat(), p)
    }

    /** The rough inside of paper, laid bare within [shape] where it was torn (OBJECT-18). */
    internal fun pulp(c: Canvas, shape: Path, k: Double) {
        if (k < 3) return
        val p = Paint(Paint.FILTER_BITMAP_FLAG)
        val s = GRAIN_MM / GRAIN_PX * 0.6f
        p.shader = BitmapShader(PULP.value, Shader.TileMode.REPEAT, Shader.TileMode.REPEAT).apply { setLocalMatrix(Matrix().apply { setScale(s, s) }) }
        p.alpha = 150
        c.drawPath(shape, p)
    }

    private const val GRAIN_PX = 256
    private const val GRAIN_MM = 16f

    /** A seamless tile whose pixels lighten (above 0) or darken (below 0) by [shade], from -1 to 1. */
    private fun grainTile(shade: (x: Int, y: Int) -> Float) = lazy {
        val px = IntArray(GRAIN_PX * GRAIN_PX)
        for (y in 0 until GRAIN_PX) for (x in 0 until GRAIN_PX) {
            val v = shade(x, y).coerceIn(-1f, 1f)
            px[y * GRAIN_PX + x] = if (v > 0) ((v * 150).toInt() shl 24) or 0xFFFFFF else ((-v * 110).toInt() shl 24) or 0x2A2018
        }
        Bitmap.createBitmap(px, GRAIN_PX, GRAIN_PX, Bitmap.Config.ARGB_8888)
    }

    /**
     * Smooth noise from about -1 to 1 that repeats every [GRAIN_PX], with [nx] by [ny] slopes in
     * that length. Slopes at the corners, not heights: heights line up in rows and columns, which
     * reads as square pixels when tape is seen up close.
     */
    private fun noise(seed: Int, nx: Int, ny: Int): (Int, Int) -> Float {
        val rnd = Random(seed.toLong()); val g = FloatArray(nx * ny) { rnd.nextFloat() * 6.2832f }
        fun soft(t: Float) = t * t * t * (t * (t * 6 - 15) + 10)
        fun at(ix: Int, iy: Int, dx: Float, dy: Float): Float { val a = g[iy % ny * nx + ix % nx]; return kotlin.math.cos(a) * dx + kotlin.math.sin(a) * dy }
        return { x, y ->
            val fx = x.toFloat() * nx / GRAIN_PX; val fy = y.toFloat() * ny / GRAIN_PX
            val ix = fx.toInt(); val iy = fy.toInt(); val u = soft(fx - ix); val v = soft(fy - iy)
            val dx = fx - ix; val dy = fy - iy
            val a = at(ix, iy, dx, dy); val b = at(ix + 1, iy, dx - 1, dy); val c = at(ix, iy + 1, dx, dy - 1); val d = at(ix + 1, iy + 1, dx - 1, dy - 1)
            ((a + (b - a) * u) * (1 - v) + (c + (d - c) * u) * v) * 1.5f
        }
    }

    /** Handmade paper: thicker and thinner clouds of pulp. */
    private val WASHI_GRAIN = run { val a = noise(11, 14, 14); val b = noise(12, 46, 46); grainTile { x, y -> a(x, y) * 0.34f + b(x, y) * 0.3f } }
    /** Torn paper: short clumps of fibre. */
    private val PULP = run { val a = noise(41, 26, 26); val b = noise(42, 80, 80); grainTile { x, y -> a(x, y) * 0.45f + b(x, y) * 0.5f } }
    /** Creped paper: fine wrinkles across the strip. */
    private val CREPE = run { val a = noise(21, 52, 7); val b = noise(22, 90, 24); grainTile { x, y -> a(x, y) * 0.42f + b(x, y) * 0.26f } }
    /** Woven cloth: threads over and under, none quite like the next. */
    private val WEAVE = run {
        val n = 32; val each = GRAIN_PX / n; val rnd = Random(31)
        val warp = FloatArray(n) { rnd.nextFloat() - 0.5f }; val weft = FloatArray(n) { rnd.nextFloat() - 0.5f }
        grainTile { x, y ->
            val i = x / each; val j = y / each
            // How far across the thread on top here: round, so bright along its middle.
            val over = (i + j) % 2 == 0
            val t = ((if (over) x % each else y % each) + 0.5f) / each * 2 - 1
            (if (over) warp[i] else weft[j]) * 0.4f + (0.42f - t * t * 0.85f) + (if (over) 0.06f else -0.1f)
        }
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
        val path = Path()
        for (cy in floor((r.minY - 3) / 10).toInt()..floor((r.maxY + 3) / 10).toInt()) for (cx in floor((r.minX - 3) / 10).toInt()..floor((r.maxX + 3) / 10).toInt()) {
            val rnd = Random(cx * 73_856_093L xor cy * 19_349_663L xor 0x5DEECE66DL); rnd.nextInt()
            for (i in 0 until n) {
                val x = cx * 10 + rnd.nextFloat() * 10; val y = cy * 10 + rnd.nextFloat() * 10
                val ang = rnd.nextFloat() * 6.283f; val len = 0.3f + rnd.nextFloat() * rnd.nextFloat() * 3.4f
                p.color = if (i % 2 == 0) shade else light; p.strokeWidth = 0.09f + rnd.nextFloat() * 0.1f
                val dx = Math.cos(ang.toDouble()).toFloat() * len / 2; val dy = Math.sin(ang.toDouble()).toFloat() * len / 2
                val bend = (rnd.nextFloat() - 0.5f) * len * 0.5f
                // Off this tile: its numbers are still drawn from the sequence, so the rest stay where they are.
                if (x + len < r.minX || x - len > r.maxX || y + len < r.minY || y - len > r.maxY) continue
                if (k < 6) c.drawLine(x - dx, y - dy, x + dx, y + dy, p)
                else c.drawPath(path.apply { rewind(); moveTo(x - dx, y - dy); quadTo(x - dy / len * bend * 2, y + dx / len * bend * 2, x + dx, y + dy) }, p)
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

    /** Coated paper's still sheen; its moving light is drawn over it (Gleam). */
    fun gloss(c: Canvas, b: MmRect) {
        val p = Paint(Paint.ANTI_ALIAS_FLAG)
        p.shader = LinearGradient(b.minX.toFloat(), b.minY.toFloat(), b.maxX.toFloat(), b.maxY.toFloat(),
            intArrayOf(0x2EFFFFFF, 0x0AFFFFFF, 0x30FFFFFF, 0x00FFFFFF, 0x0A000000), floatArrayOf(0f, 0.28f, 0.36f, 0.5f, 1f), Shader.TileMode.CLAMP)
        c.drawRect(b.minX.toFloat(), b.minY.toFloat(), b.maxX.toFloat(), b.maxY.toFloat(), p)
    }

    /** Shiny tape: light along its upper edge and a soft gleam across it here and there, as from a window. */
    fun tapeGloss(c: Canvas, b: MmRect, region: MmRect) {
        val p = Paint(Paint.ANTI_ALIAS_FLAG)
        val l = max(b.minX, region.minX).toFloat(); val r = min(b.maxX, region.maxX).toFloat(); val t = b.minY.toFloat(); val e = b.maxY.toFloat()
        if (r <= l) return
        p.shader = LinearGradient(0f, t, 0f, e, intArrayOf(0x3AFFFFFF, 0x14FFFFFF, 0x00FFFFFF, 0x10000000), floatArrayOf(0f, 0.22f, 0.6f, 1f), Shader.TileMode.CLAMP)
        c.drawRect(l, t, r, e, p)
        p.shader = LinearGradient(0f, 0f, 62f, 34f, intArrayOf(0x00FFFFFF, 0x00FFFFFF, 0x5CFFFFFF, 0x00FFFFFF, 0x00FFFFFF), floatArrayOf(0f, 0.22f, 0.31f, 0.42f, 1f), Shader.TileMode.REPEAT)
        c.drawRect(l, t, r, e, p)
    }

    internal fun blend(a: Int, b: Int, t: Float): Int {
        fun m(s: Int) = ((a shr s and 255) * (1 - t) + (b shr s and 255) * t).toInt()
        return OPAQUE or (m(16) shl 16) or (m(8) shl 8) or m(0)
    }
    internal fun luma(c: Int) = ((c shr 16 and 255) * 0.299f + (c shr 8 and 255) * 0.587f + (c and 255) * 0.114f) / 255f
    private const val OPAQUE = 0xFF000000.toInt()
}
