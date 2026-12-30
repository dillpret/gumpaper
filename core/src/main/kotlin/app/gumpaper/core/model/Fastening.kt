package app.gumpaper.core.model

import app.gumpaper.core.Id
import app.gumpaper.core.MmPoint
import kotlin.math.PI
import kotlin.math.ceil
import kotlin.math.cos
import kotlin.math.min
import kotlin.math.sin
import kotlin.math.sqrt

/**
 * What holds what on one paper (OBJECT-10 to OBJECT-15). Nothing about it is stored: tape and
 * stickers stick to whatever is directly beneath them, so it follows from where things lie, and
 * undoing a move or a strip undoes what it held.
 *
 * A strip that touches a photo and the paper beside it holds the photo down; one that lies wholly
 * on the photo is decoration and goes along with it; one across two photos joins them. A sliver of
 * paper too narrow to be meant, in a gap or past an edge, doesn't count ([reachesPaper]). A sticky
 * note sticks along its top to the one thing under it and joins nothing.
 *
 * [stack] is everything lying on the paper, lowest first ([Placed.STACK]).
 */
class Fastening(private val stack: List<Placed>) {
    private val at = stack.withIndex().associate { (i, p) -> p.id to i }
    private val areas = stack.map { it.area() }

    /** What each sticky thing is stuck to: things by id, and null for the paper itself. */
    private val touching: Map<Id, Set<Id?>> by lazy {
        val out = HashMap<Id, Set<Id?>>()
        stack.forEachIndexed { i, p -> when {
            p.isFastener -> out[p.id] = contacts(p, i)
            p.surface.kind == SurfaceKind.STICKY_NOTE -> out[p.id] = setOf(gumOn(p, i))
        } }
        // Pinned from its own menu (CLIP-05).
        for (p in stack) if (p.taped) out[p.id] = out[p.id].orEmpty() + null
        out
    }

    /** What is stuck onto each thing from above. */
    private val stuckOn: Map<Id, List<Id>> by lazy {
        val out = HashMap<Id, MutableList<Id>>()
        for ((f, on) in touching) for (t in on) if (t != null) out.getOrPut(t) { ArrayList() } += f
        out
    }

    /** What tape or sticker [id] is stuck to; null in it is the paper. */
    fun stuckTo(id: Id): Set<Id?> = touching[id].orEmpty()

    /** What moves when a thing is taken hold of: [with] it, lowest first (itself included), unless it is [fixed]. */
    class Grip(val with: List<Placed>, val fixed: Boolean)

    /**
     * Taking hold of [id]: tape, a sticker or a sticky note peels off what it was stuck to, and
     * anything else brings all it is joined to. When that reaches the paper, it stays put.
     */
    fun grip(id: Id): Grip {
        val first = at[id]?.let(stack::get) ?: return Grip(emptyList(), false)
        val seen = HashSet<Id>().apply { add(id) }
        val todo = ArrayDeque<Id>().apply { add(id) }
        var fixed = first.taped
        while (todo.isNotEmpty()) {
            val x = todo.removeFirst()
            if (x != id || !peels(first)) for (t in touching[x].orEmpty()) if (t == null) fixed = true else if (seen.add(t)) todo += t
            for (f in stuckOn[x].orEmpty()) if (seen.add(f)) todo += f
        }
        return Grip(stack.filter { it.id in seen }, fixed)
    }

    /** Everything that tape or stickers hold to the paper: it lies flatter than what is loose. */
    val held: Set<Id> by lazy {
        val out = HashSet<Id>(); val seen = HashSet<Id>()
        for (p in stack) {
            if (p.id !in touching && p.id !in stuckOn) continue
            // A note's own gum does not hold it, so it is asked by itself.
            if (peels(p)) { if (!p.isFastener && p.id in stuckOn && grip(p.id).fixed) out += p.id; continue }
            if (p.id in seen) continue
            // Everything joined together is held or loose together.
            val g = grip(p.id)
            for (m in g.with) { seen += m.id; if (g.fixed && !peels(m)) out += m.id }
        }
        out
    }

    /** The tape and stickers lying across [id], lowest first. */
    fun holding(id: Id): List<Placed> = stuckOn[id].orEmpty().mapNotNull { at[it]?.let(stack::get) }.filter { it.isFastener }.sortedWith(Placed.STACK)

    /**
     * [id] and all that lies on it alone, lowest first: taking a photo off takes its stickers too,
     * but not the tape that also holds something else.
     */
    fun withRiders(id: Id): List<Placed> {
        val gone = HashSet<Id>().apply { add(id) }
        // Riders lie above what they ride on, so one pass up the stack finds them all.
        for (p in stack) { val on = touching[p.id] ?: continue; if (p.id !in gone && on.isNotEmpty() && on.all { it != null && it in gone }) gone += p.id }
        return stack.filter { it.id in gone }
    }

