package app.gumpaper.app

// Spec: SAVE-08, SAFE-05, AC-46, BACKUP-01, BACKUP-02, BACKUP-03, BACKUP-05, BACKUP-06, BACKUP-07, AC-21, PRIV-01

import android.content.Context
import android.content.ContextWrapper
import android.content.SharedPreferences
import android.graphics.Bitmap
import android.net.Uri
import android.os.SystemClock
import android.view.View
import android.view.ViewGroup
import android.widget.TextView
import androidx.test.core.app.ActivityScenario
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import app.gumpaper.app.backup.AppChoices
import app.gumpaper.app.backup.BackupView
import app.gumpaper.app.backup.Backups
import app.gumpaper.app.create.BibleSetup
import app.gumpaper.app.graph.AppGraph
import app.gumpaper.app.ui.Ui
import app.gumpaper.core.Id
import app.gumpaper.store.Store
import app.gumpaper.store.backup.DataSwap
import app.gumpaper.store.backup.Manifest
import app.gumpaper.store.backup.Problem
import java.io.File
import java.io.FileOutputStream
import java.io.RandomAccessFile
import org.junit.After
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith

/** Backup and restore in the app itself, with Android's own SQLite, through files on the tablet. Picking a place on Android's own screens is stood in for. */
@RunWith(AndroidJUnit4::class)
class BackupScreenTest {
    private val inst = InstrumentationRegistry.getInstrumentation()
    private val tablet = inst.targetContext.applicationContext
    private val shelf = File(tablet.cacheDir, "backup-shelf").apply { deleteRecursively(); mkdirs() }
    private val file = File(shelf, "gumpaper-backup.zip")

    /** The app's files and choices in a place of their own: another tablet, as far as the app can tell. */
    private class Elsewhere(base: Context, private val dir: File) : ContextWrapper(base) {
        override fun getApplicationContext(): Context = this
        override fun getFilesDir() = dir
        override fun getCacheDir() = File(dir, "cache").apply { mkdirs() }
        override fun getSharedPreferences(name: String, mode: Int): SharedPreferences = super.getSharedPreferences("elsewhere-$name", mode)
    }

    @After fun end() {
        AppGraph.get(tablet).backups.endDaily()
        for (n in listOf("backup", "elsewhere-backup", "elsewhere-chrome", "elsewhere-hints")) tablet.getSharedPreferences(n, Context.MODE_PRIVATE).edit().clear().commit()
        shelf.deleteRecursively()
    }

    private fun <T> on(s: ActivityScenario<MainActivity>, f: (MainActivity) -> T): T {
        var r: Result<T>? = null
        s.onActivity { a -> r = runCatching { f(a) } }
        return r!!.getOrThrow()
    }

    private fun waitFor(what: String, cond: () -> Boolean) {
        val end = SystemClock.uptimeMillis() + 40_000
        while (SystemClock.uptimeMillis() < end) { if (cond()) return; inst.waitForIdleSync(); Thread.sleep(50) }
        throw AssertionError("timed out waiting for $what")
    }

    private fun words(v: View?): List<String> = when {
        v == null || v.visibility != View.VISIBLE -> emptyList()
        v is TextView -> listOf(v.text.toString())
        v is ViewGroup -> (0 until v.childCount).flatMap { words(v.getChildAt(it)) }
        else -> emptyList()
    }

    private fun button(v: View?, word: String): View? = when {
        v is TextView && v.text.toString() == word && v.hasOnClickListeners() -> v
        v is ViewGroup -> (0 until v.childCount).firstNotNullOfOrNull { button(v.getChildAt(it), word) }
        else -> null
    }

    private fun shot(name: String) {
        inst.waitForIdleSync(); Thread.sleep(500)
        val bmp = inst.uiAutomation.takeScreenshot() ?: return
        val dir = File(inst.targetContext.getExternalFilesDir(null), "screenshots").apply { mkdirs() }
        FileOutputStream(File(dir, "$name.png")).use { bmp.compress(Bitmap.CompressFormat.PNG, 90, it) }
    }

    private fun graphWithBible() = AppGraph.get(tablet).also { g ->
        if (BibleSetup.firstBible(g) == null) g.onSaveThread { BibleSetup.importAndBind(g, SamplePackage.files) { _, _ -> } }
    }

