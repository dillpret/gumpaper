package app.gumpaper.app

// Spec: SCOPE-14, BACKUP-02, BACKUP-06, BACKUP-07, ENG-01, ENG-05, IMPORT-02

import android.content.Context
import android.content.ContextWrapper
import android.content.SharedPreferences
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.net.Uri
import android.os.SystemClock
import androidx.test.core.app.ActivityScenario
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import app.gumpaper.app.backup.AppChoices
import app.gumpaper.app.backup.Backups
import app.gumpaper.app.bag.DecorArt
import app.gumpaper.app.bag.ToolArt
import app.gumpaper.app.data.AndroidDb
import app.gumpaper.app.export.Exporter
import app.gumpaper.app.notebook.NotebookSheets
import app.gumpaper.app.study.BibleSheets
import app.gumpaper.ink.text.AndroidFonts
import app.gumpaper.ink.text.PaintMeasurer
import app.gumpaper.store.NotebookShelf
import app.gumpaper.store.SampleData
import app.gumpaper.store.Store
import app.gumpaper.store.WholeBag
import app.gumpaper.store.backup.DataSwap
import app.gumpaper.store.backup.Manifest
import app.gumpaper.store.backup.Problem
import java.io.File
import java.io.FileOutputStream
import java.security.MessageDigest
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Assume.assumeTrue
import org.junit.Test
import org.junit.runner.RunWith

/**
 * A bag holding every kind of book, object and tool (SampleData) comes through what may never lose
 * anything (WU-35): a backup restored onto a clean install, and a newer build installed over this
 * one. Compared are every row, everything the app reads out of them, the picture files, and each
 * page as it is drawn, dot for dot.
 */
@RunWith(AndroidJUnit4::class)
class WholeBagTest {
    private val inst = InstrumentationRegistry.getInstrumentation()
    private val tablet = inst.targetContext.applicationContext
    private val part: String? = InstrumentationRegistry.getArguments().getString("wholeBag")

    /** The app's files and choices in a place of their own: another tablet, as far as the app can tell. */
    private class Elsewhere(base: Context, val name: String) : ContextWrapper(base) {
        private val dir = File(base.cacheDir, name).apply { deleteRecursively(); mkdirs() }
        override fun getApplicationContext(): Context = this
        override fun getFilesDir() = dir
        override fun getCacheDir() = File(dir, "cache").apply { mkdirs() }
        override fun getSharedPreferences(name: String, mode: Int): SharedPreferences = super.getSharedPreferences("${this.name}-$name", mode)
        fun gone() { dir.deleteRecursively(); for (n in listOf("backup", "chrome", "hints")) getSharedPreferences(n, MODE_PRIVATE).edit().clear().commit() }
    }

    private fun <T> on(s: ActivityScenario<MainActivity>, f: (MainActivity) -> T): T {
        var r: Result<T>? = null
        s.onActivity { a -> r = runCatching { f(a) } }
        return r!!.getOrThrow()
    }

    private fun waitFor(what: String, cond: () -> Boolean) {
        val end = SystemClock.uptimeMillis() + 60_000
        while (SystemClock.uptimeMillis() < end) { if (cond()) return; inst.waitForIdleSync(); Thread.sleep(50) }
        throw AssertionError("timed out waiting for $what")
    }

    /** Puts the full bag in [place], where the app has never run. */
    private fun fill(place: Context) {
        val picture = inst.context.assets.open("older/${SampleData.PICTURE}").use { it.readBytes() }
        AndroidDb(File(place.filesDir, "gumpaper.db")).use { db ->
            SampleData.fill(db, PaintMeasurer(AndroidFonts(place.assets)), picture)
            val hash = MessageDigest.getInstance("SHA-256").digest(picture).joinToString("") { "%02x".format(it) }
            File(place.filesDir, "pictures/${Store(db).bags().single().id}/$hash").apply { parentFile!!.mkdirs(); writeBytes(picture) }
        }
        Ui.setLeftHanded(place, true)
    }

    /** Runs [use] with the app started on [graph] instead of the tablet's own bag. */
    private fun startedOn(graph: AppGraph, use: (ActivityScenario<MainActivity>) -> Unit) {
        val field = AppGraph::class.java.getDeclaredField("instance").apply { isAccessible = true }
        val own = field.get(null); val piece = ToolArt.piece; val letters = ToolArt.letters; val kit = DecorArt.kit
        try {
            field.set(null, graph)
            ActivityScenario.launch(MainActivity::class.java).use(use)
        } finally { field.set(null, own); ToolArt.piece = piece; ToolArt.letters = letters; DecorArt.kit = kit }
        graph.onSaveThread { graph.saves.flush() }
    }

