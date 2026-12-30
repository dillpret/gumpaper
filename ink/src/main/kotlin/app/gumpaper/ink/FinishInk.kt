package app.gumpaper.ink

import android.graphics.Bitmap
import android.graphics.BitmapShader
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.LinearGradient
import android.graphics.Matrix
import android.graphics.Paint
import android.graphics.Path
import android.graphics.PorterDuff
import android.graphics.PorterDuffXfermode
import android.graphics.RectF
import android.graphics.Shader
import androidx.ink.geometry.outlinesToPath
import androidx.ink.strokes.Stroke
import app.gumpaper.core.model.BrushStyle
import app.gumpaper.core.model.Finish
import java.util.WeakHashMap
import kotlin.random.Random

/**
 * The flecks in glitter and metallic ink and surfaces (FINISH-02). They are tileable textures
 * fixed to the surface's millimetres, like pencil grain, so wet and dry ink have the same flecks
 * in the same places, a partly erased stroke keeps the rest of its own, and a stroke costs one
 * path to fill however many flecks it holds. Each has two forms made from one list: how the flecks
 * look, in white and black over whatever colour they are in, and which way each one faces, for
 * the shine map ([ShineArt]).
 *
 * Shaders never change once made, so tile threads share them.
 */
object Flecks {
    enum class Field(
        internal val perMm2: Float, internal val least: Float, internal val most: Float,
        /** What the flecks look like, each as likely as the others. */
        internal val tints: IntArray,
        /** Laid evenly beneath them. */
        internal val ground: Int,
        /** The lowest of the 127 codes that say which way a fleck faces; how many of [tints] face any way at all. */
        internal val code: Int, internal val facing: Int,
    ) {
        /** Glitter in gel ink: flakes about a tenth to a third of a millimetre across. */
        GLITTER(11f, 0.07f, 0.19f, intArrayOf(0xBFFFFFFF.toInt(), 0x80FFFFFF.toInt(), 0x40FFFFFF, 0x33000000), 0, 129, 4),
        /** Mica in metallic ink: specks almost too fine to see apart. */
        MICA(20f, 0.034f, 0.095f, intArrayOf(0x59FFFFFF, 0x4DFFFFFF, 0x1F000000, 0x1A000000), 0x14FFFFFF, 1, 2),
        /** Glitter over a whole surface, such as tape: larger flakes, further apart. */
        SHEET(2.6f, 0.09f, 0.27f, intArrayOf(0xB3FFFFFF.toInt(), 0x73FFFFFF, 0x33FFFFFF, 0x33000000), 0, 129, 4),
    }

    private const val N = 512
    /** How far a texture goes before it repeats. */
    private const val PERIOD_MM = 25.6f
    private const val BRUSH_MM = 38.4f
    private const val SMALL = N / 4
    private const val MIDDLE = N / 2

    private val made = HashMap<Any, BitmapShader>()
    private inline fun cached(key: Any, make: () -> BitmapShader) = synchronized(made) { made.getOrPut(key, make) }

    /** How many textures there are so far, for tests. */
    val ready: Int get() = synchronized(made) { made.size }

    /** The flecks of [f] for drawing at [pxPerMm], no finer than can be seen so they never shimmer. */
    fun look(f: Field, pxPerMm: Double): Shader = sized(f, when { pxPerMm < 7 -> SMALL; pxPerMm < 13 -> MIDDLE; else -> N })

    private fun sized(f: Field, n: Int): Shader = cached(f to n) { texture(f, n, facing = false) }

    /** Which way each fleck of [f] faces, in the blue channel; black between them. */
    internal fun facing(f: Field): Shader = cached(f) { texture(f, N / 2, facing = true) }

    private fun texture(f: Field, n: Int, facing: Boolean): BitmapShader {
        val b = Bitmap.createBitmap(n, n, Bitmap.Config.ARGB_8888)
        val c = Canvas(b); val k = n / PERIOD_MM; c.scale(k, k)
        val p = Paint().apply { isAntiAlias = !facing }
        c.drawColor(if (facing) Color.BLACK else f.ground)
        val r = Random(f.ordinal + 7)
        val flake = Path()
        repeat((f.perMm2 * PERIOD_MM * PERIOD_MM).toInt()) {
            val x = r.nextFloat() * PERIOD_MM; val y = r.nextFloat() * PERIOD_MM
            val size = f.least + r.nextFloat() * (f.most - f.least)
            val tint = r.nextInt(f.tints.size); val way = f.code + r.nextInt(127); val turn = r.nextFloat() * 6.283f
            if (facing) { if (tint >= f.facing) return@repeat; p.color = Color.rgb(0, 0, way) } else p.color = f.tints[tint]
            // Cut foil has corners; seen this small, six are enough.
            flake.rewind()
            for (i in 0 until 6) {
                val a = turn + i * 1.0472; val px = (size * Math.cos(a)).toFloat(); val py = (size * Math.sin(a)).toFloat()
                if (i == 0) flake.moveTo(px, py) else flake.lineTo(px, py)
            }
            flake.close()
            // One that crosses the texture's edge comes in again at the other side.
            for (dx in -1..1) for (dy in -1..1) {
                val cx = x + dx * PERIOD_MM; val cy = y + dy * PERIOD_MM
                if (cx < -size || cy < -size || cx > PERIOD_MM + size || cy > PERIOD_MM + size) continue
                c.save(); c.translate(cx, cy); c.drawPath(flake, p); c.restore()
            }
        }
        return tiled(b, 1 / k, smooth = !facing)
    }

