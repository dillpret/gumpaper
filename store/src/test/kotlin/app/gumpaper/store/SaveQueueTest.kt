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

    @Test fun oneWriteThatNeverWorksHoldsNothingElseBack() {
        val (db, sched, q) = setup()
        repeat(10) { q.submit(bagWrite()) }
        q.submit(PendingWrite("bad") { error("cannot be written") })
        var told = 0
        repeat(10) { q.submit(PendingWrite("bag", { told++ }) { it.insertBag(Bag(Id.new(), 1)) }) }
        sched.runNext(); sched.runNext()
        assertIs<SaveStatus.Failing>(q.status); assertEquals(0L, bagCount(db)); assertEquals(21, q.unsaved)
        sched.runNext()
        assertEquals(20L, bagCount(db)); assertEquals(10, told); assertEquals(0, q.unsaved)
        assertEquals(SaveStatus.Lost(1, "cannot be written"), q.status)
        // Saving goes on as before, and the loss is not forgotten.
        q.submit(bagWrite()); assertEquals(150L, sched.runNext())
        assertEquals(21L, bagCount(db)); assertIs<SaveStatus.Lost>(q.status)
    }

    @Test fun troubleWithTheStorageGivesNothingUp() {
        val (db, sched, q) = setup()
        repeat(3) { q.submit(bagWrite()) }
        for (why in listOf("[SQLITE_IOERR] disk I/O error", "[SQLITE_FULL] database or disk is full", "[SQLITE_BUSY] locked")) {
            db.failWith = SQLException(why)
            repeat(4) { sched.runNext() }
            assertEquals(3, assertIs<SaveStatus.Failing>(q.status).count)
        }
        db.failWith = null; sched.runNext()
        assertEquals(3L, bagCount(db)); assertEquals(SaveStatus.Saved, q.status)
    }

    @Test fun storageFailingHalfwayKeepsTheRestInOrder() {
        val (db, sched, q) = setup()
        var full = true
        q.submit(bagWrite())
        q.submit(PendingWrite("bad") { error("cannot be written") })
        q.submit(PendingWrite("late") { s -> if (full) throw SQLException("[SQLITE_FULL] full"); s.insertBag(Bag(Id.new(), 2)) })
        repeat(3) { sched.runNext() }
        assertEquals(1L, bagCount(db)); assertEquals(1, q.unsaved); assertTrue(q.refuseImports)
        full = false; sched.runNext()
        assertEquals(2L, bagCount(db)); assertEquals(1, assertIs<SaveStatus.Lost>(q.status).count)
    }

    @Test fun whatIsSavedIsNeverWrittenTwice() {
        val (db, sched, q) = setup()
        q.submit(PendingWrite("bag", { error("nobody listens") }) { it.insertBag(Bag(Id.new(), 1)) })
        sched.runNext()
        assertEquals(1L, bagCount(db)); assertEquals(0, q.unsaved); assertEquals(SaveStatus.Saved, q.status)
    }

    @Test fun aSettingThatCannotBeSavedWaitsWithTheRest() {
        val raw = JdbcDb(File(dir, "m.db").path).also { Schema.migrator.migrate(it) { error("fresh") } }
        var full = true
        val db = object : Db by raw {
            override fun exec(sql: String, vararg args: Any?) { if (full) throw SQLException("[SQLITE_FULL] full"); raw.exec(sql, *args) }
        }
        val store = Store(db); val sched = ManualScheduler(); val q = SaveQueue(store, sched)
        q.setting("hand", "left"); q.setting("hand", "right")
        sched.runNext(); assertTrue(q.refuseImports)
        full = false; q.setting("hand", "both"); sched.runNext()
        assertEquals("both", store.meta("hand"), "an older value never comes back"); assertEquals(SaveStatus.Saved, q.status)
    }

    @Test fun retryDelaysAreCapped() {
        assertEquals(500L, SaveQueue.retryDelay(1))
        assertEquals(30_000L, SaveQueue.retryDelay(50))
    }
}