    private fun Backups.rest() = waitFor("the backup thread to rest") { doing == Backups.Doing.NOTHING }

    private fun rows(s: Store): Map<String, Int> = s.db.query("SELECT name FROM sqlite_master WHERE type = 'table' AND name NOT LIKE 'android%' ORDER BY name") { it.string(0) }
        .associateWith { t ->
            val cols = s.db.query("SELECT name FROM pragma_table_info('$t')") { "quote(\"${it.string(0)}\")" }
            s.db.query("SELECT ${cols.joinToString(" || '|' || ")} FROM \"$t\"") { it.string(0) }.sorted().hashCode()
        }

    private fun closed(g: AppGraph) { g.onSaveThread { g.saves.flush() }; g.saveHandler.looper.quitSafely(); g.reader.db.close(); g.writer.db.close() }

    @Test fun aBackupComesBackWholeOnAnotherTablet() {
        val here = graphWithBible()
        val bag = here.reader.bags().first().id
        val photo = here.pictures.keepBitmap(bag, Bitmap.createBitmap(900, 700, Bitmap.Config.ARGB_8888).apply { eraseColor(0xFF336699.toInt()) }, 5)
        here.onSaveThread { it.insertPicture(photo) }
        assertTrue(here.backups.save(Uri.fromFile(file))); here.backups.rest()
        assertNull(here.backups.problem); assertNotNull(here.backups.lastGood); assertTrue(file.length() > 0)
        val before = here.onSaveThread(::rows)

        val dir = File(tablet.cacheDir, "other-tablet").apply { deleteRecursively(); mkdirs() }
        val there = Elsewhere(tablet, dir)
        try {
            val first = AppGraph(there)
            assertTrue(first.reader.bags().isEmpty())
            var found: Manifest? = null; var failed: Problem? = null
            assertTrue(first.backups.read(Uri.fromFile(file)) { m, p -> found = m; failed = p })
            waitFor("the backup to be read") { found != null || failed != null }
            assertNull(failed); assertEquals(1, found!!.pictures.count { it.hash == photo.hash }); assertFalse(first.swap.pending)
            first.backups.rest()
            var ready = false
            assertTrue(first.backups.restore({ failed = it }) { ready = true })
            waitFor("the restore") { ready || failed != null }
            assertNull(failed)
            closed(first)

            val second = AppGraph(there)
            assertEquals(DataSwap.Outcome.Restored, second.restored)
            assertEquals(before, rows(second.reader))
            assertArrayEquals(here.pictures.file(bag, photo.hash).readBytes(), second.pictures.file(bag, photo.hash).readBytes())
            assertEquals(AppChoices.read(tablet), AppChoices.read(there))
            assertNull("an empty bag is not offered back", second.backups.safetyMadeAt)
            assertEquals(BibleSetup.firstBible(here)!!.id, BibleSetup.firstBible(second)!!.id)
            closed(second)
        } finally {
            dir.deleteRecursively()
            here.onSaveThread { it.deletePicture(bag, photo.hash) }; here.pictures.delete(bag, photo.hash)
        }
    }

    /** Owner, 2026-12-30: restored with light controls chosen, the app came up dark until the setting was changed. */
    @Test fun aRestoreComesUpInItsOwnColours() {
        val was = Ui.themeChoice(tablet)
        try {
            Ui.setThemeChoice(tablet, Ui.ThemeChoice.LIGHT)
            val old = graphWithBible()
            assertTrue(old.backups.save(Uri.fromFile(file))); old.backups.rest(); assertNull(old.backups.problem)
            Ui.setThemeChoice(tablet, Ui.ThemeChoice.DARK)
            var ready = false; var failed: Problem? = null; var found: Manifest? = null
            assertTrue(old.backups.read(Uri.fromFile(file)) { m, p -> found = m; failed = p })
            waitFor("the backup to be read") { found != null || failed != null }; old.backups.rest()
            assertTrue(old.backups.restore({ failed = it }) { ready = true })
            waitFor("the restore") { ready || failed != null }; assertNull(failed)
            closed(old); AppGraph.forget()
            ActivityScenario.launch(MainActivity::class.java).use { s ->
                waitFor("the study screen") { on(s) { it.study != null } }
                assertEquals(DataSwap.Outcome.Restored, AppGraph.get(tablet).restored)
                assertEquals(Ui.ThemeChoice.LIGHT, Ui.themeChoice(tablet))
                assertFalse("light controls", on(s) { Ui.palette.dark }); shot("restored-light")
            }
        } finally { Ui.setThemeChoice(tablet, was) }
    }

