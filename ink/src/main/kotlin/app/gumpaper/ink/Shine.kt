package app.gumpaper.ink

import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.ColorMatrixColorFilter
import android.graphics.Paint
import android.graphics.Path
import android.graphics.PorterDuff
import android.graphics.PorterDuffXfermode
import android.graphics.RectF
import app.gumpaper.core.MmRect
import app.gumpaper.core.StrokeCodec
import app.gumpaper.core.StrokePoints
import app.gumpaper.core.model.BrushStyle
import app.gumpaper.core.model.Finish
import app.gumpaper.core.model.InkPortion
import app.gumpaper.core.model.Nib
import app.gumpaper.core.model.ToolType
import kotlin.math.PI
import kotlin.math.atan2
import kotlin.math.ceil
import kotlin.math.floor
import kotlin.math.hypot
import kotlin.math.max
import kotlin.math.min

/**
 * How one tile catches the light (ENG-12, FINISH-03): a picture at half the tile's detail of just
 * the part with something shiny in it, [area] of the surface. [Gleam] lights the tile by it as the
 * page moves; the tile itself is never drawn again. Its channels:
 *
 * - red: how strongly it shines;
 * - green: 1 to 255, the way a line of ink runs there, over half a turn; 0 for a flat surface;
 * - blue: which way a fleck faces, 1 to 127 for mica and 129 to 255 for glitter; 0 between them.
 */
class Shine(val map: Bitmap, val area: MmRect) {
    val bytes get() = map.allocationByteCount.toLong()
}

/** Makes shine maps. Not thread-safe: one per tile thread. */
class ShineArt(private val meshes: Strokes.MeshCache) {
    // Hard edges throughout: half of one direction and half of another is a third.
    private val line = Paint().apply { isAntiAlias = false; style = Paint.Style.STROKE; strokeCap = Paint.Cap.ROUND; strokeJoin = Paint.Join.ROUND }
    private val fill = Paint().apply { isAntiAlias = false }
    /** Adds which way flecks face to the strength and direction already there. */
    private val add = Paint().apply { isAntiAlias = false; xfermode = PorterDuffXfermode(PorterDuff.Mode.ADD) }
    private val trim = Paint().apply { isAntiAlias = false; style = Paint.Style.STROKE; strokeJoin = Paint.Join.ROUND; xfermode = PorterDuffXfermode(PorterDuff.Mode.CLEAR) }
    private val rub = Paint().apply { isAntiAlias = false; xfermode = PorterDuffXfermode(PorterDuff.Mode.CLEAR) }
    private val shapes = FinishInk()
    private val path = Path()

    /** How [r] of a surface showing [content] catches the light at [pxPerMm], or null when nothing in it does. */
    fun of(content: TileContent, r: MmRect, pxPerMm: Double): Shine? {
        if (pxPerMm < LEAST_PX_PER_MM) return null
        val inkToo = pxPerMm >= INK_PX_PER_MM
        var area: MmRect? = null
        fun reach(b: MmRect) {
            val x0 = max(b.minX, r.minX); val y0 = max(b.minY, r.minY); val x1 = min(b.maxX, r.maxX); val y1 = min(b.maxY, r.maxY)
            if (x1 > x0 && y1 > y0) MmRect(x0, y0, x1, y1).let { area = area?.union(it) ?: it }
        }
        if (inkToo) for (c in listOfNotNull(content, content.above)) for ((p, s) in c.ink) if (shines(s)) reach(p.bounds)
        for (l in content.lying) if (l.shines) reach(l.area)
        val a = area ?: return null

        return within(r, a, pxPerMm) { c, m, at ->
            c.save()
            content.outline?.takeIf { !it.isRectangle }?.let { c.clipPath(it.toPath()) }
            content.edge?.paper?.let { c.clipRect(it.minX.toFloat(), it.minY.toFloat(), it.maxX.toFloat(), it.maxY.toFloat()) }
            if (inkToo) { ink(c, content.ink, m); content.above?.let { ink(c, it.ink, m) } }
            c.restore()
            for (l in content.lying) if (l.area.intersects(at)) l.drawShine(c, m, this)
        }
    }

