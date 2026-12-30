package app.gumpaper.core.model

import java.util.Random
import kotlin.math.ceil
import kotlin.math.cos
import kotlin.math.hypot

/**
 * The edge of a page pulled out of a ring-bound notebook (OBJECT-18): a row of holes down its left
 * side, each ripped open to the edge, with ragged paper left between them. The other sides stay
 * clean. On an oval or a traced shape the holes follow its left side round.
 */
internal object NotebookEdge {
    /** How far in the holes reach. */
    const val DEEP_MM = 4.3
    private const val PITCH_MM = 6.2
    private const val HALF_HOLE_MM = 1.5
    /** Paper between the hole and the edge it is ripped open to. */
    private const val STRIP_MM = 1.3
    private const val ROUND_MM = 0.55
    private const val STEP_MM = 0.35
    private const val MAX_HOLES = 60

    /** [ring] with its left side torn; [inward] is 1 when inwards is to the left of travel, else -1. [face]: where its printed face ends, a little further in at the rips. */
    fun ring(ring: DoubleArray, inward: Double, seed: Int, face: Boolean): DoubleArray {
        val n = ring.size / 2
        fun x(i: Int) = ring[2 * Math.floorMod(i, n)]
        fun y(i: Int) = ring[2 * Math.floorMod(i, n) + 1]
        fun side(degrees: Double) = leftSide(n, inward, degrees, ::x, ::y).let { (from, count) -> Side(DoubleArray(count + 1) { x(from + it) }, DoubleArray(count + 1) { y(from + it) }, inward) to from + count }
        val height = (0 until n).maxOf(::y) - (0 until n).minOf(::y)
        val (left, end) = side(12.0).takeIf { it.first.length > height * 0.4 } ?: side(50.0)
        if (left.length < PITCH_MM * 0.7) return ring
        tear(left, Random(seed * 7919L + 5), face)
        val rest = n - left.sides - 1
        return DoubleArray(left.out.size + 2 * rest) { i ->
            if (i < left.out.size) left.out[i] else (i - left.out.size).let { r -> if (r % 2 == 0) x(end + 1 + r / 2) else y(end + 1 + r / 2) }
        }
    }

    /** The left side as points in order, and what it becomes in [out]. */
    private class Side(private val x: DoubleArray, private val y: DoubleArray, private val inward: Double) {
        val sides = x.size - 1
        private val at = DoubleArray(x.size).also { for (i in 1..sides) it[i] = it[i - 1] + hypot(x[i] - x[i - 1], y[i] - y[i - 1]) }
        val length = at.last()
        val out = ArrayList<Double>()

        /** Adds the point [d] mm along the side, [depth] mm in from it. */
        fun put(d: Double, depth: Double) {
            var s = 0; while (s < sides - 1 && at[s + 1] < d) s++
            val l = (at[s + 1] - at[s]).coerceAtLeast(1e-9); val t = (d - at[s]).coerceIn(0.0, l)
            val dx = (x[s + 1] - x[s]) / l; val dy = (y[s + 1] - y[s]) / l
            out += x[s] + dx * t - dy * depth * inward; out += y[s] + dy * t + dx * depth * inward
        }
    }

    private fun tear(side: Side, rnd: Random, face: Boolean) {
        val holes = Math.round(side.length / PITCH_MM).toInt().coerceIn(1, MAX_HOLES); val pitch = side.length / holes
        var d = 0.0
        for (i in 0 until holes) {
            val c = pitch * (i + 0.5); val near = STRIP_MM + 0.15 * rnd.nextDouble()
            // Most rips are a slit, now and then the strip came away altogether.
            val wide = if (rnd.nextInt(5) == 0) 0.75 else 0.12
            val a = wide + 0.5 * rnd.nextDouble(); val b = wide + 0.5 * rnd.nextDouble()
            strip(side, d, c - a, rnd, face)
            side.put(c - a * 0.7, near); hole(side, c, near); side.put(c + b * 0.7, near)
            d = c + b
        }
        strip(side, d, side.length, rnd, face)
    }

    /** Round the hole at [c], from its gap to the edge and back to it, [near] mm in. */
    private fun hole(side: Side, c: Double, near: Double) {
        val h = HALF_HOLE_MM; val r = ROUND_MM; val q = r * 0.3
        side.put(c - h + r, near); side.put(c - h + q, near + q); side.put(c - h, near + r)
        side.put(c - h, DEEP_MM - r); side.put(c - h + q, DEEP_MM - q); side.put(c - h + r, DEEP_MM)
        side.put(c + h - r, DEEP_MM); side.put(c + h - q, DEEP_MM - q); side.put(c + h, DEEP_MM - r)
        side.put(c + h, near + r); side.put(c + h - q, near + q); side.put(c + h - r, near)
    }

    /** The ragged end of the paper between two holes, from [a] to [b] mm along. */
    private fun strip(side: Side, a: Double, b: Double, rnd: Random, face: Boolean) {
        val steps = ceil((b - a) / STEP_MM).toInt().coerceAtLeast(1); val lean = rnd.nextDouble() * 0.5
        for (i in 0..steps) {
            val ragged = lean * i / steps + 0.4 * rnd.nextDouble(); val core = 0.12 + 0.45 * rnd.nextDouble()
            side.put(a + (b - a) * i / steps, ragged + if (face) core else 0.0)
        }
    }

    /** The longest run of sides that face left within [degrees]: where it starts and how many sides it has. */
    private fun leftSide(n: Int, inward: Double, degrees: Double, x: (Int) -> Double, y: (Int) -> Double): Pair<Int, Int> {
        val least = cos(Math.toRadians(degrees))
        fun length(i: Int) = hypot(x(i + 1) - x(i), y(i + 1) - y(i))
        fun left(i: Int) = -(y(i + 1) - y(i)) * inward >= least * length(i)
        var best = 0 to 0; var longest = 0.0
        for (s in 0 until n) if (left(s) && !left(s - 1)) {
            var c = 0; var l = 0.0
            while (c < n && left(s + c)) { l += length(s + c); c++ }
            if (l > longest) { longest = l; best = s to c }
        }
        return best
    }
}
