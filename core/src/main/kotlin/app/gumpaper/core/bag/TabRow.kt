package app.gumpaper.core.bag

import kotlin.math.abs

/**
 * Where a new divider's tab goes along the bag's top edge (BAG-03). Nothing already there moves
 * (BAG-04), so it takes the spot farthest from every other tab: clear of them all while there is
 * room, and once the row is full, half over two neighbours rather than right on top of one.
 * Places are tabX values, 0 to 1 along the edge.
 */
object TabRow {
    /** The last place a tab can be slid to: past it is the workshop's "+" tab. */
    const val LAST = 0.86f

    fun freeSpot(taken: List<Float>): Float {
        if (taken.isEmpty()) return 0.5f
        val xs = taken.map { it.coerceIn(0f, 1f) }.sorted()
        val spots = xs.zipWithNext { a, b -> (a + b) / 2 }.filter { it <= LAST } + 0f + LAST
        fun room(x: Float) = xs.minOf { abs(it - x) }
        // Of equally good spots the last one, as new dividers come after the others.
        return spots.sorted().reduce { best, x -> if (room(x) >= room(best) - 1e-4f) x else best }
    }
}
