package app.gumpaper.app.debug

import android.os.SystemClock
import android.view.MotionEvent
import app.gumpaper.core.debug.PenTrace
import app.gumpaper.core.debug.Watch
import app.gumpaper.core.debug.What

/** Times what the pen and fingers do: how long each report waited for the app and took it, and one line for each stroke or gesture. */
class TouchWatch internal constructor(private val awake: () -> Unit) {
    private var from = 0L
    private var began = 0L
    private var reports = 0L
    private var longestMs = 0L
    private var fingers = 0

    fun before(e: MotionEvent) {
        awake()
        if (PenTrace.on) trace(e)
        val waited = SystemClock.uptimeMillis() - e.eventTime
        if (e.actionMasked == MotionEvent.ACTION_DOWN) { began = System.nanoTime(); reports = 0; longestMs = 0; fingers = 1 }
        reports += 1 + e.historySize; fingers = maxOf(fingers, e.pointerCount)
        if (waited > longestMs) longestMs = waited
        Watch.took(What.TOUCH_WAITED, waited * 1_000_000)
        from = System.nanoTime()
    }

    /** Records what the pen does in [e], if it is in it, also near the glass: a pen that comes and goes there may be a glitch. */
    fun trace(e: MotionEvent) {
        val i = (0 until e.pointerCount).firstOrNull { p -> e.getToolType(p).let { it == MotionEvent.TOOL_TYPE_STYLUS || it == MotionEvent.TOOL_TYPE_ERASER } } ?: return
        val did = when (e.actionMasked) {
            MotionEvent.ACTION_MOVE -> PenTrace.Did.MOVES
            MotionEvent.ACTION_CANCEL -> PenTrace.Did.TAKEN
            MotionEvent.ACTION_HOVER_ENTER -> PenTrace.Did.NEARS
            MotionEvent.ACTION_HOVER_EXIT -> PenTrace.Did.LEAVES
            MotionEvent.ACTION_DOWN, MotionEvent.ACTION_POINTER_DOWN -> if (e.actionIndex == i) PenTrace.Did.LANDS else return
            MotionEvent.ACTION_UP, MotionEvent.ACTION_POINTER_UP -> if (e.actionIndex == i) PenTrace.Did.LIFTS else return
            else -> return
        }
        for (h in 0 until e.historySize) PenTrace.note(did, e.getHistoricalX(i, h), e.getHistoricalY(i, h), e.getHistoricalPressure(i, h), e.getHistoricalEventTime(h))
        PenTrace.note(did, e.getX(i), e.getY(i), e.getPressure(i), e.eventTime)
    }

    fun after(e: MotionEvent) {
        val now = System.nanoTime()
        Watch.took(What.TOUCH_HANDLED, now - from)
        val a = e.actionMasked
        if (a != MotionEvent.ACTION_UP && a != MotionEvent.ACTION_CANCEL) return
        val by = when (e.getToolType(0)) {
            MotionEvent.TOOL_TYPE_STYLUS -> "pen"; MotionEvent.TOOL_TYPE_ERASER -> "pen's eraser"
            MotionEvent.TOOL_TYPE_FINGER -> if (fingers > 1) "$fingers fingers" else "finger"
            else -> "mouse"
        }
        Watch.notes?.add(What.TOUCH, began, now - began, reports, longestMs, "$by, ended at ${e.x.toInt()},${e.y.toInt()}${if (a == MotionEvent.ACTION_CANCEL) ", taken away" else ""}")
    }
}
