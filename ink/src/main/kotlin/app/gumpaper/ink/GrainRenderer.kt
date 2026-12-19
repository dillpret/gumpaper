package app.gumpaper.ink

import android.graphics.Bitmap
import android.graphics.BitmapShader
import android.graphics.Canvas
import android.graphics.Matrix
import android.graphics.Paint
import android.graphics.Path
import android.graphics.Shader
import app.gumpaper.core.StrokePoints
import app.gumpaper.core.model.BrushStyle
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
 *   width, with a visible graphite grain so it never reads as a faint pen (Q1-6).
 *
 * Canvas units are surface millimetres. Not thread-safe: one instance per tile thread.
 */
class GrainRenderer {
    private val paint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE; strokeCap = Paint.Cap.ROUND; strokeJoin = Paint.Join.ROUND
    }
    private val path = Path()

    fun drawWax(canvas: Canvas, s: BrushStyle, pts: StrokePoints, ox: Float, oy: Float) {
        val rgb = s.argb and 0x00FFFFFF
        val xs = pts.xs; val ys = pts.ys
        fun pr(i: Int) = pts.pressure?.get(i) ?: 0.6f
        fun pass(from: Int, to: Int) {
            path.reset(); path.moveTo(ox + xs[from], oy + ys[from])
            if (to == from) path.lineTo(ox + xs[from] + 0.01f, oy + ys[from])
            var sum = 0f
            for (k in from..to) { if (k > from) path.lineTo(ox + xs[k], oy + ys[k]); sum += pr(k) }
            val p = (sum / (to - from + 1)).coerceIn(0f, 1f)
            paint.color = rgb or ((255 * (0.55f + 0.35f * p)).toInt() shl 24)
            // A rough edge, not a smooth outline with texture inside (owner 2026-12-19): the outer
            // rim catches only scattered tooth tops, so the stroke's border is broken and bitten,
            // the next band in catches most of it, and the paper's grain decides the shape.
            paint.shader = Grain.rim(0)
            paint.strokeWidth = s.sizeMm * 1.06f
            canvas.drawPath(path, paint)
            paint.shader = Grain.rim(1)
            paint.strokeWidth = s.sizeMm * 0.92f
            canvas.drawPath(path, paint)
            // ...while the core fills as much of the tooth as the pressure reaches.
            paint.shader = Grain.shader(p, s.grain)
            paint.strokeWidth = s.sizeMm * 0.78f
            canvas.drawPath(path, paint)
        }
        var start = 0
        var ax = xs[0]; var ay = ys[0]; var dx0 = 0f; var dy0 = 0f
        val minRun = s.sizeMm // direction is judged over about one nib width
        for (i in 1 until pts.size) {
            val sx = xs[i] - ax; val sy = ys[i] - ay
            val len = hypot(sx, sy)
            if (len >= minRun) {
                val l0 = hypot(dx0, dy0)
                if (l0 > 0f && (sx * dx0 + sy * dy0) / (len * l0) < -0.3f) { pass(start, i - 1); start = i - 1 }
                dx0 = sx; dy0 = sy; ax = xs[i]; ay = ys[i]
            }
        }
        pass(start, pts.size - 1)
        paint.shader = null
    }

    fun drawPencil(canvas: Canvas, s: BrushStyle, pts: StrokePoints, ox: Float, oy: Float) {
        val rgb = s.argb and 0x00FFFFFF
        val darkest = 0.55f + 0.45f * s.hardness // H stays light, B goes dark
        fun alpha(bucket: Int) = (255 * darkest * (0.3f + 0.7f * bucket / 5f)).toInt().coerceIn(0, 255)
        fun flush(bucket: Int) {
            paint.color = rgb or (alpha(bucket) shl 24)
            paint.strokeWidth = s.sizeMm * (0.85f + 0.3f * bucket / 5f)
            canvas.drawPath(path, paint)
        }
        paint.shader = Grain.shader(0.75f, 0.35f + 0.65f * s.grain)
        val xs = pts.xs; val ys = pts.ys
        fun pr(i: Int) = (pts.pressure?.get(i) ?: 0.5f).coerceIn(0f, 1f)
        path.reset(); path.moveTo(ox + xs[0], oy + ys[0])
        var bucket = Math.round(pr(0) * 5f)
        if (pts.size == 1) { path.lineTo(ox + xs[0] + 0.01f, oy + ys[0]); flush(bucket); paint.shader = null; return }
        var px = xs[0]; var py = ys[0]
        for (i in 1 until pts.size) {
            val raw = pr(i) * 5f
            val nb = if (abs(raw - bucket) > 0.75f) Math.round(raw) else bucket
            if (nb != bucket) { flush(bucket); path.reset(); path.moveTo(ox + px, oy + py); bucket = nb }
            path.lineTo(ox + xs[i], oy + ys[i]); px = xs[i]; py = ys[i]
        }
        flush(bucket)
        paint.shader = null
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

    private val rims: Array<BitmapShader> by lazy { Array(2) { makeRim(it) } }

    /**
     * Hard-edged tooth masks for a wax stroke's border, with coarser features than the fill grain
     * (bites of 0.2 to 0.5 mm) and no floor, so the border reads as broken wax on rough paper.
     * [band] 0 is the outer rim (about a third covered), 1 the band inside it (most of it).
     */
    fun rim(band: Int): BitmapShader = rims[band.coerceIn(0, 1)]

    private fun makeRim(band: Int): BitmapShader {
        val threshold = if (band == 0) 0.58f else 0.38f
        val px = ByteArray(N * N)
        for (k in px.indices) {
            val t = ((noise[k] - threshold) / 0.05f + 0.5f).coerceIn(0f, 1f)
            px[k] = (t * 255).toInt().toByte()
        }
        val b = Bitmap.createBitmap(N, N, Bitmap.Config.ALPHA_8)
        b.copyPixelsFromBuffer(ByteBuffer.wrap(px))
        return BitmapShader(b, Shader.TileMode.REPEAT, Shader.TileMode.REPEAT).apply {
            // Coarser than the fill grain, and offset so its bites do not line up with it.
            setLocalMatrix(Matrix().apply { setScale(TEXEL_MM * 1.6f, TEXEL_MM * 1.6f); postTranslate(3.7f, 1.9f) })
        }
    }

    private fun step(grain: Float) = (grain.coerceIn(0f, 1f) * (GRAIN_STEPS - 1) + 0.5f).toInt()

    fun edge(grain: Float): BitmapShader = shaders[step(grain)][0]
    fun shader(pressure: Float, grain: Float): BitmapShader = shaders[step(grain)][(pressure.coerceIn(0f, 1f) * (LEVELS - 1) + 0.5f).toInt()]
}
