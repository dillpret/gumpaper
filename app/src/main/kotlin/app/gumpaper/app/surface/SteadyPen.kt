package app.gumpaper.app.surface

import android.view.MotionEvent
import android.view.MotionEvent.PointerCoords
import android.view.MotionEvent.PointerProperties
import android.view.View
import app.gumpaper.core.input.PenSample
import app.gumpaper.core.input.PenSteady

/**
 * Puts what the pen reports through [PenSteady] on its way to the ink (TOOL-10). What comes out is
 * an ordinary pen event, so wet ink, dry ink and the guess at where the pen is going all follow
 * the same calmed line. With no smoothing the events pass untouched.
 */
class SteadyPen {
    private var steady: PenSteady? = null
    private var pxPerMm = 1f

    /** From the calmed line's end to the pen, in the view's pixels: added to what is drawn ahead of the pen. */
    val leadX get() = (steady?.leadX ?: 0f) * pxPerMm
    val leadY get() = (steady?.leadY ?: 0f) * pxPerMm

    /** The pen touches [v] with a tool that smooths by [amount]. Its first point is the line's as it is. */
    fun down(v: View, e: MotionEvent, amount: Float) {
        pxPerMm = v.resources.displayMetrics.xdpi / 25.4f
        steady = if (amount > PenSteady.OFF) PenSteady(amount).also { it.down(sample(e.x, e.y, e.pressure, e.eventTime)) } else null
    }

    /** Hands [use] the calmed move of [pointer], if any of it is sure yet. */
    fun move(e: MotionEvent, pointer: Int, use: (MotionEvent) -> Unit) {
        val s = steady ?: return use(e)
        val i = e.findPointerIndex(pointer).coerceAtLeast(0)
        val out = ArrayList<PenSample>(e.historySize + 1)
        for (h in 0 until e.historySize) s.move(sample(e.getHistoricalX(i, h), e.getHistoricalY(i, h), e.getHistoricalPressure(i, h), e.getHistoricalEventTime(h)), out::add)
        s.move(sample(e.getX(i), e.getY(i), e.getPressure(i), e.eventTime), out::add)
        hand(e, i, MotionEvent.ACTION_MOVE, out, use)
    }

    /** The pen lifts: [moved] gets anything that was still waiting, then [lifted] the end of the line. */
    fun up(e: MotionEvent, pointer: Int, moved: (MotionEvent) -> Unit, lifted: (MotionEvent) -> Unit) {
        val s = steady ?: return lifted(e)
        val i = e.findPointerIndex(pointer).coerceAtLeast(0)
        val out = ArrayList<PenSample>(2)
        s.up(sample(e.getX(i), e.getY(i), e.getPressure(i), e.eventTime), out::add)
        hand(e, i, MotionEvent.ACTION_MOVE, out.dropLast(1), moved)
        hand(e, i, e.action, out.takeLast(1), lifted)
    }

    private fun sample(x: Float, y: Float, pressure: Float, time: Long) = PenSample(x / pxPerMm, y / pxPerMm, pressure, time)

    /** An event like [e] with only the pen in it, at [points]. */
    private fun hand(e: MotionEvent, index: Int, action: Int, points: List<PenSample>, use: (MotionEvent) -> Unit) {
        val first = points.firstOrNull() ?: return
        val who = arrayOf(PointerProperties().also { e.getPointerProperties(index, it) })
        fun at(p: PenSample) = arrayOf(PointerCoords().also { e.getPointerCoords(index, it); it.x = p.x * pxPerMm; it.y = p.y * pxPerMm; it.pressure = p.pressure })
        val calm = MotionEvent.obtain(e.downTime, first.timeMs, action, 1, who, at(first), e.metaState, e.buttonState,
            e.xPrecision, e.yPrecision, e.deviceId, e.edgeFlags, e.source, e.flags)
        for (i in 1 until points.size) calm.addBatch(points[i].timeMs, at(points[i]), e.metaState)
        try { use(calm) } finally { calm.recycle() }
    }
}
