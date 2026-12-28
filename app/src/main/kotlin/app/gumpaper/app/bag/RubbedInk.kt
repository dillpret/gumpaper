package app.gumpaper.app.bag

import android.graphics.Canvas
import android.graphics.Matrix
import android.graphics.Paint
import android.graphics.RenderNode
import app.gumpaper.core.Id
import app.gumpaper.core.model.BrushStyle
import app.gumpaper.core.model.InkPortion
import app.gumpaper.core.model.ToolType
import app.gumpaper.ink.TileRenderer
import app.gumpaper.ink.saveWholeLayer

/**
 * Ink on the bag while the eraser is on it. Each stroke is recorded once by itself, so when the
 * eraser cuts a few of hundreds, only the pieces it left are drawn anew. They go together as
 * [TileRenderer.draw] puts them: highlighters, wax by how far it builds up, then everything else.
 */
internal class RubbedInk(private val renderer: TileRenderer) {
    private var strokes = HashMap<Id, RenderNode>()
    private val at = Matrix()
    private val back = Matrix()
    private val layer = Paint()

    /** Draws [styled] onto [canvas], a recording whose units are the wearer's millimetres. */
    fun draw(canvas: Canvas, styled: List<Pair<InkPortion, BrushStyle>>, pxPerMm: Float) {
        val now = Matrix().also { @Suppress("DEPRECATION") canvas.getMatrix(it) }
        if (now != at) { strokes.clear(); at.set(now) }
        if (!at.invert(back)) return
        val had = strokes; strokes = HashMap(had.size * 2)
        fun put(ink: List<Pair<InkPortion, BrushStyle>>) = ink.forEach { (p, s) ->
            val node = had[p.id] ?: RenderNode("stroke").apply {
                setClipToBounds(false); setPosition(0, 0, canvas.width, canvas.height)
                val c = beginRecording()
                try { c.concat(at); renderer.drawStroke(c, p, s, pxPerMm.toDouble()) } finally { endRecording() }
            }
            strokes[p.id] = node; canvas.drawRenderNode(node)
        }
        fun together(ink: List<Pair<InkPortion, BrushStyle>>, most: Float) {
            canvas.saveWholeLayer(layer.apply { alpha = (255 * most).toInt() }); put(ink); canvas.restore()
        }
        canvas.save(); canvas.concat(back)
        val (tints, inks) = styled.partition { it.second.isTint }
        val (wax, highlights) = tints.partition { it.second.tool == ToolType.WAX }
        if (highlights.isNotEmpty()) together(highlights, 1f)
        wax.groupBy { it.second.saturationCap }.forEach { (cap, passes) -> together(passes, cap) }
        put(inks)
        canvas.restore()
    }

    fun release() { strokes.clear(); at.reset() }
}
