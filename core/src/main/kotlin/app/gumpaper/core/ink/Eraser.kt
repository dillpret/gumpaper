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
 *
 * A pen reports several hundred positions a second, so [sweep] only marks what it touched. The
 * pieces left are worked out when somebody asks, which is about once a frame ([changes]).
 */
class EraseSession(
    private val stack: SurfaceStack,
    val radiusMm: Double,
    /** Ink as it was when the eraser came down; it does not change under the session. */
    private val source: PortionSource,
    /** Half the widest width the portion's brush can draw, in surface millimetres. */
    private val halfWidth: (InkPortion) -> Double,
    private val newId: () -> Id,
) {
    /**
     * What the eraser did since it was last asked: stored portions now gone, pieces of this
     * session gone again, new pieces, and the area of each surface that looks different.
     */
    class Change(val removed: List<InkPortion>, val dropped: List<InkPortion>, val added: List<InkPortion>, val areas: Map<Id, MmRect>)

    /** Every portion looked at closely so far, by id, and those the eraser has touched, in order. */
    private val looked = HashMap<Id, Worn>()
    private val touched = LinkedHashSet<Worn>()
    /** Those touched since [changes] was last asked. */
    private val dirty = LinkedHashSet<Worn>()
    private val near = HashMap<Id, Pair<MmRect, List<InkPortion>>>()

    /** Portions the session has changed so far: removed and added. */
    val removedSoFar: Collection<InkPortion> get() = touched.map { it.ink }
    val addedSoFar: Collection<InkPortion> get() { touched.forEach(Worn::cut); return touched.flatMap { it.pieces.values } }

    /** Erases along view segment a to b. Returns true if any ink changed. */
    fun sweep(ax: Double, ay: Double, bx: Double, by: Double): Boolean {
        val sweep = MmRect(min(ax, bx), min(ay, by), max(ax, bx), max(ay, by)).outset(radiusMm)
        var changed = false
        for (layer in stack.layers) {
            val placed = layer.placed
            val local = placed.placement.viewRectToLocal(sweep)
            val radius = radiusMm / placed.placement.scale
            val a = placed.placement.toLocal(ax, ay); val b = placed.placement.toLocal(bx, by)
            for (p in inkNear(placed.surface, local)) {
                val worn = looked.getOrPut(p.id) { Worn(p, halfWidth(p), (radius / 3.0).coerceIn(MIN_STEP_MM, MAX_STEP_MM)) }
                if (rub(worn, placed, a, b, radius)) { touched += worn; dirty += worn; changed = true }
            }
        }
        return changed
    }

    /** What changed since the last call, or null when nothing did. */
    fun changes(): Change? {
        if (dirty.isEmpty()) return null
        val removed = ArrayList<InkPortion>(); val dropped = ArrayList<InkPortion>(); val added = ArrayList<InkPortion>()
        val areas = HashMap<Id, MmRect>()
        for (w in dirty) {
            w.cut()
            if (!w.told) { w.told = true; removed += w.ink }
            val now = w.pieces.values.mapTo(HashSet()) { it.id }; val before = w.shown.mapTo(HashSet()) { it.id }
            dropped += w.shown.filter { it.id !in now }; added += w.pieces.values.filter { it.id !in before }
            w.shown = w.pieces.values.toList()
            areas.merge(w.ink.surface, w.takeArea(), MmRect::union)
        }
        dirty.clear()
        return Change(removed, dropped, added, areas)
    }

    /** The whole gesture as one edit op, or null if nothing was erased. */
    fun finish(): Op.ReplacePortions? = if (touched.isEmpty()) null else Op.ReplacePortions(removedSoFar.toList(), addedSoFar.toList())

    /** Ink that meets [local]. It is read a little wider than asked, so most movements need no read at all. */
    private fun inkNear(surface: Id, local: MmRect): List<InkPortion> {
        val had = near[surface]?.takeIf { (area, _) -> local.minX >= area.minX && local.minY >= area.minY && local.maxX <= area.maxX && local.maxY <= area.maxY }
        val (_, ink) = had ?: local.outset(READ_AROUND_MM).let { it to source.near(surface, it) }.also { near[surface] = it }
        return ink.filter { it.bounds.intersects(local) }
    }

    /** Marks the points of [w] under the capsule a to b (local millimetres) as gone; true if any were left there. */
    private fun rub(w: Worn, placed: SurfacePlacement, a: MmPoint, b: MmPoint, radius: Double): Boolean {
        val reach = radius + w.half
        val minX = min(a.x, b.x) - reach; val maxX = max(a.x, b.x) + reach; val minY = min(a.y, b.y) - reach; val maxY = max(a.y, b.y) + reach
        var any = false
        for (i in w.gone.indices) {
            if (w.gone[i]) continue
            val x = w.xs[i]; val y = w.ys[i]
            if (x < minX || x > maxX || y < minY || y > maxY || distToSegment(x, y, a.x, a.y, b.x, b.y) > reach) continue
            val v = placed.placement.toView(x, y)
            if (stack.ownerAt(v.x, v.y)?.surface != placed.surface) continue
            w.take(i); any = true
        }
        return any
    }

    /**
     * A portion the eraser is working on: its points, with more put in between so that a cut falls
     * close to the eraser's edge ([step] apart at most), and which of them are gone.
     */
    private inner class Worn(val ink: InkPortion, val half: Double, step: Double) {
        val xs: DoubleArray; val ys: DoubleArray
        private val ps: FloatArray?; private val ts: IntArray?
        /** The stroke's own points, as opposed to those put in between. */
        private val own: BooleanArray
        val gone: BooleanArray

        /** The pieces left, by the first and last point of each. One the eraser didn't touch again stays the very same. */
        var pieces: Map<Pair<Int, Int>, InkPortion> = emptyMap()
            private set
        private var stale = false
        /** The edges of what looks different since [changes] was asked. Numbers, not a rectangle, as each point rubbed out adds to them. */
        private var minX = 0.0; private var minY = 0.0; private var maxX = 0.0; private var maxY = 0.0
        /** The pieces it told of then. */
        var shown: List<InkPortion> = emptyList()
        var told = false

        init {
            val pts = StrokeCodec.decode(ink.points); val n = pts.size
            fun between(i: Int) = max(1, ceil(hypot((pts.xs[i] - pts.xs[i - 1]).toDouble(), (pts.ys[i] - pts.ys[i - 1]).toDouble()) / step).toInt())
            var size = min(n, 1); for (i in 1 until n) size += between(i)
            xs = DoubleArray(size); ys = DoubleArray(size); own = BooleanArray(size); gone = BooleanArray(size)
            val pressure = pts.pressure; val time = pts.timeMs
            ps = pressure?.let { FloatArray(size) }; ts = time?.let { IntArray(size) }
            var at = 0
            for (i in 0 until n) {
                val parts = if (i == 0) 1 else between(i); val from = max(0, i - 1)
                for (k in 1..parts) {
                    val u = k.toDouble() / parts
                    xs[at] = ink.origin.x + pts.xs[from] + (pts.xs[i] - pts.xs[from]) * u
                    ys[at] = ink.origin.y + pts.ys[from] + (pts.ys[i] - pts.ys[from]) * u
                    if (pressure != null) ps!![at] = (pressure[from] + (pressure[i] - pressure[from]) * u).toFloat()
                    if (time != null) ts!![at] = (time[from] + (time[i] - time[from]) * u).toInt()
                    own[at] = k == parts; at++
                }
            }
        }

        init { forget() }
        private fun forget() { minX = Double.MAX_VALUE; minY = Double.MAX_VALUE; maxX = -Double.MAX_VALUE; maxY = -Double.MAX_VALUE }

        /** What looks different since this was last asked. */
        fun takeArea(): MmRect = (if (minX > maxX) MmRect.EMPTY else MmRect(minX, minY, maxX, maxY).outset(half + EDGE_MM)).also { forget() }

        private fun mark(i: Int) { minX = min(minX, xs[i]); minY = min(minY, ys[i]); maxX = max(maxX, xs[i]); maxY = max(maxY, ys[i]) }

        fun take(i: Int) { gone[i] = true; stale = true; mark(i) }

        /**
         * Marks what looks different beside a cut, from the new end [i] on, [way] along: ink is smoothed over
         * a few of the pen's points and so takes a slightly other shape there.
         */
        private fun markFrom(i: Int, way: Int) {
            val cut = i - way; var j = i; var points = 0
            while (j in own.indices && !gone[j] && points <= SMOOTHED_POINTS && hypot(xs[j] - xs[cut], ys[j] - ys[cut]) <= SMOOTHED_MM) {
                mark(j)
                if (own[j]) points++
                j += way
            }
        }

        /** Works out [pieces]. A crumb too short to see goes too. */
        fun cut() {
            if (!stale) return
            stale = false
            val left = LinkedHashMap<Pair<Int, Int>, InkPortion>()
            var start = -1
            for (i in 0..gone.size) {
                val keep = i < gone.size && !gone[i]
                if (keep && start < 0) start = i
                if (keep || start < 0) continue
                var length = 0.0
                for (j in start + 1 until i) length += hypot(xs[j] - xs[j - 1], ys[j] - ys[j - 1])
                if (i - start >= 2 && length >= half * 0.5) (start to i).let { run -> left[run] = pieces[run] ?: piece(start, i) }
                else for (j in start until i) take(j)
                start = -1
            }
            stale = false
            pieces = left
        }

        /** Points [from] until [to]: the stroke's own ones and the two ends, so cutting adds nothing in between. */
        private fun piece(from: Int, to: Int): InkPortion {
            if (from > 0) markFrom(from, 1)
            if (to < gone.size) markFrom(to - 1, -1)
            val at = (from until to).filter { own[it] || it == from || it == to - 1 }
            val origin = MmPoint(floor(xs[from]), floor(ys[from]))
            val bytes = StrokeCodec.encode(StrokePoints(
                FloatArray(at.size) { (xs[at[it]] - origin.x).toFloat() },
                FloatArray(at.size) { (ys[at[it]] - origin.y).toFloat() },
                ps?.let { p -> FloatArray(at.size) { p[at[it]] } },
                ts?.let { t -> IntArray(at.size) { t[at[it]] - t[from] } },
            ))
            val bounds = StrokeCodec.decode(bytes).bounds().offset(origin.x, origin.y).outset(half)
            return InkPortion(newId(), ink.mark, ink.surface, origin, bounds, bytes)
        }
    }

    companion object {
        /** How far round the eraser ink is read at once, in millimetres. */
        const val READ_AROUND_MM = 15.0
        /** How far apart points on a stroke may be: a cut falls within this of the eraser's edge, whatever its size. */
        const val MIN_STEP_MM = 0.1
        const val MAX_STEP_MM = 0.25
        /** Room round what is rubbed out for a line's rough edge and the new end it leaves. */
        const val EDGE_MM = 1.0
        /** How far beside a cut the shape of the ink can change: this many of the pen's points, and at most this far, in millimetres. */
        private const val SMOOTHED_POINTS = 4
        private const val SMOOTHED_MM = 2.5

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
