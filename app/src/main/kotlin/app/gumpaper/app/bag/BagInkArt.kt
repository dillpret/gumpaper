package app.gumpaper.app.bag

import android.graphics.Canvas
import android.graphics.Paint
import app.gumpaper.app.surface.MovingPart
import app.gumpaper.core.Id
import app.gumpaper.core.MmPoint
import app.gumpaper.core.StrokeCodec
import app.gumpaper.core.StrokePoints
import app.gumpaper.core.bag.LabelInk
import app.gumpaper.core.model.BrushStyle
import app.gumpaper.core.model.InkPortion
import app.gumpaper.core.model.ToolType
import app.gumpaper.ink.Strokes
import app.gumpaper.ink.TileContent
import app.gumpaper.ink.TileRenderer
import app.gumpaper.ink.saveWholeLayer
import java.util.WeakHashMap

/**
 * Draws ink written straight on the bag (owner, 2026-12-19): on tabs, divider faces, name tapes
 * and covers. Strokes that carry a tool's look go through the same renderer as pages, so pencil
 * grain, wax texture and highlighter tint look as they do on paper; plain strokes (starter tab
 * pictures, old pad labels) are drawn as round lines. Canvas units are the owner's millimetres.
 */
class BagInkArt(private val meshes: Strokes.MeshCache, private val styleOf: (Id) -> BrushStyle?) {
    private val renderer = TileRenderer(meshes)
    private val portions = WeakHashMap<LabelInk.Stroke, InkPortion>()
    private val mark = Id.of(0x6261_6749_6E6BL, 1L)
    private val surface = Id.of(0x6261_6749_6E6BL, 2L)

    /** Draws [ink] at 1:1 in the canvas's millimetres, [pxPerMm] screen pixels per millimetre (for the renderer's level of detail). */
    fun draw(canvas: Canvas, ink: LabelInk, pxPerMm: Float) = render(canvas, plainFirst(canvas, ink), pxPerMm)

    /** The same while the eraser is cutting it ([RubbedInk]), until [release]. */
    fun drawRubbed(canvas: Canvas, ink: LabelInk, pxPerMm: Float) {
        if (canvas.isHardwareAccelerated) rubbed.draw(canvas, ink.strokes, pxPerMm) else draw(canvas, ink, pxPerMm)
    }

    /** The order of [render], after [plainFirst]: highlighters, wax by how far it builds up, then everything else. */
    private val rubbed = RubbedInk { s ->
        val style = s.style?.let(styleOf)
        if (style == null) RubbedInk.Look(0, null) { c, _ -> LabelArt.stroke(c, s) }
        else {
            val portion = portion(s); val (rank, layer) = when (style.tool) { ToolType.HIGHLIGHTER -> 1 to 1f; ToolType.WAX -> 2 to style.saturationCap; else -> 3 to null }
            RubbedInk.Look(rank, layer) { c, pxPerMm -> renderer.drawStroke(c, portion, style, pxPerMm.toDouble()) }
        }
    }

    /** Draws the strokes with no tool's look, and answers the others with theirs. */
    private fun plainFirst(canvas: Canvas, ink: LabelInk): List<Pair<InkPortion, BrushStyle>> {
        val styled = ArrayList<Pair<InkPortion, BrushStyle>>()
        for (s in ink.strokes) {
            val st = s.style?.let(styleOf)
            if (st == null) LabelArt.stroke(canvas, s) else styled += portion(s) to st
        }
        return styled
    }

    private fun render(canvas: Canvas, styled: List<Pair<InkPortion, BrushStyle>>, pxPerMm: Float) {
        if (styled.isEmpty()) return
        val b = styled.fold(styled[0].first.bounds) { acc, p -> acc.union(p.first.bounds) }
        renderer.draw(canvas, b, pxPerMm.toDouble(), TileContent(null, styled))
    }

