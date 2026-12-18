package app.gumpaper.store

// Spec: SAVE-01, SAVE-05, SAVE-06

import app.gumpaper.core.Id
import app.gumpaper.core.model.Bag
import java.io.File
import java.nio.file.Files
import java.sql.SQLException
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertIs
import kotlin.test.assertTrue

class SaveQueueTest {
    private val dir: File = Files.createTempDirectory("gp-save").toFile()

    /** Runs scheduled tasks only when the test says so. */
    private class ManualScheduler : Scheduler {
        val queue = ArrayList<Pair<Long, () -> Unit>>()
        override fun schedule(delayMs: Long, task: () -> Unit) { queue += delayMs to task }
        fun runNext(): Long { val (d, t) = queue.removeAt(0); t(); return d }
    }

    /** A Db that can be told to fail the next transactions. */
    private class FlakyDb(val inner: Db) : Db by inner {
        var failWith: Throwable? = null
        var transactions = 0
        override fun <T> transaction(block: () -> T): T {
            failWith?.let { throw it }
            transactions++
            return inner.transaction(block)
        }
    }

    private fun setup(): Triple<FlakyDb, ManualScheduler, SaveQueue> {
        val raw = JdbcDb(File(dir, "s.db").path)
        Schema.migrator.migrate(raw) { error("fresh") }
        val db = FlakyDb(raw)
        val sched = ManualScheduler()
        return Triple(db, sched, SaveQueue(Store(db), sched, clock = { 1000L }))
    }

    private fun bagWrite(id: Id = Id.new()) = PendingWrite("bag") { it.insertBag(Bag(id, 1)) }

    private fun bagCount(db: Db) = db.queryOne("SELECT COUNT(*) FROM bag") { it.long(0) }

    @Test fun burstBecomesOneTransaction() {
        val (db, sched, q) = setup()
        repeat(5) { q.submit(bagWrite()) }
        assertEquals(1, sched.queue.size, "one flush scheduled for the burst")
        assertEquals(150L, sched.runNext())
        assertEquals(1, db.transactions)
        assertEquals(5L, bagCount(db))
        assertEquals(SaveStatus.Saved, q.status)
    }

    @Test fun failureKeepsEverythingAndRetries() {
        val (db, sched, q) = setup()
        q.submit(bagWrite()); q.submit(bagWrite())
        db.failWith = SQLException("[SQLITE_IOERR] disk I/O error")
        sched.runNext()
        val failing = assertIs<SaveStatus.Failing>(q.status)
        assertEquals(2, failing.count)
        assertTrue(!q.refuseImports, "an I/O error is not a full disk")
        q.submit(bagWrite()) // work continues in memory while failing
        assertEquals(3, q.unsaved)
        assertEquals(1, sched.queue.size, "one retry pending, not one per submit")
        db.failWith = null
        assertEquals(500L, sched.runNext())
        assertEquals(3L, bagCount(db))
        assertEquals(SaveStatus.Saved, q.status)
    }

    @Test fun diskFullRefusesImports() {
        val (db, sched, q) = setup()
        q.submit(bagWrite())
        db.failWith = SQLException("[SQLITE_FULL] database or disk is full")
        sched.runNext()
        assertTrue(q.refuseImports)
        sched.runNext()
        assertEquals(1000L, sched.queue.single().first, "back-off grows")
    }

    @Test fun failedBatchLeavesNothingHalfWritten() {
        val (db, sched, q) = setup()
        val dup = Id.new()
        q.submit(bagWrite(dup)); q.submit(bagWrite(dup)) // second insert violates the primary key
        sched.runNext()
        assertIs<SaveStatus.Failing>(q.status)
        assertEquals(0L, bagCount(db), "the batch rolled back as a whole")
    }

    @Test fun retryDelaysAreCapped() {
        assertEquals(500L, SaveQueue.retryDelay(1))
        assertEquals(30_000L, SaveQueue.retryDelay(50))
    }
}
