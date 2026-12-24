package app.gumpaper.app.surface

import android.graphics.Canvas
import android.graphics.Paint
import android.graphics.Path
import android.graphics.RectF
import androidx.ink.rendering.android.canvas.CanvasStrokeRenderer
import androidx.ink.strokes.Stroke
import app.gumpaper.core.Id
import app.gumpaper.core.StrokePoints
import app.gumpaper.core.ink.StrokeInput
import app.gumpaper.core.model.BrushStyle
import app.gumpaper.core.model.DarkPaper
import app.gumpaper.core.model.ToolType
import app.gumpaper.ink.EdgeTexture
import app.gumpaper.ink.FinishInk
import app.gumpaper.ink.GrainRenderer
import app.gumpaper.ink.Strokes

/**
 * A stroke still being written that the page or margin draws itself instead of Jetpack Ink's
 * wet layer, because the wet layer sits above everything and cannot draw grain (owner
 * 2026-12-19: "pencil grain doesn't show when wet", "in the margin the wet ink is over the text"):
 *
 * - Highlighters and wax go beneath printed text and ink while wet, exactly where they will dry.
 * - Pencil and wax show their paper grain while wet, drawn by the same [GrainRenderer] as dry ink.
 * - Pens and highlighters with textured edges (TOOL-09) show them while wet, drawn by the same
 *   [EdgeTexture] as dry ink.
 * - Metallic and glitter pens show their flecks while wet, where they will lie when dry (FINISH-02).
 * - A rectangular highlighter nib keeps its fixed angle to the paper while wet (Section 9.2): it
 *   is drawn with the very Ink brush its dry stroke uses, never as a path with square caps that
 *   turns with the pen.
 *
 * Points are in the target surface's millimetres. Wet and dry look identical (WU-10).
 */
class WetInk(val surface: Id, val style: BrushStyle) {
    // The pen's own points, then [tail] predicted ones that only show until the real ones arrive.
    private var xs = FloatArray(256); private var ys = FloatArray(256)
    private var ps = FloatArray(256); private var ts = IntArray(256)
    private var n = 0
    private var tail = 0
    private var t0 = -1L
    private var minX = Float.MAX_VALUE; private var minY = Float.MAX_VALUE
    private var maxX = -Float.MAX_VALUE; private var maxY = -Float.MAX_VALUE

    /** Counts changes, so what was built from the points is built once for each. */
    private var version = 0
    private var built: Stroke? = null
    private var builtVersion = -1
    private var builtArgb = 0

    /** Whether this ink goes under the printed text (W1). */
    val under get() = style.isTint

    val isEmpty get() = n == 0

    /** Where it may show, in the surface's millimetres, or null for anywhere the surface draws. */
    var clip: Path? = null

    fun add(xMm: Float, yMm: Float, pressure: Float, timeMs: Long) {
        if (tail > 0) { tail = 0; version++ }
        if (n > 0 && xs[n - 1] == xMm && ys[n - 1] == yMm) return
        if (t0 < 0) t0 = timeMs
        put(n, xMm, yMm, pressure, timeMs)
        n++; version++
    }

    /**
     * Adds a point where the pen is expected to be when this frame shows, after all real ones. It
     * is drawn, never kept: the next real point replaces every predicted one.
     */
    fun addPredicted(xMm: Float, yMm: Float, pressure: Float, timeMs: Long) {
        val end = n + tail
        if (end == 0 || (xs[end - 1] == xMm && ys[end - 1] == yMm)) return
        put(end, xMm, yMm, pressure, timeMs)
        tail++; version++
    }

    /** The pen lifted: no more points come, so the stroke takes the shape it dries in. */
    fun finish() { tail = 0; version++ }

    private fun put(i: Int, x: Float, y: Float, pressure: Float, timeMs: Long) {
        if (i == xs.size) { xs = xs.copyOf(2 * i); ys = ys.copyOf(2 * i); ps = ps.copyOf(2 * i); ts = ts.copyOf(2 * i) }
        xs[i] = x; ys[i] = y; ps[i] = pressure.coerceIn(0f, 1f)
        ts[i] = (timeMs - t0).toInt().coerceAtLeast(if (i > 0) ts[i - 1] else 0)
        minX = minOf(minX, x); minY = minOf(minY, y); maxX = maxOf(maxX, x); maxY = maxOf(maxY, y)
    }