    /**
     * The map of [part] of a picture that covers [r] at [pxPerMm], marked by [draw]: on a canvas in
     * millimetres, at the map pixels each it is given, covering the area it is given.
     */
    fun within(r: MmRect, part: MmRect, pxPerMm: Double, draw: (Canvas, Double, MmRect) -> Unit): Shine {
        val m = pxPerMm / DETAIL
        // Whole map pixels from the picture's corner, so the map lies true on it.
        val x0 = floor((part.minX - r.minX) * m); val y0 = floor((part.minY - r.minY) * m)
        val w = (ceil((part.maxX - r.minX) * m) - x0).toInt().coerceAtLeast(1); val h = (ceil((part.maxY - r.minY) * m) - y0).toInt().coerceAtLeast(1)
        val at = MmRect(r.minX + x0 / m, r.minY + y0 / m, r.minX + (x0 + w) / m, r.minY + (y0 + h) / m)
        val bmp = Bitmap.createBitmap(w, h, Bitmap.Config.ARGB_8888)
        val c = Canvas(bmp)
        c.drawColor(Color.BLACK)
        c.scale(m.toFloat(), m.toFloat()); c.translate(-at.minX.toFloat(), -at.minY.toFloat())
        draw(c, m, at)
        // On the GPU before a frame needs it, like the tile itself.
        val hw = bmp.copy(Bitmap.Config.HARDWARE, false) ?: return Shine(bmp, at)
        bmp.recycle()
        return Shine(hw, at)
    }

    /** Marks [ink] on [c] (millimetres, [m] map pixels each), in the order it was written: what is matte hides what shines beneath it. */
    fun ink(c: Canvas, ink: List<Pair<InkPortion, BrushStyle>>, m: Double) {
        for ((p, s) in ink) {
            if (s.isTint) continue
            val pts = StrokeCodec.decode(p.points)
            val ox = p.origin.x.toFloat(); val oy = p.origin.y.toFloat()
            if (!shines(s)) { along(c, pts, ox, oy, s, s.sizeMm, 0); continue }
            val strength = (strength(s.finish) * s.opacity).toInt()
            // Never wider than the ink: beyond it the paper would light up.
            val round = s.nib == Nib.ROUND && !s.pressureWidth
            val shape = if (!round || s.finish.flecked) shapes.outline(meshes.get(p.id, Brushes.argb(s)) { Strokes.build(s, pts) }, ox, oy) else null
            // Cut to its true shape by rubbing out what is past it: a clip's soft edge would mix up the directions.
            if (round) c.save() else p.bounds.let { b -> c.saveLayer(b.minX.toFloat(), b.minY.toFloat(), b.maxX.toFloat(), b.maxY.toFloat(), null) }
            along(c, pts, ox, oy, s, if (round) max(s.sizeMm - (1 / m).toFloat(), 0f) else s.sizeMm * 1.6f, strength)
            if (!round) {
                shape!!.toggleInverseFillType(); c.drawPath(shape, rub); shape.toggleInverseFillType()
                // And half a map pixel within it, as a round line is drawn narrower above.
                trim.strokeWidth = (1 / m).toFloat(); c.drawPath(shape, trim)
            }
            FinishInk.fieldOf(s.finish)?.let { add.shader = Flecks.facing(it); c.drawPath(shape!!, add) }
            c.restore()
        }
    }

