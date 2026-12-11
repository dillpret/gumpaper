package app.gumpaper.core.ink

import app.gumpaper.core.Id
import app.gumpaper.core.MmPoint
import app.gumpaper.core.MmRect
import app.gumpaper.core.StrokeCodec
import app.gumpaper.core.StrokePoints
import app.gumpaper.core.edit.Op
import app.gumpaper.core.model.InkPortion
import kotlin.math.ceil
import kotlin.math.floor
import kotlin.math.hypot
import kotlin.math.max
import kotlin.math.min
import kotlin.math.sqrt

/** Finds stored ink portions of a surface near a local rectangle (the store's R-tree on device). */
fun interface PortionSource {
    fun near(surface: Id, local: MmRect): List<InkPortion>
}

/**
 * The partial eraser (Section 9.2, OBJECT-07, OBJECT-08). Each eraser movement sweeps a capsule
 * of [radiusMm]; only the touched parts of ink are removed, and only where the ink's own surface
 * is exposed, so it never erases through a covering object and clips exactly at surface edges.
 * Surviving pieces keep their mark, so note links and Keepsake categories survive. A whole drag
 * is one undo step (SAFE-03): [finish] returns it as one [Op.ReplacePortions].
 */
class EraseSession(
    private val stack: SurfaceStack,
    val radiusMm: Double,
    private val source: PortionSource,
    /** Half the widest width the portion's brush can draw, in surface millimetres. */
    private val halfWidth: (InkPortion) -> Double,
    private val newId: () -> Id,
) {
    private val removedOriginals = LinkedHashMap<Id, InkPortion>()
    private val liveFragments = LinkedHashMap<Id, InkPortion>()
    private val decoded = HashMap<Id, StrokePoints>()

    /** Portions the session has changed so far, for live redraw: removed and added. */
    val removedSoFar: Collection<InkPortion> get() = removedOriginals.values
    val addedSoFar: Collection<InkPortion> get() = liveFragments.values

    /** Erases along view segment a to b. Returns true if any ink changed. */
    fun sweep(ax: Double, ay: Double, bx: Double, by: Double): Boolean {
        val sweep = MmRect(min(ax, bx), min(ay, by), max(ax, bx), max(ay, by)).outset(radiusMm)
        var changed = false
        for (layer in stack.layers) {
            val placed = layer.placed
            val s = placed.placement.scale
            val local = placed.placement.viewRectToLocal(sweep)
            val la = placed.placement.toLocal(ax, ay); val lb = placed.placement.toLocal(bx, by)
            for (p in current(placed.surface, local.outset(MAX_HALF_WIDTH_MM))) {
                if (!p.bounds.intersects(local)) continue
                val pieces = cut(placed, p, la, lb, radiusMm / s) ?: continue
                changed = true
                if (liveFragments.remove(p.id) == null) removedOriginals[p.id] = p
                decoded.remove(p.id)
                pieces.forEach { liveFragments[it.id] = it }
            }
        }
        return changed
    }

    /** The whole gesture as one edit op, or null if nothing was erased. */
    fun finish(): Op.ReplacePortions? =
        if (removedOriginals.isEmpty()) null else Op.ReplacePortions(removedOriginals.values.toList(), liveFragments.values.toList())

    private fun current(surface: Id, local: MmRect): List<InkPortion> =
        source.near(surface, local).filter { it.id !in removedOriginals } +
            liveFragments.values.filter { it.surface == surface && it.bounds.intersects(local) }

    private fun cut(placed: SurfacePlacement, p: InkPortion, a: MmPoint, b: MmPoint, radius: Double): List<InkPortion>? {
        val pts = decoded.getOrPut(p.id) { StrokeCodec.decode(p.points) }
        val ox = p.origin.x; val oy = p.origin.y
        val reach = radius + halfWidth(p)
        val step = max(0.1, min(radius / 3.0, 1.0))

        fun erased(x: Double, y: Double): Boolean {
            if (distToSegment(x, y, a.x, a.y, b.x, b.y) > reach) return false
            val v = placed.placement.toView(x, y)
            return stack.ownerAt(v.x, v.y)?.surface == placed.surface
        }

        val xs = ArrayList<Double>(); val ys = ArrayList<Double>(); val ps = ArrayList<Float>(); val ts = ArrayList<Int>()
        val gone = ArrayList<Boolean>()
        var any = false
        fun emit(x: Double, y: Double, pr: Float, t: Int, e: Boolean) { xs += x; ys += y; ps += pr; ts += t; gone += e; any = any || e }
        fun pr(i: Int) = pts.pressure?.get(i) ?: 1f
        fun tm(i: Int) = pts.timeMs?.get(i) ?: 0

        emit(ox + pts.xs[0], oy + pts.ys[0], pr(0), tm(0), erased(ox + pts.xs[0], oy + pts.ys[0]))
        for (i in 1 until pts.size) {
            val x0 = ox + pts.xs[i - 1]; val y0 = oy + pts.ys[i - 1]
            val x1 = ox + pts.xs[i]; val y1 = oy + pts.ys[i]
            val len = hypot(x1 - x0, y1 - y0)
            if (distToSegment((x0 + x1) / 2, (y0 + y1) / 2, a.x, a.y, b.x, b.y) - len / 2 <= reach) {
                val n = max(1, ceil(len / step).toInt())
                for (k in 1 until n) {
                    val u = k.toDouble() / n
                    val x = x0 + (x1 - x0) * u; val y = y0 + (y1 - y0) * u
                    emit(x, y, (pr(i - 1) + (pr(i) - pr(i - 1)) * u).toFloat(), (tm(i - 1) + (tm(i) - tm(i - 1)) * u).toInt(), erased(x, y))
                }
                emit(x1, y1, pr(i), tm(i), erased(x1, y1))
            } else {
                emit(x1, y1, pr(i), tm(i), false)
            }
        }
        if (!any) return null

        val pieces = ArrayList<InkPortion>()
        val pad = halfWidth(p)
        var start = -1
        for (i in 0..gone.size) {
            val keep = i < gone.size && !gone[i]
            if (keep && start < 0) start = i
            if (!keep && start >= 0) {
                val n = i - start
                var length = 0.0
                for (j in start + 1 until i) length += hypot(xs[j] - xs[j - 1], ys[j] - ys[j - 1])
                if (n >= 2 && length >= halfWidth(p) * 0.5) pieces += piece(p, xs, ys, ps, ts, start, i, pad)
                start = -1
            }
        }
        return pieces
    }

    private fun piece(p: InkPortion, xs: List<Double>, ys: List<Double>, ps: List<Float>, ts: List<Int>, from: Int, to: Int, pad: Double): InkPortion {
        val src = decoded[p.id]
        val n = to - from
        val origin = MmPoint(floor(xs[from]), floor(ys[from]))
        val t0 = ts[from]
        val pts = StrokePoints(
            FloatArray(n) { (xs[from + it] - origin.x).toFloat() },
            FloatArray(n) { (ys[from + it] - origin.y).toFloat() },
            if (src?.pressure != null) FloatArray(n) { ps[from + it] } else null,
            if (src?.timeMs != null) IntArray(n) { ts[from + it] - t0 } else null,
        )
        val bytes = StrokeCodec.encode(pts)
        val bounds = StrokeCodec.decode(bytes).bounds().offset(origin.x, origin.y).outset(pad)
        return InkPortion(newId(), p.mark, p.surface, origin, bounds, bytes)
    }

    companion object {
        /** Broad-phase allowance for the widest brush (a wide highlighter), in millimetres. */
        const val MAX_HALF_WIDTH_MM = 15.0

        fun distToSegment(px: Double, py: Double, ax: Double, ay: Double, bx: Double, by: Double): Double {
            val dx = bx - ax; val dy = by - ay
            val l2 = dx * dx + dy * dy
            if (l2 == 0.0) return hypot(px - ax, py - ay)
            val t = (((px - ax) * dx + (py - ay) * dy) / l2).coerceIn(0.0, 1.0)
            val qx = ax + t * dx - px; val qy = ay + t * dy - py
            return sqrt(qx * qx + qy * qy)
        }
    }
}
