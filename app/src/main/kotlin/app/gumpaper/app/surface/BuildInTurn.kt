package app.gumpaper.app.surface

import android.view.View

/**
 * Builds a long column of controls over several frames, so its screen opens at once: the first
 * [atOnce] parts, enough to fill what shows, are built straight away and the rest one a frame, in
 * order. Without this, opening a workbench or the binding workshop waited for hundreds of small
 * views below the fold.
 */
class BuildInTurn(private val host: View, private val atOnce: Int) {
    private val waiting = ArrayDeque<() -> Unit>()
    private var built = 0
    private val next = object : Runnable {
        override fun run() {
            waiting.removeFirstOrNull()?.invoke()
            if (waiting.isNotEmpty()) host.postOnAnimation(this)
        }
    }

    /** Adds a part, built now or in a coming frame. A part must not add parts of its own. */
    fun add(part: () -> Unit) {
        if (built < atOnce) { built++; part(); return }
        if (waiting.isEmpty()) host.postOnAnimation(next)
        waiting += part
    }

    /** Builds what is still waiting, now. */
    fun finish() { while (true) (waiting.removeFirstOrNull() ?: break)() }

    /** Forgets what is still waiting. From here on parts are built at once: a rebuild must not flicker. */
    fun restart() { waiting.clear(); host.removeCallbacks(next); built = Int.MIN_VALUE }
}
