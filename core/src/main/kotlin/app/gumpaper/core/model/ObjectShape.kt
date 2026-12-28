package app.gumpaper.core.model

import app.gumpaper.core.MmRect
import app.gumpaper.core.MmSize
import java.util.Random
import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.atan2
import kotlin.math.ceil
import kotlin.math.cos
import kotlin.math.hypot
import kotlin.math.min
import kotlin.math.sin

/**
 * The geometry of placed objects (OBJECT-17 to OBJECT-20): from a sheet's size and its
 * [ObjectLook] to the shape that shows, takes ink and is cut by the eraser. Pure and seeded, so
 * the screen, the export and the stroke splitter always agree.
 */
object ObjectShape {
    /** The part of the picture or sheet that shows, before any frame. */
    fun content(size: MmSize, look: ObjectLook): MmRect = look.crop ?: MmRect(0.0, 0.0, size.width, size.height)

    /** The opening the picture shows through: [content] in the look's shape, with a clean edge. */
    fun window(size: MmSize, look: ObjectLook): Outline = shaped(content(size, look), look, 0.0)

    /**
     * The whole object's outline with its frame, border and edge, or null when it is exactly the
     * plain [size] rectangle (which needs no stored outline, ENG-15).
     */
    fun outline(size: MmSize, look: ObjectLook): Outline? {
        look.tapeEnd?.let { return TapeShape.outline(size, it) }
        val plain = look.crop == null && look.shape == CutShape.RECT && look.edge == CutEdge.STRAIGHT &&
            (look.frame == FrameStyle.NONE || look.frameMm == 0.0) && look.borderMm == 0.0
        if (plain) return null
        val r = content(size, look)
        val w = look.frameMm
        val outer = when (look.frame) {
            FrameStyle.NONE -> shaped(r, look, look.borderMm)
            FrameStyle.PRINT -> shaped(r, look, w)
            FrameStyle.POLAROID -> rounded(MmRect(r.minX - w, r.minY - w, r.maxX + w, r.maxY + w * ObjectLook.POLAROID_FOOT), 0.8)
            FrameStyle.MAT -> Outline.rect(r.outset(w))
        }
        return if (look.edge == CutEdge.STRAIGHT) outer else edged(outer, look.edge, look.seed)
    }

    /** [r] grown by [grow] all round, in the look's shape. */
    private fun shaped(r: MmRect, look: ObjectLook, grow: Double): Outline = when (look.shape) {
        CutShape.RECT -> Outline.rect(r.outset(grow))
        CutShape.ROUNDED -> rounded(r.outset(grow), look.cornerMm + grow)
        CutShape.OVAL -> oval(r.outset(grow))
        CutShape.FREE -> look.cut!!.let { if (grow > 0) Contour.grown(it, grow) else it }
    }

    fun rounded(r: MmRect, radiusMm: Double): Outline {
        val q = radiusMm.coerceIn(0.0, min(r.width, r.height) / 2)
        if (q < 0.05) return Outline.rect(r)
        val n = ceil(q * 1.6).toInt().coerceIn(4, 24)
        val pts = ArrayList<Double>()
        val centres = listOf(r.maxX - q to r.minY + q, r.maxX - q to r.maxY - q, r.minX + q to r.maxY - q, r.minX + q to r.minY + q)
        for ((i, c) in centres.withIndex()) for (j in 0..n) {
            val a = -PI / 2 + i * PI / 2 + j * PI / 2 / n
            pts += c.first + q * cos(a); pts += c.second + q * sin(a)
        }
        return Outline(listOf(pts.toDoubleArray()))
    }

    fun oval(r: MmRect): Outline {
        val a = r.width / 2; val b = r.height / 2
        val n = ceil((a + b) * 1.2).toInt().coerceIn(32, 180)
        return Outline(listOf(DoubleArray(n * 2) { i ->
            val t = 2 * PI * (i / 2) / n
            if (i % 2 == 0) r.minX + a + a * cos(t) else r.minY + b + b * sin(t)
        }))
    }

    // ---- Edges (OBJECT-18) ----

    /** Most points an edge may add, so a poster-sized torn sheet stays quick to test and store. */
    private const val MAX_POINTS = 1400
    /** A turn sharper than this is a corner: teeth start and end on it. */
    private val CORNER = Math.toRadians(35.0)

