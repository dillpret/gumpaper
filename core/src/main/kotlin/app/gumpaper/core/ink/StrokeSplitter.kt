package app.gumpaper.core.ink

import app.gumpaper.core.Id
import app.gumpaper.core.MmPoint
import app.gumpaper.core.StrokeCodec
import app.gumpaper.core.StrokePoints
import app.gumpaper.core.model.InkPortion
import kotlin.math.ceil
import kotlin.math.floor
import kotlin.math.hypot

/** Raw stylus input in view millimetres, as committed at pen-up. */
class StrokeInput(val xs: DoubleArray, val ys: DoubleArray, val pressure: FloatArray?, val timeMs: IntArray?) {
    val size get() = xs.size
    init {
        require(xs.size == ys.size)
        require(pressure == null || pressure.size == xs.size)
        require(timeMs == null || timeMs.size == xs.size)
    }
}

/**
 * Splits a finished stroke into one portion per surface it crossed (OBJECT-01, ADR 0006). Each
 * part belongs to the topmost writable surface under it; boundaries are found by bisection and
 * the boundary point is shared by both neighbours, so the stroke looks continuous. Ink over
 * nowhere writable (off the paper, across a margin ruled line, under a clipping) is dropped,
 * which is how ink "stops at the line" (AC-07).
 */
object StrokeSplitter {
    /** Probe spacing in view millimetres; features narrower than this may be stepped over. */
    const val PROBE_MM = 0.5
    private const val BISECT_STEPS = 16
    /** Pieces shorter than this at a surface boundary are dropped. */
    const val MIN_SLIVER_MM = 0.05

    /**
     * [padMm] is how far ink can reach beyond its centreline (half the widest brush width);
     * it pads the stored bounds used for visible-region loading.
     */
    fun split(stack: SurfaceStack, input: StrokeInput, mark: Id, padMm: Double, newId: () -> Id): List<InkPortion> {
        if (input.size == 0) return emptyList()
        val runs = ArrayList<Run>()
        var cur = stack.ownerAt(input.xs[0], input.ys[0])
        var run = Run(cur).also { runs += it }
        run.add(input, 0, 0.0)

        for (i in 1 until input.size) {
            val x0 = input.xs[i - 1]; val y0 = input.ys[i - 1]
            val dx = input.xs[i] - x0; val dy = input.ys[i] - y0
            val steps = maxOf(1, ceil(hypot(dx, dy) / PROBE_MM).toInt())
            var uPrev = 0.0
            for (k in 1..steps) {
                val u = k.toDouble() / steps
                val o = stack.ownerAt(x0 + dx * u, y0 + dy * u)
                if (o?.surface != cur?.surface) {
                    var lo = uPrev; var hi = u
                    repeat(BISECT_STEPS) {
                        val mid = (lo + hi) / 2
                        if (stack.ownerAt(x0 + dx * mid, y0 + dy * mid)?.surface == cur?.surface) lo = mid else hi = mid
                    }
                    run.add(input, i, lo) // last point still on the old owner
                    cur = stack.ownerAt(x0 + dx * hi, y0 + dy * hi)
                    run = Run(cur).also { runs += it }
                    run.add(input, i, hi)
                }
                uPrev = u
            }
            run.add(input, i, 1.0)
        }

        val owned = runs.filter { it.owner != null }
        return owned.mapNotNull { r -> r.toPortion(r.owner!!, input, mark, padMm, alone = owned.size == 1, newId) }
    }

    /** A run of samples on one owner; a sample is (segment end index, fraction along it). */
    private class Run(val owner: SurfacePlacement?) {
        val idx = ArrayList<Int>(); val frac = ArrayList<Double>()

        fun add(input: StrokeInput, i: Int, u: Double) { idx += i; frac += u }

        fun toPortion(owner: SurfacePlacement, input: StrokeInput, mark: Id, padMm: Double, alone: Boolean, newId: () -> Id): InkPortion? {
            val n = idx.size
            if (n == 0) return null
            val lx = DoubleArray(n); val ly = DoubleArray(n)
            for (j in 0 until n) {
                val v = viewPoint(input, idx[j], frac[j])
                val l = owner.placement.toLocal(v.x, v.y)
                lx[j] = l.x; ly[j] = l.y
            }
            // A sliver too short to see at a boundary is not a mark; a single tap (a dot) is.
            var length = 0.0
            for (j in 1 until n) length += hypot(lx[j] - lx[j - 1], ly[j] - ly[j - 1])
            if (!alone && length < MIN_SLIVER_MM) return null
            // The origin is the first point rounded to whole millimetres, so stored offsets stay small.
            val origin = MmPoint(floor(lx[0]), floor(ly[0]))
            val pts = StrokePoints(
                FloatArray(n) { (lx[it] - origin.x).toFloat() },
                FloatArray(n) { (ly[it] - origin.y).toFloat() },
                input.pressure?.let { p -> FloatArray(n) { lerpF(p, idx[it], frac[it]) } },
                input.timeMs?.let { t -> val t0 = lerpI(t, idx[0], frac[0]); IntArray(n) { lerpI(t, idx[it], frac[it]) - t0 } },
            )
            val bytes = StrokeCodec.encode(pts)
            // Bounds come from the quantised points actually stored.
            val stored = StrokeCodec.decode(bytes).bounds().offset(origin.x, origin.y).outset(padMm)
            return InkPortion(newId(), mark, owner.surface, origin, stored, bytes)
        }
    }

    private fun viewPoint(input: StrokeInput, i: Int, u: Double): MmPoint {
        if (i == 0 || u >= 1.0) return MmPoint(input.xs[i], input.ys[i])
        return MmPoint(input.xs[i - 1] + (input.xs[i] - input.xs[i - 1]) * u, input.ys[i - 1] + (input.ys[i] - input.ys[i - 1]) * u)
    }

    private fun lerpF(a: FloatArray, i: Int, u: Double): Float =
        if (i == 0 || u >= 1.0) a[i] else (a[i - 1] + (a[i] - a[i - 1]) * u).toFloat()

    private fun lerpI(a: IntArray, i: Int, u: Double): Int =
        if (i == 0 || u >= 1.0) a[i] else (a[i - 1] + (a[i] - a[i - 1]) * u).toInt()
}
