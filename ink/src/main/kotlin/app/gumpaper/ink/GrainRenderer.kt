package app.gumpaper.ink

import android.graphics.Bitmap
import android.graphics.BitmapShader
import android.graphics.Canvas
import android.graphics.Matrix
import android.graphics.Paint
import android.graphics.Path
import android.graphics.PorterDuff
import android.graphics.PorterDuffXfermode
import android.graphics.RectF
import android.graphics.Shader
import app.gumpaper.core.StrokePoints
import app.gumpaper.core.model.BrushStyle
import app.gumpaper.core.model.InkTexture
import app.gumpaper.core.model.ToolType
import java.nio.ByteBuffer
import kotlin.math.abs
import kotlin.math.floor
import kotlin.math.hypot
import kotlin.random.Random

/**
 * Pencil and wax highlighter pencil (Section 9.2, ADR 0017), drawn the same way for wet and dry
 * ink so they look identical. Both draw through a paper-tooth grain mask fixed to the surface,
 * so the grain stays put on the paper while scrolling.
 *
 * - Wax: the stroke is cut into passes where it reverses direction. Each pass is one path with
 *   its mean pressure; light pressure only catches the tops of the tooth, heavy pressure fills
 *   it. The caller composites all wax of a tile through one layer at the style's saturation cap,
 *   so layering never darkens past the cap (non-additive, W2).
 * - Pencil: runs of similar pressure; pressure sets darkness (scaled by hardness) and a little
 *   width, with a visible graphite grain so it never reads as a faint pen (Q1-6), and edges
 *   that break up like crayon as far as its grain says (owner 2026-12-20).
 *
 * Canvas units are surface millimetres. Not thread-safe: one instance per tile thread.
 */
