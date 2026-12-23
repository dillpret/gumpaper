package app.gumpaper.core.model

import app.gumpaper.core.MmPoint
import app.gumpaper.core.MmRect
import kotlin.math.abs
import kotlin.math.max
import kotlin.math.min

/**
 * Things that hang off the edge of the page they lie on (OBJECT-27): a sticky note stuck by its
 * edge gives a little more room to write. Nothing about it is stored: a piece hangs over when its
 * place on the page reaches past the page's edge. Papers are rectangles in their own millimetres;
 * an endless side simply lies very far away.
 */
object Overhang {
    /** At least this share of a piece stays on the paper, as a sticky note needs some of itself stuck down. */
    const val LEAST_SHARE = 1.0 / 8
    /** Desk left showing past a piece that hangs over, when the view is panned to it. */
    const val ROOM_MM = 6.0
    private const val SLIVER_MM = 0.05

    /** Whether any of [p] reaches past [paper]. */
    fun hangs(p: Placed, paper: MmRect): Boolean = p.area().let {
        it.minX < paper.minX - SLIVER_MM || it.minY < paper.minY - SLIVER_MM || it.maxX > paper.maxX + SLIVER_MM || it.maxY > paper.maxY + SLIVER_MM
    }

    /** How much of [p]'s box (turned as it lies) is on [paper], from 0 to 1. */
    fun shareOn(p: Placed, paper: MmRect): Double {
        val whole = size(p.corners)
        if (whole <= 0.0) return 0.0
        var c = p.corners
        c = cut(c, { it.x - paper.minX }); c = cut(c, { paper.maxX - it.x })
        c = cut(c, { it.y - paper.minY }); c = cut(c, { paper.maxY - it.y })
        return size(c) / whole
    }

    /**
     * Where [p] stays when it is let go on [paper]: just there when enough of it is on the paper,
     * else drawn in until it is. Null when it is wholly beside the paper.
     */
    fun settled(p: Placed, paper: MmRect): Placed? {
        val share = shareOn(p, paper)
        if (share >= LEAST_SHARE) return p
        if (share <= 0.0) return null
        return drawnIn(p, paper)
    }

    /** [p] moved no further than it must for enough of it to lie on [paper], wherever it is. */
    fun drawnIn(p: Placed, paper: MmRect): Placed {
        if (shareOn(p, paper) >= LEAST_SHARE) return p
        val c = p.centre
        val dx = c.x.coerceIn(paper.minX, paper.maxX) - c.x; val dy = c.y.coerceIn(paper.minY, paper.maxY) - c.y
        // With its middle on the edge, at least a quarter of it is on the paper.
        var out = 0.0; var on = 1.0
        repeat(24) { val t = (out + on) / 2; if (shareOn(p.placedAt(xMm = p.xMm + dx * t, yMm = p.yMm + dy * t), paper) >= LEAST_SHARE) on = t else out = t }
        return p.placedAt(xMm = p.xMm + dx * on, yMm = p.yMm + dy * on)
    }

    /**
     * [now], a piece that lay as [was] and has just grown (a frame, OBJECT-19), on a paper that ends
     * at its top left corner and hides what goes past it, as a note's margin section does: moved
     * right and down as far as it must so no more of it is hidden than was.
     */
    fun clearOfCorner(was: Placed, now: Placed): Placed {
        val a = was.area(); val b = now.area()
        val dx = (min(a.minX, CLEAR_MM) - b.minX).coerceAtLeast(0.0); val dy = (min(a.minY, CLEAR_MM) - b.minY).coerceAtLeast(0.0)
        return if (dx == 0.0 && dy == 0.0) now else now.placedAt(xMm = now.xMm + dx, yMm = now.yMm + dy)
    }
    /** Paper left showing beside a piece moved clear of an edge, enough for its shadow. */
    const val CLEAR_MM = 1.0

    /**
     * [sheet], a piece of [paper] shown or exported by itself, with room for what of [things]
     * hangs off it. Only the sides that are the paper's own edge grow, not where it was cut.
     */
    fun sheet(sheet: MmRect, paper: MmRect, things: List<Placed>): MmRect {
        var r = sheet
        for (p in things) {
            val a = p.area(1.0)
            if (!a.intersects(sheet) || !hangs(p, paper)) continue
            r = MmRect(
                if (sheet.minX <= paper.minX) min(r.minX, a.minX) else r.minX, if (sheet.minY <= paper.minY) min(r.minY, a.minY) else r.minY,
                if (sheet.maxX >= paper.maxX) max(r.maxX, a.maxX) else r.maxX, if (sheet.maxY >= paper.maxY) max(r.maxY, a.maxY) else r.maxY,
            )
        }
        return r
    }

    /**
     * How far the left edge of a view [viewW] wide may go sideways: from [lo] to [hi] for the page
     * alone, and further where what [hangs] over would not show otherwise. [clearLeft] and
     * [clearRight] are the parts of the view under the controls.
     */
    fun pan(lo: Double, hi: Double, hangs: List<MmRect>, viewW: Double, clearLeft: Double = 0.0, clearRight: Double = 0.0): Pair<Double, Double> {
        if (hangs.isEmpty()) return lo to hi
        return min(lo, hangs.minOf { it.minX } - ROOM_MM - clearLeft) to max(hi, hangs.maxOf { it.maxX } + ROOM_MM - viewW + clearRight)
    }

    private fun size(c: List<MmPoint>): Double {
        var s = 0.0
        for (i in c.indices) { val a = c[i]; val b = c[(i + 1) % c.size]; s += a.x * b.y - b.x * a.y }
        return abs(s) / 2
    }

    /** The part of shape [c] where [inside] is not negative. */
    private fun cut(c: List<MmPoint>, inside: (MmPoint) -> Double): List<MmPoint> {
        val out = ArrayList<MmPoint>()
        for (i in c.indices) {
            val a = c[i]; val b = c[(i + 1) % c.size]
            val da = inside(a); val db = inside(b)
            if (da >= 0) out += a
            if ((da >= 0) != (db >= 0)) { val t = da / (da - db); out += MmPoint(a.x + (b.x - a.x) * t, a.y + (b.y - a.y) * t) }
        }
        return out
    }
}
