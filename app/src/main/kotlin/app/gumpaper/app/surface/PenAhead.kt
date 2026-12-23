package app.gumpaper.app.surface

import android.view.MotionEvent
import android.view.View
import androidx.input.motionprediction.MotionEventPredictor

/**
 * Keeps a line up with the pen on the small surfaces that draw their own: test sheets and sample
 * pages. Moves arrive as they happen rather than once a frame, and [ahead] says where the pen will
 * be when the frame shows, to draw but never keep. Pages and the bag have the same from [PenWriter].
 */
class PenAhead(private val view: View) {
    private var predictor: MotionEventPredictor? = null

    fun down(e: MotionEvent) {
        view.requestUnbufferedDispatch(e)
        (predictor ?: MotionEventPredictor.newInstance(view).also { predictor = it }).record(e)
    }

    /** Call for each move; [each] gets the points the pen is expected to pass next, in the view's pixels. */
    fun ahead(e: MotionEvent, each: (x: Float, y: Float, pressure: Float, timeMs: Long) -> Unit) {
        val p = predictor ?: return
        p.record(e)
        val next = p.predict() ?: return
        try {
            for (h in 0 until next.historySize) each(next.getHistoricalX(h), next.getHistoricalY(h), next.getHistoricalPressure(h), next.getHistoricalEventTime(h))
            each(next.x, next.y, next.pressure, next.eventTime)
        } finally { next.recycle() }
    }
}