    /**
     * Draws [ink] with [line] where a line in [style] dries among it, in the renderer's own order:
     * highlighters, then wax by how far it builds up, then everything else. So [ink] can stay as it
     * is drawn while the line, drawn by [drawLine], goes on, until [release].
     */
    fun drawAround(canvas: Canvas, ink: LabelInk, pxPerMm: Float, style: BrushStyle, line: (Canvas) -> Unit) {
        val styled = plainFirst(canvas, ink); inUse = 0
        if (!style.isTint) { keep(canvas, styled, pxPerMm); line(canvas); return }
        val (highlights, over) = styled.partition { it.second.tool == ToolType.HIGHLIGHTER }
        keep(canvas, highlights, pxPerMm)
        if (style.tool != ToolType.WAX) { line(canvas); keep(canvas, over, pxPerMm); return }
        val (wax, rest) = over.partition { it.second.tool == ToolType.WAX }
        val byCap = wax.groupBy { it.second.saturationCap }
        for ((cap, passes) in byCap) if (cap == style.saturationCap) waxLayer(canvas, passes, pxPerMm, cap, line) else keep(canvas, passes, pxPerMm)
        if (style.saturationCap !in byCap) waxLayer(canvas, emptyList(), pxPerMm, style.saturationCap, line)
        keep(canvas, rest, pxPerMm)
    }

    /** Every pass builds up in one layer, the line's too, and the layer goes on at the cap (W2). */
    private fun waxLayer(canvas: Canvas, passes: List<Pair<InkPortion, BrushStyle>>, pxPerMm: Float, cap: Float, line: (Canvas) -> Unit) {
        canvas.saveWholeLayer(layer.apply { alpha = (255 * cap).toInt() })
        keep(canvas, passes.map { (p, s) -> p to s.copy(saturationCap = 1f) }, pxPerMm)
        line(canvas)
        canvas.restore()
    }
    private val layer = Paint()

    /** Draws [styled], which stays while the line goes on: as a ready picture once it is more than a few strokes. */
    private fun keep(canvas: Canvas, styled: List<Pair<InkPortion, BrushStyle>>, pxPerMm: Float) {
        if (styled.size < WORTH_KEEPING) { render(canvas, styled, pxPerMm); return }
        if (inUse == kept.size) kept += MovingPart("ink beside the line", picture = true)
        kept[inUse++].place(canvas) { c -> render(c, styled, pxPerMm) }
    }
    private val kept = ArrayList<MovingPart>()
    private var inUse = 0

    /** The pen or eraser is up: frees what was kept meanwhile. */
    fun release() { rubbed.release(); kept.forEach { it.release() }; kept.clear() }

    private companion object { const val WORTH_KEEPING = 24 }

    /** Draws the line under the pen, on its own, at its place in [drawAround]. */
    fun drawLine(canvas: Canvas, line: LiveLine, pxPerMm: Float) {
        val grained = line.style.tool == ToolType.PENCIL || line.style.tool == ToolType.WAX
        // In grain a whole line costs little, and wax must build up with what is there already.
        if (grained) render(canvas, listOf(build(line.stroke) to line.style.copy(saturationCap = 1f)), pxPerMm)
        else line.wet.draw(canvas, pxPerMm = pxPerMm.toDouble())
    }

    /** [ink] as a page's renderer draws it, for things that carry ink of their own (DecorArt). */
    fun portions(ink: LabelInk): List<Pair<InkPortion, BrushStyle>> = ink.strokes.mapNotNull { s -> s.style?.let(styleOf)?.let { style ->
        // A line on a thing that was made smaller or larger is as wide as it says, not as its tool draws.
        portion(s) to if (style.sizeMm == s.widthMm) style else style.copy(sizeMm = s.widthMm)
    } }

    private fun portion(s: LabelInk.Stroke): InkPortion = portions.getOrPut(s) { build(s) }

    private fun build(s: LabelInk.Stroke): InkPortion {
        val n = s.points
        val x0 = s.xy[0]; val y0 = s.xy[1]
        val pts = StrokePoints(FloatArray(n) { s.xy[it * 2] - x0 }, FloatArray(n) { s.xy[it * 2 + 1] - y0 }, s.pressure, s.timeMs)
        return InkPortion(Id.new(), mark, surface, MmPoint(x0.toDouble(), y0.toDouble()), pts.bounds().offset(x0.toDouble(), y0.toDouble()).outset(6.0), StrokeCodec.encode(pts))
    }
}
