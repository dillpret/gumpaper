package app.gumpaper.ink

import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Matrix
import android.graphics.Paint
import android.graphics.RectF
import androidx.ink.geometry.outlinesToPath
import androidx.ink.rendering.android.canvas.CanvasStrokeRenderer
import androidx.ink.strokes.Stroke
import app.gumpaper.core.MmRect
import app.gumpaper.core.StrokeCodec
import app.gumpaper.core.StrokePoints
import app.gumpaper.core.model.BrushStyle
import app.gumpaper.core.model.DarkPaper
import app.gumpaper.core.model.InkPortion
import app.gumpaper.core.model.Outline
import app.gumpaper.core.model.SeeThrough
import app.gumpaper.core.model.ToolType
import kotlin.math.abs
import kotlin.math.ceil
import kotlin.math.max
import kotlin.math.min
import kotlin.math.sqrt

/** Printed or painted content of a surface that is not ink: paper, ruling, scripture. */
interface SurfaceArt {
    /** Paper colour, texture and ruling for [local] (surface millimetres; the canvas maps mm). */
    fun drawPaper(canvas: Canvas, local: MmRect, pxPerMm: Double)
    /** Printed text and other content that sits above tints and below ink (ADR 0017). */
    fun drawPrinted(canvas: Canvas, local: MmRect, pxPerMm: Double) {}
    /** True when [drawPaper] covers every pixel opaquely: tiles are then marked opaque, so the GPU
     *  skips blending them and whatever lies under them. */
    val opaque: Boolean get() = false
    /** The paper's own colour where it has one: tints on dark paper stay dim enough to read over ([app.gumpaper.core.model.DarkPaper]). */
    val paperArgb: Int? get() = null
}

/**
 * Something lying on a surface that is drawn into the surface's own tiles: a clipping, a photo, a
 * sticker. It draws itself whole (shadow, paper, print, its own ink) on top of what is beneath it.
 */
interface LyingArt {
    /**
     * Whether what lies beneath shows through it (OBJECT-22). It is then handed a picture of all
     * that, and draws it filtered as its own paper; ink written on it stays sharp (OBJECT-25).
     */
    val seeThrough: Boolean get() = false
    /** Its place on the surface, with room for its shadow. */
    val area: MmRect
    /**
     * Draws it on [canvas], whose units are the millimetres of the surface it lies on, where it
     * meets [local], at [pxPerMm] device pixels per millimetre.
     */
    fun draw(canvas: Canvas, local: MmRect, pxPerMm: Double, renderer: TileRenderer, beneath: Beneath? = null)
    /** Whether any of it catches the light: its own surface, or ink on it (FINISH-03). */
    val shines: Boolean get() = false
    /**
     * Marks on the shine map [canvas] (the surface's millimetres, [mapPxPerMm] map pixels each) how
     * it catches the light. Asked of everything that lies over something shiny too, as it hides that.
     */
    fun drawShine(canvas: Canvas, mapPxPerMm: Double, art: ShineArt) {}
}

/** Everything under a see-through piece, already drawn: [picture] shows [area] of the surface. */
class Beneath(val picture: Bitmap, val area: MmRect, val pxPerMm: Double,
    /** What shows where the picture is clear, past the page's edge; null: there is no such place. */
    val behindArgb: Int? = null)

/** Where a surface's paper ends: past [paper] only what lies on it and hangs over shows (OBJECT-27), with [behindArgb] behind it. */
class PaperEdge(val paper: MmRect, val behindArgb: Int) {
    fun covers(r: MmRect) = r.minX >= paper.minX && r.minY >= paper.minY && r.maxX <= paper.maxX && r.maxY <= paper.maxY
}

