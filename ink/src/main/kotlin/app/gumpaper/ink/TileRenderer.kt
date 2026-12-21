package app.gumpaper.ink

import android.graphics.Canvas
import android.graphics.Paint
import androidx.ink.geometry.outlinesToPath
import androidx.ink.rendering.android.canvas.CanvasStrokeRenderer
import app.gumpaper.core.MmRect
import app.gumpaper.core.StrokeCodec
import app.gumpaper.core.StrokePoints
import app.gumpaper.core.model.BrushStyle
import app.gumpaper.core.model.InkPortion
import app.gumpaper.core.model.ToolType
import kotlin.math.max

/** Printed or painted content of a surface that is not ink: paper, ruling, scripture. */
interface SurfaceArt {
    /** Paper colour, texture and ruling for [local] (surface millimetres; the canvas maps mm). */
    fun drawPaper(canvas: Canvas, local: MmRect, pxPerMm: Double)
    /** Printed text and other content that sits above tints and below ink (ADR 0017). */
    fun drawPrinted(canvas: Canvas, local: MmRect, pxPerMm: Double) {}
    /** True when [drawPaper] covers every pixel opaquely: tiles are then marked opaque, so the GPU
     *  skips blending them and whatever lies under them. */
    val opaque: Boolean get() = false
}

/** Everything a tile needs, gathered off the UI thread. */
class TileContent(
    val art: SurfaceArt?,
    val ink: List<Pair<InkPortion, BrushStyle>>,
    /** The surface's shape when it is not a plain rectangle: everything is clipped to it (ENG-15). */
    val outline: app.gumpaper.core.model.Outline? = null,
)

/**
 * Draws one tile in the fixed order paper, highlighters, wax, printed text, pen and pencil ink
 * (ADR 0017), so tints never reduce the contrast of scripture or ink. Canvas units are surface
 * millimetres. One instance per tile thread.
 */