class GrainRenderer {
    private val paint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE; strokeCap = Paint.Cap.ROUND; strokeJoin = Paint.Join.ROUND
    }
    private val path = Path()

    /**
     * Finds where a pencil or wax stroke turns back on itself, point by point as it grows. What it
     * has cut off never changes again, whatever comes after.
     */
    class Cutter(s: BrushStyle) {
        /** Direction is judged over about one nib width. */
        private val minRun = if (s.tool == ToolType.PENCIL) s.sizeMm.coerceAtLeast(0.4f) else s.sizeMm
        private var ax = 0f; private var ay = 0f; private var dx = 0f; private var dy = 0f

        /** Takes the next point; true when a pass ended at the point before it, where the next one starts. */
        fun turns(x: Float, y: Float, first: Boolean): Boolean {
            if (first) { ax = x; ay = y; return false }
            val sx = x - ax; val sy = y - ay
            val len = hypot(sx, sy)
            if (len < minRun) return false
            val l0 = hypot(dx, dy)
            val back = l0 > 0f && (sx * dx + sy * dy) / (len * l0) < -0.3f
            dx = sx; dy = sy; ax = x; ay = y
            return back
        }

        fun set(o: Cutter) { ax = o.ax; ay = o.ay; dx = o.dx; dy = o.dy }
    }

    private inline fun passes(s: BrushStyle, pts: StrokePoints, draw: (Int, Int) -> Unit) {
        val cut = Cutter(s); var start = 0
        for (i in 0 until pts.size) if (cut.turns(pts.xs[i], pts.ys[i], i == 0)) { draw(start, i - 1); start = i - 1 }
        draw(start, pts.size - 1)
    }

    fun drawWax(canvas: Canvas, s: BrushStyle, pts: StrokePoints, ox: Float, oy: Float) =
        passes(s, pts) { from, to -> waxPass(canvas, s, pts, from, to, ox, oy) }

    /** One pass of a pencil or wax stroke in [s], by itself. */
    fun drawPass(canvas: Canvas, s: BrushStyle, pts: StrokePoints, from: Int, to: Int) =
        if (s.tool == ToolType.PENCIL) pencilPass(canvas, s, pts, from, to, 0f, 0f) else waxPass(canvas, s, pts, from, to, 0f, 0f)

    private fun waxPass(canvas: Canvas, s: BrushStyle, pts: StrokePoints, from: Int, to: Int, ox: Float, oy: Float) {
        val rgb = s.argb and 0x00FFFFFF
        val xs = pts.xs; val ys = pts.ys
        fun pr(i: Int) = pts.pressure?.get(i) ?: 0.6f
        path.reset(); path.moveTo(ox + xs[from], oy + ys[from])
        if (to == from) path.lineTo(ox + xs[from] + 0.01f, oy + ys[from])
        var sum = 0f
        for (k in from..to) { if (k > from) path.lineTo(ox + xs[k], oy + ys[k]); sum += pr(k) }
        val p = (sum / (to - from + 1)).coerceIn(0f, 1f)
        paint.color = rgb or ((255 * (0.55f + 0.35f * p)).toInt() shl 24)
        // A rough edge, not a smooth outline with texture inside (owner 2026-12-19): the outer
        // rim catches only scattered tooth tops, so the stroke's border is broken and bitten,
        // the next band in catches most of it, and the paper's grain decides the shape.
        paint.shader = Grain.rim(0, s.grain)
        // The rings are narrow so the stroke never reads as a solid core with a textured
        // outline (owner 2026-12-21).
        paint.strokeWidth = s.sizeMm * 1.04f
        canvas.drawPath(path, paint)
        paint.shader = Grain.rim(1, s.grain)
        paint.strokeWidth = s.sizeMm * 0.96f
        canvas.drawPath(path, paint)
        // ...while the core fills as much of the tooth as the pressure reaches.
        paint.shader = Grain.shader(p, s.grain)
        paint.strokeWidth = s.sizeMm * 0.88f
        canvas.drawPath(path, paint)
        paint.shader = null
    }

    private class Run(val path: Path, val bucket: Int)
    private val runs = ArrayList<Run>()
    private val spare = ArrayList<Path>()
    private val src = PorterDuffXfermode(PorterDuff.Mode.SRC)
    private val bounds = RectF()

    /**
     * Pencil: passes split where the stroke turns back on itself, so scratching back and forth
     * builds up graphite like a real pencil, wet and dry alike (owner 2026-12-21). Each pass is
     * runs of similar pressure, each with its darkness and width, drawn in a layer the size of
     * the pass: two narrow rim bands that catch only the paper's tooth tops (the edge breaks up
     * like crayon as far as the grain says, owner 2026-12-20), then the inner band and the
     * graphite core in SRC mode, so nothing doubles up inside one pass. Runs go lightest first,
     * so where a light run meets a dark one the dark one wins: no pale dots where the pressure
     * eases off at a stroke's end.
     */
    fun drawPencil(canvas: Canvas, s: BrushStyle, pts: StrokePoints, ox: Float, oy: Float) =
        passes(s, pts) { from, to -> pencilPass(canvas, s, pts, from, to, ox, oy) }

    private fun pencilPass(canvas: Canvas, s: BrushStyle, pts: StrokePoints, from: Int, to: Int, ox: Float, oy: Float) {
        val rgb = s.argb and 0x00FFFFFF
        val darkest = 0.55f + 0.45f * s.hardness // H stays light, B goes dark
        fun alpha(bucket: Int) = (255 * darkest * (0.3f + 0.7f * bucket / 5f)).toInt().coerceIn(0, 255)
        fun width(bucket: Int) = s.sizeMm * (0.85f + 0.3f * bucket / 5f)
        val xs = pts.xs; val ys = pts.ys
        fun pr(i: Int) = (pts.pressure?.get(i) ?: 0.5f).coerceIn(0f, 1f)
        spare.addAll(runs.map { it.path }); runs.clear()
        fun newPath(x: Float, y: Float) = (spare.removeLastOrNull() ?: Path()).apply { reset(); moveTo(ox + x, oy + y) }
        var bucket = Math.round(pr(from) * 5f)
        var cur = newPath(xs[from], ys[from])
        var minX = xs[from]; var maxX = xs[from]; var minY = ys[from]; var maxY = ys[from]
        if (to == from) cur.lineTo(ox + xs[from] + 0.01f, oy + ys[from])
        var px = xs[from]; var py = ys[from]
        for (i in from + 1..to) {
            val raw = pr(i) * 5f
            val nb = if (abs(raw - bucket) > 0.75f) Math.round(raw) else bucket
            if (nb != bucket) { runs += Run(cur, bucket); cur = newPath(px, py); bucket = nb }
            cur.lineTo(ox + xs[i], oy + ys[i]); px = xs[i]; py = ys[i]
            if (px < minX) minX = px; if (px > maxX) maxX = px; if (py < minY) minY = py; if (py > maxY) maxY = py
        }
        runs += Run(cur, bucket)
        runs.sortBy { it.bucket }
        val reach = s.sizeMm * 0.8f + 0.1f
        bounds.set(ox + minX - reach, oy + minY - reach, ox + maxX + reach, oy + maxY + reach)
        val fine = s.sizeMm < 1f
        canvas.saveLayer(bounds, null)
        for (band in 0..1) {
            // The inner band replaces the outer one where they overlap, so it is never doubled.
            paint.xfermode = if (band == 1) src else null
            paint.shader = Grain.rim(band, s.grain, fine)
            for (r in runs) {
                paint.color = rgb or (alpha(r.bucket) shl 24)
                // Narrow rings: no solid core inside a textured outline (owner 2026-12-21).
                paint.strokeWidth = width(r.bucket) * (if (band == 0) 1.07f else 1.0f)
                canvas.drawPath(r.path, paint)
            }
        }
        paint.xfermode = src
        paint.shader = Grain.shader(0.75f, 0.35f + 0.65f * s.grain)
        for (r in runs) {
            paint.color = rgb or (alpha(r.bucket) shl 24)
            paint.strokeWidth = width(r.bucket) * 0.92f
            canvas.drawPath(r.path, paint)
        }
        paint.xfermode = null
        paint.shader = null
        canvas.restore()
    }
}

