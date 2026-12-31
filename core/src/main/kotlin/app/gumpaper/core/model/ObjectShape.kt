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
        look.tapeEnd?.let { return TapeShape.outline(size, it, look.seed) }
        val plain = look.crop == null && look.shape == CutShape.RECT && !look.hasEdge &&
            (look.frame == FrameStyle.NONE || look.frameMm == 0.0) && look.borderMm == 0.0
        if (plain) return null
        look.cutSides?.let { return SideEdges.outline(box(size, look), roundingOf(look), it, look.seed, face = false) }
        val outer = uncut(size, look)
        return if (look.edge == CutEdge.STRAIGHT) outer else edged(outer, look.edge, look.seed)
    }

    /** A piece with sides as the rectangle round its frame, or round the room its edges need beside words. */
    private fun box(size: MmSize, look: ObjectLook): MmRect {
        val r = content(size, look); val w = look.frameMm
        return when (look.frame) {
            FrameStyle.NONE -> MmRect(r.minX - look.roomFor(Side.LEFT), r.minY - look.roomFor(Side.TOP), r.maxX + look.roomFor(Side.RIGHT), r.maxY + look.roomFor(Side.BOTTOM))
            FrameStyle.POLAROID -> polaroid(r, w)
            FrameStyle.PRINT, FrameStyle.MAT -> r.outset(w)
        }
    }

    private fun roundingOf(look: ObjectLook): Double = when (look.frame) {
        FrameStyle.POLAROID -> POLAROID_ROUND_MM
        FrameStyle.MAT -> 0.0
        FrameStyle.NONE, FrameStyle.PRINT -> if (look.shape == CutShape.ROUNDED) look.cornerMm + if (look.frame == FrameStyle.PRINT) look.frameMm else 0.0 else 0.0
    }

    private fun polaroid(r: MmRect, w: Double) = MmRect(r.minX - w, r.minY - w, r.maxX + w, r.maxY + w * ObjectLook.POLAROID_FOOT)
    private const val POLAROID_ROUND_MM = 0.8

    /** The whole object with its frame or border, before its edge is cut. */
    private fun uncut(size: MmSize, look: ObjectLook): Outline {
        val r = content(size, look)
        val w = look.frameMm
        return when (look.frame) {
            // Words need room beside the holes only.
            FrameStyle.NONE -> if (look.holesBesideWords) shaped(MmRect(r.minX - look.borderMm, r.minY, r.maxX, r.maxY), look, 0.0) else shaped(r, look, look.borderMm)
            FrameStyle.PRINT -> shaped(r, look, w)
            FrameStyle.POLAROID -> rounded(polaroid(r, w), POLAROID_ROUND_MM)
            FrameStyle.MAT -> Outline.rect(r.outset(w))
        }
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
    internal const val MAX_POINTS = 1400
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
        return Outline(o.rings.mapIndexed { i, r -> if (i == outer) cutRing(r, edge, seed) else r })
    }

    /**
     * Where the printed face of a torn piece ends, a little inside its [outline]: between the two
     * the paper's own pale core shows, wide here and hardly at all there, as real tears leave it (OBJECT-18).
     */
    fun tornFace(size: MmSize, look: ObjectLook): Outline = look.cutSides?.let { SideEdges.outline(box(size, look), roundingOf(look), it, look.seed, face = true) } ?: uncut(size, look)
        .let { o -> Outline(o.rings.mapIndexed { i, r -> if (i == o.rings.indices.maxByOrNull { k -> abs(area(o.rings[k])) }) cutRing(r, look.edge, look.seed, face = true) else r }) }

    private fun area(r: DoubleArray): Double {
        var a = 0.0; val n = r.size / 2
        for (i in 0 until n) { val j = (i + 1) % n; a += r[2 * i] * r[2 * j + 1] - r[2 * j] * r[2 * i + 1] }
        return a / 2
    }

    /** Part of what makes each edge fall as it does: fixed for ever, or edges already cut would change. */
    internal val WAVE = mapOf(CutEdge.STRAIGHT to 0, CutEdge.TORN to 1, CutEdge.DECKLED to 2, CutEdge.SCALLOPED to 3, CutEdge.PINKED to 4, CutEdge.NOTEBOOK to 5)

    /** [face]: where the printed face ends, on an edge that tears ([tornFace]). */
    private fun cutRing(ring: DoubleArray, edge: CutEdge, seed: Int, face: Boolean = false): DoubleArray =
        if (edge == CutEdge.NOTEBOOK) NotebookEdge.ring(ring, if (area(ring) > 0) 1.0 else -1.0, seed, face) else edgeRing(ring, edge, seed, face)

    private fun edgeRing(ring: DoubleArray, edge: CutEdge, seed: Int, face: Boolean): DoubleArray {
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
                CutEdge.DECKLED -> along(len, from(0.6), maxOf(0.8, perimeter / MAX_POINTS), corners.isNotEmpty()) { d -> put(d, noise.deckle(walked + d, perimeter)) }
                CutEdge.TORN -> torn(noise, face, len, walked, perimeter, corners.isNotEmpty(), ::put)
                CutEdge.STRAIGHT, CutEdge.NOTEBOOK -> Unit
            }
            walked += len
        }
        return if (out.size >= 6) out.toDoubleArray() else ring
    }

    /** The points of one side, [len] mm long, about [step] mm apart and starting [m] mm from its corners when it has them. */
    private inline fun along(len: Double, m: Double, step: Double, cornered: Boolean, point: (Double) -> Unit) {
        val run = len - 2 * m; val steps = ceil(run / step).toInt().coerceAtLeast(2)
        for (i in 0 until steps + (if (cornered) 1 else 0)) point(m + run * i / steps)
    }

    /** One side torn, [walked] mm round the edge. */
    private fun torn(noise: Waves, face: Boolean, len: Double, walked: Double, perimeter: Double, cornered: Boolean, put: (Double, Double) -> Unit) {
        val m = if (cornered) min(if (face) 2.0 else 1.6, len / 4) else 0.0
        along(len, m, maxOf(0.35, perimeter / MAX_POINTS), cornered) { d ->
            val w = walked + d; val deep = noise.torn(w, perimeter) + if (face) noise.core(w, perimeter) else 0.0
            // Drawn towards the corner's meeting point, or a shallow stretch there would leave a horn.
            val near = if (cornered) (min(d - m, len - m - d) / 2.2).coerceIn(0.0, 1.0) else 1.0
            put(d, m + (deep - m) * near * (2 - near))
        }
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
    internal class Waves(rnd: Random) {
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
        /** A tear: slow wander, short bites and a ragged, fibrous line. */
        fun torn(d: Double, around: Double): Double {
            val bite = at(d, around, 3.4, 4)
            return 1.2 * at(d, around, 12.0, 3) + 0.7 * bite * bite + 0.35 * at(d, around, 1.3, 5) + 0.4 * at(d, around, 0.6, 8)
        }
        /** How wide a tear's pale core shows: a broad shelf in some stretches, a mere thread in others. */
        fun core(d: Double, around: Double): Double {
            val shelf = at(d, around, 19.0, 6); val nibble = at(d, around, 2.6, 7)
            return 0.04 + 1.3 * shelf * shelf * shelf + 0.75 * nibble * nibble * (0.25 + shelf) + 0.2 * at(d, around, 0.7, 9)
        }
    }
}
