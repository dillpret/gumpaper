package app.gumpaper.ink

import androidx.ink.brush.InputToolType
import androidx.ink.strokes.MutableStrokeInputBatch
import androidx.ink.strokes.Stroke
import androidx.ink.strokes.StrokeInput
import androidx.ink.strokes.StrokeInputBatch
import app.gumpaper.core.Id
import app.gumpaper.core.StrokePoints
import app.gumpaper.core.cache.ByteCache
import app.gumpaper.core.cache.CacheBudget
import app.gumpaper.core.ink.StrokeInput as CoreStrokeInput
import app.gumpaper.core.model.BrushStyle

/**
 * Builds Jetpack Ink strokes from stored points. Ink needs increasing time stamps; strokes saved
 * without time (ENG-04) get a steady synthetic clock, which only matters to time-based brush
 * behaviours, and GumPaper's brushes use none.
 */
object Strokes {
    private const val SYNTHETIC_MS_PER_SAMPLE = 4L

    /** A stroke in portion-local millimetres (draw it translated by the portion's origin). */
    fun build(style: BrushStyle, pts: StrokePoints): Stroke = Stroke(Brushes.brush(style), inputs(pts))

    fun inputs(pts: StrokePoints): MutableStrokeInputBatch {
        val b = MutableStrokeInputBatch()
        var lastX = Float.NaN; var lastY = Float.NaN; var lastT = -1L
        for (i in 0 until pts.size) {
            val x = pts.xs[i]; val y = pts.ys[i]
            if (x == lastX && y == lastY) continue // Ink rejects repeated positions
            val t = pts.timeMs?.get(i)?.toLong()?.let { maxOf(lastT, it) } ?: maxOf(lastT + 1, i * SYNTHETIC_MS_PER_SAMPLE)
            b.add(type = InputToolType.STYLUS, x = x, y = y, elapsedTimeMillis = t, pressure = (pts.pressure?.get(i) ?: 0.5f).coerceIn(0f, 1f))
            lastX = x; lastY = y; lastT = t
        }
        return b
    }

    /**
     * Converts a finished wet stroke to view millimetres for [app.gumpaper.core.ink.StrokeSplitter].
     * [toViewMm] maps the wet-ink view's coordinates to view millimetres.
     */
    fun committedInput(batch: StrokeInputBatch, toViewMm: (Float, Float) -> Pair<Double, Double>): CoreStrokeInput {
        val n = batch.size
        val xs = DoubleArray(n); val ys = DoubleArray(n); val ps = FloatArray(n); val ts = IntArray(n)
        var hasPressure = false
        val tmp = StrokeInput()
        var t0 = 0L
        for (i in 0 until n) {
            batch.populate(i, tmp)
            val (x, y) = toViewMm(tmp.x, tmp.y)
            xs[i] = x; ys[i] = y
            ps[i] = if (tmp.hasPressure) tmp.pressure.also { hasPressure = true } else 0.5f
            if (i == 0) t0 = tmp.elapsedTimeMillis
            ts[i] = (tmp.elapsedTimeMillis - t0).toInt()
        }
        // Sample timing (relative to the stroke's start, never a clock time) is kept because Ink's
        // input smoothing is time based: without it dry ink would be smoothed differently from
        // the wet stroke and change shape when the pen lifts (WU-10 acceptance 2).
        return CoreStrokeInput(xs, ys, if (hasPressure) ps else null, ts)
    }

    /**
     * Ink mesh cache, bounded by bytes in the shared budget (PERF-13, ADR 0018). Ink does not
     * report mesh sizes, so entries are estimated from their input count; round Q measured
     * about 13 KB per typical handwritten stroke.
     */
    class MeshCache(budget: CacheBudget) {
        private val cache = ByteCache<Id, Stroke>(budget, { 2_048L + 96L * it.inputs.size })

        /** The mesh of [portion] in colour [argb]: a tint is another colour on dark paper than on the bench. */
        fun get(portion: Id, argb: Int, build: () -> Stroke): Stroke =
            cache[portion]?.takeIf { it.brush.colorIntArgb == argb } ?: build().also { cache.put(portion, it) }
        fun drop(portion: Id) = cache.remove(portion)
    }
}
