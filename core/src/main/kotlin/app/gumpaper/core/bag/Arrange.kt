package app.gumpaper.core.bag

import app.gumpaper.core.MmRect
import app.gumpaper.core.model.Place
import kotlin.math.abs
import kotlin.math.cos
import kotlin.math.max
import kotlin.math.min
import kotlin.math.roundToInt
import kotlin.math.sin

/**
 * Gentle arranging help for the bag workshop (owner, 2026-12-20): a slight pull that lines a
 * dragged thing up with its neighbours, so a neat row of pens or straps is easy, and a slight pull
 * toward upright and sideways when turning something. The pull is weak on purpose: it only acts
 * within a small distance, so free placement (BAG-03) is never fought.
 */
object Arrange {
    /** Where a snapped edge or centre lines up, for drawing a faint guide. */
    data class Guide(val vertical: Boolean, val atMm: Double)

    /** How far to move a dragged box, and the guides it now lines up on. */
    data class Snap(val dx: Double, val dy: Double, val guides: List<Guide>) {
        val snapped get() = guides.isNotEmpty()
    }

    /**
     * Snaps [moving] to [others] along each axis on its own: left edges to left edges, centres to
     * centres, right edges to right edges (and the same for top, middle and bottom), and to the
     * same gap as its neighbours in a row or column. Only matches nearer than [thresholdMm] count;
     * the nearest wins.
     */
    fun snap(moving: MmRect, others: List<MmRect>, thresholdMm: Double): Snap {
        val guides = ArrayList<Guide>(2)
        val dx = axis(moving, others, thresholdMm, true, guides)
        val dy = axis(moving, others, thresholdMm, false, guides)
        return Snap(dx ?: 0.0, dy ?: 0.0, guides)
    }

    private fun axis(m: MmRect, others: List<MmRect>, t: Double, x: Boolean, guides: MutableList<Guide>): Double? {
        fun lo(r: MmRect) = if (x) r.minX else r.minY
        fun hi(r: MmRect) = if (x) r.maxX else r.maxY
        fun mid(r: MmRect) = (lo(r) + hi(r)) / 2
        // The other axis: boxes beside the moving one in a row (for x) share some of its height.
        fun across(r: MmRect) = if (x) min(r.maxY, m.maxY) - max(r.minY, m.minY) else min(r.maxX, m.maxX) - max(r.minX, m.minX)
        var best: Double? = null
        var guide = 0.0
        fun offer(delta: Double, at: Double) {
            if (abs(delta) <= t && (best == null || abs(delta) < abs(best!!) - 1e-9)) { best = delta; guide = at }
        }
        for (o in others) {
            offer(lo(o) - lo(m), lo(o)); offer(mid(o) - mid(m), mid(o)); offer(hi(o) - hi(m), hi(o))
        }
        // Even spacing: in the same row (or column), the gap to the nearest neighbour matches the
        // gap that neighbour has to its own nearest one.
        val row = others.filter { across(it) > 0.0 }.sortedBy { lo(it) }
        for (i in row.indices) {
            val n = row[i]
            val gaps = ArrayList<Double>(2)
            if (i > 0) gaps += lo(n) - hi(row[i - 1])
            if (i < row.size - 1) gaps += lo(row[i + 1]) - hi(n)
            for (g in gaps) if (g > 0.5) {
                offer(hi(n) + g - lo(m), hi(n) + g) // after n
                offer(lo(n) - g - hi(m), lo(n) - g) // before n
            }
        }
        best?.let { guides += Guide(x, guide) }
        return best
    }

    /**
     * Turns [deg] to the nearest quarter turn when within [pullDeg] of it, else leaves it, and
     * keeps it within 0..360.
     */
    fun snapAngle(deg: Float, pullDeg: Float = 5f): Float {
        val norm = ((deg % 360f) + 360f) % 360f
        val q = (norm / 90f).roundToInt() * 90f
        return if (abs(norm - q) <= pullDeg) q % 360f else norm
    }

    /**
     * The upright box of a [w] by [h] millimetre thing whose top-centre is at ([x], [y]) and
     * which is turned [rotDeg] clockwise about that point (how bag tools are placed).
     */
    fun turnedBox(x: Double, y: Double, w: Double, h: Double, rotDeg: Float): MmRect {
        val a = Math.toRadians(rotDeg.toDouble()); val c = cos(a); val s = sin(a)
        var minX = Double.MAX_VALUE; var minY = Double.MAX_VALUE; var maxX = -Double.MAX_VALUE; var maxY = -Double.MAX_VALUE
        for ((px, py) in listOf(-w / 2 to 0.0, w / 2 to 0.0, w / 2 to h, -w / 2 to h)) {
            val qx = x + px * c - py * s; val qy = y + px * s + py * c
            minX = min(minX, qx); maxX = max(maxX, qx); minY = min(minY, qy); maxY = max(maxY, qy)
        }
        return MmRect(minX, minY, maxX, maxY)
    }

    /** [p] turned to [deg] about the middle of the [w] by [h] thing lying there, so it stays where it was. */
    fun turnedAbout(p: Place, w: Double, h: Double, deg: Float): Place {
        val from = turnedBox(p.xMm, p.yMm, w, h, p.rotDeg); val to = turnedBox(p.xMm, p.yMm, w, h, deg)
        return p.copy(xMm = p.xMm + (from.minX + from.maxX - to.minX - to.maxX) / 2, yMm = p.yMm + (from.minY + from.maxY - to.minY - to.maxY) / 2, rotDeg = deg)
    }

    /** A point in a turned thing's own millimetres (top-centre origin, unturned). */
    fun toLocal(x: Double, y: Double, rotDeg: Float, px: Double, py: Double): Pair<Double, Double> {
        val a = Math.toRadians(-rotDeg.toDouble()); val dx = px - x; val dy = py - y
        return (dx * cos(a) - dy * sin(a)) to (dx * sin(a) + dy * cos(a))
    }
}