    /**
     * [o] with its outer edge cut as [edge]. Every style cuts inwards from the straight line, so
     * an object never grows past its size and ink near the edge is hidden, not moved.
     */
    fun edged(o: Outline, edge: CutEdge, seed: Int): Outline {
        if (edge == CutEdge.STRAIGHT) return o
        // Holes inside a traced cut keep their clean edge: only the outside is torn or punched.
        val outer = o.rings.indices.maxByOrNull { abs(area(o.rings[it])) } ?: return o
        return Outline(o.rings.mapIndexed { i, r -> if (i == outer) edgeRing(r, edge, seed) else r })
    }

    /**
     * Where the printed face of a torn piece ends, a little inside its [outline]: between the two
     * shows the paper's pale core, wide here and narrow there as real tears leave it (OBJECT-18).
     */
    fun tornFace(size: MmSize, look: ObjectLook): Outline = outline(size, look.copy(edge = CutEdge.STRAIGHT))
        .let { it ?: Outline.rect(size.width, size.height) }
        .let { o -> Outline(o.rings.mapIndexed { i, r -> if (i == o.rings.indices.maxByOrNull { k -> abs(area(o.rings[k])) }) edgeRing(r, CutEdge.TORN, look.seed, face = true) else r }) }

    private fun area(r: DoubleArray): Double {
        var a = 0.0; val n = r.size / 2
        for (i in 0 until n) { val j = (i + 1) % n; a += r[2 * i] * r[2 * j + 1] - r[2 * j] * r[2 * i + 1] }
        return a / 2
    }

    /** Part of what makes each edge fall as it does: fixed for ever, or edges already cut would change. */
    private val WAVE = mapOf(CutEdge.STRAIGHT to 0, CutEdge.TORN to 1, CutEdge.DECKLED to 2, CutEdge.SCALLOPED to 3, CutEdge.PINKED to 4)

    private fun edgeRing(ring: DoubleArray, edge: CutEdge, seed: Int, face: Boolean = false): DoubleArray {
        val n = ring.size / 2
        // Inwards is to the left of travel for a ring that runs clockwise on screen (positive area).
        val inward = if (area(ring) > 0) 1.0 else -1.0
        fun x(i: Int) = ring[2 * Math.floorMod(i, n)]
        fun y(i: Int) = ring[2 * Math.floorMod(i, n) + 1]
        val corners = (0 until n).filter { i ->
            val a = atan2(y(i) - y(i - 1), x(i) - x(i - 1)); val b = atan2(y(i + 1) - y(i), x(i + 1) - x(i))
            var d = b - a; while (d > PI) d -= 2 * PI; while (d < -PI) d += 2 * PI
            abs(d) > CORNER
        }
        val starts = corners.ifEmpty { listOf(0) }
        val perimeter = (0 until n).sumOf { hypot(x(it + 1) - x(it), y(it + 1) - y(it)) }
        val rnd = Random(seed * 7919L + WAVE.getValue(edge))
        val noise = Waves(rnd)
        val out = ArrayList<Double>()
        var walked = 0.0
        for ((si, s) in starts.withIndex()) {
            var e = starts[(si + 1) % starts.size]; if (e <= s) e += n
            // This side as points with their distance along it.
            val px = DoubleArray(e - s + 1) { x(s + it) }; val py = DoubleArray(e - s + 1) { y(s + it) }
            val at = DoubleArray(px.size); for (i in 1 until px.size) at[i] = at[i - 1] + hypot(px[i] - px[i - 1], py[i] - py[i - 1])
            val len = at.last()
            if (len < 0.01) continue
            var seg = 0
            /** Adds the point [d] mm along this side, cut [depth] mm inwards. */
            fun put(d: Double, depth: Double) {
                while (seg < px.size - 2 && at[seg + 1] < d) seg++
                val l = (at[seg + 1] - at[seg]).coerceAtLeast(1e-9); val t = ((d - at[seg]) / l).coerceIn(0.0, 1.0)
                val dx = (px[seg + 1] - px[seg]) / l; val dy = (py[seg + 1] - py[seg]) / l
                out += px[seg] + (px[seg + 1] - px[seg]) * t - dy * depth * inward
                out += py[seg] + (py[seg + 1] - py[seg]) * t + dx * depth * inward
            }
            // Both sides of a corner start as far in as they are cut deep, so they meet in one
            // point; starting on the corner itself would leave a sliver of paper standing there.
            fun from(deep: Double) = if (corners.isEmpty()) 0.0 else min(deep, len / 4)
            when (edge) {
                CutEdge.PINKED -> {
                    val m = from(PINK_DEEP_MM); val run = len - 2 * m
                    val teeth = teeth(run, PINK_MM, perimeter, 2)
                    val deep = min(PINK_DEEP_MM, run / teeth * 0.6)
                    for (i in 0 until teeth) { put(m + run * i / teeth, deep); put(m + run * (i + 0.5) / teeth, 0.0) }
                    if (corners.isNotEmpty()) put(len - m, deep)
                }
                CutEdge.SCALLOPED -> {
                    val m = from(SCALLOP_DEEP_MM); val run = len - 2 * m
                    val teeth = teeth(run, SCALLOP_MM, perimeter, SCALLOP_STEPS)
                    val deep = min(SCALLOP_DEEP_MM, run / teeth * 0.45)
                    for (i in 0 until teeth) for (j in 0 until SCALLOP_STEPS) {
                        val t = j / SCALLOP_STEPS.toDouble()
                        put(m + run * (i + t) / teeth, deep * (1 - sin(PI * t)))
                    }
                    if (corners.isNotEmpty()) put(len - m, deep)
                }
                CutEdge.DECKLED, CutEdge.TORN -> {
                    val step = maxOf(if (edge == CutEdge.TORN) 0.5 else 0.8, perimeter / MAX_POINTS)
                    val m = from(if (face) 1.9 else if (edge == CutEdge.TORN) 1.1 else 0.6); val run = len - 2 * m
                    val steps = ceil(run / step).toInt().coerceAtLeast(2)
                    for (i in 0 until steps + (if (corners.isEmpty()) 0 else 1)) {
                        val d = m + run * i / steps; val w = walked + d
                        put(d, (if (edge == CutEdge.TORN) noise.torn(w, perimeter) else noise.deckle(w, perimeter)) + (if (face) noise.core(w, perimeter) else 0.0))
                    }
                }
                CutEdge.STRAIGHT -> Unit
            }
            walked += len
        }
        return if (out.size >= 6) out.toDoubleArray() else ring
    }

