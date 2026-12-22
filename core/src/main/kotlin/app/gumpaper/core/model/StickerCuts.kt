package app.gumpaper.core.model

import app.gumpaper.core.MmRect
import app.gumpaper.core.MmSize
import kotlin.math.PI
import kotlin.math.cos
import kotlin.math.pow
import kotlin.math.sin

/**
 * The drawn stickers that come with the app (SCRAP-02, BAG-18): each one's size and the line it is
 * cut along, in millimetres. The app draws what is printed on them, by the same names. A placed
 * sticker keeps its own copy of the cut, so a later redrawing never changes ink already on one.
 */
object StickerCuts {
    const val TICKET = "ticket"; const val TAG = "tag"; const val CORNER = "corner"; const val STAMP = "stamp"
    const val HEART = "heart"; const val STAR = "star"; const val FLOWER = "flower"; const val LEAF = "leaf"
    val ALL = listOf(TICKET, TAG, CORNER, STAMP, HEART, STAR, FLOWER, LEAF)

    fun size(art: String): MmSize = when (art) {
        TICKET -> MmSize(54.0, 25.0); TAG -> MmSize(30.0, 54.0); CORNER -> MmSize(16.0, 16.0); STAMP -> MmSize(24.0, 29.0)
        HEART -> MmSize(20.0, 18.0); STAR -> MmSize(20.0, 20.0); FLOWER -> MmSize(22.0, 22.0); LEAF -> MmSize(16.0, 34.0)
        else -> error("no sticker called $art")
    }

    /** A sticker of [art] in [argb], as the starter book has it. */
    fun sheet(art: String, argb: Int, borderMm: Double = 0.0): Sheet =
        Sheet(ObjectLook(art = art, paperArgb = argb, borderMm = borderMm, shape = CutShape.FREE, cut = cut(art)), size(art))

    /** Points along joined cubic curves from ([x0], [y0]), each given as two handles and an end. */
    private fun curves(x0: Double, y0: Double, vararg c: DoubleArray): List<Pair<Double, Double>> {
        val out = arrayListOf(x0 to y0); var x = x0; var y = y0
        for (q in c) {
            for (i in 1..14) { val t = i / 14.0; val u = 1 - t
                out += (u * u * u * x + 3 * u * u * t * q[0] + 3 * u * t * t * q[2] + t * t * t * q[4]) to (u * u * u * y + 3 * u * u * t * q[1] + 3 * u * t * t * q[3] + t * t * t * q[5]) }
            x = q[4]; y = q[5]
        }
        return out
    }

    private fun cut(art: String): Outline {
        val s = size(art); val w = s.width; val h = s.height
        fun ring(n: Int, f: (Double) -> Pair<Double, Double>) = DoubleArray(n * 2).also { a -> for (i in 0 until n) { val (x, y) = f(2 * PI * i / n); a[2 * i] = x; a[2 * i + 1] = y } }
        return when (art) {
            TICKET -> {
                // A half-round bite out of each short end, and small nicks where the stub tears off.
                val p = ArrayList<Double>()
                fun arc(cx: Double, cy: Double, r: Double, from: Double, to: Double) { for (i in 0..10) { val a = from + (to - from) * i / 10; p += cx + r * cos(a); p += cy + r * sin(a) } }
                val x = w * 0.72; val nick = 1.3; val bite = 3.4
                p += 0.0; p += 0.0
                arc(x, 0.0, nick, PI, 0.0); p += w; p += 0.0
                arc(w, h / 2, bite, -PI / 2, -3 * PI / 2); p += w; p += h
                arc(x, h, nick, 0.0, -PI); p += 0.0; p += h
                arc(0.0, h / 2, bite, PI / 2, -PI / 2)
                Outline(listOf(p.toDoubleArray()))
            }
            TAG -> Outline(listOf(
                doubleArrayOf(w * 0.27, 0.0, w * 0.73, 0.0, w, h * 0.15, w, h - 0.8, w - 0.8, h, 0.8, h, 0.0, h - 0.8, 0.0, h * 0.15),
                ring(28) { t -> w / 2 + 2.1 * cos(t) to 7.2 + 2.1 * sin(t) }))
            // The long side is where the photo's corner tucks in under the slit.
            CORNER -> Outline(listOf(doubleArrayOf(0.0, 0.0, w, 0.0, w - 1.2, 1.2, 1.2, h - 1.2, 0.0, h)))
            HEART -> {
                // One side as curves, with a softly rounded point; the other is its mirror.
                val side = curves(0.5, 0.2, doubleArrayOf(0.55, 0.05, 0.68, 0.0, 0.76, 0.0), doubleArrayOf(0.92, 0.0, 1.0, 0.14, 1.0, 0.29), doubleArrayOf(1.0, 0.56, 0.7, 0.79, 0.55, 0.965), doubleArrayOf(0.53, 0.99, 0.515, 1.0, 0.5, 1.0))
                val p = ArrayList<Double>()
                for ((x, y) in side) { p += x * w; p += y * h }
                for ((x, y) in side.subList(1, side.size - 1).asReversed()) { p += (1 - x) * w; p += y * h }
                Outline(listOf(p.toDoubleArray()))
            }
            STAMP -> {
                // Torn along its perforation: small round bites all the way round, none at the corners.
                val p = ArrayList<Double>(); val r = 0.52
                fun side(x0: Double, y0: Double, dx: Double, dy: Double, len: Double) {
                    val n = (len / 1.85).toInt()
                    p += x0; p += y0
                    for (i in 0 until n) for (j in 0..6) { val a = PI * j / 6; val along = len * (i + 0.5) / n - r * cos(a); val deep = r * sin(a); p += x0 + dx * along - dy * deep; p += y0 + dy * along + dx * deep }
                }
                side(0.0, 0.0, 1.0, 0.0, w); side(w, 0.0, 0.0, 1.0, h); side(w, h, -1.0, 0.0, w); side(0.0, h, 0.0, -1.0, h)
                Outline(listOf(p.toDoubleArray()))
            }
            // Rounded points: a drawn star, not a geometric one.
            STAR -> Outline(listOf(ring(100) { t -> val r = w * (0.375 + 0.105 * cos(5 * t) + 0.02 * cos(10 * t)); w / 2 + r * sin(t) to h * 0.52 - r * cos(t) }))
            FLOWER -> Outline(listOf(ring(108) { t -> val r = w * (0.36 + 0.125 * kotlin.math.abs(cos(3 * t)).pow(0.7)); w / 2 + r * sin(t) to h / 2 - r * cos(t) }))
            LEAF -> Outline(listOf(ring(80) { t ->
                val v = (1 - cos(t)) / 2 // 0 at the tip, 1 where the stalk starts
                val wide = if (v < 0.86) w * 0.47 * sin(PI * (v / 0.86).pow(0.8)).coerceAtLeast(0.0).pow(0.8) else 0.0
                w / 2 + (if (t < PI) 1 else -1) * maxOf(wide, 0.55) to 0.4 + v * (h - 0.8)
            }))
            else -> error("no sticker called $art")
        }
    }
}
