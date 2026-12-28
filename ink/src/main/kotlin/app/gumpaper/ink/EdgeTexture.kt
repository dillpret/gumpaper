package app.gumpaper.ink

import android.graphics.Canvas
import android.graphics.ColorMatrix
import android.graphics.ColorMatrixColorFilter
import android.graphics.DashPathEffect
import android.graphics.Paint
import android.graphics.Path
import android.graphics.PorterDuff
import android.graphics.PorterDuffXfermode
import android.graphics.RectF
import androidx.ink.brush.Brush
import androidx.ink.geometry.MutableVec
import androidx.ink.strokes.Stroke
import app.gumpaper.core.StrokePoints
import app.gumpaper.core.model.BrushStyle
import app.gumpaper.core.model.InkTexture
import app.gumpaper.core.model.ToolType
import java.util.WeakHashMap
import kotlin.math.hypot
import kotlin.math.min
import kotlin.random.Random

/**
 * Textured sides and ends for pens and highlighters (TOOL-09, owner 2026-12-20): smooth by
 * default, a tiny bit of paper tooth on a workhorse pen, or scrungly, splotchy or dry-marker ink
 * for scrapbook pages. The middle of the stroke stays solid; only a band along its outline (which
 * runs round the ends too) is bitten into and speckled beyond. Splotchy ink also lies unevenly,
 * and dry ink has streaks running along the stroke.
 *
 * Every mask is fixed to the surface's millimetres, like pencil grain, so wet and dry strokes
 * look identical and the texture never swims while scrolling. The stroke is drawn in a layer
 * whose alpha is clamped back to the ink's own, so specks never darken the stroke they sit on.
 *
 * Not thread-safe: one instance per drawing thread (each [TileRenderer] has its own).
 */
