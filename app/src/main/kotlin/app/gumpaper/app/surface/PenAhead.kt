package app.gumpaper.app.surface

import android.view.MotionEvent
import android.view.View
import androidx.input.motionprediction.MotionEventPredictor

/** Gets one point of a line, in the view's pixels. */
typealias PenPoint = (x: Float, y: Float, pressure: Float, timeMs: Long) -> Unit

/**
 * Keeps a line up with the pen on the small surfaces that draw their own: test sheets and sample
 * pages. Moves arrive as they happen rather than once a frame, calmed as on a page ([SteadyPen]),
 * and what lies ahead says where the pen will be when the frame shows, to draw but never keep.
 * Pages and the bag have the same from [PenWriter].
 */
class PenAhead(private val view: View) {
    private var predictor: MotionEventPredictor? = null
    private val steady = SteadyPen()

    /** The pen lands, with a tool that smooths by [smoothing]. */
    fun down(e: MotionEvent, smoothing: Float) {
        view.requestUnbufferedDispatch(e)
        steady.down(view, e, smoothing)
        (predictor ?: MotionEventPredictor.newInstance(view).also { predictor = it }).record(e)
    }

    /** Call for each move: [line] gets the line's own new points, then [ahead] those the pen is expected to pass next. */
    fun move(e: MotionEvent, line: PenPoint, ahead: PenPoint) = steady.move(e, e.getPointerId(0)) { s ->
        each(s, line)
        val p = predictor
        p?.record(s)
        p?.predict()?.let { next ->
            next.offsetLocation(steady.leadX, steady.leadY)
            try { each(next, ahead) } finally { next.recycle() }
        }
    }

    /** The pen lifts: [line] gets the end of the line. */
    fun up(e: MotionEvent, line: PenPoint) = steady.up(e, e.getPointerId(0), { each(it, line) }, { each(it, line) })

    private fun each(e: MotionEvent, to: PenPoint) {
        for (h in 0 until e.historySize) to(e.getHistoricalX(h), e.getHistoricalY(h), e.getHistoricalPressure(h), e.getHistoricalEventTime(h))
        to(e.x, e.y, e.pressure, e.eventTime)
    }
}