    /**
     * Follows a stroke in short pieces, each with the direction of the stretch round it: the pen's
     * own points lie so close together that the way from one to the next is mostly its trembling.
     */
    private fun along(c: Canvas, pts: StrokePoints, ox: Float, oy: Float, s: BrushStyle, width: Float, strength: Int) {
        line.strokeWidth = width; line.strokeCap = Paint.Cap.ROUND
        if (strength == 0 || pts.size == 1) {
            line.color = Color.rgb(strength, if (strength == 0) 0 else 1, 0)
            path.rewind(); path.moveTo(ox + pts.xs[0], oy + pts.ys[0])
            if (pts.size == 1) path.lineTo(ox + pts.xs[0] + 0.001f, oy + pts.ys[0]) else for (i in 1 until pts.size) path.lineTo(ox + pts.xs[i], oy + pts.ys[i])
            c.drawPath(path, line)
            return
        }
        // Points evenly far apart.
        val n = pts.size; var total = 0f
        for (i in 1 until n) total += hypot(pts.xs[i] - pts.xs[i - 1], pts.ys[i] - pts.ys[i - 1])
        val m = max((total / (s.sizeMm * 0.15f).coerceIn(0.12f, 0.25f)).toInt(), 1); val step = total / m
        val x = FloatArray(m + 1); val y = FloatArray(m + 1)
        var j = 1; var at = 0f
        x[0] = pts.xs[0]; y[0] = pts.ys[0]; x[m] = pts.xs[n - 1]; y[m] = pts.ys[n - 1]
        for (i in 1 until m) {
            val want = i * step
            while (j < n - 1) { val d = hypot(pts.xs[j] - pts.xs[j - 1], pts.ys[j] - pts.ys[j - 1]); if (at + d >= want) break; at += d; j++ }
            val d = hypot(pts.xs[j] - pts.xs[j - 1], pts.ys[j] - pts.ys[j - 1]); val t = if (d > 0f) ((want - at) / d).coerceIn(0f, 1f) else 0f
            x[i] = pts.xs[j - 1] + (pts.xs[j] - pts.xs[j - 1]) * t; y[i] = pts.ys[j - 1] + (pts.ys[j] - pts.ys[j - 1]) * t
        }
        for (i in 0 until m) {
            val from = max(i - 2, 0); val to = min(i + 3, m); val end = min(i + 2, m)
            line.color = Color.rgb(strength, way(x[to] - x[from], y[to] - y[from]), 0)
            // Square across, or each piece would lie in the one before as a round blob; a little past its end, so a curve has no gaps.
            line.strokeCap = if (i == 0) Paint.Cap.ROUND else Paint.Cap.BUTT
            c.drawLine(ox + x[i], oy + y[i], ox + x[end], oy + y[end], line)
        }
        line.strokeCap = Paint.Cap.ROUND
        c.drawPoint(ox + x[m], oy + y[m], line)
    }

    private fun way(dx: Float, dy: Float): Int {
        var a = atan2(dy, dx); if (a < 0) a += PI.toFloat()
        return 1 + ((a / PI.toFloat()).coerceIn(0f, 1f) * 254f).toInt()
    }

    /**
     * Marks the flat surface [shape] on [c]: shining as [finish] does, at [share] of its strength,
     * or hiding what is beneath it when it is matte.
     */
    fun surface(c: Canvas, shape: Path, finish: Finish, share: Float = 1f) {
        fill.color = Color.rgb((strength(finish, flat = true) * share).toInt(), 0, 0)
        c.drawPath(shape, fill)
        if (finish == Finish.GLITTER) { add.shader = Flecks.facing(Flecks.Field.SHEET); c.drawPath(shape, add) }
    }

    /** The same for a picture that is clear in places: only what there is of [picture] shines, over [w] by [h] millimetres. */
    fun surface(c: Canvas, picture: Bitmap, w: Float, h: Float, finish: Finish) {
        val red = strength(finish, flat = true).toFloat()
        val p = Paint(Paint.FILTER_BITMAP_FLAG).apply { colorFilter = ColorMatrixColorFilter(floatArrayOf(
            0f, 0f, 0f, 0f, red, 0f, 0f, 0f, 0f, 0f, 0f, 0f, 0f, 0f, 0f, 0f, 0f, 0f, 255f, -127f * 255f)) }
        val dst = RectF(0f, 0f, w, h)
        c.drawBitmap(picture, null, dst, p)
        if (finish != Finish.GLITTER) return
        // Flakes only where the picture is.
        c.saveLayer(dst, add.apply { shader = null })
        fill.shader = Flecks.facing(Flecks.Field.SHEET); c.drawRect(dst, fill); fill.shader = null
        p.colorFilter = null; p.xfermode = PorterDuffXfermode(PorterDuff.Mode.DST_IN); c.drawBitmap(picture, null, dst, p)
        c.restore()
    }

    companion object {
        /** Map pixels are this many tile pixels wide. */
        const val DETAIL = 2.0
        /** With less detail than this nothing is lit, and with less than the second no ink is: it is too small to see. */
        const val LEAST_PX_PER_MM = 4.0
        const val INK_PX_PER_MM = 6.0

        fun shines(s: BrushStyle) = s.tool == ToolType.PEN && s.finish != Finish.MATTE

        /** From the sampler the owner passed (GATE-08): metal shines most; in glitter the flakes do the work. */
        private fun strength(f: Finish, flat: Boolean = false) = when (f) {
            Finish.MATTE -> 0
            Finish.GLOSSY -> if (flat) 150 else 160
            Finish.METALLIC -> if (flat) 190 else 230
            Finish.GLITTER -> if (flat) 40 else 50
        }
    }
}
