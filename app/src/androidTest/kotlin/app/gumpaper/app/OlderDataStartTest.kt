package app.gumpaper.app

// Spec: ENG-05

import android.content.Context
import android.content.ContextWrapper
import android.os.SystemClock
import androidx.test.core.app.ActivityScenario
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import app.gumpaper.app.graph.AppGraph
import app.gumpaper.store.NotebookShelf
import app.gumpaper.store.Schema
import java.io.File
import java.security.MessageDigest
import java.util.zip.GZIPInputStream
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith

/**
 * Starts the app on data saved by earlier builds, as after an update: the tablet's own SQLite
 * upgrades it, and the Bible, bag and notebook in it are drawn. OlderDataTest in the store module
 * tries every kept database without a device; this one needs only those that differ most.
 */
@RunWith(AndroidJUnit4::class)
class OlderDataStartTest {
    private val inst = InstrumentationRegistry.getInstrumentation()

    private fun <T> on(s: ActivityScenario<MainActivity>, f: (MainActivity) -> T): T {
        var r: T? = null
        s.onActivity { r = f(it) }
        @Suppress("UNCHECKED_CAST") return r as T
    }

    private fun waitFor(what: String, timeoutMs: Long = 30_000, cond: () -> Boolean) {
        val end = SystemClock.uptimeMillis() + timeoutMs
        while (SystemClock.uptimeMillis() < end) { if (cond()) return; Thread.sleep(30) }
        throw AssertionError("timed out waiting for $what")
    }

    /** The app's files in a folder of their own, so the other tests' data stays as it is. */
    private class Elsewhere(base: Context, private val dir: File) : ContextWrapper(base) {
        override fun getApplicationContext(): Context = this
        override fun getFilesDir() = dir
        override fun getCacheDir() = File(dir, "cache").apply { mkdirs() }
    }

    /** Runs [use] with the app on the kept database [name]. */
    private fun startedOn(name: String, use: (ActivityScenario<MainActivity>, AppGraph) -> Unit) {
        val app = inst.targetContext.applicationContext
        val dir = File(app.cacheDir, "older").apply { deleteRecursively(); mkdirs() }
        val assets = inst.context.assets
        // The packager may unpack a .gz asset and drop the ending.
        val db = assets.list("older")!!.single { it.removeSuffix(".gz") == "$name.db" }
        assets.open("older/$db").use { raw -> (if (db.endsWith(".gz")) GZIPInputStream(raw) else raw).use { i -> File(dir, "gumpaper.db").outputStream().use(i::copyTo) } }

        val field = AppGraph::class.java.getDeclaredField("instance").apply { isAccessible = true }
        val own = field.get(null)
        val graph = AppGraph(Elsewhere(app, dir))
        try {
            val picture = assets.open("older/picture.png").use { it.readBytes() }
            val hash = MessageDigest.getInstance("SHA-256").digest(picture).joinToString("") { "%02x".format(it) }
            graph.pictures.file(graph.reader.bags().single().id, hash).apply { parentFile!!.mkdirs(); writeBytes(picture) }
            field.set(null, graph)
            ActivityScenario.launch(MainActivity::class.java).use { use(it, graph) }
        } finally {
            field.set(null, own)
            graph.onSaveThread { graph.saves.flush() }
            graph.saveHandler.looper.quitSafely()
            graph.reader.db.close(); graph.writer.db.close()
            dir.deleteRecursively()
        }
    }

    private fun opens(name: String) = startedOn(name) { s, graph ->
        assertEquals(Schema.migrator.latest, graph.reader.db.userVersion)
        waitFor("the Bible drawn") { on(s) { a -> a.study?.page?.let { it.pxPerMm > 0f && it.tiles.busy == 0 && it.isFresh(it.visibleMm()) } == true } }
        on(s) { a -> a.study!!.bag.openWorkshop() }
        inst.waitForIdleSync()
        on(s) { a -> a.study!!.bag.closeWorkshop() }
        val bag = graph.reader.bags().single().id
        for (book in NotebookShelf.notebooks(graph.reader, bag)) {
            on(s) { a -> a.study!!.openNotebook(book) }
            waitFor("the notebook drawn") { on(s) { a -> a.study!!.notebook?.view?.let { it.pxPerMm > 0f && it.tiles.busy == 0 } == true } }
            // An endless notebook is one page; the others have a blank one waiting after the last.
            val (paged, pages) = on(s) { a -> a.study!!.notebook!!.let { it.binding.paged to it.view.pages.size } }
            assertTrue("$pages pages, paged: $paged", if (paged) pages >= 2 else pages == 1)
        }
    }

    /** The first builds with a Bible: no bag, no notebooks. */
    @Test fun opensTheOldestData() = opens("v03-layout1-edit1-stroke1-typed0-label0-decor0")

    /** The last data before printed pages changed format: every build from 22 December refused it at first. */
    @Test fun opensDataFromBeforeLayoutFormat2() = opens("v14-layout1-edit5-stroke1-typed1-label2-decor0")

    /** What 1.0 itself saves: the first data that no update may lose. */
    @Test fun opensWhatVersionOneSaved() = opens("v21-layout2-edit8-stroke1-typed2-label1-decor2")
}