class TileRenderer(
    private val meshes: Strokes.MeshCache,
    /**
     * Draw pens and highlighters as filled outline paths instead of through Ink's renderer, for
     * PDF export (EXPORT-01, EXPORT-03): a PDF canvas must get vector paths, and Ink could pick
     * its mesh drawing, which a PDF cannot hold. The outlines are the ones Ink fills itself on a
     * software canvas, so the result looks the same.
     */
    val vectorInk: Boolean = false,
) {
    private val strokes = CanvasStrokeRenderer.create()
    private val grain = GrainRenderer()
    private val edges = EdgeTexture()
    private val layer = Paint()
    private val line = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.STROKE; strokeCap = Paint.Cap.ROUND }
    private val matrix = android.graphics.Matrix()

    companion object {
        /** Below this density ink is drawn as polylines instead of Ink meshes. */
        const val POLYLINE_BELOW_PX_PER_MM = 1.5
        /** Below this each stroke is a short bar. */
        const val BAR_BELOW_PX_PER_MM = 0.3
    }

    /**
     * Draws [local] of a surface onto any [canvas] whose units are that surface's millimetres, at
     * [pxPerMm] device pixels per millimetre: a screen tile, a whole page bitmap, or later a PDF
     * page (ENG-15, EXPORT-01). Ink outside a shaped surface's outline is hidden, never deleted.
     */
    fun draw(canvas: Canvas, local: MmRect, pxPerMm: Double, content: TileContent) {
        val shaped = content.outline?.takeIf { !it.isRectangle }
        if (shaped != null) { canvas.save(); canvas.clipPath(shaped.toPath()) }
        drawLayers(canvas, local, pxPerMm, content)
        if (shaped != null) canvas.restore()
    }

    private fun drawLayers(canvas: Canvas, local: MmRect, pxPerMm: Double, content: TileContent) {
        content.art?.drawPaper(canvas, local, pxPerMm)

        val highlighters = content.ink.filter { it.second.tool == ToolType.HIGHLIGHTER }
        if (highlighters.isNotEmpty()) {
            // One layer: a stroke never darkens itself (DISCARD), separate strokes combine (TOOL-04).
            canvas.saveLayer(null, layer.apply { alpha = 255 })
            highlighters.forEach { (p, s) -> drawInk(canvas, p, s, pxPerMm) }
            canvas.restore()
        }

        // Wax: every pass builds up inside the layer, and the layer is composited at the cap,
        // so however often it is layered it never goes past the cap (W2).
        content.ink.filter { it.second.tool == ToolType.WAX }.groupBy { it.second.saturationCap }.forEach { (cap, wax) ->
            canvas.saveLayer(null, layer.apply { alpha = (255 * cap).toInt() })
            wax.forEach { (p, s) -> drawInk(canvas, p, s, pxPerMm) }
            canvas.restore()
        }
        layer.alpha = 255

        content.art?.drawPrinted(canvas, local, pxPerMm)

        for ((p, s) in content.ink) if (!s.isTint) drawInk(canvas, p, s, pxPerMm)
    }

    private fun drawInk(canvas: Canvas, p: InkPortion, s: BrushStyle, pxPerMm: Double) {
        val b = p.bounds
        if (pxPerMm < BAR_BELOW_PX_PER_MM) {
            if (b.width * pxPerMm < 0.6 && b.height * pxPerMm < 0.6) return
            line.color = Brushes.argb(s); line.strokeWidth = max(s.sizeMm, (1.0 / pxPerMm).toFloat())
            val y = ((b.minY + b.maxY) / 2).toFloat()
            canvas.drawLine(b.minX.toFloat(), y, b.maxX.toFloat(), y, line)
            return
        }
        val pts = StrokeCodec.decode(p.points)
        val ox = p.origin.x.toFloat(); val oy = p.origin.y.toFloat()
        if (pxPerMm < POLYLINE_BELOW_PX_PER_MM) {
            drawPolyline(canvas, pts, ox, oy, s, pxPerMm)
            return
        }
        when (s.tool) {
            ToolType.PENCIL -> grain.drawPencil(canvas, s, pts, ox, oy)
            ToolType.WAX -> grain.drawWax(canvas, s, pts, ox, oy)
            else -> {
                val stroke = meshes.get(p.id) { Strokes.build(s, pts) }
                val mesh = { st: androidx.ink.strokes.Stroke ->
                    if (vectorInk) drawOutlines(canvas, st, ox, oy, s)
                    else {
                        matrix.reset(); matrix.setTranslate(ox, oy)
                        canvas.save(); canvas.concat(matrix)
                        strokes.draw(canvas, st, canvas.matrix)
                        canvas.restore()
                    }
                }
                // Pens and highlighters with grain break up at their sides and ends (TOOL-09).
                if (s.texturedEdges) edges.draw(canvas, stroke, s, pts, ox, oy, mesh) else mesh(stroke)
            }
        }
    }

    private val fill = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.FILL }

    private fun drawOutlines(canvas: Canvas, stroke: androidx.ink.strokes.Stroke, ox: Float, oy: Float, s: BrushStyle) {
        fill.color = Brushes.argb(s)
        canvas.save(); canvas.translate(ox, oy)
        for (g in 0 until stroke.shape.getRenderGroupCount()) canvas.drawPath(stroke.shape.outlinesToPath(g), fill)
        canvas.restore()
    }

    private fun drawPolyline(canvas: Canvas, pts: StrokePoints, ox: Float, oy: Float, s: BrushStyle, pxPerMm: Double) {
        line.color = Brushes.argb(s)
        line.strokeWidth = max(s.sizeMm * 0.8f, (0.8 / pxPerMm).toFloat())
        if (pts.size == 1) { canvas.drawPoint(ox + pts.xs[0], oy + pts.ys[0], line); return }
        // Skip points closer than about a pixel.
        val minGap = (1.0 / pxPerMm).toFloat()
        var px = pts.xs[0]; var py = pts.ys[0]
        for (i in 1 until pts.size) {
            val x = pts.xs[i]; val y = pts.ys[i]
            if (i < pts.size - 1 && kotlin.math.abs(x - px) + kotlin.math.abs(y - py) < minGap) continue
            canvas.drawLine(ox + px, oy + py, ox + x, oy + y, line)
            px = x; py = y
        }
    }
}
