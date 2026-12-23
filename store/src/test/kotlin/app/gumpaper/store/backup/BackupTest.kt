package app.gumpaper.store.backup

// Spec: BACKUP-01, BACKUP-02, BACKUP-04, BACKUP-05, BACKUP-06, BACKUP-07, EXPORT-02, IMPORT-02, AC-21

import app.gumpaper.core.Id
import app.gumpaper.core.model.Picture
import app.gumpaper.store.Db
import app.gumpaper.store.JdbcDb
import app.gumpaper.store.SampleData
import app.gumpaper.store.Schema
import app.gumpaper.store.Store
import java.io.File
import java.nio.file.Files
import java.time.ZoneId
import kotlin.random.Random
import kotlin.test.AfterTest
import kotlin.test.Test
import kotlin.test.assertContentEquals
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertFalse
import kotlin.test.assertIs
import kotlin.test.assertNull
import kotlin.test.assertTrue

/** Whole backups and restores of a bag with something of everything in it, against a pretend Drive with faults. */
class BackupTest {
    private val root = Files.createTempDirectory("gp-backup").toFile()
    private var now = 1_766_500_000_000L
    private val drive = FakeDrive { now }
    private val client = Drive(drive, drive.url, sleep = {})
    @AfterTest fun end() { drive.close(); root.deleteRecursively() }

