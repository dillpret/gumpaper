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
import java.util.zip.ZipEntry
import java.util.zip.ZipFile
import java.util.zip.ZipOutputStream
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

/** Whole backups and restores of a bag with something of everything in it, through an ordinary file. */
class BackupTest {
    private val root = Files.createTempDirectory("gp-backup").toFile()
    private var now = 1_766_500_000_000L
    @AfterTest fun end() { root.deleteRecursively() }

    /** One installation of the app: its files, and the parts of it that backup and restore use. */
    private inner class Tablet(val name: String, sample: Boolean) : BackupHost, RestoreHost {
        val dir = File(root, name).apply { mkdirs() }
        val dbFile = File(dir, "gumpaper.db")
        var store = Store(JdbcDb(dbFile.path)).also { if (sample) SampleData.fill(it.db) else Schema.migrator.migrate(it.db) { error("new") } }
        override val app = "app.gumpaper.preview"; override val appVersion = "0.1.7-preview"; override val device = name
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

        private val maker = BackupFile(this, File(dir, "backup")) { now }
        fun make(last: String? = null) = maker.make(last)
        /** Makes a backup and keeps it as a file somewhere else, as the app does. */
        fun backUp(to: String = "$name.zip"): File = make()!!.let { m -> File(root, to).also { m.file.copyTo(it, overwrite = true); maker.clear() } }
        val swap = DataSwap(dir, ::picture)
        fun read(f: File) = RestoreFile(this, swap).read(f::inputStream, f.length())
        fun restore(f: File) = read(f).also { swap.ready(choices, listed(), now) }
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

    private fun names(f: File) = ZipFile(f).use { z -> z.entries().asSequence().map { it.name }.toList() }

    /** A copy of [f] with its entries changed by [change]; null leaves one out. */
    private fun changed(f: File, change: (String, ByteArray) -> ByteArray?): File = File(root, "changed.zip").also { to ->
        ZipFile(f).use { z -> ZipOutputStream(to.outputStream()).use { o ->
            for (e in z.entries()) change(e.name, z.getInputStream(e).readBytes())?.let { o.putNextEntry(ZipEntry(e.name)); o.write(it); o.closeEntry() }
        } }
    }

    @Test fun aBackupOnAnotherTabletIsTheSameToTheLastByte() {
        val a = Tablet("desk", sample = true).withoutLostPictures()
        val pictures = listOf(a.addPicture(3_000_000, 1), a.addPicture(700, 2))
        val f = a.backUp()
        // One ordinary file that any zip program opens, with the photos as photos; the list is last.
        val names = names(f)
        assertEquals(listOf("gumpaper.db", "settings.json"), names.take(2)); assertEquals("gumpaper-backup.json", names.last()); assertEquals(5, names.size)
        assertTrue(names.drop(2).dropLast(1).all { Regex("pictures/gumpaper-picture-\\d{4}-\\d\\d-\\d\\d-\\d{4}-[0-9a-f]{12}\\.jpg").matches(it) }, "$names")
        assertTrue(Regex("gumpaper-backup-\\d{4}-\\d\\d-\\d\\d-\\d{4}").matches(Manifest.nameAt(now, a.zone)))

        val b = Tablet("sofa", sample = false)
        val m = b.restore(f)
        assertEquals("desk", m.device); assertEquals(2, m.pictures.size); assertEquals(now, m.createdAt)
        assertTrue(b.store.bags().isEmpty(), "nothing changes before the restart")
        assertEquals(DataSwap.Outcome.Restored, b.restart())
        assertEquals(a.everything(), b.everything())
        assertEquals("""{"hand.left":true}""", b.choices)
        for (h in pictures) assertContentEquals(a.picture(a.bag, h).readBytes(), b.picture(a.bag, h).readBytes())
        assertFalse(b.swap.waiting.exists())
    }

    @Test fun anUnchangedBagMakesNoNewBackup() {
        val a = Tablet("desk", sample = true).withoutLostPictures().apply { addPicture(500, 1) }
        val made = a.make()!!; assertEquals(made.sha, Hashes.of(made.file))
        val last = made.manifest.content
        now += 86_400_000L
        assertNull(a.make(last)); assertFalse(File(a.dir, "backup/backup.zip").exists())
        a.choices = "{}"; val other = a.make(last)!!.manifest.content
        a.store.setMeta("later", "work"); assertTrue(a.make(other) != null)
    }

    @Test fun stoppingAnywhereLeavesNoHalfBackup() {
        val a = Tablet("desk", sample = true).withoutLostPictures().apply { addPicture(2_100_000, 1) }
        var stops = 0
        while (true) {
            a.pauses = 0; a.stopAt = 1 + stops
            try { a.make(); break } catch (e: BackupStopped) { stops++; assertTrue(File(a.dir, "backup").listFiles().isNullOrEmpty()) }
        }
        assertTrue(stops > 5, "$stops")
        // The same for reading one: nothing is left behind and nothing has changed.
        a.stopAt = -1; val f = a.backUp()
        val b = Tablet("sofa", sample = true); val before = b.everything(); stops = 0
        while (true) {
            b.pauses = 0; b.stopAt = 1 + stops
            try { b.read(f); break } catch (e: BackupStopped) { stops++; assertFalse(b.swap.waiting.exists()) }
        }
        assertTrue(stops > 3, "$stops"); b.stopAt = -1
        assertEquals(DataSwap.Outcome.None, b.restart(), "read but never agreed to"); assertFalse(b.swap.waiting.exists()); assertEquals(before, b.everything())
    }

    @Test fun aPictureThatWasAlreadyLostDoesNotStopTheRest() {
        val a = Tablet("desk", sample = true).withoutLostPictures()
        val lost = a.addPicture(1_000, 1); val kept = a.addPicture(1_000, 2); val hurt = a.addPicture(1_000, 3)
        a.picture(a.bag, lost).delete(); a.picture(a.bag, hurt).writeBytes(ByteArray(1_000))
        val b = Tablet("sofa", sample = false)
        assertEquals(setOf(lost, hurt), b.restore(a.backUp()).missing.toSet()); b.restart()
        assertTrue(b.picture(b.bag, kept).isFile); assertFalse(b.picture(b.bag, lost).exists())
        assertEquals(3, b.listed().size)
    }

    @Test fun aDamagedForeignOrNewerFileIsRefusedWithNothingChanged() {
        val a = Tablet("desk", sample = true).withoutLostPictures().apply { addPicture(200_000, 1) }; val good = a.backUp()
        val b = Tablet("sofa", sample = true); val before = b.everything()
        fun refused(p: Problem, f: File, what: String) { assertEquals(p, assertFailsWith<BackupException>(what) { b.restore(f) }.problem, what); assertFalse(b.swap.pending); assertFalse(b.swap.waiting.exists(), what) }
        // Cut short anywhere, as by a place that ran full.
        val bytes = good.readBytes(); val f = File(root, "bad.zip")
        for (part in listOf(0, 1, 10, 50, 90, 99)) refused(Problem.DAMAGED, f.apply { writeBytes(bytes.copyOf(bytes.size * part / 100)) }, "$part percent of it")
        refused(Problem.DAMAGED, f.apply { writeText("a shopping list") }, "another file")
        for (name in names(good)) {
            refused(Problem.DAMAGED, changed(good) { n, d -> d.takeIf { n != name } }, "without $name")
            refused(Problem.DAMAGED, changed(good) { n, d -> if (n == name) d.copyOf(d.size / 2) else d }, "half of $name")
            if (name != BackupFile.LIST) refused(Problem.DAMAGED, changed(good) { n, d -> if (n == name) d.also { it[it.size / 2] = (it[it.size / 2] + 1).toByte() } else d }, "one byte of $name")
        }
        refused(Problem.NEWER, changed(good) { n, d -> if (n == BackupFile.LIST) d.decodeToString().replace("\"format\":1", "\"format\":2").encodeToByteArray() else d }, "a newer kind of file")
        b.room = 1_000; refused(Problem.TABLET_FULL, good, "no room"); b.room = Long.MAX_VALUE
        a.store.db.userVersion = Schema.migrator.latest + 1; refused(Problem.NEWER, a.backUp(), "newer data")
        assertEquals(DataSwap.Outcome.None, b.restart()); assertEquals(before, b.everything())
    }

    @Test fun aFileThatStopsArrivingIsSaidToBeUnreadable() {
        val a = Tablet("desk", sample = true).withoutLostPictures(); val f = a.backUp()
        val b = Tablet("sofa", sample = false)
        val drops = { object : java.io.FilterInputStream(f.inputStream()) { var n = 0; override fun read(b: ByteArray, off: Int, len: Int) = if (n++ > 0) throw java.io.IOException("gone") else super.read(b, off, 100) } }
        problem(Problem.PLACE) { RestoreFile(b, b.swap).read(drops, null) }
        problem(Problem.PLACE) { RestoreFile(b, b.swap).read({ throw java.io.FileNotFoundException() }, null) }
        assertFalse(b.swap.waiting.exists())
    }

    @Test fun noRoomForTheCopyIsSaid() {
        val a = Tablet("desk", sample = true).withoutLostPictures(); a.room = 1_000
        problem(Problem.TABLET_FULL) { a.make() }; assertTrue(File(a.dir, "backup").listFiles().isNullOrEmpty())
    }

    @Test fun aRestoreCanBeTakenBack() {
        val a = Tablet("desk", sample = true).withoutLostPictures(); a.addPicture(1_000, 1); val f = a.backUp()
        val b = Tablet("sofa", sample = true).withoutLostPictures(); val own = b.addPicture(1_000, 5); b.choices = "{}"; val before = b.everything(); val bag = b.bag
        b.restore(f); b.restart()
        assertEquals(now, b.swap.safetyMadeAt); assertEquals(setOf(own), b.swap.safetyPictures)
        assertEquals(0, b.swap.sweep(File(b.dir, "pictures"), emptySet(), Long.MAX_VALUE), "the safety copy's pictures stay")
        b.swap.readyToGoBack(b.choices, b.listed(), now + 1); assertEquals(DataSwap.Outcome.Restored, b.restart())
        assertEquals(before, b.everything()); assertEquals("{}", b.choices); assertTrue(b.picture(bag, own).isFile)
        // Once the safety copy goes, so do the pictures only it had.
        b.swap.dropSafety(); assertNull(b.swap.safetyMadeAt)
        assertEquals(1, b.swap.sweep(File(b.dir, "pictures"), setOf("$bag" to own), Long.MAX_VALUE)); assertTrue(b.picture(bag, own).isFile)
    }

    @Test fun aRestoredBagThatDoesNotOpenIsPutBack() {
        val a = Tablet("desk", sample = true).withoutLostPictures(); val f = a.backUp()
        val b = Tablet("sofa", sample = true); val before = b.everything(); b.choices = "{}"
        b.restore(f)
        val out = b.restart { error("no good") }
        assertEquals("no good", assertIs<DataSwap.Outcome.PutBack>(out).why)
        assertEquals(before, b.everything()); assertEquals("{}", b.choices); assertFalse(b.swap.pending)
    }

    /** Being killed at any moment of the trade leaves one bag or the other, never a mix. */
    @Test fun beingKilledDuringTheTradeIsPutRightAtTheNextStart() {
        class Killed : Error()
        val a = Tablet("desk", sample = true).withoutLostPictures(); a.addPicture(1_000, 1); val f = a.backUp()
        val b = Tablet("sofa", sample = true); val before = b.everything(); val after = a.everything()
        b.restore(f); b.store.db.close()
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
