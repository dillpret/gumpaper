package app.gumpaper.app

// Spec: BACKUP-01, BACKUP-02, BACKUP-05, BACKUP-06, BACKUP-07, AC-21, PRIV-01

import android.content.Context
import android.content.ContextWrapper
import android.content.SharedPreferences
import android.graphics.Bitmap
import android.os.SystemClock
import android.view.View
import android.view.ViewGroup
import android.widget.TextView
import androidx.test.core.app.ActivityScenario
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import app.gumpaper.app.backup.AppChoices
import app.gumpaper.app.backup.Backups
import app.gumpaper.core.Id
import app.gumpaper.store.Store
import app.gumpaper.store.backup.DataSwap
import app.gumpaper.store.backup.Drive
import app.gumpaper.store.backup.FakeDrive
import app.gumpaper.store.backup.Problem
import app.gumpaper.store.backup.RestorePoint
import java.io.File
import java.io.FileOutputStream
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import org.junit.After
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith

/** Backup and restore in the app itself, with Android's own SQLite and HTTP, against a pretend Google Drive on the tablet. */
@RunWith(AndroidJUnit4::class)
class BackupScreenTest {
    private val inst = InstrumentationRegistry.getInstrumentation()
    private val tablet = inst.targetContext.applicationContext
    private val fake = FakeDrive(System::currentTimeMillis)

    /** The app's files and choices in a place of their own: another tablet, as far as the app can tell. */
    private class Elsewhere(base: Context, private val dir: File) : ContextWrapper(base) {
        override fun getApplicationContext(): Context = this
        override fun getFilesDir() = dir
        override fun getCacheDir() = File(dir, "cache").apply { mkdirs() }
        override fun getSharedPreferences(name: String, mode: Int): SharedPreferences = super.getSharedPreferences("elsewhere-$name", mode)
    }

    @After fun end() {
        AppGraph.get(tablet).backups.disconnect()
        for (n in listOf("backup", "elsewhere-backup", "elsewhere-chrome", "elsewhere-hints")) tablet.getSharedPreferences(n, Context.MODE_PRIVATE).edit().clear().commit()
        fake.close()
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
        g.backups.drive = { Drive(fake, fake.url, sleep = {}) }
    }

    private fun Backups.backUpAndWait() {
        val done = CountDownLatch(1)
        waitFor("the backup to start") { backUp(byHand = true) { done.countDown() } }
        assertTrue(done.await(60, TimeUnit.SECONDS)); waitFor("the backup thread to rest") { doing == Backups.Doing.NOTHING }
    }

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
        here.backups.connect("someone@example.com")
        here.backups.backUpAndWait()
        assertNull(here.backups.problem); assertNotNull(here.backups.lastGood)
        val before = here.onSaveThread(::rows)

        val dir = File(tablet.cacheDir, "other-tablet").apply { deleteRecursively(); mkdirs() }
        val there = Elsewhere(tablet, dir)
        try {
            val first = AppGraph(there)
            first.backups.drive = { Drive(fake, fake.url, sleep = {}) }; first.backups.connect("someone@example.com")
            assertTrue(first.reader.bags().isEmpty())
            var points: List<RestorePoint>? = null
            first.backups.list { p, _ -> points = p }
            waitFor("the backups") { points != null && first.backups.doing == Backups.Doing.NOTHING }
            var ready = false; var failed: Problem? = null
            assertTrue(first.backups.restore(points!!.single(), { failed = it ?: Problem.OTHER }) { ready = true })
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
            second.backups.disconnect()
            closed(second)
        } finally {
            dir.deleteRecursively()
            here.onSaveThread { it.deletePicture(bag, photo.hash) }; here.pictures.delete(bag, photo.hash)
        }
    }

    // The first screen of a fresh install leads here too (BACKUP-06): SetupScreenTest.
    @Test fun theCardSaysHowThingsStand() {
        val graph = graphWithBible(); val backups = graph.backups
        backups.disconnect()
        ActivityScenario.launch(MainActivity::class.java).use { s ->
            waitFor("the study screen") { on(s) { it.study != null } }
            fun card() = on(s) { words(it.backupView) }
            on(s) { it.showBackups() }
            assertTrue("${card()}", "Connect Google Drive" in card())
            shot("backup-unconnected")
            on(s) { it.onBackPressed() }; assertNull(on(s) { it.backupView })

            backups.connect("someone@example.com")
            on(s) { it.showBackups() }
            waitFor("an empty list") { "There are none in your Drive yet." in card() }
            on(s) { button(it.backupView, "Back up now")!!.performClick() }
            waitFor("one backup") { "Restore" in card() && backups.doing == Backups.Doing.NOTHING }
            assertTrue("${card()}", card().any { it.startsWith("Last backup: ") })
            shot("backup-made")

            // Restoring asks first, and says what happens to what is here.
            on(s) { button(it.backupView, "Restore")!!.performClick() }
            assertTrue("${card()}", card().any { "takes the place of everything" in it }); shot("backup-restore-asks")
            on(s) { button(it.backupView, "Keep what I have")!!.performClick() }
            assertTrue("Back up now" in card()); assertFalse(graph.swap.pending)

            // BACKUP-05: a refusal is said here and marked on the settings cog, and nothing pops up.
            fake.signedOut = true
            val good = backups.lastGood
            on(s) { button(it.backupView, "Back up now")!!.performClick() }
            waitFor("the refusal") { "Sign in to Google" in card() }
            assertEquals("a failed backup never counts", good, backups.lastGood)
            assertTrue(backups.needsOwner); shot("backup-sign-in-again")
            on(s) { it.onBackPressed() }
            val said = on(s) { a -> val w = a.study!!.bag.openWorkshop(); w.openSettings(); words(w.settings!!.contentView) }
            assertTrue("$said", Backups.words(Problem.SIGN_IN) in said && "Open backups" in said); shot("backup-in-settings")
            on(s) { a -> a.study!!.bag.workshop!!.settings!!.dismiss(); a.study!!.bag.closeWorkshop() }
        }
    }
}
