package app.gumpaper.core.model

import app.gumpaper.core.MmRect
import java.util.Random
import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.ceil
import kotlin.math.cos
import kotlin.math.min
import kotlin.math.sin

/**
 * A piece with an edge of its own on each side (OBJECT-32). Every side is cut by itself and stops
 * where its neighbour's cut begins, so two different edges meet in one point: no gap, and no
 * sliver of paper left standing in the corner. Round a rounded corner each comes back to the
 * line itself where they meet.
 */
internal object SideEdges {
    /** A rounding smaller than this is lost where an edge is cut. */
    private const val SMALL_ROUND_MM = 1.5
    /** The printed face goes this far past a side that does not tear, so no core shows there. */
    private const val PAST_MM = 0.3

    /** How the corner between two sides is: a point, or an arc that belongs half to each. */
    private class Corner(val round: Boolean)

    /** [r], its corners rounded by [radiusMm], with [sides] cut; [face]: where its printed face ends. */
    fun outline(r: MmRect, radiusMm: Double, sides: EdgeSides, seed: Int, face: Boolean): Outline {
        val q = radiusMm.coerceIn(0.0, min(r.width, r.height) / 2); val all = sides.all
        // Corner i is where side i begins.
        val corners = List(4) { i -> Corner(q >= SMALL_ROUND_MM || q >= 0.05 && all[i] == CutEdge.STRAIGHT && all[(i + 3) % 4] == CutEdge.STRAIGHT) }
        val around = 2 * (r.width + r.height); var walked = 0.0
        val out = ArrayList<Double>()
        for (i in 0 until 4) {
            val line = line(r, i, q, corners[i].round, corners[(i + 1) % 4].round)
            val from = End(corners[i].round, all[i], all[(i + 3) % 4], line.length, face); val to = End(corners[(i + 1) % 4].round, all[i], all[(i + 1) % 4], line.length, face)
            Cut(line, from, to, face, around, walked, Random(seed * 7919L + 101 * (i + 1) + ObjectShape.WAVE.getValue(all[i]))).run(all[i])
            walked += line.length
            for (k in line.out.indices step 2) {
                val x = line.out[k]; val y = line.out[k + 1]
                if (out.size < 2 || abs(x - out[out.size - 2]) + abs(y - out.last()) > 1e-6) { out += x; out += y }
            }
        }
        return Outline(listOf(out.toDoubleArray()))
    }

    /** How far in [e] is cut where it meets the corner it shares with [other]. */
    private fun depth(e: CutEdge, other: CutEdge, face: Boolean): Double = when (e) {
        CutEdge.TORN -> if (face) 2.0 else 1.6
        // Clear of its ragged ends, or the two would run through each other.
        CutEdge.NOTEBOOK -> if (other == CutEdge.STRAIGHT || other == CutEdge.NOTEBOOK) 0.0 else 0.95
        else -> if (face) -PAST_MM else cleanDepth(e)
    }

    /** The same for an edge that is cut, not torn. */
    private fun cleanDepth(e: CutEdge) = when (e) {
        CutEdge.DECKLED -> 0.6
        CutEdge.PINKED -> ObjectShape.PINK_DEEP_MM
        CutEdge.SCALLOPED -> ObjectShape.SCALLOP_DEEP_MM
        else -> 0.0
    }

    /** One end of a side: how far short of the corner its cut stops, and how deep it is there. */
    private class End(val round: Boolean, own: CutEdge, next: CutEdge, length: Double, face: Boolean) {
        // The printed face stops where the paper's own edge does, so the core runs up to the corner.
        val short = if (round) 0.0 else depth(next, own, face && next != CutEdge.PINKED && next != CutEdge.SCALLOPED && next != CutEdge.DECKLED).coerceIn(0.0, length / 4)
        /** The same for the paper itself: a face's holes lie where the paper's do. */
        val paper = if (round) 0.0 else depth(next, own, false).coerceIn(0.0, length / 4)
        val deep = depth(own, next, face).let { if (round) min(it, 0.0) else it }
        /** Where two rows of holes meet, both leave the corner to stand between them. */
        val clear = if (own == CutEdge.NOTEBOOK && next == CutEdge.NOTEBOOK) NotebookEdge.DEEP_MM else 0.0
    }

