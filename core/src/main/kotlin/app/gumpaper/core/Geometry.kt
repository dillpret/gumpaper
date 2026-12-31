package app.gumpaper.core

import kotlin.math.max
import kotlin.math.min

/*
 * Document geometry is in millimetres (PROD-10, ADR 0008). Positions of things on a surface
 * are doubles in surface-local millimetres; dense data (stroke points) is stored as floats
 * relative to a nearby origin, so precision never depends on how far down a long scroll it is.
 */

/** A point in millimetres. */
data class MmPoint(val x: Double, val y: Double) {
    operator fun plus(o: MmPoint) = MmPoint(x + o.x, y + o.y)
    operator fun minus(o: MmPoint) = MmPoint(x - o.x, y - o.y)

    companion object {
        val ZERO = MmPoint(0.0, 0.0)
    }
}

/** A size in millimetres. */
data class MmSize(val width: Double, val height: Double) {
    init {
        require(width >= 0 && height >= 0) { "negative size" }
    }
}

/** An axis-aligned rectangle in millimetres. Empty when max < min. */
data class MmRect(val minX: Double, val minY: Double, val maxX: Double, val maxY: Double) {
    val width get() = maxX - minX
    val height get() = maxY - minY
    val isEmpty get() = maxX < minX || maxY < minY

    fun intersects(o: MmRect) = !isEmpty && !o.isEmpty &&
        minX <= o.maxX && maxX >= o.minX && minY <= o.maxY && maxY >= o.minY

    fun contains(x: Double, y: Double) = x in minX..maxX && y in minY..maxY

    /** What both cover, or [EMPTY]. */
    fun intersect(o: MmRect) = if (!intersects(o)) EMPTY else MmRect(maxOf(minX, o.minX), maxOf(minY, o.minY), minOf(maxX, o.maxX), minOf(maxY, o.maxY))

    fun union(o: MmRect) = when {
        isEmpty -> o
        o.isEmpty -> this
        else -> MmRect(min(minX, o.minX), min(minY, o.minY), max(maxX, o.maxX), max(maxY, o.maxY))
    }

    fun outset(d: Double) = MmRect(minX - d, minY - d, maxX + d, maxY + d)
    fun offset(dx: Double, dy: Double) = MmRect(minX + dx, minY + dy, maxX + dx, maxY + dy)

    companion object {
        val EMPTY = MmRect(0.0, 0.0, -1.0, -1.0)
        fun of(origin: MmPoint, size: MmSize) = MmRect(origin.x, origin.y, origin.x + size.width, origin.y + size.height)
    }
}