    private fun closed(g: AppGraph) { g.onSaveThread { g.saves.flush() }; g.saveHandler.looper.quitSafely(); g.reader.db.close(); g.writer.db.close() }

    /** Every page of every open book in [graph], drawn the way it is shown and shared, by name, into [dir]. */
    private fun pagesOf(graph: AppGraph, dir: File): List<String> {
        dir.deleteRecursively(); dir.mkdirs()
        val names = ArrayList<String>()
        fun keep(name: String, sheets: List<app.gumpaper.app.export.Sheet>) = sheets.forEachIndexed { i, sheet ->
            val n = "$name-${i + 1}.png"; names += n
            // An endless canvas is large, so it is drawn a little coarser.
            val bmp = Exporter.picture(graph.meshes, sheet, if (sheet.widthMm > 250) 4.0 else 6.0)
            FileOutputStream(File(dir, n)).use { bmp.compress(Bitmap.CompressFormat.PNG, 100, it) }
            bmp.recycle()
        }
        startedOn(graph) { s ->
            waitFor("the study screen") { on(s) { a -> a.study?.page?.let { it.pxPerMm > 0f && it.tiles.busy == 0 } == true } }
            on(s) { a -> a.study!!.openMargin() }
            waitFor("the margin") { on(s) { a -> !a.study!!.marginCollapsed && a.study!!.margin.sections.isNotEmpty() } }
            Thread.sleep(1_000)
            keep("bible", on(s) { a -> BibleSheets.chapters(a.study!!.page, a.study!!.margin, 1..2, withNotes = true) })
            val bag = graph.reader.bags().single().id
            NotebookShelf.notebooks(graph.reader, bag).forEachIndexed { i, book ->
                on(s) { a -> a.study!!.openNotebook(book) }
                waitFor("notebook ${i + 1}") { on(s) { a -> a.study!!.notebook?.view?.let { it.pxPerMm > 0f && it.tiles.busy == 0 } == true } }
                Thread.sleep(500)
                keep("notebook-${i + 1}", on(s) { a -> a.study!!.notebook!!.let { m -> if (m.binding.paged) NotebookSheets.pages(m, 1..m.stored.size) else NotebookSheets.canvas(m) } })
            }
            on(s) { a -> a.study!!.bag.openWorkshop() }
            Thread.sleep(1_000)
            // To look at, not compared: the emulator draws the bag through its own graphics.
            inst.uiAutomation.takeScreenshot()?.let { b -> FileOutputStream(File(dir, "bag.png")).use { b.compress(Bitmap.CompressFormat.PNG, 90, it) } }
            on(s) { a -> a.study!!.bag.closeWorkshop() }
        }
        assertTrue("only $names", names.size >= 5)
        return names
    }

    private fun samePages(before: File, after: File, names: List<String>) {
        for (n in names) {
            val a = BitmapFactory.decodeFile(File(before, n).path); val b = BitmapFactory.decodeFile(File(after, n).path)
            assertTrue("$n is another size", a.width == b.width && a.height == b.height)
            val x = IntArray(a.width); val y = IntArray(a.width); var other = 0
            for (row in 0 until a.height) { a.getPixels(x, 0, a.width, 0, row, a.width, 1); b.getPixels(y, 0, a.width, 0, row, a.width, 1); if (!x.contentEquals(y)) for (i in x.indices) if (x[i] != y[i]) other++ }
            a.recycle(); b.recycle()
            assertEquals("$n: dots that differ", 0, other)
        }
    }

