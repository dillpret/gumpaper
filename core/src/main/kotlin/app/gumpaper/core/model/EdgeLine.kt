package app.gumpaper.core.model

import kotlin.math.hypot

/**
 * One side of a piece as points in order, being cut into what its edge becomes ([out]). [inward]
 * is 1 when inwards is to the left of travel, else -1.
 */
internal class EdgeLine(private val x: DoubleArray, private val y: DoubleArray, private val inward: Double) {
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

    /** Follows the side itself from [a] to [b] mm along, [depth] mm in. */
    fun follow(a: Double, b: Double, depth: Double) {
        put(a, depth)
        for (d in at) if (d > a + 0.01 && d < b - 0.01) put(d, depth)
        put(b, depth)
    }
}