class EdgeTexture {
    private val layer = Paint()
    private val fade = Paint()
    private val band = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE; strokeJoin = Paint.Join.ROUND; strokeCap = Paint.Cap.ROUND
    }
    private val fill = Paint()
    private val out = PorterDuffXfermode(PorterDuff.Mode.DST_OUT)
    private val outlines = WeakHashMap<Stroke, Path>()
    private val placed = Path()
    private val streak = Path()
    private val vec = MutableVec()
    private val bounds = RectF()
    private val clampFilters = HashMap<Int, ColorMatrixColorFilter>()

    /**
     * Draws [stroke] (portion-local, built from [pts]) at origin ([ox], [oy]) of a canvas in surface
     * millimetres. [drawStroke] draws a stroke mesh (this one, or its narrower core) translated
     * to its origin. [starts] and [ends] are false where it is only a piece of a longer stroke.
     */
    fun draw(canvas: Canvas, stroke: Stroke, s: BrushStyle, pts: StrokePoints, ox: Float, oy: Float, starts: Boolean = true, ends: Boolean = true, drawStroke: (Stroke) -> Unit) {
        val argb = Brushes.argb(s)
        val alpha = argb ushr 24
        if (alpha == 0) return
        val box = stroke.shape.computeBoundingBox() ?: return
        val level = Grain.edgeLevel(s.grain)
        if (level == 0) { drawStroke(stroke); return }
        // The slider's top gives what half of it used to (owner 2026-12-21).
        val g = level / 20f
        val size = s.sizeMm
        // The band eats into the edge by half its width and speckles beyond it by the other half.
        val w = min(size * (0.12f + 0.30f * g), 0.3f + 0.9f * g).coerceAtLeast(0.08f)
        bounds.set(box.xMin + ox - w, box.yMin + oy - w, box.xMax + ox + w, box.yMax + oy + w)

        // Two layers: Skia applies a paint's alpha before its colour filter, so the clamp and the
        // ink's own alpha cannot share one. The outer one is only needed for see-through ink.
        val seeThrough = alpha < 255
        if (seeThrough) { fade.alpha = alpha; canvas.saveLayer(bounds, fade) }
        layer.colorFilter = clampFilters.getOrPut(alpha) { clampTo(alpha) }
        canvas.saveLayer(bounds, layer)
        drawStroke(stroke)

        placed.set(outline(stroke)); placed.offset(ox, oy)
        val tooth = s.texture == InkTexture.TOOTH
        band.xfermode = null; band.pathEffect = null
        band.color = argb or (0xFF shl 24)
        if (s.tool == ToolType.PEN && s.texture != InkTexture.DRY && pts.size > 1) {
            fill.color = band.color
            if (starts) pool(canvas, s, pts, 0, ox, oy, g)
            if (ends) pool(canvas, s, pts, pts.size - 1, ox, oy, g)
        }
        // Specks just beyond the edge: ink wicked along paper fibres (fine and feathery for paper
        // tooth, as in the macro photos) or caught on raised tooth.
        band.shader = Grain.edgeSpeck(s.texture, level)
        band.strokeWidth = if (tooth) w * 1.4f else w
        canvas.drawPath(placed, band)
        // Bites out of the edge where the paper's hollows took no ink, tapering inwards: dense
        // in a narrow outer band, sparse in a wider one, so there is no textured outline round a
        // solid core (owner 2026-12-21).
        band.xfermode = out
        band.color = 0xFF000000.toInt()
        band.shader = Grain.edgeBite(s.texture, level)
        band.strokeWidth = if (tooth) w * 0.6f else w * 0.9f
        canvas.drawPath(placed, band)
        band.shader = Grain.edgeBite(s.texture, (level / 2).coerceAtLeast(1))
        band.strokeWidth = if (tooth) w * 1.2f else w * 1.6f
        canvas.drawPath(placed, band)
        band.shader = null
        band.xfermode = null
        // Where the stroke crosses itself, the later pass's edge band runs across the earlier
        // pass's middle; a narrower copy of the stroke puts that middle back (owner 2026-12-21:
        // overlaps went spotty), leaving only bites within the band's reach of a real edge.
        val inset = if (tooth) w * 0.55f else w * 0.75f
        if (size - 2 * inset > size * 0.2f) drawStroke(core(stroke, (size - 2 * inset) / size))
        if (tooth) {
            // Tiny pale flecks inside where paper fibres stand proud of the ink.
            fill.xfermode = out; fill.shader = Grain.flecks(level)
            canvas.drawRect(bounds, fill)
            fill.shader = null; fill.xfermode = null
        }

        when (s.texture) {
            InkTexture.SPLOTCHY -> {
                // Ink soaked in unevenly: soft blotches of thinner ink across the whole stroke.
                fill.xfermode = out; fill.shader = Grain.blotch(level)
                canvas.drawRect(bounds, fill)
                fill.shader = null; fill.xfermode = null
            }
            InkTexture.DRY -> streaks(canvas, s, pts, ox, oy, g)
            InkTexture.TOOTH -> Unit
        }
        band.xfermode = null; band.pathEffect = null
        canvas.restore()
        if (seeThrough) canvas.restore()
    }

    /**
     * A felt or fibre tip pools a little ink where it touches down and lifts (owner's macro photos
     * of fineliners and markers, 2026-12-21): the ends, at point [i], are slightly wider blobs.
     */
    private fun pool(canvas: Canvas, s: BrushStyle, pts: StrokePoints, i: Int, ox: Float, oy: Float, g: Float) {
        val pr = if (s.pressureWidth) 0.6f + 0.5f * (pts.pressure?.get(i) ?: 0.5f) else 1f
        canvas.drawCircle(ox + pts.xs[i], oy + pts.ys[i], s.sizeMm * 0.5f * pr * (1.08f + 0.14f * g), fill)
    }

    private val cores = WeakHashMap<Stroke, Stroke>()

    /** The same stroke with its brush [scale] times as wide (opaque: the layer clamps alpha anyway). */
    private fun core(stroke: Stroke, scale: Float): Stroke = cores.getOrPut(stroke) {
        val b = stroke.brush
        Stroke(Brush.createWithColorIntArgb(b.family, b.colorIntArgb or (0xFF shl 24), b.size * scale, b.epsilon), stroke.inputs)
    }

    /**
     * A dried-out marker leaves gaps running along the stroke: a few thin lines parallel to its
     * centre, each broken into dashes, are taken out of the ink. Seeded by where the stroke starts,
     * so the wet stroke and its dry ink get the same streaks.
     */
    private fun streaks(canvas: Canvas, s: BrushStyle, pts: StrokePoints, ox: Float, oy: Float, g: Float) {
        val n = pts.size
        if (n < 2) return
        val xs = pts.xs; val ys = pts.ys
        val size = s.sizeMm
        val count = when { size < 0.9f -> 2; size < 2.5f -> 4; size < 5f -> 6; else -> 8 }
        val seed = (Math.round((xs[0] + ox) * 10f) * 73856093) xor (Math.round((ys[0] + oy) * 10f) * 19349663)
        band.xfermode = out
        band.color = 0xFF000000.toInt()
        for (k in 0 until count) {
            val r = Random(seed + k * 7919)
            val off = (-0.4f + 0.8f * (k + 0.5f) / count + (r.nextFloat() - 0.5f) * 0.6f / count) * size
            streak.reset()
            for (i in 0 until n) {
                val a = maxOf(0, i - 1); val b = minOf(n - 1, i + 1)
                var tx = xs[b] - xs[a]; var ty = ys[b] - ys[a]
                val l = hypot(tx, ty)
                if (l > 0f) { tx /= l; ty /= l } else { tx = 1f; ty = 0f }
                val p = if (s.pressureWidth) 0.55f + 0.45f * (pts.pressure?.get(i) ?: 0.5f) else 1f
                val x = ox + xs[i] - ty * off * p; val y = oy + ys[i] + tx * off * p
                if (i == 0) streak.moveTo(x, y) else streak.lineTo(x, y)
            }
            band.strokeWidth = size * (0.03f + 0.08f * r.nextFloat()) * (0.6f + 0.6f * g)
            band.alpha = (255 * g * (0.55f + 0.4f * r.nextFloat())).toInt().coerceIn(0, 255)
            // Short, uneven dry patches with ink between, so no streak reads as a drawn line (a tube
            // outline breaks FINISH-02); a drier pen has longer and more of them.
            val dash = FloatArray(8) { j -> if (j % 2 == 0) (0.4f + 2.2f * r.nextFloat()) * (0.6f + 0.7f * g) else 0.5f + 3f * r.nextFloat() * (1.3f - g) }
            band.pathEffect = DashPathEffect(dash, r.nextFloat() * 4f)
            canvas.drawPath(streak, band)
        }
        band.alpha = 255
    }

    /** The stroke mesh's outline (round the sides and both ends), in portion-local millimetres. */
    private fun outline(stroke: Stroke): Path = outlines.getOrPut(stroke) {
        val p = Path()
        val mesh = stroke.shape
        for (g in 0 until mesh.getRenderGroupCount()) for (o in 0 until mesh.getOutlineCount(g)) {
            val n = mesh.getOutlineVertexCount(g, o)
            if (n < 2) continue
            for (i in 0 until n) {
                mesh.populateOutlinePosition(g, o, i, vec)
                if (i == 0) p.moveTo(vec.x, vec.y) else p.lineTo(vec.x, vec.y)
            }
            p.close()
        }
        p
    }

    /**
     * Layer filter that lifts every covered pixel's alpha to full (clamped), before the outer layer
     * draws it all at the ink's own [alpha]: where specks overlap the stroke the result is just the ink, and where the
     * edge was bitten the ink thins in proportion.
     */
    private fun clampTo(alpha: Int): ColorMatrixColorFilter {
        val k = 255f / alpha.coerceAtLeast(1)
        return ColorMatrixColorFilter(ColorMatrix(floatArrayOf(
            1f, 0f, 0f, 0f, 0f,
            0f, 1f, 0f, 0f, 0f,
            0f, 0f, 1f, 0f, 0f,
            0f, 0f, 0f, k, 0f,
        )))
    }
}