/**
 * Tileable paper-tooth masks (alpha only, tinted by the paint colour) in surface millimetres.
 * Shaders are immutable after creation, so tile threads share them.
 */
object Grain {
    private const val N = 256
    private const val LEVELS = 6
    private const val GRAIN_STEPS = 4
    /** Millimetres per grain texel. */
    private const val TEXEL_MM = 0.08f

    private val noise: FloatArray by lazy { makeNoise() }
    private val shaders: Array<Array<BitmapShader>> by lazy { Array(GRAIN_STEPS) { g -> Array(LEVELS) { makeShader(it, g) } } }

    private fun makeNoise(): FloatArray {
        val r = Random(11)
        fun lattice(g: Int) = FloatArray(g * g) { r.nextFloat() }
        val coarse = lattice(64); val mid = lattice(128)
        fun sample(l: FloatArray, g: Int, x: Float, y: Float): Float {
            val fx = x * g / N; val fy = y * g / N
            val x0 = floor(fx).toInt(); val y0 = floor(fy).toInt()
            val tx = fx - x0; val ty = fy - y0
            fun v(i: Int, j: Int) = l[((j % g + g) % g) * g + ((i % g + g) % g)]
            val sx = tx * tx * (3 - 2 * tx); val sy = ty * ty * (3 - 2 * ty)
            val a = v(x0, y0) + (v(x0 + 1, y0) - v(x0, y0)) * sx
            val b = v(x0, y0 + 1) + (v(x0 + 1, y0 + 1) - v(x0, y0 + 1)) * sx
            return a + (b - a) * sy
        }
        return FloatArray(N * N) { k ->
            val x = (k % N).toFloat(); val y = (k / N).toFloat()
            (0.45f * sample(coarse, 64, x, y) + 0.35f * sample(mid, 128, x, y) + 0.2f * r.nextFloat()).coerceIn(0f, 1f)
        }
    }