    /** The fine lines of brushed metal, running along x. */
    private fun brushed(): BitmapShader = cached("brushed") {
        val b = Bitmap.createBitmap(N, N / 4, Bitmap.Config.ARGB_8888)
        val c = Canvas(b); val p = Paint(); val r = Random(23)
        repeat(1500) {
            val x = r.nextInt(N).toFloat(); val y = r.nextInt(N / 4).toFloat(); val l = 20f + r.nextFloat() * 200f
            p.color = if (it % 2 == 0) (8 + r.nextInt(28) shl 24) or 0xFFFFFF else (4 + r.nextInt(17) shl 24)
            c.drawRect(x, y, x + l, y + 1, p); if (x + l > N) c.drawRect(0f, y, x + l - N, y + 1, p)
        }
        tiled(b, BRUSH_MM / N, smooth = true)
    }

    private fun tiled(b: Bitmap, mm: Float, smooth: Boolean) = BitmapShader(b, Shader.TileMode.REPEAT, Shader.TileMode.REPEAT).apply {
        setLocalMatrix(Matrix().apply { setScale(mm, mm) })
        if (Gleam.supported) filterMode = if (smooth) BitmapShader.FILTER_MODE_LINEAR else BitmapShader.FILTER_MODE_NEAREST
    }

    /** Makes what ink in [s] needs, off the UI thread. */
    fun warm(s: BrushStyle) {
        val f = FinishInk.fieldOf(s.finish) ?: return
        // Every size: tiles are drawn at several, and the pen's own frame waits for one that is still being made.
        for (n in intArrayOf(SMALL, MIDDLE, N)) sized(f, n)
        facing(f)
    }

    /**
     * Gives a surface ([area], in the canvas's millimetres at [pxPerMm] pixels each) the still look
     * of [finish]: flakes, or metal brushed along its length. The caller keeps it to the surface.
     */
    fun surface(c: Canvas, area: RectF, finish: Finish, pxPerMm: Double) {
        val p = Paint(Paint.FILTER_BITMAP_FLAG)
        when (finish) {
            Finish.GLITTER -> { p.shader = look(Field.SHEET, pxPerMm); c.drawRect(area, p) }
            Finish.METALLIC -> {
                p.shader = LinearGradient(0f, area.top, 0f, area.bottom, intArrayOf(0x4DFFFFFF, 0x1AFFFFFF, 0x38FFFFFF, 0x1A000000), floatArrayOf(0f, 0.35f, 0.62f, 1f), Shader.TileMode.CLAMP)
                c.drawRect(area, p)
                p.shader = brushed(); c.drawRect(area, p)
            }
            Finish.MATTE, Finish.GLOSSY -> Unit
        }
    }
}

/**
 * Draws ink that has flecks in it, the same way wet and dry. The ink itself stays flat: no shading
 * along its sides, which made strokes look like tubes (FINISH-02). Not thread-safe: one per
 * drawing thread.
 */
class FinishInk {
    private val paint = Paint(Paint.ANTI_ALIAS_FLAG or Paint.FILTER_BITMAP_FLAG)
    private val atop = PorterDuffXfermode(PorterDuff.Mode.SRC_ATOP)
    private val outlines = WeakHashMap<Stroke, Path>()
    private val placed = Path()
    private val bounds = RectF()

    /**
     * Draws [stroke] with [ink], then its flecks. It lies at ([ox], [oy]) of a canvas in the
     * surface's millimetres, [pxPerMm] pixels each.
     */
    fun draw(canvas: Canvas, stroke: Stroke, s: BrushStyle, ox: Float, oy: Float, pxPerMm: Double, ink: () -> Unit) {
        val field = fieldOf(s.finish)
        if (field == null) { ink(); return }
        paint.shader = Flecks.look(field, pxPerMm)
        paint.alpha = Brushes.argb(s) ushr 24
        if (!s.texturedEdges) {
            ink()
            canvas.drawPath(outline(stroke, ox, oy), paint)
            return
        }
        // Edges that are bitten into and speckled beyond: flecks go only where there is ink.
        val box = stroke.shape.computeBoundingBox() ?: return
        bounds.set(box.xMin + ox - EDGE_MM, box.yMin + oy - EDGE_MM, box.xMax + ox + EDGE_MM, box.yMax + oy + EDGE_MM)
        canvas.saveLayer(bounds, null)
        ink()
        paint.alpha = 255; paint.xfermode = atop
        canvas.drawRect(bounds, paint)
        paint.xfermode = null
        canvas.restore()
    }

    /** The shape of [stroke] at ([ox], [oy]); good until the next call. */
    fun outline(stroke: Stroke, ox: Float, oy: Float): Path {
        placed.set(outlines.getOrPut(stroke) { Path().also { for (g in 0 until stroke.shape.getRenderGroupCount()) it.addPath(stroke.shape.outlinesToPath(g)) } })
        placed.offset(ox, oy)
        return placed
    }

    companion object {
        private const val EDGE_MM = 1.3f
        fun fieldOf(f: Finish): Flecks.Field? = when (f) { Finish.GLITTER -> Flecks.Field.GLITTER; Finish.METALLIC -> Flecks.Field.MICA; else -> null }
    }
}
