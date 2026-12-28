package app.gumpaper.ink

import android.graphics.Bitmap
import android.graphics.Canvas
import app.gumpaper.core.StrokePoints
import app.gumpaper.core.model.BrushStyle
import java.util.concurrent.LinkedBlockingQueue
import java.util.concurrent.ThreadPoolExecutor
import java.util.concurrent.TimeUnit
import kotlin.math.floor

/**
 * A pencil or wax stroke still being written. Shading back and forth makes one very long stroke,
 * and drawing all of it every frame got slower the longer the pen stayed down. A pass that has
 * turned back never changes ([GrainRenderer.Cutter]), so passes are drawn once into pictures on a
 * worker, and a frame draws those and the few passes since. Short strokes never get that far.
 *
 * The passes and their order are the same either way, so the look is too. One UI thread.
 */
class WetGrain(private val style: BrushStyle) {
    /** Where the surface lies on the screen's pixels: [k] pixels a millimetre, its corner [fx], [fy] of a pixel in. */
    data class Grid(val k: Float, val fx: Float, val fy: Float) {
        companion object {
            /** Of a surface drawn upright by screen = (mm - [ox], [oy]) * [k]. */
            fun of(k: Float, ox: Double, oy: Double): Grid { val x = ox * k; val y = oy * k; return Grid(k, (x - floor(x)).toFloat(), (y - floor(y)).toFloat()) }
        }
    }

    /** The first [count] passes in [style] (its colour depends on the paper), as squares of [PX] pixels. Never drawn on once handed over. */
    private class Kept(val grid: Grid, val style: BrushStyle, val count: Int, val squares: Map<Long, Bitmap>)

    /** The last point of each pass that has turned back: the next starts on it. */
    private var ends = IntArray(16); private var closed = 0
    private val cut = GrainRenderer.Cutter(style)
    private val ahead = GrainRenderer.Cutter(style)
    private var seen = 0

    @Volatile private var kept: Kept? = null
    @Volatile private var drawing = false

    private fun startOf(pass: Int) = if (pass == 0) 0 else ends[pass - 1]

    /** Passes drawn already and used by the last frame, for tests. */
    var reused = 0
        private set

    /**
     * Draws the stroke's [n] real points and what is [total] with the predicted ones, in [shown]
     * (this stroke's style on its paper). [points] copies out a range of them. Without a [grid] all
     * of it is drawn afresh.
     */
    fun draw(canvas: Canvas, renderer: GrainRenderer, shown: BrushStyle, xs: FloatArray, ys: FloatArray, n: Int, total: Int, grid: Grid?, points: (Int, Int) -> StrokePoints) {
        close(xs, ys, n)
        val ready = kept?.takeIf { it.grid == grid && it.style == shown }
        val from = ready?.count ?: 0
        reused = from
        if (ready != null) show(canvas, ready)
        val first = startOf(from)
        val pts = points(first, total)
        for (p in from until closed) renderer.drawPass(canvas, shown, pts, startOf(p) - first, ends[p] - first)
        // The pass under the pen; where the pen is expected next may turn back too.
        var start = startOf(closed)
        ahead.set(cut)
        for (i in n until total) if (ahead.turns(xs[i], ys[i], i == 0)) { renderer.drawPass(canvas, shown, pts, start - first, i - 1 - first); start = i - 1 }
        renderer.drawPass(canvas, shown, pts, start - first, total - 1 - first)

        if (grid == null || drawing || closed == from || startOf(closed) - first < WORTH_POINTS) return
        val count = closed; val all = ends.copyOf(count); val settled = points(first, startOf(closed) + 1)
        drawing = true
        worker.execute { try { kept = keep(ready, grid, shown, settled, first, from, count, all) } finally { drawing = false } }
    }

    /** Finds the passes that have turned back among the first [n] points. */
    private fun close(xs: FloatArray, ys: FloatArray, n: Int) {
        while (seen < n) {
            if (cut.turns(xs[seen], ys[seen], seen == 0)) { if (closed == ends.size) ends = ends.copyOf(2 * closed); ends[closed++] = seen - 1 }
            seen++
        }
    }

    private fun show(canvas: Canvas, k: Kept) {
        canvas.save()
        canvas.translate(k.grid.fx / k.grid.k, k.grid.fy / k.grid.k); canvas.scale(1 / k.grid.k, 1 / k.grid.k)
        for ((at, b) in k.squares) canvas.drawBitmap(b, (at shr 32).toInt() * PX.toFloat(), at.toInt() * PX.toFloat(), null)
        canvas.restore()
    }

    /** [was] with the passes [from] until [count] drawn on, [pts] starting at the stroke's point [first]. */
    private fun keep(was: Kept?, grid: Grid, shown: BrushStyle, pts: StrokePoints, first: Int, from: Int, count: Int, ends: IntArray): Kept {
        val squares = HashMap<Long, Bitmap>(was?.squares ?: emptyMap())
        val mine = HashMap<Long, Canvas>()
        val reach = shown.sizeMm * 0.8f + 0.3f
        for (p in from until count) {
            val a = (if (p == 0) 0 else ends[p - 1]) - first; val b = ends[p] - first
            var x0 = pts.xs[a]; var x1 = x0; var y0 = pts.ys[a]; var y1 = y0
            for (i in a..b) { x0 = minOf(x0, pts.xs[i]); x1 = maxOf(x1, pts.xs[i]); y0 = minOf(y0, pts.ys[i]); y1 = maxOf(y1, pts.ys[i]) }
            fun square(mm: Float, f: Float) = floor((mm * grid.k - f) / PX).toInt()
            for (ty in square(y0 - reach, grid.fy)..square(y1 + reach, grid.fy)) for (tx in square(x0 - reach, grid.fx)..square(x1 + reach, grid.fx)) {
                val at = (tx.toLong() shl 32) or (ty.toLong() and 0xFFFFFFFFL)
                val c = mine.getOrPut(at) {
                    // The frame may be drawing the one before.
                    val bmp = squares[at]?.copy(Bitmap.Config.ARGB_8888, true) ?: Bitmap.createBitmap(PX, PX, Bitmap.Config.ARGB_8888)
                    squares[at] = bmp
                    Canvas(bmp).apply { translate(-tx * PX - grid.fx, -ty * PX - grid.fy); scale(grid.k, grid.k) }
                }
                offscreen.drawPass(c, shown, pts, a, b)
            }
        }
        for (at in mine.keys) squares.getValue(at).prepareToDraw()
        return Kept(grid, shown, count, squares)
    }

    companion object {
        private const val PX = 256
        /** Below this many settled points, drawing them again costs less than keeping them. */
        private const val WORTH_POINTS = 64
        /** Used by [worker] only. */
        private val offscreen = GrainRenderer()
        private val worker = ThreadPoolExecutor(1, 1, 10, TimeUnit.SECONDS, LinkedBlockingQueue()) { r -> Thread(r, "gumpaper-wet-grain") }.apply { allowCoreThreadTimeOut(true) }
        /** Waits until what was asked for is drawn, for tests. */
        fun settle() { worker.submit {}.get() }
    }
}