/** Everything a tile needs, gathered off the UI thread. */
class TileContent(
    val art: SurfaceArt?,
    val ink: List<Pair<InkPortion, BrushStyle>>,
    /** The surface's shape when it is not a plain rectangle: everything is clipped to it (ENG-15). */
    val outline: Outline? = null,
    /**
     * Drawn whole on top of this content (its own paper, tints, print and ink): things lying on
     * the surface that cover what is under them, such as a notebook's heading areas.
     */
    val above: TileContent? = null,
    /** What lies on the surface (OBJECT-09), lowest first, drawn over everything else. */
    val lying: List<LyingArt> = emptyList(),
    /** The colour of the paper the ink is on, which tints depend on; null where it has no one colour (a photo). */
    val paperArgb: Int? = art?.paperArgb,
    /** Where the paper ends, when it may be drawn past its edge; null: it is only ever drawn within it. */
    val edge: PaperEdge? = null,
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
    /** How detailed photos are when it differs from the drawing itself (export, EXPORT-03); null: as the drawing needs. */
    val photos: PhotoDetail? = null,
) {
    private val strokes = CanvasStrokeRenderer.create()
    private val grain = GrainRenderer()
    private val edges = EdgeTexture()
    private val finishes = FinishInk()
    private val layer = Paint()
    private val line = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.STROKE; strokeCap = Paint.Cap.ROUND }
    private val matrix = Matrix()

    companion object {
        /** Below this density ink is drawn as polylines instead of Ink meshes. */
        const val POLYLINE_BELOW_PX_PER_MM = 1.5
        /** Below this each stroke is a short bar. */
        const val BAR_BELOW_PX_PER_MM = 0.3
        /** Largest ink picture drawn for a PDF page (an A4 page at 300 dpi is about 8.7 million). */
        const val MAX_PICTURE_PX = 24_000_000.0
        /** How far past a tile what is beneath a see-through piece is drawn: as far as full cloudiness reaches. */
        const val ROUND_MM = SeeThrough.REACH_MM
        /** Largest picture kept whole while see-through pieces are drawn into it; a tile is far smaller. */
        const val MAX_WHOLE_PX = 3_000_000L
    }

    /**
     * Draws [local] of a surface onto any [canvas] whose units are that surface's millimetres, at
     * [pxPerMm] device pixels per millimetre: a screen tile, a whole page bitmap, or later a PDF
     * page (ENG-15, EXPORT-01). Ink outside a shaped surface's outline is hidden, never deleted.
     */
    fun draw(canvas: Canvas, local: MmRect, pxPerMm: Double, content: TileContent) {
        if (!vectorInk && content.lying.any { it.seeThrough && it.area.intersects(local) } && drawThrough(canvas, local, pxPerMm, content)) return
        val shaped = content.outline?.takeIf { !it.isRectangle }
        if (shaped != null) { canvas.save(); canvas.clipPath(shaped.toPath()) }
        drawLayers(canvas, local, pxPerMm, content)
        content.above?.let { drawLayers(canvas, local, pxPerMm, it, content.edge) }
        content.lying.forEachIndexed { i, item ->
            item.draw(canvas, local, pxPerMm, this, if (item.seeThrough) beneath(item, i, local, pxPerMm, content) else null)
        }
        if (shaped != null) canvas.restore()
    }

    /**
     * Draws [content] with see-through pieces in it: into one picture a little larger than
     * [local], in stacking order, so each piece reads what is already there instead of everything
     * beneath it being drawn again (OBJECT-25). A page of washi tape then costs about what a page
     * of stickers does. False when the picture would be too large, as for a whole page in detail.
     */
    private fun drawThrough(canvas: Canvas, local: MmRect, pxPerMm: Double, content: TileContent): Boolean {
        // A whole number of pixels round it, so it goes back on the canvas pixel for pixel.
        val round = ceil(ROUND_MM * pxPerMm).toInt()
        val w = ceil(local.width * pxPerMm - 1e-3).toInt() + 2 * round; val h = ceil(local.height * pxPerMm - 1e-3).toInt() + 2 * round
        if (w.toLong() * h > MAX_WHOLE_PX) return false
        val r = MmRect(local.minX - round / pxPerMm, local.minY - round / pxPerMm, local.minX + (w - round) / pxPerMm, local.minY + (h - round) / pxPerMm)
        val bmp = Bitmap.createBitmap(w, h, Bitmap.Config.ARGB_8888)
        val c = Canvas(bmp)
        c.scale(pxPerMm.toFloat(), pxPerMm.toFloat()); c.translate(-r.minX.toFloat(), -r.minY.toFloat())
        content.outline?.takeIf { !it.isRectangle }?.let { c.clipPath(it.toPath()) }
        drawLayers(c, r, pxPerMm, content)
        content.above?.let { drawLayers(c, r, pxPerMm, it, content.edge) }
        val seen = Beneath(bmp, r, pxPerMm, content.edge?.behindArgb)
        for (item in content.lying) if (item.area.intersects(r)) item.draw(c, r, pxPerMm, this, if (item.seeThrough) seen else null)
        canvas.save()
        canvas.clipRect(local.minX.toFloat(), local.minY.toFloat(), local.maxX.toFloat(), local.maxY.toFloat())
        canvas.drawBitmap(bmp, null, RectF(r.minX.toFloat(), r.minY.toFloat(), r.maxX.toFloat(), r.maxY.toFloat()), picturePaint)
        canvas.restore()
        if (!canvas.isHardwareAccelerated) bmp.recycle()
        return true
    }

    /**
     * What the see-through piece number [index] lies over, within [local] and a little round it so
     * cloudiness is the same on both sides of a tile's edge. Pieces beneath it that are see-through
     * themselves filter what is beneath them first, in stacking order (OBJECT-25).
     */
    private fun beneath(item: LyingArt, index: Int, local: MmRect, pxPerMm: Double, content: TileContent): Beneath? {
        val r = MmRect(max(item.area.minX, local.minX) - ROUND_MM, max(item.area.minY, local.minY) - ROUND_MM,
            min(item.area.maxX, local.maxX) + ROUND_MM, min(item.area.maxY, local.maxY) + ROUND_MM)
        if (r.width <= 2 * ROUND_MM || r.height <= 2 * ROUND_MM) return null
        val k = min(pxPerMm, sqrt(MAX_PICTURE_PX / 3 / (r.width * r.height)))
        val bmp = Bitmap.createBitmap(ceil(r.width * k).toInt().coerceAtLeast(1), ceil(r.height * k).toInt().coerceAtLeast(1), Bitmap.Config.ARGB_8888)
        val c = Canvas(bmp)
        c.scale(k.toFloat(), k.toFloat()); c.translate(-r.minX.toFloat(), -r.minY.toFloat())
        val raster = if (vectorInk) plain else this
        raster.drawLayers(c, r, k, content)
        content.above?.let { raster.drawLayers(c, r, k, it, content.edge) }
        for (i in 0 until index) {
            val under = content.lying[i]
            if (!under.area.intersects(r)) continue
            // Those beneath read what is already drawn here instead of drawing it all again.
            under.draw(c, r, k, raster, if (under.seeThrough) Beneath(bmp, r, k, content.edge?.behindArgb) else null)
        }
        return Beneath(bmp, r, k, content.edge?.behindArgb)
    }

    /** For a PDF, what shows through a piece is a picture, so it is drawn as the screen draws it. */
    private val plain by lazy { TileRenderer(meshes) }

    private fun drawLayers(canvas: Canvas, local: MmRect, pxPerMm: Double, content: TileContent, edge: PaperEdge? = content.edge) {
        if (edge == null || edge.covers(local)) { drawPaperAndInk(canvas, local, pxPerMm, content); return }
        val p = edge.paper
        if (!p.intersects(local)) return
        canvas.save()
        canvas.clipRect(p.minX.toFloat(), p.minY.toFloat(), p.maxX.toFloat(), p.maxY.toFloat())
        drawPaperAndInk(canvas, local, pxPerMm, content)
        canvas.restore()
    }

    private fun drawPaperAndInk(canvas: Canvas, local: MmRect, pxPerMm: Double, content: TileContent) {
        content.art?.drawPaper(canvas, local, pxPerMm)

        val tints = content.ink.filter { it.second.isTint }.map { (p, s) -> p to DarkPaper.on(content.paperArgb, s) }
        if (tints.isNotEmpty()) {
            // Tints build up in layers, which a PDF canvas would flatten at 72 dpi: there they are
            // drawn into a sharp picture first (owner 2026-12-21: PDF ink was pixelated).
            if (vectorInk) rasterized(canvas, local, pxPerMm, tints) { c -> drawTints(c, tints, pxPerMm, vector = false) }
            else drawTints(canvas, tints, pxPerMm, vector = false)
        }

        content.art?.drawPrinted(canvas, local, pxPerMm)

        val inks = content.ink.filter { !it.second.isTint }
        if (inks.isEmpty()) return
        // In a PDF, plain pens stay vector outlines; pencil grain, textured edges and flecks need
        // layers and masks, so that ink is drawn into a 300 dpi picture instead.
        if (vectorInk && inks.any { (_, s) -> s.tool == ToolType.PENCIL || s.texturedEdges || s.finish.flecked })
            rasterized(canvas, local, pxPerMm, inks) { c -> for ((p, s) in inks) drawInk(c, p, s, pxPerMm, vector = false) }
        else for ((p, s) in inks) drawInk(canvas, p, s, pxPerMm, vector = vectorInk)
    }

    private fun drawTints(canvas: Canvas, tints: List<Pair<InkPortion, BrushStyle>>, pxPerMm: Double, vector: Boolean) {
        val highlighters = tints.filter { it.second.tool == ToolType.HIGHLIGHTER }
        if (highlighters.isNotEmpty()) {
            // One layer: a stroke never darkens itself (DISCARD), separate strokes combine (TOOL-04).
            canvas.saveWholeLayer(layer.apply { alpha = 255 })
            highlighters.forEach { (p, s) -> drawInk(canvas, p, s, pxPerMm, vector) }
            canvas.restore()
        }

        // Wax: every pass builds up inside the layer, and the layer is composited at the cap,
        // so however often it is layered it never goes past the cap (W2).
        tints.filter { it.second.tool == ToolType.WAX }.groupBy { it.second.saturationCap }.forEach { (cap, wax) ->
            canvas.saveWholeLayer(layer.apply { alpha = (255 * cap).toInt() })
            wax.forEach { (p, s) -> drawInk(canvas, p, s, pxPerMm, vector) }
            canvas.restore()
        }
        layer.alpha = 255
    }

    private val picturePaint = Paint(Paint.FILTER_BITMAP_FLAG)

    /**
     * Draws [items] with [draw] into a bitmap at [pxPerMm] (capped at [MAX_PICTURE_PX] pixels)
     * covering only where they lie within [local], then that bitmap onto [canvas] in millimetres.
     * For PDF pages: a layer or blend mode on a PDF canvas is flattened at 72 dpi, a picture
     * keeps every pixel it is given.
     */
    private fun rasterized(canvas: Canvas, local: MmRect, pxPerMm: Double, items: List<Pair<InkPortion, BrushStyle>>, draw: (Canvas) -> Unit) {
        var area = MmRect.EMPTY
        for ((p, s) in items) area = area.union(p.bounds.let { b -> val r = Brushes.reachMm(s) + 0.5; MmRect(b.minX - r, b.minY - r, b.maxX + r, b.maxY + r) })
        val r = MmRect(max(area.minX, local.minX), max(area.minY, local.minY), min(area.maxX, local.maxX), min(area.maxY, local.maxY))
        if (r.isEmpty || r.width <= 0.0 || r.height <= 0.0) return
        var k = pxPerMm
        val px = r.width * k * r.height * k
        if (px > MAX_PICTURE_PX) k *= sqrt(MAX_PICTURE_PX / px)
        val w = ceil(r.width * k).toInt().coerceAtLeast(1); val h = ceil(r.height * k).toInt().coerceAtLeast(1)
        val bmp = Bitmap.createBitmap(w, h, Bitmap.Config.ARGB_8888)
        val c = Canvas(bmp)
        c.scale((w / r.width).toFloat(), (h / r.height).toFloat())
        c.translate(-r.minX.toFloat(), -r.minY.toFloat())
        draw(c)
        canvas.drawBitmap(bmp, null, RectF(r.minX.toFloat(), r.minY.toFloat(), r.maxX.toFloat(), r.maxY.toFloat()), picturePaint)
        // Not recycled: a PDF page may read its pixels until the page is finished (as ClipFade's picture).
    }


    /** One stroke by itself, for whoever puts strokes together in the order and layers of [draw]. */
    fun drawStroke(canvas: Canvas, p: InkPortion, s: BrushStyle, pxPerMm: Double) = drawInk(canvas, p, s, pxPerMm, vectorInk)

    private fun drawInk(canvas: Canvas, p: InkPortion, s: BrushStyle, pxPerMm: Double, vector: Boolean) {
        val b = p.bounds
        if (pxPerMm < BAR_BELOW_PX_PER_MM) {
            if (b.width * pxPerMm < 0.6 && b.height * pxPerMm < 0.6) return
            line.color = Brushes.argb(s); line.strokeWidth = max(s.sizeMm, (1.0 / pxPerMm).toFloat())
            val y = ((b.minY + b.maxY) / 2).toFloat()
            canvas.drawLine(b.minX.toFloat(), y, b.maxX.toFloat(), y, line)
            return
        }
        // Most pen ink on a tile is drawn from a mesh that is ready, and needs none of its points.
        val pts by lazy(LazyThreadSafetyMode.NONE) { StrokeCodec.decode(p.points) }
        val ox = p.origin.x.toFloat(); val oy = p.origin.y.toFloat()
        if (pxPerMm < POLYLINE_BELOW_PX_PER_MM) {
            drawPolyline(canvas, pts, ox, oy, s, pxPerMm)
            return
        }
        when (s.tool) {
            ToolType.PENCIL -> grain.drawPencil(canvas, s, pts, ox, oy)
            ToolType.WAX -> grain.drawWax(canvas, s, pts, ox, oy)
            else -> {
                val stroke = meshes.get(p.id, Brushes.argb(s)) { Strokes.build(s, pts) }
                val mesh = { st: Stroke ->
                    if (vector) drawOutlines(canvas, st, ox, oy, s)
                    else {
                        matrix.reset(); matrix.setTranslate(ox, oy)
                        canvas.save(); canvas.concat(matrix)
                        strokes.draw(canvas, st, canvas.matrix)
                        canvas.restore()
                    }
                }
                // Pens and highlighters with grain break up at their sides and ends (TOOL-09).
                val ink = { if (s.texturedEdges) edges.draw(canvas, stroke, s, pts, ox, oy, drawStroke = mesh) else mesh(stroke) }
                if (s.finish.flecked) finishes.draw(canvas, stroke, s, ox, oy, pxPerMm, ink) else ink()
            }
        }
    }

    private val fill = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.FILL }

    private fun drawOutlines(canvas: Canvas, stroke: Stroke, ox: Float, oy: Float, s: BrushStyle) {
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
            if (i < pts.size - 1 && abs(x - px) + abs(y - py) < minGap) continue
            canvas.drawLine(ox + px, oy + py, ox + x, oy + y, line)
            px = x; py = y
        }
    }
}

/** Photos drawn with [pxPerMm] of detail on the page, each taking at most [maxPixels] (EXPORT-03). */
class PhotoDetail(val pxPerMm: Double, val maxPixels: Long)
