package app.gumpaper.core.model

import app.gumpaper.core.Id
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
import kotlin.math.roundToInt
import kotlin.math.sin

/**
 * The geometry of a strip of tape (Section 9.2): as long as it was pulled and as wide as its
 * roll, running along its own x axis, with both ends cut the way the roll is.
 */
object TapeShape {
    /** A pull shorter than this lays nothing: the pen only touched the paper. */
    const val MIN_LENGTH_MM = 5.0
    const val MAX_LENGTH_MM = 600.0
    /** A pull this near to level or upright lies exactly so. */
    const val SNAP_DEG = 4.0
    private const val TOOTH_MM = 1.7
    private const val TOOTH_DEEP_MM = 1.0
    /** One tooth of the blade: how far along it, and how far out. */
    private val TOOTH = listOf(0.0 to 0.0, 0.12 to 0.12, 0.38 to 0.88, 0.5 to 1.0, 0.62 to 0.88, 0.88 to 0.12)

    /** The strip's outline, or null when it is exactly its [size] rectangle. [seed] makes hand-torn ends its own. */
    fun outline(size: MmSize, end: TapeEnd, seed: Int = 0): Outline? {
        val l = size.width; val w = size.height
        val pts = ArrayList<Double>()
        fun put(x: Double, y: Double) { pts += x; pts += y }
        when (end) {
            TapeEnd.SQUARE -> return null
            TapeEnd.SKEW -> { val d = min(w * 0.5, l / 3); put(d, 0.0); put(l, 0.0); put(l - d, w); put(0.0, w) }
            TapeEnd.ROUND -> {
                val rx = min(w / 2, l / 2); val ry = w / 2; val n = ceil(ry * 2.4).toInt().coerceIn(8, 32)
                for (i in 0..n) { val a = -PI / 2 + PI * i / n; put(l - rx + rx * cos(a), ry + ry * sin(a)) }
                for (i in 0..n) { val a = PI / 2 + PI * i / n; put(rx + rx * cos(a), ry + ry * sin(a)) }
            }
            TapeEnd.JAGGED -> {
                val teeth = (w / TOOTH_MM).roundToInt().coerceAtLeast(2); val d = min(TOOTH_DEEP_MM, l / 4)
                // Both ends come off the same blade, so one end's points face the other's notches.
                // Points and notches are a little blunt, as torn tape is (DESIGN.md: no perfect points).
                for (i in 0 until teeth) for ((at, out) in TOOTH) put(l - d + d * out, w * (i + at) / teeth)
                put(l - d + d * TOOTH[0].second, w)
                for (i in teeth downTo 1) for ((at, out) in TOOTH) put(d * out, w * (i - at) / teeth)
                put(d * TOOTH[0].second, 0.0)
            }
            TapeEnd.TORN -> return torn(size, seed, face = false)
        }
        return Outline(listOf(pts.toDoubleArray()))
    }

    /**
     * A strip torn off by hand: each end leans its own way and is frayed along the tear. [face]:
     * where the tape is whole again, a little further in than the frayed edge itself.
     */
    fun torn(size: MmSize, seed: Int, face: Boolean): Outline {
        val l = size.width; val w = size.height; val n = ceil(w / TEAR_STEP_MM).toInt().coerceAtLeast(6)
        val pts = ArrayList<Double>()
        for (end in 0..1) {
            // Neither end changes while the strip is pulled longer.
            val rnd = Random(seed * 7919L + 31 + end); val waves = ObjectShape.Waves(rnd)
            val lean = (rnd.nextDouble() - 0.5) * min(w * 0.36, 5.0); 
            val tear = DoubleArray(n + 1) { i -> val t = i / n.toDouble(); lean * t + 0.8 * waves.torn(t * w, TEAR_AROUND_MM) }
            // Its furthest fray is where the strip ends.
            val least = tear.min()
            for (i in 0..n) {
                val d = w * i / n
                val deep = min(tear[i] - least, l * 0.3) + if (face) 0.25 + 0.9 * waves.core(d, TEAR_AROUND_MM) else 0.0
                // Down the far end, then up the near one.
                if (end == 0) { pts += l - deep; pts += d } else { pts += deep; pts += w - d }
            }
        }
        return Outline(listOf(pts.toDoubleArray()))
    }
    private const val TEAR_STEP_MM = 0.3
    /** Its frays are cut from noise that would close after this far round. */
    private const val TEAR_AROUND_MM = 120.0

    /** How a strip pulled from ([x0], [y0]) to ([x1], [y1]) lies: its length, turn and top-left corner. */
    class Pull(val lengthMm: Double, val rotDeg: Float, val xMm: Double, val yMm: Double) {
        /** Exactly level or upright. */
        val square: Boolean get() = abs(rotDeg % 90f) < 0.001f
    }

    /**
     * The pull's line is the middle of the strip. Close to level or upright it snaps there; the
     * end follows the pen along that line, so the strip is never longer than the pull.
     */
    fun pull(x0: Double, y0: Double, x1: Double, y1: Double, widthMm: Double): Pull {
        val dx = x1 - x0; val dy = y1 - y0
        var deg = Math.toDegrees(atan2(dy, dx))
        val nearest = Math.round(deg / 90) * 90.0
        val off = deg - nearest
        var len = hypot(dx, dy)
        if (abs(off) < SNAP_DEG) { deg = nearest; len *= cos(Math.toRadians(off)) }
        if (deg <= -180.0) deg += 360.0
        val r = Math.toRadians(deg)
        return Pull(min(len, MAX_LENGTH_MM), deg.toFloat(), x0 + sin(r) * widthMm / 2, y0 - cos(r) * widthMm / 2)
    }

    /** How much of the way from ([x0], [y0]) on [paper] to ([x1], [y1]) stays on it, from 0 to 1. */
    fun reach(x0: Double, y0: Double, x1: Double, y1: Double, paper: MmRect): Double {
        fun until(from: Double, to: Double, lo: Double, hi: Double) = if (to > hi) (hi - from) / (to - from) else if (to < lo) (lo - from) / (to - from) else 1.0
        return min(until(x0, x1, paper.minX, paper.maxX), until(y0, y1, paper.minY, paper.maxY)).coerceIn(0.0, 1.0)
    }

    /** The strip [p] of [roll] on [paper] of [book], or null when it was pulled too short. */
    fun strip(p: Pull, roll: Sheet, id: Id, paper: Id, book: Id, now: Long): PlacedObject? {
        if (p.lengthMm < MIN_LENGTH_MM) return null
        val s = Surface(id, book, SurfaceKind.TAPE, parent = paper, orderKey = "", size = MmSize(p.lengthMm, roll.size.height), createdAt = now, modifiedAt = now)
        val look = if (roll.look.tapeEnd == TapeEnd.TORN) roll.look.copy(seed = 1 + Math.floorMod(id.hi xor id.lo, 1_000_000L).toInt()) else roll.look
        return PlacedObject(s, look, p.xMm, p.yMm, p.rotDeg).looking(look)
    }

    /** [o] made [lengthMm] long from its start: what was written past a nearer end is hidden, not lost (OBJECT-20). */
    fun lengthened(o: PlacedObject, lengthMm: Double): PlacedObject =
        o.copy(surface = o.surface.copy(size = MmSize(lengthMm.coerceIn(MIN_LENGTH_MM, MAX_LENGTH_MM), o.heightMm))).looking(o.look)
}