    /** Another tablet with a small bag of its own, and pages enough that some lie far from the start of the file. */
    private fun elsewhereWithBible(name: String, use: (Elsewhere, File) -> Unit) {
        val dir = File(tablet.cacheDir, name).apply { deleteRecursively(); mkdirs() }; val there = Elsewhere(tablet, dir)
        try {
            val g = AppGraph(there)
            g.onSaveThread { s -> BibleSetup.importAndBind(g, SamplePackage.files) { _, _ -> }; s.db.exec("CREATE TABLE filler(b BLOB)"); s.db.transaction { repeat(400) { s.db.exec("INSERT INTO filler VALUES (?)", ByteArray(3000) { 7 }) } } }
            closed(g)
            use(there, File(dir, "gumpaper.db"))
        } finally { dir.deleteRecursively() }
    }

    private fun spoil(f: File, at: Long, bytes: Int) = RandomAccessFile(f, "rw").use { it.seek(at); it.write(ByteArray(bytes) { 0x55 }) }

    // Android's own answer to a damaged database is to delete it.
    @Test fun aBagThatOpensNoMoreIsSetAsideNotDeleted() = elsewhereWithBible("damaged-tablet") { there, db ->
        spoil(db, 0, 64); val was = db.readBytes()
        // A picture of that bag, long at rest: nothing lists it now, and it must stay.
        val photo = File(there.filesDir, "pictures/bag/photo").apply { parentFile!!.mkdirs(); writeText("photo"); setLastModified(1) }
        val g = AppGraph(there); g.onSaveThread { }
        assertTrue(g.damaged.any); assertFalse(g.partlyDamaged); assertTrue("a new bag", g.reader.bags().isEmpty())
        val kept = File(there.filesDir, "damaged").walk().single { it.name == "gumpaper.db" }
        assertArrayEquals(was, kept.readBytes()); assertTrue(photo.exists())
        closed(g)
    }

    @Test fun backingUpADamagedBagLeavesItAndTheOldBackupAlone() = elsewhereWithBible("spoilt-tablet") { there, db ->
        val g = AppGraph(there); assertFalse(g.partlyDamaged)
        g.onSaveThread { it.db.query("PRAGMA wal_checkpoint(TRUNCATE)") { } }
        spoil(db, db.length() / 4096 * 3072, 16384); val size = db.length()
        file.writeText("the older backup")
        there.getSharedPreferences("backup", Context.MODE_PRIVATE).edit().putString("file", Uri.fromFile(file).toString()).commit()
        assertTrue(g.backups.backUpDaily(byHand = true)); g.backups.rest()
        assertEquals(Problem.BAG_DAMAGED, g.backups.problem); assertEquals("the older backup", file.readText())
        assertTrue(db.length() >= size)
        closed(g)
        // From then on the owner is asked first, until a choice is made.
        val next = AppGraph(there); assertTrue(next.partlyDamaged); assertFalse("it still opens", next.damaged.any)
        assertNotNull(BibleSetup.firstBible(next)); next.goOnDamaged(); closed(next)
        AppGraph(there).let { assertFalse(it.partlyDamaged); closed(it) }
    }

    @Test fun theDailyFileOfAnotherBagIsNotWrittenOver() = elsewhereWithBible("new-bag-tablet") { there, _ ->
        val g = AppGraph(there); val prefs = there.getSharedPreferences("backup", Context.MODE_PRIVATE)
        file.writeText("another bag")
        prefs.edit().putString("file", Uri.fromFile(file).toString()).putStringSet("bags", setOf("${Id.new()}")).commit()
        assertTrue(g.backups.backUpDaily(byHand = true)); g.backups.rest()
        assertEquals(Problem.OTHER_BAG, g.backups.problem); assertEquals("another bag", file.readText()); assertTrue(g.backups.needsOwner)
        // The same bag's own file is written as always, and again.
        prefs.edit().remove("bags").commit()
        repeat(2) { assertTrue(g.backups.backUpDaily(byHand = true)); g.backups.rest(); assertNull(g.backups.problem) }
        assertTrue(file.length() > 1000)
        closed(g)
    }