    /** What the underside of [f] (number [index]) touches, leaving out slivers. */
    private fun contacts(f: Placed, index: Int): Set<Id?> {
        val b = f.visible
        val under = (index - 1 downTo 0).filter { areas[it].intersects(areas[index]) }.map { stack[it] }
        if (under.isEmpty()) return setOf(null)
        // Finer than [SLIP_MM], so that no strip of paper that counts falls between the points.
        val step = (min(b.width, b.height) / 6).coerceIn(0.4, 1.0).coerceAtLeast(sqrt(b.width * b.height / MAX_SAMPLES))
        val nx = ceil(b.width / step).toInt().coerceAtLeast(1); val ny = ceil(b.height / step).toInt().coerceAtLeast(1)
        val found = HashMap<Id?, Int>(); var all = 0
        val bare = ArrayList<MmPoint>()
        for (i in 0 until nx) for (j in 0 until ny) {
            val x = b.minX + b.width * (i + 0.5) / nx; val y = b.minY + b.height * (j + 0.5) / ny
            if (!f.holds(x, y)) continue
            all++
            val on = topOf(under, f, x, y)
            if (on == null) bare += MmPoint(x, y)
            found[on] = (found[on] ?: 0) + 1
        }
        if (all == 0) return setOf(null)
        // A corner just brushing something does not hold it.
        val each = b.width / nx * b.height / ny * f.scale * f.scale
        val least = min(STICK_MM2, all * each * STICK_SHARE)
        val stuck = found.filterValues { it * each >= least }.keys.ifEmpty { setOf(found.maxByOrNull { it.value }!!.key) }
        if (null !in stuck || stuck.size == 1 || reachesPaper(f, bare) { x, y -> f.holds(x, y) && topOf(under, f, x, y) == null }) return stuck
        return stuck - null
    }

    /** The topmost of [under] beneath [f]'s own point ([x], [y]), or null for the paper. */
    private fun topOf(under: List<Placed>, f: Placed, x: Double, y: Double): Id? {
        val v = f.placement.toView(x, y)
        return under.firstOrNull { u -> u.placement.toLocal(v.x, v.y).let { u.holds(it.x, it.y) } }?.id
    }

    /**
     * Whether [f] lies on the paper somewhere wider than a slip of the hand (OBJECT-10): a round spot
     * [SLIP_MM] across fits where [onPaper] is true. [bare] are the points of [f] found on the paper.
     * Tape that is properly on the paper answers at one of the first points.
     */
    private fun reachesPaper(f: Placed, bare: List<MmPoint>, onPaper: (Double, Double) -> Boolean): Boolean {
        // In the strip's own millimetres; a very narrow strip is judged by its own width.
        val r = min(SLIP_MM / f.scale, min(f.visible.width, f.visible.height) / 2) / 2
        fun fits(x: Double, y: Double) = onPaper(x, y) && RIM.all { onPaper(x + it.x * r, y + it.y * r) }
        if (bare.any { fits(it.x, it.y) }) return true
        // Between the points: a spot that fits has its middle within its own half-width of one.
        val near = (-NEAR..NEAR).map { it * r / NEAR }
        return bare.any { p -> near.any { dx -> near.any { dy -> fits(p.x + dx, p.y + dy) } } }
    }

    /** What the gummed strip along the top of note [n] is on. */
    private fun gumOn(n: Placed, index: Int): Id? {
        val b = n.visible
        val v = n.placement.toView((b.minX + b.maxX) / 2, b.minY + b.height * 0.1)
        return (index - 1 downTo 0).firstOrNull { i -> stack[i].let { u -> u.placement.toLocal(v.x, v.y).let { u.holds(it.x, it.y) } } }?.let { stack[it].id }
    }

    companion object {
        private const val MAX_SAMPLES = 3000.0
        /** Touching this much, or this share of a small sticker, is enough to stick. */
        private const val STICK_MM2 = 6.0
        private const val STICK_SHARE = 0.06
        /** Paper showing between two things, or past the edge of one, no wider than this is an accident. */
        private const val SLIP_MM = 1.5
        private const val NEAR = 4
        /** The edge of a round spot, a hair inside it so that rounding never decides. */
        private val RIM = List(12) { val a = it * PI / 6; MmPoint(cos(a) * 0.999, sin(a) * 0.999) }

        /** Tape and stickers hold things (OBJECT-15); nothing else does. */
        val Placed.isFastener: Boolean get() = surface.kind == SurfaceKind.TAPE || surface.kind == SurfaceKind.STICKER

        /** Comes off what it is stuck to when it is lifted, instead of taking it along. */
        fun peels(p: Placed): Boolean = p.isFastener || p.surface.kind == SurfaceKind.STICKY_NOTE

        /**
         * [p] carried along as the thing it is joined to goes from [from] to [to]: moved, turned
         * and scaled with it, onto the same paper.
         */
        fun carried(p: Placed, from: Placed, to: Placed): Placed {
            val l = from.placement.toLocal(p.xMm, p.yMm); val v = to.placement.toView(l.x, l.y)
            val moved = p.placedAt(v.x, v.y, (p.rotDeg + to.rotDeg - from.rotDeg) % 360f, p.scale * to.scale / from.scale)
            return if (p.parent == to.parent) moved else moved.withSurface(moved.surface.copy(parent = to.surface.parent))
        }

        /** [all] raised to the top of their paper as one (OBJECT-09), or put at [from] and up, keeping their order. */
        fun restacked(all: List<Placed>, from: Long): List<Placed> =
            all.sortedWith(Placed.STACK).mapIndexed { i, p -> p.withSurface(p.surface.copy(orderKey = Placed.stackKeyOf(from + i))) }
    }
}
