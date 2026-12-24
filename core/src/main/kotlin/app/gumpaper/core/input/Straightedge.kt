package app.gumpaper.core.input

import app.gumpaper.core.model.TapeShape
import kotlin.math.abs
import kotlin.math.cos
import kotlin.math.sin

/** A line on the screen that a pen is held to: through ([x], [y]), along the unit direction ([ux], [uy]). */
class RuledLine(val x: Float, val y: Float, val ux: Float, val uy: Float) {
    /** How far along the line the point nearest ([px], [py]) is. */
    fun along(px: Float, py: Float) = (px - x) * ux + (py - y) * uy
    fun xAt(s: Float) = x + ux * s
    fun yAt(s: Float) = y + uy * s
}

/**
 * Where a ruler lies on the screen (Section 5.12), in pixels: the middle of its drawing edge at
 * ([x], [y]) and its turn in degrees clockwise. At 0 the drawing edge is the upper one and the
 * ruler's body lies below it, so the hand's work above the edge stays in view.
 */
data class Straightedge(val x: Float, val y: Float, val deg: Float, val length: Float, val width: Float) {
    // Exactly level and upright, not a rounding error off them.
    private val ux = if (deg % 180f == 90f || deg % 180f == -90f) 0f else cos(Math.toRadians(deg.toDouble())).toFloat()
    private val uy = if (deg % 180f == 0f) 0f else sin(Math.toRadians(deg.toDouble())).toFloat()

    /** The middle of the body. */
    val midX get() = x - uy * width / 2
    val midY get() = y + ux * width / 2

    /** How far along the edge from its middle, and how far from it towards the body. */
    private fun along(px: Float, py: Float) = (px - x) * ux + (py - y) * uy
    private fun across(px: Float, py: Float) = -(px - x) * uy + (py - y) * ux

    fun contains(px: Float, py: Float, slop: Float = 0f) =
        abs(along(px, py)) <= length / 2 + slop && across(px, py) in -slop..width + slop

    fun moved(dx: Float, dy: Float) = copy(x = x + dx, y = y + dy)

    /** Turned to [to] degrees about the point ([px], [py]). */
    fun turned(to: Float, px: Float, py: Float): Straightedge {
        val a = Math.toRadians((to - deg).toDouble()); val c = cos(a).toFloat(); val s = sin(a).toFloat()
        val dx = x - px; val dy = y - py
        return copy(x = px + dx * c - dy * s, y = py + dx * s + dy * c, deg = to)
    }

    /**
     * Follows a pen at ([px], [py]): its edge comes up to [clearance] from the nib, so a line
     * [clearance] wide each way is drawn beside the ruler and not under it. It moves along itself
     * only when the pen nears an end, so its marks don't slide about under a small movement.
     */
    fun following(px: Float, py: Float, clearance: Float): Straightedge {
        val s = along(px, py); val room = length * REACH / 2
        val slide = s - s.coerceIn(-room, room); val d = across(px, py) + clearance
        return moved(ux * slide - uy * d, uy * slide + ux * d)
    }

    /**
     * The line a pen landing at ([px], [py]) is held to: through that very point, parallel to the
     * ruler (RULER-03). With [fromEdge], a pen that lands on the ruler itself draws along the
     * nearer of its long edges instead, [clearance] away from it.
     */
    fun line(px: Float, py: Float, clearance: Float, fromEdge: Boolean): RuledLine {
        val d = across(px, py)
        if (!fromEdge || !contains(px, py)) return RuledLine(px, py, ux, uy)
        val off = (if (d <= width / 2) -clearance else width + clearance) - d
        return RuledLine(px - uy * off, py + ux * off, ux, uy)
    }

    /** Pushed back so that the middle of its body is on a screen [w] by [h]. */
    fun within(w: Float, h: Float) = moved(midX.coerceIn(0f, w) - midX, midY.coerceIn(0f, h) - midY)

    companion object {
        /** The share of its length the pen can wander along before the ruler slides with it. */
        private const val REACH = 0.8f

        /** [deg] kept within -180..180. */
        fun norm(deg: Float): Float { val d = deg % 360f; return if (d > 180f) d - 360f else if (d <= -180f) d + 360f else d }

        /** A turn close to level or upright lies exactly so (RULER-02), just as tape does. */
        fun snapped(deg: Float): Float {
            val near = Math.round(deg / 90f) * 90f
            return if (abs(deg - near) <= TapeShape.SNAP_DEG) near else deg
        }
        fun isSquare(deg: Float) = deg % 90f == 0f
    }
}
