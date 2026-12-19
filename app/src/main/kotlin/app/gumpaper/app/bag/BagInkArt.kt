package app.gumpaper.app.bag

import android.graphics.Canvas
import app.gumpaper.core.Id
import app.gumpaper.core.MmPoint
import app.gumpaper.core.StrokeCodec
import app.gumpaper.core.StrokePoints
import app.gumpaper.core.bag.LabelInk
import app.gumpaper.core.model.BrushStyle
import app.gumpaper.core.model.InkPortion
import app.gumpaper.ink.Strokes
import app.gumpaper.ink.TileContent
import app.gumpaper.ink.TileRenderer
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

    /**
     * Draws [ink] at 1:1 in the canvas's millimetres, [pxPerMm] screen pixels per millimetre (for
     * the renderer's level of detail), [live] being a stroke still under the pen, if any.
     */
    fun draw(canvas: Canvas, ink: LabelInk, pxPerMm: Float, live: Pair<LabelInk.Stroke, BrushStyle>? = null) {
        val styled = ArrayList<Pair<InkPortion, BrushStyle>>()
        for (s in ink.strokes) {
            val st = s.style?.let(styleOf)
            if (st == null) LabelArt.stroke(canvas, s) else styled += portion(s) to st
        }
        live?.let { (s, st) -> styled += portion(s) to st }
        if (styled.isEmpty()) return
        val b = styled.fold(styled[0].first.bounds) { acc, p -> acc.union(p.first.bounds) }
        renderer.draw(canvas, b, pxPerMm.toDouble(), TileContent(null, styled))
        live?.let { portions.remove(it.first)?.let { p -> meshes.drop(p.id) } }
    }

    private fun portion(s: LabelInk.Stroke): InkPortion = portions.getOrPut(s) {
        val n = s.points
        val x0 = s.xy[0]; val y0 = s.xy[1]
        val pts = StrokePoints(FloatArray(n) { s.xy[it * 2] - x0 }, FloatArray(n) { s.xy[it * 2 + 1] - y0 }, s.pressure, s.timeMs)
        InkPortion(Id.new(), mark, surface, MmPoint(x0.toDouble(), y0.toDouble()), pts.bounds().offset(x0.toDouble(), y0.toDouble()).outset(6.0), StrokeCodec.encode(pts))
    }
}