    @Test fun aDamagedBagIsSaidBeforeItIsOpened() {
        graphWithBible()
        ActivityScenario.launch(MainActivity::class.java).use { s ->
            waitFor("the study screen") { on(s) { it.study != null } }
            on(s) { it.showDamaged() }
            fun said() = on(s) { words(it.window.decorView) }
            assertTrue("${said()}", "Part of your bag is damaged" in said() && "Restore a backup" in said()); shot("bag-damaged")
            on(s) { button(it.window.decorView, "Open it as it is")!!.performClick() }
            waitFor("the study screen") { "Part of your bag is damaged" !in said() }
            on(s) { it.showSetup(MainActivity.SET_ASIDE) }; assertTrue(MainActivity.SET_ASIDE in said()); shot("bag-set-aside")
        }
    }

    // The first screen of a fresh install leads here too (BACKUP-06): SetupScreenTest.
    @Test fun theCardSaysHowThingsStand() {
        val graph = graphWithBible(); val backups = graph.backups
        backups.endDaily(); tablet.getSharedPreferences("backup", Context.MODE_PRIVATE).edit().clear().commit()
        ActivityScenario.launch(MainActivity::class.java).use { s ->
            waitFor("the study screen") { on(s) { it.study != null } }
            fun card() = on(s) { words(it.backupView) }
            fun pick(request: Int, f: File) = on(s) { it.showBackups(); it.backupView!!.picked(request, Uri.fromFile(f)) }
            on(s) { it.showBackups() }
            assertTrue("${card()}", "Save a backup" in card() && "Choose a backup file" in card())
            shot("backup-none")
            on(s) { it.onBackPressed() }; assertNull(on(s) { it.backupView })

            // BACKUP-03: one file, written again and again.
            pick(BackupView.REQUEST_DAILY, file)
            waitFor("one backup") { "Back up now" in card() && backups.lastGood != null }
            assertTrue("${card()}", card().any { it.startsWith("Last backup: ") }); shot("backup-made")
            val first = file.readBytes(); val good = backups.lastGood!!
            // Something longer that was there before leaves no tail.
            file.writeBytes(ByteArray(first.size * 2))
            on(s) { button(it.backupView, "Back up now")!!.performClick() }
            waitFor("the second backup") { backups.lastGood!! > good && "Back up now" in card() }
            assertTrue(file.length() < first.size * 2)

            // Restoring reads and checks the file, then asks, and says what happens to what is here.
            pick(BackupView.REQUEST_RESTORE, file)
            waitFor("the question") { card().any { "takes the place of everything" in it } }; shot("backup-restore-asks")
            assertFalse(graph.swap.pending)
            on(s) { button(it.backupView, "Keep what I have")!!.performClick() }
            waitFor("nothing kept of it") { "Back up now" in card() && !graph.swap.waiting.exists() }
            pick(BackupView.REQUEST_RESTORE, File(shelf, "list.txt").apply { writeText("a shopping list") })
            waitFor("the refusal of another file") { Backups.restoreWords(Problem.DAMAGED) in card() }; shot("backup-refused")
            on(s) { it.onBackPressed() }

            // BACKUP-05: a daily file that is gone is said here and marked on the settings cog, and nothing pops up.
            val before = backups.lastGood
            shelf.deleteRecursively()
            waitFor("a try") { backups.backUpDaily(byHand = false) }; backups.rest()
            assertEquals("a failed backup never counts", before, backups.lastGood); assertTrue(backups.needsOwner)
            on(s) { it.showBackups() }
            assertTrue("${card()}", Backups.words(Problem.GONE) in card() && "Choose a place" in card()); shot("backup-gone")
            on(s) { it.onBackPressed() }
            val said = on(s) { a -> val w = a.study!!.bag.openWorkshop(); w.openSettings(); words(w.settings!!.contentView) }
            assertTrue("$said", Backups.words(Problem.GONE) in said && "Open backups" in said); shot("backup-in-settings")
            on(s) { a -> a.study!!.bag.workshop!!.settings!!.dismiss(); a.study!!.bag.closeWorkshop() }
        }
    }
}