    /** The stroke so far as committed input, in the surface's millimetres. */
    fun input() = input(n)
    /** The same with the points the pen is expected to pass next: to draw, never to keep. */
    fun inputAhead() = input(n + tail)
    private fun input(n: Int) = StrokeInput(DoubleArray(n) { xs[it].toDouble() }, DoubleArray(n) { ys[it].toDouble() }, ps.copyOf(n), ts.copyOf(n))

    private fun points(from: Int, to: Int) = StrokePoints(xs.copyOfRange(from, to), ys.copyOfRange(from, to), ps.copyOfRange(from, to), ts.copyOfRange(from, to))

    /**
     * Sets [out] to where the stroke may draw, in the surface's millimetres. Layers are kept to it:
     * one the size of the screen costs the tablet a good part of a frame, and a stroke needs one or two.
     */
    fun boundsTo(out: RectF) {
        val reach = style.sizeMm * 1.1f + 1.5f
        out.set(minX - reach, minY - reach, maxX + reach, maxY + reach)
    }

    /** Draws onto [canvas], whose units are the surface's millimetres. Tints go through the caller's under-text layer, on [paperArgb]. */
    fun draw(canvas: Canvas, paperArgb: Int? = null, pxPerMm: Double = 10.0) {
        if (n == 0) return
        val style = DarkPaper.on(paperArgb, this.style)
        when (style.tool) {
            ToolType.WAX -> {
                // Composited once at the cap, like the dry tile's wax layer (W2).
                cap.alpha = (255 * style.saturationCap).toInt().coerceIn(0, 255)
                boundsTo(area)
                canvas.saveLayer(area, cap)
                grain.drawWax(canvas, style, points(0, n + tail), 0f, 0f)
                canvas.restore()
            }
            ToolType.PENCIL -> grain.drawPencil(canvas, style, points(0, n + tail), 0f, 0f)
            else -> {
                val pts = points(0, n + tail)
                // Built whole, as the dry stroke is: Ink's own growing stroke (InProgressStroke) came out
                // a different shape. Built once per new point: tints draw twice a frame (see LiveInk.paperArgb).
                val stroke = built?.takeIf { builtVersion == version && builtArgb == style.argb } ?: Strokes.build(style, pts).also { built = it; builtVersion = version; builtArgb = style.argb }
                val ink = {
                    if (style.texturedEdges) edges.draw(canvas, stroke, style, pts, 0f, 0f) { st -> strokes.draw(canvas, st, canvas.matrix) }
                    else strokes.draw(canvas, stroke, canvas.matrix)
                }
                if (style.finish.flecked) finishes.draw(canvas, stroke, style, 0f, 0f, pxPerMm, ink) else ink()
            }
        }
    }

    companion object {
        /** Tools whose wet ink the page draws itself instead of Ink's wet layer. */
        fun drawnByPage(s: BrushStyle) = s.isTint || s.tool == ToolType.PENCIL || s.texturedEdges || s.finish.flecked

        /** The finished [stroke] of Ink's wet layer, whose points are [input], for the surface to go on drawing. */
        fun finished(surface: Id, style: BrushStyle, input: StrokeInput, stroke: Stroke) = WetInk(surface, style).apply {
            for (i in 0 until input.size) add(input.xs[i].toFloat(), input.ys[i].toFloat(), input.pressure?.get(i) ?: 0.5f, input.timeMs?.get(i)?.toLong() ?: 0L)
            built = stroke; builtVersion = version; builtArgb = style.argb
        }

        private val grain = GrainRenderer()
        private val edges = EdgeTexture()
        private val finishes = FinishInk()
        private val strokes = CanvasStrokeRenderer.create()
        private val cap = Paint()
        private val area = RectF()
    }
}
