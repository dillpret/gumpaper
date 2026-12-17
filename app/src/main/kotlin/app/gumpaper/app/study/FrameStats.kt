package app.gumpaper.app.study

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
        val now = System.nanoTime()
        if (lastFrameAt != 0L) gaps[(frames % gaps.size).toInt()] = (now - lastFrameAt) / 1e6
        lastFrameAt = now
        times[(frames % times.size).toInt()] = drawMs
        frames++; n = minOf(n + 1, times.size)
        if (blank > 0) blankFrames++ else if (missing > 0) blurryFrames++
    }

    private fun p95(a: DoubleArray): Double = a.copyOf(n).sorted().let { if (it.isEmpty()) 0.0 else it[(it.size * 0.95).toInt().coerceAtMost(it.size - 1)] }

    fun summary(tilesBusy: Int, cacheMb: Double, level: Int, pxPerMm: Float) = buildString {
        append("draw p95 %.1f ms  frame gap p95 %.0f ms\n".format(p95(times), p95(gaps)))
        append("frames %d  blurry %d  blank %d\n".format(frames, blurryFrames, blankFrames))
        append("tiles rendering %d  cache %.0f MB  level %d  %.1f px/mm\n".format(tilesBusy, cacheMb, level, pxPerMm))
        append("stroke commit %.1f ms  hand-off %.0f ms\n".format(lastCommitMs, lastHandOffMs))
        append("erase sweep last %.1f ms  max %.1f ms".format(lastSweepMs, maxSweepMs))
    }
}
