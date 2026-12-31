package app.gumpaper.app.bag

import android.view.MotionEvent
import app.gumpaper.app.surface.ClipGestures
import kotlin.math.abs
import kotlin.math.atan2

/** Two fingers turning something, with the same soft catch at each quarter turn as on a page (OBJECT-09). */
internal class TwoFingerTurn {
    var on = false
        private set
    private var from = 0f; private var was = 0f
    private var x = 0f; private var y = 0f

    fun midX(e: MotionEvent) = (e.getX(0) + e.getX(1)) / 2
    fun midY(e: MotionEvent) = (e.getY(0) + e.getY(1)) / 2
    private fun angle(e: MotionEvent) = Math.toDegrees(atan2((e.getY(1) - e.getY(0)).toDouble(), (e.getX(1) - e.getX(0)).toDouble())).toFloat()

    fun begin(e: MotionEvent, turn: Float) { on = true; was = turn; from = angle(e); x = midX(e); y = midY(e) }

    /** Gives how far the fingers moved together since the last time, in pixels, and how it is turned now. */
    fun move(e: MotionEvent, to: (Float, Float, Float) -> Unit) {
        val dx = midX(e) - x; val dy = midY(e) - y; x += dx; y += dy
        val turned = was + angle(e) - from; val square = Math.round(turned / 90f) * 90f
        to(dx, dy, if (abs(turned - square) < ClipGestures.SNAP_DEG) square else turned)
    }

    fun end() { on = false }
}
