package app.gumpaper.app.surface

import android.content.Context
import android.view.MotionEvent
import app.gumpaper.app.ui.Ui
import kotlin.math.abs
import kotlin.math.hypot

/** What a finger on paper means, the same on the Bible, in the margin and in notebooks. */
object TouchRule {
    /** How far a finger or pen may wander and still count as a tap or a hold. */
    const val SLOP_DP = 10f
    /** XREF-01: "about half a second", the same for markers, verses, clippings and headings. */
    const val HOLD_MS = 500L
    /** The ripple starts a moment in, so a quick tap shows none. */
    const val RIPPLE_DELAY_MS = 110L

    fun slop(context: Context): Float = Ui.dp(context, SLOP_DP)

    /** Whether a finger that landed at ([x0], [y0]) and is now at ([x], [y]) has moved rather than wobbled. */
    fun moved(context: Context, x0: Float, y0: Float, x: Float, y: Float): Boolean = abs(x - x0) + abs(y - y0) > slop(context)
}

/**
 * Where the fingers on the paper are, taken together: their middle, how far apart they are and
 * which way they lie. A pen among them is left out, unless [penCounts] (the tweezers carry things).
 */
class Fingers(private val penCounts: () -> Boolean = { false }) {
    var count = 0
        private set
    /** The middle of them all; it stays where it was when the last one leaves. */
    var x = 0f
        private set
    var y = 0f
        private set
    /** Their mean distance from the middle, or 0 with fewer than two. */
    var span = 0f
        private set
    /** The way from the first to the second in radians; it stays as it was with fewer than two. */
    var angle = 0.0
        private set

    /** Reads them from [e], leaving out the pointer at index [leaving] (the one going up). */
    fun track(e: MotionEvent, leaving: Int = -1) {
        var sx = 0f; var sy = 0f; var n = 0; var first = -1; var second = -1
        for (i in 0 until e.pointerCount) if (counts(e, i, leaving)) {
            sx += e.getX(i); sy += e.getY(i); n++
            if (first < 0) first = i else if (second < 0) second = i
        }
        count = n; span = 0f
        if (n == 0) return
        x = sx / n; y = sy / n
        if (second < 0) return
        for (i in 0 until e.pointerCount) if (counts(e, i, leaving)) span += hypot(e.getX(i) - x, e.getY(i) - y) / n
        angle = Math.atan2((e.getY(second) - e.getY(first)).toDouble(), (e.getX(second) - e.getX(first)).toDouble())
    }

    /** One finger or pen at ([x], [y]), before any event of it has been read. */
    fun startAt(x: Float, y: Float) { this.x = x; this.y = y; span = 0f; count = 1 }

    private fun counts(e: MotionEvent, i: Int, leaving: Int) = i != leaving && (penCounts() || !isPen(e, i))

    companion object {
        fun isPen(e: MotionEvent, i: Int): Boolean = e.getToolType(i).let { it == MotionEvent.TOOL_TYPE_STYLUS || it == MotionEvent.TOOL_TYPE_ERASER }
    }
}