    /** Side [i] of [r] in the order of [Side], with the half of each arc that belongs to it. */
    private fun line(r: MmRect, i: Int, q: Double, roundFrom: Boolean, roundTo: Boolean): EdgeLine {
        // Along the side from its first corner, and inwards from it.
        val (x0, y0) = when (i) { 0 -> r.minX to r.minY; 1 -> r.maxX to r.minY; 2 -> r.maxX to r.maxY; else -> r.minX to r.maxY }
        val dx = when (i) { 0 -> 1.0; 2 -> -1.0; else -> 0.0 }; val dy = when (i) { 1 -> 1.0; 3 -> -1.0; else -> 0.0 }
        val len = if (i % 2 == 0) r.width else r.height
        val pts = ArrayList<Pair<Double, Double>>(); val n = ceil(q * 0.8).toInt().coerceIn(3, 12)
        if (roundFrom) for (j in 0..n) { val a = PI / 4 * (1 - j / n.toDouble()); pts += q - q * sin(a) to q - q * cos(a) } else pts += 0.0 to 0.0
        if (roundTo) for (j in 0..n) { val a = PI / 4 * j / n; pts += len - q + q * sin(a) to q - q * cos(a) } else pts += len to 0.0
        return EdgeLine(DoubleArray(pts.size) { x0 + pts[it].first * dx - pts[it].second * dy }, DoubleArray(pts.size) { y0 + pts[it].first * dy + pts[it].second * dx }, 1.0)
    }

    /** Cuts one side from its end [a] to its end [b]. */
    private class Cut(
        private val line: EdgeLine, private val a: End, private val b: End, private val face: Boolean,
        private val around: Double, private val walked: Double, private val rnd: Random,
    ) {
        private val start = a.short; private val end = line.length - b.short; private val run = end - start

        fun run(e: CutEdge) {
            val clean = e == CutEdge.STRAIGHT || face && e != CutEdge.TORN && e != CutEdge.NOTEBOOK
            when {
                clean || run < 1 || e == CutEdge.NOTEBOOK && !NotebookEdge.fits(line.length - a.paper - b.paper - a.clear - b.clear) -> line.follow(start, end, if (clean) a.deep else 0.0)
                e == CutEdge.NOTEBOOK -> { line.put(start, a.deep); NotebookEdge.tear(line, a.paper + a.clear, line.length - b.paper - b.clear, rnd, face, start, end); line.put(end, b.deep) }
                e == CutEdge.PINKED -> teeth(ObjectShape.PINK_MM, 1, 0.6) { t -> abs(t % 1.0 - 0.5) * 2 }
                e == CutEdge.SCALLOPED -> teeth(ObjectShape.SCALLOP_MM, 4, 0.45) { t -> 1 - abs(sin(PI * t)) }
                else -> ragged(ObjectShape.Waves(rnd), e == CutEdge.TORN)
            }
        }

        /** Teeth [pitch] mm wide, deepest at a corner's point and at their tips on a rounded one; each half of one in [steps] steps. */
        private fun teeth(pitch: Double, steps: Int, most: Double, shape: (Double) -> Double) {
            var halves = Math.round(2 * run / maxOf(pitch, around * 2 * steps / ObjectShape.MAX_POINTS)).toInt().coerceAtLeast(2)
            if ((halves % 2 == 1) != (a.round != b.round)) halves++
            val phase = if (a.round) 0.5 else 0.0
            val deep = min(if (steps == 1) ObjectShape.PINK_DEEP_MM else ObjectShape.SCALLOP_DEEP_MM, 2 * run / halves * most)
            val n = halves * steps
            for (i in 0..n) line.put(start + run * i / n, if (i == 0) a.deep else if (i == n) b.deep else deep * shape(phase + i / (2.0 * steps)))
        }

        private fun ragged(w: ObjectShape.Waves, torn: Boolean) {
            val n = ceil(run / maxOf(if (torn) 0.35 else 0.8, around / ObjectShape.MAX_POINTS)).toInt().coerceAtLeast(2)
            for (i in 0..n) {
                val d = start + run * i / n; val at = walked + d
                val deep = if (torn) w.torn(at, around) + (if (face) w.core(at, around) else 0.0) else w.deckle(at, around)
                // Drawn towards each corner's meeting point.
                val near = (min(d - start, end - d) / 2.2).coerceIn(0.0, 1.0); val corner = if (d - start < end - d) a.deep else b.deep
                line.put(d, corner + (deep - corner) * near * (2 - near))
            }
        }
    }
}