    /** [level] is pressure coverage; [grainStep] how strongly the tooth shows (0 = almost smooth). */
    private fun makeShader(level: Int, grainStep: Int): BitmapShader {
        val threshold = 0.62f - 0.36f * level / (LEVELS - 1)
        val contrast = 0.6f - 0.15f * grainStep // softer edges for less grain
        val floorAlpha = 0.7f * (1f - grainStep / (GRAIN_STEPS - 1f)) // less grain fills the gaps
        val px = ByteArray(N * N)
        for (k in px.indices) {
            val t = ((noise[k] - threshold) / (0.12f / contrast * 0.6f) + 0.5f).coerceIn(0f, 1f)
            px[k] = ((floorAlpha + (1f - floorAlpha) * t) * 255).toInt().toByte()
        }
        val b = Bitmap.createBitmap(N, N, Bitmap.Config.ALPHA_8)
        b.copyPixelsFromBuffer(ByteBuffer.wrap(px))
        return BitmapShader(b, Shader.TileMode.REPEAT, Shader.TileMode.REPEAT).apply {
            setLocalMatrix(Matrix().apply { setScale(TEXEL_MM, TEXEL_MM) })
        }
    }

    /**
     * Hard-edged tooth masks for a crayon-like stroke border (wax and pencil, owner 2026-12-19 and
     * 2026-12-20), with coarser features than the fill grain and no floor, so the border reads as
     * broken wax or graphite on rough paper. [band] 0 is the outer rim, 1 the band inside it. More
     * [grain] covers less of each: at no grain the edge is whole and smooth; at the wax default
     * (0.5) the outer rim is about a third covered. [fine] is for thin pencil lines.
     */
    fun rim(band: Int, grain: Float, fine: Boolean = false): BitmapShader {
        val b = band.coerceIn(0, 1); val st = step5(grain)
        val key = (if (fine) 100 else 0) + b * 10 + st
        return synchronized(masks) {
            masks.getOrPut(key) {
                val g = st / 5f
                val threshold = if (b == 0) 0.30f + 0.50f * g else 0.20f + 0.30f * g
                mask(threshold, 0.05f, 1f, TEXEL_MM * (if (fine) 1.1f else 1.6f), 3.7f, 1.9f)
            }
        }
    }

    /** Grain 0..1 in six steps (0 only at no grain at all). */
    fun step5(grain: Float): Int = if (grain <= 0.004f) 0 else (grain.coerceIn(0f, 1f) * 5f + 0.5f).toInt().coerceIn(1, 5)

    /**
     * A pen or highlighter's edge texture amount as a mask level, 0..10 (TOOL-09). The slider's top
     * gives what half of it used to (owner 2026-12-21: anything above 50% didn't look good), in
     * finer steps so the slider never jumps.
     */
    fun edgeLevel(grain: Float): Int = if (grain <= 0.004f) 0 else (grain.coerceIn(0f, 1f) * 10f + 0.5f).toInt().coerceIn(1, 10)

    private val masks = HashMap<Int, BitmapShader>()

    private fun cached(key: Int, make: () -> BitmapShader): BitmapShader = synchronized(masks) { masks.getOrPut(key, make) }

    /**
     * Specks of ink just beyond a pen or highlighter's edge (TOOL-09): sparse at a little grain,
     * denser at a lot. Paper tooth gives fine flecks, splotchy ink round blobs, dry ink few.
     */
    fun edgeSpeck(texture: InkTexture, step: Int): BitmapShader = cached(1000 + texture.ordinal * 20 + step) {
        val g = step / 20f
        when (texture) {
            InkTexture.TOOTH -> mask(0.68f - 0.12f * g, 0.03f, 1f, TEXEL_MM * 0.7f, 1.3f, 5.1f)
            InkTexture.SPLOTCHY -> mask(0.72f - 0.10f * g, 0.06f, 1f, TEXEL_MM * 4f, 7.7f, 2.3f)
            InkTexture.DRY -> mask(0.80f - 0.06f * g, 0.03f, 1f, TEXEL_MM * 0.8f, 4.4f, 6.6f)
        }
    }

