package app.gumpaper.store

/** Runs tasks later on the single save thread. */
fun interface Scheduler {
    fun schedule(delayMs: Long, task: () -> Unit)
}

/**
 * One durable change, applied inside a save transaction. [committed] runs on the save thread
 * once the transaction holding it has committed.
 */
class PendingWrite(val describe: String, val committed: () -> Unit = {}, val apply: (Store) -> Unit)

/** What the UI may show (SAVE-05): nothing while saving normally; a notice only when delayed or failing. */
sealed interface SaveStatus {
    data object Saved : SaveStatus
    data class Pending(val count: Int, val sinceMs: Long) : SaveStatus
    data class Failing(val count: Int, val sinceMs: Long, val reason: String, val diskFull: Boolean) : SaveStatus
}

/**
 * Autosave (SAVE-01 to SAVE-07, WU-06). Edits are queued from any thread and written by the save
 * thread in one transaction about [delayMs] after the first unsaved edit, so a burst of strokes
 * becomes one transaction and the UI thread never touches the disk.
 *
 * On failure nothing is dropped (SAVE-06): every write stays queued in memory in order, the
 * status turns [SaveStatus.Failing], and the whole batch is retried with growing back-off.
 * A batch is all-or-nothing, so a crash mid-transaction never leaves half an action on disk.
 */
class SaveQueue(
    private val store: Store,
    private val scheduler: Scheduler,
    private val clock: () -> Long = System::currentTimeMillis,
    private val delayMs: Long = 150,
    private val onStatus: (SaveStatus) -> Unit = {},
) {
    private val lock = Any()
    private val pending = ArrayList<PendingWrite>()
    private var scheduled = false
    private var firstPendingAt = 0L
    private var failures = 0

    @Volatile var status: SaveStatus = SaveStatus.Saved
        private set

    /** True while saving fails because storage is full: new imports must be refused first (SAVE-06). */
    val refuseImports get() = (status as? SaveStatus.Failing)?.diskFull == true

    fun submit(write: PendingWrite) {
        synchronized(lock) {
            if (pending.isEmpty()) firstPendingAt = clock()
            pending += write
            if (status !is SaveStatus.Failing) setStatus(SaveStatus.Pending(pending.size, firstPendingAt))
            if (!scheduled) {
                scheduled = true
                scheduler.schedule(delayMs, ::flush)
            }
        }
    }

    /** Number of writes not yet on disk. */
    val unsaved: Int get() = synchronized(lock) { pending.size }

    /** Writes everything queued now. Runs on the save thread. */
    fun flush() {
        val batch = synchronized(lock) {
            scheduled = false
            if (pending.isEmpty()) return
            ArrayList(pending)
        }
        try {
            store.db.transaction { batch.forEach { it.apply(store) } }
        } catch (t: Throwable) {
            synchronized(lock) {
                failures++
                setStatus(SaveStatus.Failing(pending.size, firstPendingAt, t.message ?: t.javaClass.simpleName, isDiskFull(t)))
                if (!scheduled) {
                    scheduled = true
                    scheduler.schedule(retryDelay(failures), ::flush)
                }
            }
            return
        }
        batch.forEach { it.committed() }
        synchronized(lock) {
            failures = 0
            repeat(batch.size) { pending.removeAt(0) }
            if (pending.isEmpty()) {
                setStatus(SaveStatus.Saved)
            } else {
                firstPendingAt = clock()
                setStatus(SaveStatus.Pending(pending.size, firstPendingAt))
                if (!scheduled) {
                    scheduled = true
                    scheduler.schedule(delayMs, ::flush)
                }
            }
        }
    }

    private fun setStatus(s: SaveStatus) {
        status = s
        onStatus(s)
    }

    companion object {
        /** 0.5 s, 1 s, 2 s ... capped at 30 s. */
        fun retryDelay(failures: Int): Long = (250L shl failures.coerceIn(1, 7)).coerceAtMost(30_000)

        fun isDiskFull(t: Throwable): Boolean {
            var e: Throwable? = t
            while (e != null) {
                val m = (e.message ?: "") + " " + e.javaClass.simpleName
                if ("SQLITE_FULL" in m || "disk is full" in m || "DiskFull" in m || "ENOSPC" in m) return true
                e = e.cause
            }
            return false
        }
    }
}
