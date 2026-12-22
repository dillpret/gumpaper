package app.gumpaper.app.surface

import android.graphics.Canvas
import android.graphics.Paint
import app.gumpaper.core.Id
import app.gumpaper.core.StrokePoints
import app.gumpaper.core.model.BrushStyle
import app.gumpaper.core.model.DarkPaper
import app.gumpaper.core.model.ToolType
import app.gumpaper.ink.GrainRenderer
import app.gumpaper.ink.Strokes
import androidx.ink.rendering.android.canvas.CanvasStrokeRenderer

/**
 * A stroke still being written that the page or margin draws itself instead of Jetpack Ink's
 * wet layer, because the wet layer sits above everything and cannot draw grain (owner
 * 2026-12-19: "pencil grain doesn't show when wet", "in the margin the wet ink is over the text"):
 *
 * - Highlighters and wax go beneath printed text and ink while wet, exactly where they will dry.
 * - Pencil and wax show their paper grain while wet, drawn by the same [GrainRenderer] as dry ink.
 * - Pens and highlighters with textured edges (TOOL-09) show them while wet, drawn by the same
 *   [app.gumpaper.ink.EdgeTexture] as dry ink.
 * - A rectangular highlighter nib keeps its fixed angle to the paper while wet (Section 9.2): it
 *   is drawn with the very Ink brush its dry stroke uses, never as a path with square caps that
 *   turns with the pen.
 *
 * Points are in the target surface's millimetres. Wet and dry look identical (WU-10).
 */
class WetInk(val surface: Id, val style: BrushStyle) {
    private val xs = ArrayList<Float>(); private val ys = ArrayList<Float>()
    private val ps = ArrayList<Float>(); private val ts = ArrayList<Int>()
    private var t0 = -1L
    private var built: androidx.ink.strokes.Stroke? = null
    private var builtN = -1
    private var builtArgb = 0

    /** Whether this ink goes under the printed text (W1). */
    val under get() = style.isTint

    val isEmpty get() = xs.isEmpty()

    fun add(xMm: Float, yMm: Float, pressure: Float, timeMs: Long) {
        if (xs.isNotEmpty() && xs.last() == xMm && ys.last() == yMm) return
        if (t0 < 0) t0 = timeMs
        xs += xMm; ys += yMm; ps += pressure.coerceIn(0f, 1f); ts += (timeMs - t0).toInt().coerceAtLeast(ts.lastOrNull() ?: 0)
    }

    /** The stroke so far as committed input, in the surface's millimetres. */
    fun input() = app.gumpaper.core.ink.StrokeInput(DoubleArray(xs.size) { xs[it].toDouble() }, DoubleArray(ys.size) { ys[it].toDouble() }, ps.toFloatArray(), ts.toIntArray())

    private fun points() = StrokePoints(xs.toFloatArray(), ys.toFloatArray(), ps.toFloatArray(), ts.toIntArray())

    /** Draws onto [canvas], whose units are the surface's millimetres. Tints go through the caller's under-text layer, on [paperArgb]. */
    fun draw(canvas: Canvas, paperArgb: Int? = null) {
        if (xs.isEmpty()) return
        val pts = points()
        val style = DarkPaper.on(paperArgb, this.style)
        when (style.tool) {
            ToolType.WAX -> {
                // Composited once at the cap, like the dry tile's wax layer (W2).
                cap.alpha = (255 * style.saturationCap).toInt().coerceIn(0, 255)
                canvas.saveLayer(null, cap)
                grain.drawWax(canvas, style, pts, 0f, 0f)
                canvas.restore()
            }
            ToolType.PENCIL -> grain.drawPencil(canvas, style, pts, 0f, 0f)
            else -> {
                if (pts.size < 1) return
                // Built once per new point: tints draw twice a frame (see LiveInk.paperArgb).
                val stroke = built?.takeIf { builtN == xs.size && builtArgb == style.argb } ?: Strokes.build(style, pts).also { built = it; builtN = xs.size; builtArgb = style.argb }
                if (style.texturedEdges) edges.draw(canvas, stroke, style, pts, 0f, 0f) { st -> strokes.draw(canvas, st, canvas.matrix) }
                else strokes.draw(canvas, stroke, canvas.matrix)
            }
        }
    }

    companion object {
        /** Tools whose wet ink the page draws itself instead of Ink's wet layer. */
        fun drawnByPage(s: BrushStyle) = s.isTint || s.tool == ToolType.PENCIL || s.texturedEdges

        private val grain = GrainRenderer()
        private val edges = app.gumpaper.ink.EdgeTexture()
        private val strokes = CanvasStrokeRenderer.create()
        private val cap = Paint()
    }
}