    /** How much of a pen or highlighter's edge band is bitten away (TOOL-09), more with more grain. */
    fun edgeBite(texture: InkTexture, step: Int): BitmapShader = cached(2000 + texture.ordinal * 20 + step) {
        val g = step / 20f
        when (texture) {
            InkTexture.TOOTH -> mask(0.72f - 0.16f * g, 0.04f, 1f, TEXEL_MM * 0.9f, 2.9f, 0.7f)
            InkTexture.SPLOTCHY -> mask(0.64f - 0.16f * g, 0.08f, 1f, TEXEL_MM * 3.5f, 0.3f, 8.1f)
            InkTexture.DRY -> mask(0.62f - 0.22f * g, 0.03f, 1f, TEXEL_MM * 0.7f, 5.5f, 3.3f)
        }
    }

    /** Tiny pale flecks inside a paper-tooth stroke, where fibres stand proud of the ink (TOOL-09). */
    fun flecks(step: Int): BitmapShader = cached(4000 + step) {
        mask(0.80f - 0.06f * step / 20f, 0.03f, 0.55f * step / 20f, TEXEL_MM * 0.6f, 6.3f, 7.9f)
    }

    /** Soft blotches of thinner ink inside a splotchy stroke (TOOL-09), at most about 40% thinner. */
    fun blotch(step: Int): BitmapShader = cached(3000 + step) {
        mask(0.5f, 0.35f, 0.42f * step / 20f, TEXEL_MM * 6f, 9.1f, 4.2f)
    }

    /** An alpha mask: [gain] where the noise is above [threshold], fading over [softness]. */
    private fun mask(threshold: Float, softness: Float, gain: Float, texel: Float, dx: Float, dy: Float): BitmapShader {
        val px = ByteArray(N * N)
        for (k in px.indices) {
            val t = ((noise[k] - threshold) / softness + 0.5f).coerceIn(0f, 1f)
            px[k] = (gain * t * 255).toInt().toByte()
        }
        val b = Bitmap.createBitmap(N, N, Bitmap.Config.ALPHA_8)
        b.copyPixelsFromBuffer(ByteBuffer.wrap(px))
        return BitmapShader(b, Shader.TileMode.REPEAT, Shader.TileMode.REPEAT).apply {
            // Each mask has its own scale and offset so their features never line up.
            setLocalMatrix(Matrix().apply { setScale(texel, texel); postTranslate(dx, dy) })
        }
    }

    /**
     * Makes the masks a stroke in [s] needs, off the UI thread: the first pencil, wax or textured
     * stroke would otherwise wait for them with the pen already down.
     */
    fun warm(s: BrushStyle) {
        when (s.tool) {
            ToolType.PENCIL, ToolType.WAX -> {
                val fine = s.tool == ToolType.PENCIL && s.sizeMm < 1f
                rim(0, s.grain, fine); rim(1, s.grain, fine); shaders
            }
            else -> if (s.texturedEdges) {
                val level = edgeLevel(s.grain)
                edgeSpeck(s.texture, level); edgeBite(s.texture, level); edgeBite(s.texture, (level / 2).coerceAtLeast(1))
                flecks(level); blotch(level)
            }
        }
    }

    private fun step(grain: Float) = (grain.coerceIn(0f, 1f) * (GRAIN_STEPS - 1) + 0.5f).toInt()

    fun edge(grain: Float): BitmapShader = shaders[step(grain)][0]
    fun shader(pressure: Float, grain: Float): BitmapShader = shaders[step(grain)][(pressure.coerceIn(0f, 1f) * (LEVELS - 1) + 0.5f).toInt()]
}
