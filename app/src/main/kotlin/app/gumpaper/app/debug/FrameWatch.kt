package app.gumpaper.app.debug

import android.os.Build
import android.os.Handler
import android.view.FrameMetrics
import android.view.Window
import app.gumpaper.core.debug.Frame

/** Android's own timing of every frame of the window, handed to [desk]'s thread and never the UI thread. */
internal class FrameWatch(private val desk: Handler, private val each: (Frame) -> Unit) {
    private var window: Window? = null
    @Volatile private var usualDue = 2 * 1000.0 / 60
    private val listener = Window.OnFrameMetricsAvailableListener { _, m, _ -> each(read(m)) }

    /** Call on the UI thread. */
    fun watch(w: Window?) {
        if (w === window) return
        window?.let { old -> try { old.removeOnFrameMetricsAvailableListener(listener) } catch (expected: IllegalArgumentException) { /* It let go of its listeners itself, as it was closed. */ } }
        window = w ?: return
        @Suppress("DEPRECATION") val hz = w.windowManager.defaultDisplay?.refreshRate ?: 60f
        usualDue = 2 * 1000.0 / hz
        w.addOnFrameMetricsAvailableListener(listener, desk)
    }

    private fun read(m: FrameMetrics): Frame {
        fun ms(id: Int) = m.getMetric(id) / 1e6
        return Frame(
            atNs = m.getMetric(FrameMetrics.INTENDED_VSYNC_TIMESTAMP), total = ms(FrameMetrics.TOTAL_DURATION),
            due = if (Build.VERSION.SDK_INT >= 31) ms(FrameMetrics.DEADLINE) else usualDue,
            waited = ms(FrameMetrics.UNKNOWN_DELAY_DURATION), input = ms(FrameMetrics.INPUT_HANDLING_DURATION),
            animation = ms(FrameMetrics.ANIMATION_DURATION), layout = ms(FrameMetrics.LAYOUT_MEASURE_DURATION), draw = ms(FrameMetrics.DRAW_DURATION),
            sync = ms(FrameMetrics.SYNC_DURATION), issue = ms(FrameMetrics.COMMAND_ISSUE_DURATION), swap = ms(FrameMetrics.SWAP_BUFFERS_DURATION),
            gpu = if (Build.VERSION.SDK_INT >= 31) ms(FrameMetrics.GPU_DURATION) else 0.0,
        )
    }
}
