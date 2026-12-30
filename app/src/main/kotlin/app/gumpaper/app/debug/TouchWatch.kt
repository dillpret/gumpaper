package app.gumpaper.app.debug

import android.os.SystemClock
import android.view.MotionEvent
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
        val waited = SystemClock.uptimeMillis() - e.eventTime
        if (e.actionMasked == MotionEvent.ACTION_DOWN) { began = System.nanoTime(); reports = 0; longestMs = 0; fingers = 1 }
        reports += 1 + e.historySize; fingers = maxOf(fingers, e.pointerCount)
        if (waited > longestMs) longestMs = waited
        Watch.took(What.TOUCH_WAITED, waited * 1_000_000)
        from = System.nanoTime()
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
