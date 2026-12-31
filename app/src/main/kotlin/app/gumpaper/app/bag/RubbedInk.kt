package app.gumpaper.app.bag

import android.graphics.Canvas
import android.graphics.Matrix
import android.graphics.Paint
import android.graphics.RenderNode
import app.gumpaper.core.Id
import app.gumpaper.core.bag.LabelInk
import app.gumpaper.ink.saveWholeLayer

/**
 * Ink on the bag while the eraser is on it. A frame costs about the same however much is written
 * there: the lines the eraser hasn't touched stay in recorded runs of [RUN], and only a run that
 * loses a line is put together anew. The pieces a cut leaves are drawn one by one after them.
 *
 * [lookOf] says how a line is drawn, asked once for each. Lines go together as
 * [app.gumpaper.ink.TileRenderer.draw] puts them: each kind of [Look] by itself, in order.
 */
internal class RubbedInk(private val lookOf: (LabelInk.Stroke) -> Look) {
    /**
     * How a line is drawn ([draw], in the wearer's millimetres and with the pixels in one of them), and
     * among which others: those of the lowest [rank] first, and all with the same [layer] through one
     * layer that opaque, or straight on what is there if it is null.
     */
    class Look(val rank: Int, val layer: Float?, val draw: (Canvas, Float) -> Unit)

    private class Line(val stroke: LabelInk.Stroke, val run: Run, val drawn: Drawn) { var touched = false }
    /** One line or piece as recorded. */
    private class Drawn(val look: Look) { val node = RenderNode("stroke").apply { setClipToBounds(false) } }
    private class Run { val lines = ArrayList<Line>(RUN); val node = RenderNode("run").apply { setClipToBounds(false) }; var stale = true }
    private class Piece(val kind: Kind, val drawn: Drawn)
    private class Kind(val rank: Int, val layer: Float?) { val runs = ArrayList<Run>(); val pieces = ArrayList<Piece>(); val isEmpty get() = pieces.isEmpty() && runs.all { it.lines.isEmpty() } }

    /** Lowest rank first, and within one as they came. */
    private val kinds = ArrayList<Kind>()
    /** The lines as they were when the eraser came down, less those it touched. */
    private val whole = ArrayList<Line>()
    private var pieces = HashMap<Id, Piece>()
    private var begun = false
    private val at = Matrix()
    private val back = Matrix()
    private val paint = Paint()

    /** Draws [strokes] onto [canvas], a recording whose units are the wearer's millimetres. */
    fun draw(canvas: Canvas, strokes: List<LabelInk.Stroke>, pxPerMm: Float) {
        val now = Matrix().also { @Suppress("DEPRECATION") canvas.getMatrix(it) }
        if (now != at) { release(); at.set(now) }
        if (!at.invert(back)) return
        if (begun) piecesFrom(strokes, keepWhole(strokes)) else begin(strokes)
        canvas.save(); canvas.concat(back)
        for (k in kinds) if (!k.isEmpty) put(k, canvas, pxPerMm)
        canvas.restore()
    }

    private fun put(k: Kind, canvas: Canvas, pxPerMm: Float) {
        if (k.layer != null) canvas.saveWholeLayer(paint.apply { alpha = (255 * k.layer).toInt() })
        for (r in k.runs) if (r.lines.isNotEmpty()) canvas.drawRenderNode(recorded(r, canvas, pxPerMm))
        for (p in k.pieces) canvas.drawRenderNode(recorded(p.drawn, canvas, pxPerMm))
        if (k.layer != null) canvas.restore()
    }

    private fun begin(strokes: List<LabelInk.Stroke>) {
        begun = true
        for (s in strokes) {
            val look = lookOf(s); val kind = kindOf(look)
            val run = kind.runs.lastOrNull()?.takeIf { it.lines.size < RUN } ?: Run().also { kind.runs += it }
            whole += Line(s, run, Drawn(look)).also { run.lines += it }
        }
    }

    /**
     * Lets go of the lines no longer in [strokes], and answers where its pieces begin: what is whole
     * comes first there, in the same order as ever. Should it ever not, the rest counts as pieces.
     */
    private fun keepWhole(strokes: List<LabelInk.Stroke>): Int {
        var next = 0; var lost = false
        for (l in whole) if (next < strokes.size && strokes[next] === l.stroke) next++ else { l.touched = true; l.run.lines -= l; l.run.stale = true; lost = true }
        if (lost) whole.removeAll { it.touched }
        return next
    }

    private fun piecesFrom(strokes: List<LabelInk.Stroke>, first: Int) {
        val had = pieces; pieces = HashMap(had.size * 2)
        for (k in kinds) k.pieces.clear()
        for (i in first until strokes.size) {
            val s = strokes[i]
            val p = had[s.id] ?: lookOf(s).let { Piece(kindOf(it), Drawn(it)) }
            pieces[s.id] = p; p.kind.pieces += p
        }
    }

    private fun kindOf(look: Look): Kind = kinds.firstOrNull { it.rank == look.rank && it.layer == look.layer } ?: Kind(look.rank, look.layer).also { kinds += it; kinds.sortBy(Kind::rank) }

    private fun recorded(run: Run, canvas: Canvas, pxPerMm: Float): RenderNode = run.node.also { node ->
        if (run.stale || !node.hasDisplayList()) record(node, canvas) { c -> run.lines.forEach { c.drawRenderNode(recorded(it.drawn, canvas, pxPerMm)) } }
        run.stale = false
    }

    /** Android lets go of what is recorded when the view leaves the window: then it is recorded again. */
    private fun recorded(line: Drawn, canvas: Canvas, pxPerMm: Float): RenderNode = line.node.also { node ->
        if (!node.hasDisplayList()) record(node, canvas) { c -> c.concat(at); line.look.draw(c, pxPerMm) }
    }

    private inline fun record(node: RenderNode, canvas: Canvas, draw: (Canvas) -> Unit) {
        node.setPosition(0, 0, canvas.width, canvas.height)
        val c = node.beginRecording()
        try { draw(c) } finally { node.endRecording() }
    }

    fun release() { kinds.clear(); whole.clear(); pieces.clear(); begun = false; at.reset() }

    private companion object { const val RUN = 24 }
}