    /** Every row of every table but Android's own, by table. */
    private fun rows(s: Store): Map<String, List<String>> = s.db.query("SELECT name FROM sqlite_master WHERE type = 'table' AND name NOT LIKE 'android%' ORDER BY name") { it.string(0) }
        .associateWith { t -> s.db.query("SELECT ${s.db.query("SELECT name FROM pragma_table_info('$t')") { "quote(\"${it.string(0)}\")" }.joinToString(" || '|' || ")} FROM \"$t\"") { it.string(0) }.sorted() }

    /** What is in the database apart from where the owner last was, which opening a book changes. */
    private fun work(s: Store): String = rows(s).filterKeys { it != "meta" }.entries.joinToString("\n") { (t, r) -> "$t ${r.size} ${r.hashCode()}" }

    private fun files(graph: AppGraph) = graph.reader.bags().flatMap { b -> graph.reader.pictures(b.id).map { graph.pictures.file(b.id, it.hash) } }

    private fun shots(name: String) = File(inst.targetContext.getExternalFilesDir(null), "screenshots/$name")

    @Test fun aFullBagIsTheSameAfterARestoreOnACleanInstall() {
        assumeTrue(part == null)
        val desk = Elsewhere(tablet, "whole-desk"); val sofa = Elsewhere(tablet, "whole-sofa")
        val zip = File(tablet.cacheDir, "whole-bag.zip").apply { delete() }
        try {
            fill(desk)
            val here = AppGraph(desk)
            val names = pagesOf(here, shots("whole-bag-before"))
            fun Backups.rest() = waitFor("the backup thread to rest") { doing == Backups.Doing.NOTHING }
            assertTrue(here.backups.save(Uri.fromFile(zip))); here.backups.rest()
            assertNull(here.backups.problem)

            val clean = AppGraph(sofa)
            assertTrue("a clean install", clean.reader.bags().isEmpty())
            var found: Manifest? = null; var failed: Problem? = null; var ready = false
            clean.backups.read(Uri.fromFile(zip)) { m, p -> found = m; failed = p }
            waitFor("the backup to be read") { found != null || failed != null }
            assertNull(failed); assertEquals(emptyList<String>(), found!!.missing); clean.backups.rest()
            clean.backups.restore({ failed = it }) { ready = true }
            waitFor("the restore") { ready || failed != null }
            assertNull(failed); closed(clean)

            val there = AppGraph(sofa)
            assertEquals(DataSwap.Outcome.Restored, there.restored)
            val a = rows(here.reader); val b = rows(there.reader)
            for (t in a.keys + b.keys) assertEquals(t, a[t], b[t])
            assertEquals(WholeBag.read(here.reader), WholeBag.read(there.reader))
            val pictures = files(here)
            assertTrue(pictures.isNotEmpty())
            for ((x, y) in pictures.zip(files(there))) assertArrayEquals(x.readBytes(), y.readBytes())
            assertEquals(AppChoices.read(desk), AppChoices.read(sofa)); assertTrue(Ui.leftHanded(sofa))
            assertEquals(names, pagesOf(there, shots("whole-bag-after")))
            samePages(shots("whole-bag-before"), shots("whole-bag-after"), names)
            // Undo still goes back over what was done before the backup.
            assertTrue(there.reader.db.query("SELECT COUNT(*) FROM history") { it.long(0) }.single() > 50)
            closed(here); closed(there)
        } finally { desk.gone(); sofa.gone(); zip.delete() }
    }

    // Two halves with a newer build installed in between: tools/install-over.sh runs them.

    private val kept get() = File(inst.targetContext.getExternalFilesDir(null), "whole-bag")

    /** `-e wholeBag make`: on a clean install, puts the full bag in the app itself and keeps what it looks like. */
    @Test fun beforeTheUpdate() {
        assumeTrue(part == "make")
        assertTrue("this fills the app's own data, so it needs a clean install", !File(tablet.filesDir, "gumpaper.db").exists())
        kept.deleteRecursively(); kept.mkdirs()
        fill(tablet)
        val graph = AppGraph.get(tablet)
        val names = pagesOf(graph, File(kept, "before"))
        File(kept, "names.txt").writeText(names.joinToString("\n"))
        File(kept, "work.txt").writeText(work(graph.reader)); File(kept, "build.txt").writeText("${tablet.packageManager.getPackageInfo(tablet.packageName, 0).longVersionCode}")
        File(kept, "read.txt").writeText(readable(graph.reader)); File(kept, "choices.txt").writeText(AppChoices.read(tablet))
    }

    /** `-e wholeBag check`: a newer build is installed and finds everything as it was. */
    @Test fun afterTheUpdate() {
        assumeTrue(part == "check")
        val was = File(kept, "build.txt").readText().toLong()
        assertTrue("the same build is installed", tablet.packageManager.getPackageInfo(tablet.packageName, 0).longVersionCode > was)
        val graph = AppGraph.get(tablet)
        assertEquals(File(kept, "read.txt").readText(), readable(graph.reader))
        assertEquals(File(kept, "work.txt").readText(), work(graph.reader))
        assertEquals(File(kept, "choices.txt").readText(), AppChoices.read(tablet))
        assertTrue(files(graph).isNotEmpty() && files(graph).all { it.isFile })
        val names = File(kept, "names.txt").readLines()
        assertEquals(names, pagesOf(graph, File(kept, "after")))
        samePages(File(kept, "before"), File(kept, "after"), names)
    }

    private fun readable(s: Store) = WholeBag.read(s).lines().filter { !it.startsWith("places ") }.joinToString("\n")
}
