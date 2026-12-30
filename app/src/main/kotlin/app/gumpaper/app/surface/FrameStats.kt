package app.gumpaper.app.surface

import android.os.Build
import android.view.FrameMetrics
import app.gumpaper.core.debug.Watch
import app.gumpaper.core.debug.What

/**
 * Rolling numbers for the debug overlay: draw time, frames that showed a stand-in tile
 * (blurry) or bare paper (blank), and the last stroke and erase costs. Main thread only.
 */
class FrameStats {
    private val times = DoubleArray(120)
    private var n = 0
    var frames = 0L; private set
    var blurryFrames = 0L; private set
    var blankFrames = 0L; private set
    var lastCommitMs = 0.0
    var lastHandOffMs = 0.0
    var lastSweepMs = 0.0
    var maxSweepMs = 0.0
    private var lastFrameAt = 0L
    private val gaps = DoubleArray(120)

    fun frame(drawMs: Double, missing: Int, blank: Int) {
        Watch.took(What.DRAW_PAPER, (drawMs * 1e6).toLong(), missing.toLong(), blank.toLong())
        val now = System.nanoTime()
        if (lastFrameAt != 0L) gaps[(frames % gaps.size).toInt()] = (now - lastFrameAt) / 1e6
        lastFrameAt = now
        times[(frames % times.size).toInt()] = drawMs
        frames++; n = minOf(n + 1, times.size)
        if (blank > 0) blankFrames++ else if (missing > 0) blurryFrames++
    }

    private fun p95(a: DoubleArray): Double = a.copyOf(n).sorted().let { if (it.isEmpty()) 0.0 else it[(it.size * 0.95).toInt().coerceAtMost(it.size - 1)] }

    // Whole-frame timings from the window (debug overlay only): where a frame's time goes on the
    // device, the UI thread's part (input, animation, layout, draw) against the render thread's
    // (uploads, issuing draw commands, swapping) and the GPU.
    private val rtN = 120
    private val rt = Array(6) { DoubleArray(rtN) }
    private var rtCount = 0

    fun window(m: FrameMetrics) {
        fun ms(id: Int) = m.getMetric(id) / 1e6
        val ui = ms(FrameMetrics.INPUT_HANDLING_DURATION) + ms(FrameMetrics.ANIMATION_DURATION) +
            ms(FrameMetrics.LAYOUT_MEASURE_DURATION) + ms(FrameMetrics.DRAW_DURATION)
        val gpu = if (Build.VERSION.SDK_INT >= 31) ms(FrameMetrics.GPU_DURATION) else 0.0
        val i = rtCount % rtN
        rt[0][i] = ms(FrameMetrics.TOTAL_DURATION); rt[1][i] = ui
        rt[2][i] = ms(FrameMetrics.SYNC_DURATION); rt[3][i] = ms(FrameMetrics.COMMAND_ISSUE_DURATION)
        rt[4][i] = ms(FrameMetrics.SWAP_BUFFERS_DURATION); rt[5][i] = gpu
        rtCount++
    }

    private fun rtP(a: DoubleArray, q: Double): Double {
        val m = minOf(rtCount, rtN); if (m == 0) return 0.0
        val s = a.copyOf(m).sorted(); return s[((m - 1) * q).toInt()]
    }

    /** One line of whole-frame timings, or "" before any. */
    fun windowSummary(): String = if (rtCount == 0) "" else
        "frame %.0f/%.0f ms; p95 UI %.1f upload %.1f issue %.1f swap %.1f GPU %.1f".format(
            rtP(rt[0], 0.5), rtP(rt[0], 0.95), rtP(rt[1], 0.95), rtP(rt[2], 0.95), rtP(rt[3], 0.95), rtP(rt[4], 0.95), rtP(rt[5], 0.95))

    fun summary(tilesBusy: Int, cacheMb: Double, level: Int, pxPerMm: Float) = buildString {
        append("draw p95 %.1f ms  frame gap p95 %.0f ms\n".format(p95(times), p95(gaps)))
        append("frames %d  blurry %d  blank %d\n".format(frames, blurryFrames, blankFrames))
        append("tiles rendering %d  cache %.0f MB  level %d  %.1f px/mm\n".format(tilesBusy, cacheMb, level, pxPerMm))
        append("stroke commit %.1f ms  hand-off %.0f ms\n".format(lastCommitMs, lastHandOffMs))
        append("erase sweep last %.1f ms  max %.1f ms".format(lastSweepMs, maxSweepMs))
    }
}
