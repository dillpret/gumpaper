package app.gumpaper.app.bag

import kotlin.math.cos
import kotlin.math.sin

/** How something is seen up close: its point ([xMm], [yMm]) stands at view ([x], [y]), at [k] pixels per millimetre, turned by [turn]. */
internal class Seen(val xMm: Float, val yMm: Float, val x: Float, val y: Float, val k: Float, val turn: Float) {
    fun toward(o: Seen, t: Float) = Seen(xMm + (o.xMm - xMm) * t, yMm + (o.yMm - yMm) * t, x + (o.x - x) * t, y + (o.y - y) * t, k + (o.k - k) * t, turn + (o.turn - turn) * t)
    fun toView(mx: Double, my: Double): Pair<Float, Float> {
        val a = Math.toRadians(turn.toDouble()); val dx = (mx - xMm) * k; val dy = (my - yMm) * k
        return (x + dx * cos(a) - dy * sin(a)).toFloat() to (y + dx * sin(a) + dy * cos(a)).toFloat()
    }
    fun toMm(vx: Float, vy: Float): Pair<Double, Double> {
        val a = Math.toRadians(-turn.toDouble()); val dx = (vx - x).toDouble() / k; val dy = (vy - y).toDouble() / k
        return xMm + dx * cos(a) - dy * sin(a) to yMm + dx * sin(a) + dy * cos(a)
    }
}
