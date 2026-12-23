package app.gumpaper.core.keepsake

import app.gumpaper.core.MmRect
import kotlin.math.hypot

/**
 * Which uses of a Keepsake on one paper make one result (TAG-09): the ones near each other, about
 * a hand-span across, so underlining a phrase in five strokes is one clipping in the collection,
 * not five. Order decides nothing: the same uses always group the same way.
 */
object UseClusters {
    /** Uses with no more than this between them belong together. [Gate] TAG-09: tune on real pages. */
    const val GAP_MM = 45.0
    /** A result never grows past this, so a busy page gives several readable clippings instead of one of everything. */
    const val MAX_W_MM = 120.0
    const val MAX_H_MM = 90.0

    /** Groups [boxes] (all on one paper), as lists of indices, each group and the groups from the top down. */
    fun group(boxes: List<MmRect>): List<List<Int>> {
        class Group(var box: MmRect, val members: ArrayList<Int>)
        val open = ArrayList<Group>(); val out = ArrayList<Group>()
        for (i in boxes.indices.sortedWith(compareBy({ boxes[it].minY }, { boxes[it].minX }, { boxes[it].maxX }, { it }))) {
            val b = boxes[i]
            // Uses come from the top down, so a group too far above this one can take no more.
            open.removeAll { maxOf(it.box.minY + MAX_H_MM, it.box.maxY) < b.minY }
            val near = open.filter { fits(it.box, b) }.minByOrNull { gap(it.box, b) }
            if (near != null) { near.box = near.box.union(b); near.members += i }
            else Group(b, arrayListOf(i)).also { open += it; out += it }
        }
        return out.sortedWith(compareBy({ it.box.minY }, { it.box.minX })).map { it.members }
    }

    private fun fits(g: MmRect, b: MmRect): Boolean {
        if (gap(g, b) > GAP_MM) return false
        val u = g.union(b)
        // Something already larger than a result still takes what lies on it.
        return (u.width <= maxOf(MAX_W_MM, g.width, b.width)) && (u.height <= maxOf(MAX_H_MM, g.height, b.height))
    }

    /** The space between two boxes, 0 when they touch. */
    fun gap(a: MmRect, b: MmRect): Double =
        hypot(maxOf(0.0, a.minX - b.maxX, b.minX - a.maxX), maxOf(0.0, a.minY - b.maxY, b.minY - a.maxY))
}
