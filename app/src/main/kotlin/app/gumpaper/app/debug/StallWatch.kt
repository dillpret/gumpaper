package app.gumpaper.app.debug

import android.os.Debug
import android.os.Handler
import android.os.Looper
import app.gumpaper.core.debug.Stuck
import java.util.concurrent.locks.LockSupport

/**
 * Finds out what keeps the UI thread busy, also where nobody thought of timing it. A thread of its
 * own sends the UI thread an empty message; only when that is not answered within [STUCK_MS] does it
 * look, every few milliseconds, at which function the UI thread is in. While all is smooth the UI
 * thread is never looked at. With no touch and no frame for a while it sleeps.
 */
internal class StallWatch(private val found: (Stuck) -> Unit) {
    private val ui = Looper.getMainLooper().thread
    // Asynchronous, so it is not held back until the next frame as ordinary messages can be.
    private val handler = Handler.createAsync(Looper.getMainLooper())
    @Volatile private var going = false
    @Volatile private var awakeUntil = 0L
    @Volatile private var asleep = false
    @Volatile private var answeredAt = 0L
    private val answer = Runnable { answeredAt = System.nanoTime() }
    private val thread = Thread(::run, "gumpaper-stalls").apply { isDaemon = true }
    /** What this watching has cost so far. */
    @Volatile var cpuMs = 0L; private set

    fun start() { going = true; awake(); thread.start() }
    fun stop() { going = false; handler.removeCallbacks(answer); LockSupport.unpark(thread) }

    /** Something is happening. Any thread, and often: it only wakes the watch when it sleeps. */
    fun awake() { awakeUntil = System.nanoTime() + AWAKE_NS; if (asleep) LockSupport.unpark(thread) }
    fun rest() { awakeUntil = 0 }

    private fun run() {
        while (going) {
            if (System.nanoTime() > awakeUntil) {
                cpuMs = Debug.threadCpuTimeNanos() / 1_000_000
                asleep = true
                // Looked at again, as it may have been woken in between.
                if (System.nanoTime() > awakeUntil && going) LockSupport.park(this)
                asleep = false
                continue
            }
            ask()
            LockSupport.parkNanos(this, PAUSE_NS)
        }
    }

    private fun ask() {
        answeredAt = 0
        val sent = System.nanoTime()
        if (!handler.post(answer)) return
        var looks: ArrayList<Array<StackTraceElement>>? = null
        while (going && answeredAt == 0L) {
            val waited = System.nanoTime() - sent
            if (waited < STUCK_NS) { LockSupport.parkNanos(this, minOf(WAIT_NS, STUCK_NS - waited)); continue }
            val list = looks ?: ArrayList<Array<StackTraceElement>>().also { looks = it }
            if (list.size < MOST_LOOKS) ui.stackTrace.takeUnless(::idle)?.let { list += it }
            // Longer and longer apart, so that a very long wait is not made longer by looking.
            LockSupport.parkNanos(this, if (list.size < FEW_LOOKS) LOOK_NS else LOOK_NS * 5)
        }
        looks?.takeIf { it.isNotEmpty() }?.let { found(Stuck(sent, (if (answeredAt != 0L) answeredAt else System.nanoTime()) - sent, it)) }
        cpuMs = Debug.threadCpuTimeNanos() / 1_000_000
    }

    /** It only waits for the next message: this thread was late, not that one. */
    private fun idle(l: Array<StackTraceElement>) = l.isEmpty() || l[0].methodName == "nativePollOnce"

    private companion object {
        const val STUCK_MS = 24L
        const val STUCK_NS = STUCK_MS * 1_000_000
        const val PAUSE_NS = 16_000_000L
        const val WAIT_NS = 4_000_000L
        const val LOOK_NS = 8_000_000L
        const val FEW_LOOKS = 20
        const val MOST_LOOKS = 60
        const val AWAKE_NS = 3_000_000_000L
    }
}