    /** One installation of the app: its files, and the parts of it that backup and restore use. */
    private inner class Tablet(val name: String, sample: Boolean) : BackupHost, RestoreHost {
        val dir = File(root, name).apply { mkdirs() }
        val dbFile = File(dir, "gumpaper.db")
        var store = Store(JdbcDb(dbFile.path)).also { if (sample) SampleData.fill(it.db) else Schema.migrator.migrate(it.db) { error("new") } }
        override val app = "app.gumpaper.preview"; override val appVersion = "0.1.7-preview"; override val device = name; override val set = "set-$name"
        override val zone: ZoneId = ZoneId.of("Africa/Johannesburg")
        var choices = """{"hand.left":true}"""
        var room = Long.MAX_VALUE
        var pauses = 0; var stopAt = -1
        override fun copyDatabase(to: File) = store.db.snapshotTo(to.path)
        override fun open(db: File): Db = JdbcDb(db.path)
        override fun settings() = choices
        override fun picture(bag: Id, hash: String) = File(dir, "pictures/$bag/$hash")
        override fun pause() { if (++pauses == stopAt) throw BackupStopped() }
        override fun room() = room

        val bag get() = store.bags().single().id
        fun addPicture(size: Int, seed: Int): String {
            val b = Random(seed).nextBytes(size); val f = File(dir, "x").apply { writeBytes(b) }; val h = Hashes.of(f)
            picture(bag, h).apply { parentFile.mkdirs(); f.renameTo(this) }
            store.insertPicture(Picture(bag, h, "image/jpeg", 10, 10, size.toLong(), now))
            return h
        }
        /** The sample's own picture has no file until one is made up for it. */
        fun withoutLostPictures() = apply { store.db.exec("DELETE FROM picture_use"); store.db.exec("DELETE FROM picture") }

        fun run() = BackupRun(client, this, File(dir, "backup")) { now }
        fun backUp(carryOn: Long = 0) = run().run(carryOn)
        val swap = DataSwap(dir, ::picture)
        fun restore(p: RestorePoint) { RestoreRun(client, this, swap).fetch(p); swap.ready(choices, listed(), now) }
        fun points() = RestoreRun(client, this, swap).points()
        fun listed() = store.bags().flatMap { store.pictures(it.id) }.map { it.hash }
        /** Closes the app and starts it again, which carries out a waiting trade. */
        fun restart(tryOut: (File) -> Unit = {}): DataSwap.Outcome {
            store.db.close()
            return swap.finish({ f -> JdbcDb(f.path).use { check(it.query("PRAGMA quick_check") { r -> r.string(0) } == listOf("ok")) }; tryOut(f) }) { choices = it }.also { store = Store(JdbcDb(dbFile.path)) }
        }
        /** Every row of every table, for comparing two databases. */
        fun everything(): Map<String, List<String>> = store.db.query("SELECT name FROM sqlite_master WHERE type = 'table' ORDER BY name") { it.string(0) }.associateWith { t ->
            val n = store.db.query("SELECT COUNT(*) FROM pragma_table_info('$t')") { it.long(0) }.single().toInt()
            store.db.query("SELECT ${store.db.query("SELECT name FROM pragma_table_info('$t')") { "quote(\"${it.string(0)}\")" }.joinToString()} FROM \"$t\"") { r -> (0 until n).joinToString("|") { r.string(it) } }.sorted()
        }
    }

    private fun problem(p: Problem, block: () -> Unit) = assertEquals(p, assertFailsWith<BackupException> { block() }.problem)

    @Test fun aRestorePointOnAnotherTabletIsTheSameToTheLastByte() {
        val a = Tablet("desk", sample = true).withoutLostPictures()
        val pictures = listOf(a.addPicture(3_000_000, 1), a.addPicture(700, 2))
        val done = assertIs<BackupResult.Done>(a.backUp())
        assertEquals(2, done.uploadedPictures); assertEquals(0, done.missing)

        // BACKUP-07, EXPORT-02: one visible folder; names with a time and no spaces.
        val home = drive.kinds("folder").single(); assertEquals("GumPaper-Preview", home.name)
        assertEquals(1, drive.named(".zip").size); assertEquals(home.id, drive.named(".zip").single().parent)
        assertTrue(drive.files.values.none { ' ' in it.name })
        assertTrue(Regex("gumpaper-backup-\\d{4}-\\d\\d-\\d\\d-\\d{4}\\.zip").matches(drive.named(".zip").single().name))

        val b = Tablet("sofa", sample = false)
        val p = b.points().single()
        assertEquals("desk", p.device); assertEquals(2, p.pictures); assertEquals(now, p.createdAt)
        b.restore(p)
        assertTrue(b.store.bags().isEmpty(), "nothing changes before the restart")
        assertEquals(DataSwap.Outcome.Restored, b.restart())
        assertEquals(a.everything(), b.everything())
        assertEquals("""{"hand.left":true}""", b.choices)
        for (h in pictures) assertContentEquals(a.picture(a.bag, h).readBytes(), b.picture(a.bag, h).readBytes())
        assertFalse(b.swap.waiting.exists())
    }

    @Test fun onlyNewPicturesAreSent() {
        val a = Tablet("desk", sample = true).withoutLostPictures()
        repeat(5) { a.addPicture(900_000, it) }
        a.backUp()
        now += 86_400_000L
        a.addPicture(50_000, 9)
        val before = drive.received; drive.started.clear()
        val done = assertIs<BackupResult.Done>(a.backUp())
        assertEquals(1, done.uploadedPictures)
        assertEquals(1, drive.started.count { it.startsWith("gumpaper-picture-") })
        assertTrue(drive.received - before < 50_000 + drive.named(".zip").last().data.size + 5_000)
    }

    @Test fun nothingIsSentWhenNothingChanged() {
        val a = Tablet("desk", sample = true).withoutLostPictures().apply { addPicture(500, 1) }
        a.backUp(); val at = now
        now += 86_400_000L; drive.started.clear()
        assertEquals(at, assertIs<BackupResult.NothingNew>(a.backUp()).since)
        assertTrue(drive.started.isEmpty())
        a.choices = "{}"
        assertIs<BackupResult.Done>(a.backUp())
        // Deleted from Drive by hand: the next one is whole again.
        now += 86_400_000L
        drive.kinds("folder").single().trashed = true
        assertEquals(1, assertIs<BackupResult.Done>(a.backUp()).uploadedPictures)
        assertEquals(1, a.points().size)
    }

    @Test fun everyFaultAtEveryCallEndsInAWholeBackupOrNone() {
        val calls = ArrayList<String>()
        val a = Tablet("desk", sample = true).withoutLostPictures().apply { addPicture(2_500_000, 1) }
        drive.fault = { calls += it; null }
        a.backUp()
        val content = a.everything()
        for (fault in listOf(FakeDrive.Fault.Drop, FakeDrive.Fault.HalfThenDrop, FakeDrive.Fault.Says(503, "backendError"), FakeDrive.Fault.Says(403, "userRateLimitExceeded"), FakeDrive.Fault.ForgetUpload)) for (n in calls.indices) {
            now += 86_400_000L
            drive.kinds("folder").forEach { it.trashed = true }
            var i = 0; drive.fault = { if (i++ == n) fault else null }
            assertIs<BackupResult.Done>(a.backUp(), "$fault at ${calls[n]}")
            drive.fault = { null }
            val b = Tablet("b", sample = false)
            b.restore(b.points().single()); b.restart()
            assertEquals(content, b.everything(), "$fault at ${calls[n]}")
            b.store.db.close(); b.dir.deleteRecursively()
        }
    }

    @Test fun anInterruptedUploadCarriesOn() {
        val a = Tablet("desk", sample = true).withoutLostPictures().apply { addPicture(5_000_000, 1) }
        // The Wi-Fi goes in the middle of the photo and stays away.
        var pieces = 0; drive.fault = { if (it == "PUT upload" && ++pieces > 3) FakeDrive.Fault.Drop else null }
        problem(Problem.OFFLINE) { a.backUp() }
        assertEquals(3L shl 20, drive.received); assertTrue(a.run().unfinished); assertTrue(a.points().isEmpty(), "half a backup is never listed")
        val name = Manifest.nameAt(now, a.zone)
        drive.fault = { null }; now += 3_600_000L
        a.store.setMeta("later", "work")
        assertIs<BackupResult.Done>(a.backUp(carryOn = 86_400_000L))
        assertEquals(1, drive.started.count { it.startsWith("gumpaper-picture-") }, "the same upload went on")
        assertEquals("$name.zip", drive.named(".zip").single().name, "its time is when the copy was made")
        assertTrue(drive.received < 5_000_000 + drive.named(".zip").single().data.size + 5_000)
        assertFalse(a.run().unfinished)
    }

    @Test fun stoppingAnywhereLosesNothing() {
        val a = Tablet("desk", sample = true).withoutLostPictures().apply { addPicture(2_100_000, 1) }
        var stops = 0
        while (true) {
            a.pauses = 0; a.stopAt = 1 + stops
            try { a.backUp(carryOn = 86_400_000L); break } catch (e: BackupStopped) { stops++ }
        }
        assertTrue(stops > 5, "$stops")
        assertEquals(1, a.points().size)
        a.stopAt = -1
        val b = Tablet("sofa", sample = false); b.restore(b.points().single()); b.restart()
        assertEquals(a.everything(), b.everything())
    }

    @Test fun refusalsAreToldApartAndNeverLookLikeSuccess() {
        val a = Tablet("desk", sample = true).withoutLostPictures()
        drive.fault = { if (it == "POST start") FakeDrive.Fault.Says(403, "storageQuotaExceeded") else null }
        problem(Problem.DRIVE_FULL) { a.backUp() }
        drive.fault = { FakeDrive.Fault.Says(403, "accessNotConfigured") }; problem(Problem.SETUP) { a.backUp() }
        drive.fault = { FakeDrive.Fault.Says(500, "backendError") }; problem(Problem.BUSY) { a.backUp() }
        drive.fault = { FakeDrive.Fault.Drop }; problem(Problem.OFFLINE) { a.backUp() }
        drive.fault = { null }; drive.signedOut = true; problem(Problem.SIGN_IN) { a.backUp() }
        drive.signedOut = false; assertTrue(a.points().isEmpty())
        // A token that ran out is renewed without anyone noticing.
        drive.goodToken = "token-2"
        assertIs<BackupResult.Done>(a.backUp())
        assertEquals("someone@example.com", client.about().email); assertEquals(600L, client.about().freeBytes)
    }

    @Test fun oldRestorePointsAndTheirPicturesAreTidiedAway() {
        val a = Tablet("desk", sample = true).withoutLostPictures()
        val old = a.addPicture(1_000, 1)
        // Another tablet's restore point is never touched.
        val other = Tablet("other", sample = true).withoutLostPictures(); val theirs = other.addPicture(1_000, 77); other.backUp()
        for (day in 0 until 60) {
            if (day == 10) { a.store.deletePicture(a.bag, old); a.addPicture(1_000, 2) }
            a.store.setMeta("day", "$day"); a.backUp(); now += 86_400_000L
        }
        val mine = a.points().filter { it.set == a.set }
        assertEquals(Retention.DAYS + Retention.WEEKS, mine.size)
        assertEquals(1, a.points().count { it.set == other.set })
        assertEquals(12, drive.named(".zip").size); assertEquals(12, drive.named(".json").size)
        val left = drive.kinds("picture").map { it.props["sha256"] }.toSet()
        assertFalse(old in left); assertTrue(theirs in left); assertEquals(2, left.size)
        // What is left still restores.
        val b = Tablet("sofa", sample = false); b.restore(mine.last()); b.restart()
        assertEquals(1, b.listed().size)
    }

    @Test fun aPictureThatWasAlreadyLostDoesNotStopTheRest() {
        val a = Tablet("desk", sample = true).withoutLostPictures()
        val lost = a.addPicture(1_000, 1); val kept = a.addPicture(1_000, 2); val hurt = a.addPicture(1_000, 3)
        a.picture(a.bag, lost).delete(); a.picture(a.bag, hurt).writeBytes(ByteArray(1_000))
        assertEquals(2, assertIs<BackupResult.Done>(a.backUp()).missing)
        val b = Tablet("sofa", sample = false); b.restore(b.points().single()); b.restart()
        assertTrue(b.picture(b.bag, kept).isFile); assertFalse(b.picture(b.bag, lost).exists())
        assertEquals(3, b.listed().size)
    }

    @Test fun aDamagedOrNewerRestorePointIsRefusedWithNothingChanged() {
        val a = Tablet("desk", sample = true).withoutLostPictures().apply { addPicture(2_000, 1) }; a.backUp()
        val b = Tablet("sofa", sample = true); val before = b.everything()
        for (kind in listOf("archive", "picture", "list")) {
            val f = drive.kinds(kind).single(); val good = f.data
            f.data = good.copyOf().also { it[it.size / 2] = (it[it.size / 2] + 1).toByte() }
            // A changed byte in the list may still read as a list: then something else does not match.
            assertFailsWith<BackupException>(kind) { b.restore(b.points().single()) }
            assertFalse(b.swap.pending)
            f.data = good.copyOf(good.size / 2); assertFailsWith<BackupException>(kind) { b.restore(b.points().single()) }
            f.data = good
        }
        drive.kinds("picture").single().let { drive.files.remove(it.id); problem(Problem.DAMAGED) { b.restore(b.points().single()) }; drive.files[it.id] = it }
        b.room = 1_000; problem(Problem.TABLET_FULL) { b.restore(b.points().single()) }; b.room = Long.MAX_VALUE
        assertEquals(DataSwap.Outcome.None, b.restart()); assertEquals(before, b.everything())
        b.restore(b.points().single())

        a.store.db.userVersion = Schema.migrator.latest + 1; now += 1000; a.backUp()
        problem(Problem.NEWER) { b.restore(b.points().first()) }
    }

    @Test fun aDownloadCarriesOnWhereItStopped() {
        val a = Tablet("desk", sample = true).withoutLostPictures().apply { addPicture(2_000_000, 1) }; a.backUp()
        val b = Tablet("sofa", sample = false); val p = b.points().single()
        var n = 0; drive.fault = { if (it == "GET content") when (n++) { 1, 3 -> FakeDrive.Fault.HalfThenDrop; else -> null } else null }
        b.restore(p); assertEquals(5, n, "the list, two parts of the archive, two of the photo")
        assertEquals(DataSwap.Outcome.Restored, b.restart()); assertEquals(a.everything(), b.everything())
    }

    @Test fun aRestoreCanBeTakenBack() {
        val a = Tablet("desk", sample = true).withoutLostPictures(); a.addPicture(1_000, 1); a.backUp()
        val b = Tablet("sofa", sample = true).withoutLostPictures(); val own = b.addPicture(1_000, 5); b.choices = "{}"; val before = b.everything(); val bag = b.bag
        b.restore(b.points().single()); b.restart()
        assertEquals(now, b.swap.safetyMadeAt); assertEquals(setOf(own), b.swap.safetyPictures)
        assertEquals(0, b.swap.sweep(File(b.dir, "pictures"), emptySet(), Long.MAX_VALUE), "the safety copy's pictures stay")
        b.swap.readyToGoBack(b.choices, b.listed(), now + 1); assertEquals(DataSwap.Outcome.Restored, b.restart())
        assertEquals(before, b.everything()); assertEquals("{}", b.choices); assertTrue(b.picture(bag, own).isFile)
        // Once the safety copy goes, so do the pictures only it had.
        b.swap.dropSafety(); assertNull(b.swap.safetyMadeAt)
        assertEquals(1, b.swap.sweep(File(b.dir, "pictures"), setOf("$bag" to own), Long.MAX_VALUE)); assertTrue(b.picture(bag, own).isFile)
    }

    @Test fun aRestoredBagThatDoesNotOpenIsPutBack() {
        val a = Tablet("desk", sample = true).withoutLostPictures(); a.backUp()
        val b = Tablet("sofa", sample = true); val before = b.everything(); b.choices = "{}"
        b.restore(b.points().single())
        val out = b.restart { error("no good") }
        assertEquals("no good", assertIs<DataSwap.Outcome.PutBack>(out).why)
        assertEquals(before, b.everything()); assertEquals("{}", b.choices); assertFalse(b.swap.pending)
    }

    /** Being killed at any moment of the trade leaves one bag or the other, never a mix. */
    @Test fun beingKilledDuringTheTradeIsPutRightAtTheNextStart() {
        class Killed : Error()
        val a = Tablet("desk", sample = true).withoutLostPictures(); a.addPicture(1_000, 1); a.backUp()
        val b = Tablet("sofa", sample = true); val before = b.everything(); val after = a.everything()
        b.restore(b.points().single()); b.store.db.close()
        val start = File(root, "start"); b.dir.copyRecursively(start)
        val steps = listOf("ready", "out", "in", "trying", "clear", "back")
        val seen = HashSet<Boolean>()
        for (failing in listOf(false, true)) for (kill in 0 until 40) {
            b.dir.deleteRecursively(); start.copyRecursively(b.dir)
            // Killed at the kill-th time a file's place is asked for or the database is tried.
            var n = 0; fun tick() { if (n++ == kill) throw Killed() }
            val swap = DataSwap(b.dir) { bag, h -> tick(); b.picture(bag, h) }
            val tryOut = { _: File -> tick(); if (failing) error("no good") }
            val settings = { _: String -> tick() }
            var killed = false
            try { swap.finish(tryOut, settings) } catch (e: Killed) { killed = true; assertTrue(File(b.dir, "restore/step.txt").readText() in steps) }
            swap.finish(tryOut, settings)
            assertFalse(swap.pending)
            b.store = Store(JdbcDb(b.dbFile.path)); val got = b.everything(); b.store.db.close()
            assertTrue(got == before || got == after, "killed at $kill"); if (failing) assertEquals(before, got)
            seen += got == after
            if (!killed) break
        }
        assertEquals(setOf(true, false), seen)
        b.store = Store(JdbcDb(b.dbFile.path))
    }
}
