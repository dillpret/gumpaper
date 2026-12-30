package app.gumpaper.store

import app.gumpaper.core.debug.Watch
import app.gumpaper.core.debug.What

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
    /** Everything that can be saved is saved, but [count] changes never could be: they are only on the screen. */
    data class Lost(val count: Int, val reason: String) : SaveStatus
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
 *
 * One write that can never succeed must not hold back everything after it. When a batch has failed
 * [PATIENCE] times for a reason that is not the storage itself, its writes are saved one by one in
 * order, and only those that fail by themselves are given up, which the owner is told
 * ([SaveStatus.Lost]).
 */
class SaveQueue(
    private val store: Store,
    private val scheduler: Scheduler,
    private val clock: () -> Long = System::currentTimeMillis,
    private val delayMs: Long = 150,
    private val onStatus: (SaveStatus) -> Unit = {},
    /** For the log: what went wrong, and with which write. */
    internal val onTrouble: (String, Throwable) -> Unit = { _, _ -> },
) {
    private val lock = Any()
    private val pending = ArrayList<PendingWrite>()
    private var scheduled = false
    private var firstPendingAt = 0L
    private var failures = 0
    private var lost = 0
    private var lostWhy = ""
    /** Settings that could not be written at once, by key: only the newest value counts. Used on the save thread only. */
    private val lateSettings = HashMap<String, String>()

    @Volatile var status: SaveStatus = SaveStatus.Saved
        private set

    /** True while saving fails because storage is full: new imports must be refused first (SAVE-06). */
    val refuseImports get() = (status as? SaveStatus.Failing)?.diskFull == true

    fun submit(write: PendingWrite) {
        synchronized(lock) {
            if (pending.isEmpty()) firstPendingAt = clock()
            pending += write
            if (status !is SaveStatus.Failing && lost == 0) setStatus(SaveStatus.Pending(pending.size, firstPendingAt))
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
            Watch.time(What.SAVE, batch.size.toLong()) { store.db.transaction { batch.forEach { it.apply(store) } } }
        } catch (t: Throwable) {
            if (failures + 1 < PATIENCE || isStorageTrouble(t)) failed(t) else oneByOne(batch)
            return
        }
        batch.forEach(::tellCommitted)
        done(batch.size)
    }

    /** Saves [batch] a write at a time, giving up only on those that fail for a reason of their own. */
    private fun oneByOne(batch: List<PendingWrite>) {
        for ((i, w) in batch.withIndex()) {
            try {
                store.db.transaction { w.apply(store) }
            } catch (t: Throwable) {
                // The storage failed after all: this one and the rest wait, as they always do.
                if (isStorageTrouble(t)) { synchronized(lock) { repeat(i) { pending.removeAt(0) } }; failed(t); return }
                onTrouble("given up: ${w.describe}", t)
                synchronized(lock) { lost++; lostWhy = why(t) }
                continue
            }
            tellCommitted(w)
        }
        done(batch.size)
    }

    /** It is on disk by now, so whatever goes wrong in the telling must not have it written again. */
    private fun tellCommitted(w: PendingWrite) {
        try { w.committed() } catch (e: Exception) { onTrouble("after saving: ${w.describe}", e) }
    }

    private fun failed(t: Throwable) {
        onTrouble("saving failed", t)
        synchronized(lock) {
            failures++
            setStatus(SaveStatus.Failing(pending.size, firstPendingAt, why(t), isDiskFull(t)))
            if (!scheduled) {
                scheduled = true
                scheduler.schedule(retryDelay(failures), ::flush)
            }
        }
    }

    /** The first [count] waiting writes are dealt with. */
    private fun done(count: Int) {
        synchronized(lock) {
            failures = 0
            repeat(count) { pending.removeAt(0) }
            if (pending.isEmpty()) {
                setStatus(if (lost > 0) SaveStatus.Lost(lost, lostWhy) else SaveStatus.Saved)
            } else {
                firstPendingAt = clock()
                setStatus(if (lost > 0) SaveStatus.Lost(lost, lostWhy) else SaveStatus.Pending(pending.size, firstPendingAt))
                if (!scheduled) {
                    scheduled = true
                    scheduler.schedule(delayMs, ::flush)
                }
            }
        }
    }

    /**
     * Writes a small setting at once. Call on the save thread. When that fails it waits with
     * everything else that is not saved, instead of ending the app and all of that with it.
     */
    fun setting(key: String, value: String) {
        try {
            store.setMeta(key, value)
            lateSettings.remove(key)
        } catch (t: Exception) {
            onTrouble("the setting $key is saved later", t)
            lateSettings[key] = value
            submit(PendingWrite("setting $key") { s -> lateSettings[key]?.let { s.setMeta(key, it) } })
        }
    }

    private fun setStatus(s: SaveStatus) {
        status = s
        onStatus(s)
    }

    companion object {
        /** How often a whole batch is tried before its writes are taken one by one. */
        const val PATIENCE = 3

        private fun why(t: Throwable) = t.message ?: t.javaClass.simpleName

        /** Android's names for these, and SQLite's own. */
        private val STORAGE = listOf("IOERR", "DiskIO", "disk I/O", "BUSY", "LOCKED", "Locked", "READONLY", "ReadOnly", "CANTOPEN", "CantOpen", "AccessPerm", "NOMEM", "OutOfMemory")

        /** Whether [t] is about the storage, which may get better, and not about what was being written. */
        fun isStorageTrouble(t: Throwable): Boolean = isDiskFull(t) ||
            generateSequence(t) { it.cause }.any { e -> val m = "${e.message} ${e.javaClass.simpleName}"; STORAGE.any { it in m } }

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