    private fun teeth(len: Double, pitch: Double, perimeter: Double, pointsEach: Int): Int {
        val p = maxOf(pitch, perimeter * pointsEach / MAX_POINTS)
        return Math.round(len / p).toInt().coerceAtLeast(1)
    }

    const val PINK_MM = 2.4
    const val PINK_DEEP_MM = 1.3
    const val SCALLOP_MM = 4.2
    const val SCALLOP_DEEP_MM = 1.7
    private const val SCALLOP_STEPS = 7

    /** Smooth seeded noise round the edge that meets itself where it began. */
    private class Waves(rnd: Random) {
        private val table = DoubleArray(1024) { rnd.nextDouble() }
        /** Value noise at [d] of [around] mm with features about [size] mm long, 0..1. */
        private fun at(d: Double, around: Double, size: Double, salt: Int): Double {
            val cells = Math.round(around / size).toInt().coerceAtLeast(3)
            val p = d / around * cells; val i = Math.floor(p).toInt(); val t = p - i; val s = t * t * (3 - 2 * t)
            fun v(k: Int) = table[(Math.floorMod(k, cells) * 7 + salt * 131) and 1023]
            return v(i) + (v(i + 1) - v(i)) * s
        }
        /** The feathered, wavering edge of handmade paper. */
        fun deckle(d: Double, around: Double) = 0.75 * at(d, around, 6.5, 1) + 0.35 * at(d, around, 2.2, 2)
        /** A tear: slow wander, short bites and fibres. */
        fun torn(d: Double, around: Double): Double {
            val bite = at(d, around, 3.4, 4)
            return 1.3 * at(d, around, 11.0, 3) + 0.9 * bite * bite + 0.35 * at(d, around, 1.1, 5)
        }
        /** How wide a tear's pale core shows. */
        fun core(d: Double, around: Double): Double { val a = at(d, around, 7.0, 6); return 0.25 + 1.5 * a * a + 0.3 * at(d, around, 0.9, 7) }
    }
}
