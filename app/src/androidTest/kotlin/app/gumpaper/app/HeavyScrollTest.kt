package app.gumpaper.app

// Spec: PERF-03, PERF-04, PERF-11

import android.graphics.Bitmap
import android.os.SystemClock
import android.util.Log
import androidx.test.core.app.ActivityScenario
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import app.gumpaper.core.Id
import app.gumpaper.core.model.Book
import app.gumpaper.store.BibleShelf
import app.gumpaper.store.HeavyDataset
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import java.io.File
import java.io.FileOutputStream

/**
 * Owner 2026-12-20: scrolling the heavy-data Bible showed bare paper, then tiles and writing
 * popped in. Scrolls a heavily marked copy steadily and with a fling, and checks that frames
 * show a blurry stand-in at worst, almost never bare paper. Mid-scroll screenshots go to CI's
 * screenshots for a visual check.
 */
@RunWith(AndroidJUnit4::class)
class HeavyScrollTest {
    private val inst = InstrumentationRegistry.getInstrumentation()

    private fun <T> on(s: ActivityScenario<MainActivity>, f: (MainActivity) -> T): T {
        var r: T? = null
        s.onActivity { r = f(it) }
        return r!!
    }

    private fun waitFor(what: String, timeoutMs: Long = 60_000, cond: () -> Boolean) {
        val end = SystemClock.uptimeMillis() + timeoutMs
        while (SystemClock.uptimeMillis() < end) { if (cond()) return; Thread.sleep(50) }
        throw AssertionError("timed out waiting for $what")
    }

    private fun quickShot(name: String) {
        val bmp: Bitmap = inst.uiAutomation.takeScreenshot() ?: return
        val dir = File(inst.targetContext.getExternalFilesDir(null), "screenshots").apply { mkdirs() }
        FileOutputStream(File(dir, "$name.png")).use { bmp.compress(Bitmap.CompressFormat.PNG, 90, it) }
    }

    private fun shell(cmd: String): String =
        android.os.ParcelFileDescriptor.AutoCloseInputStream(inst.uiAutomation.executeShellCommand(cmd)).use { it.readBytes().toString(Charsets.UTF_8) }

    @Test fun heavyBibleScrollsWithoutBarePaper() {
        val graph = AppGraph.get(inst.targetContext)
        if (BibleSetup.firstBible(graph) == null) graph.onSaveThread { BibleSetup.importAndBind(graph, SamplePackage.files) { _, _ -> } }
        val like = BibleSetup.firstBible(graph)!!
        val started = SystemClock.uptimeMillis()
        val heavy: Book = graph.onSaveThread { store ->
            graph.saves.flush()
            val now = System.currentTimeMillis()
            val draft = BibleShelf.newDraft(store, like.bag, like.textSource!!, BibleShelf.binding(store, like.id) ?: app.gumpaper.text.layout.BibleBinding(), now, Id::new)
            val book = BibleShelf.bindDraft(store, draft.id, app.gumpaper.ink.text.PaintMeasurer(graph.fonts), now, Id::new)
            HeavyDataset.populate(store, book, HeavyDataset.Spec(markedVerseShare = 0.9, notes = 300, longNotes = 5), now = now)
            book
        }
        Log.i("GumPaperTest", "heavy copy ms=${SystemClock.uptimeMillis() - started}")
        ActivityScenario.launch(MainActivity::class.java).use { s ->
            waitFor("study screen") { on(s) { it.study != null } }
            on(s) { a -> a.study!!.onOpenBible?.invoke(heavy) }
            waitFor("heavy Bible open") { on(s) { a -> a.study?.bible?.id == heavy.id } }
            waitFor("tiles") { on(s) { a -> a.study!!.page.let { p -> p.tiles.busy == 0 && p.isFresh(p.visibleMm()) } } }

            fun counts() = on(s) { a -> a.study!!.page.stats.let { Triple(it.frames, it.blurryFrames, it.blankFrames) } }

            // Owner 2026-12-20: Psalm 119 with heavy ink still scrolled chunkily. Time the same
            // steady scroll there without and with the scroll-speed work (PerfFlags), each from
            // an empty tile cache, and log where frame and tile time goes.
            val psalms = on(s) { a -> a.study!!.bookIndex("PSA") }
            val variants = listOf("legacy", "tuned", "software-tiles", "no-fade", "level-1")
            for (tuned in variants) {
                app.gumpaper.ink.PerfFlags.tuned = tuned != "legacy"
                app.gumpaper.ink.PerfFlags.hardwareTiles = tuned != "software-tiles"
                app.gumpaper.ink.PerfFlags.fade = tuned != "no-fade"
                app.gumpaper.ink.PerfFlags.levelBias = if (tuned == "level-1") -1 else 0
                on(s) { a -> a.study!!.let { st -> if (psalms >= 0) st.jumpTo(psalms, 119) else st.page.jumpTo(0.0); st.page.tiles.clear(); st.page.painter.dropSnaps(); st.page.invalidate() } }
                waitFor("tiles ($tuned)") { on(s) { a -> a.study!!.page.let { p -> p.tiles.busy == 0 && p.isFresh(p.visibleMm()) } } }
                shell("dumpsys gfxinfo ${inst.targetContext.packageName} reset")
                val layouts0 = on(s) { a -> a.study!!.layoutPasses }
                val (g0, gu0, gb0) = counts()
                val step = on(s) { a -> a.study!!.page.height / 60f }
                for (i in 0 until 240) { on(s) { a -> a.study!!.page.panBy(0f, -step) }; Thread.sleep(16) }
                Thread.sleep(300)
                val (g1, gu1, gb1) = counts()
                val gfx = shell("dumpsys gfxinfo ${inst.targetContext.packageName}").lines().map { it.trim() }
                    .filter { l -> listOf("Total frames", "Janky frames", "50th", "90th", "95th", "99th", "Number Slow", "Number Frame deadline", "Number High input").any { l.startsWith(it) } }
                    .take(12).joinToString("; ")
                Log.i("GumPaperTest", "PERF tuned=$tuned level=${on(s) { a -> app.gumpaper.core.tiles.TileGrid.levelFor(a.study!!.page.pxPerMm.toDouble()) }} psalms=${psalms >= 0}: frames=${g1 - g0} blurry=${gu1 - gu0} blank=${gb1 - gb0} layouts=${on(s) { a -> a.study!!.layoutPasses } - layouts0}; " +
                    on(s) { a -> a.study!!.page.let { p -> p.stats.summary(p.tiles.busy, graph.budget.usedBytes / 1048576.0, 0, p.pxPerMm).replace('\n', ';') + "; " + p.tiles.timing.summary() } } + "; gfx: " + gfx)
            }
            app.gumpaper.ink.PerfFlags.tuned = true; app.gumpaper.ink.PerfFlags.hardwareTiles = true
            app.gumpaper.ink.PerfFlags.fade = true; app.gumpaper.ink.PerfFlags.levelBias = 0
            on(s) { a -> a.study!!.page.jumpTo(0.0) }
            waitFor("tiles") { on(s) { a -> a.study!!.page.let { p -> p.tiles.busy == 0 && p.isFresh(p.visibleMm()) } } }

            // A steady scroll, about a screen a second, as when reading on.
            val (f0, u0, b0) = counts()
            val stepPx = on(s) { a -> a.study!!.page.height / 60f }
            for (i in 0 until 180) {
                on(s) { a -> a.study!!.page.panBy(0f, -stepPx) }
                if (i == 90) quickShot("20-heavy-scroll-mid")
                Thread.sleep(16)
            }
            val (f1, u1, b1) = counts()
            Log.i("GumPaperTest", "heavy steady scroll: frames=${f1 - f0} blurry=${u1 - u0} blank=${b1 - b0}")

            // A hard fling down the page.
            on(s) { a -> a.study!!.page.fling(0f, -12_000f) }
            Thread.sleep(250); quickShot("21-heavy-fling")
            Thread.sleep(1500)
            val (f2, u2, b2) = counts()
            Log.i("GumPaperTest", "heavy fling: frames=${f2 - f1} blurry=${u2 - u1} blank=${b2 - b1}; " +
                on(s) { a -> a.study!!.page.let { p -> p.stats.summary(p.tiles.busy, graph.budget.usedBytes / 1048576.0, 0, p.pxPerMm).replace('\n', ';') } })

            // The emulator renders tiles in software, far slower than the tablet: allow a little
            // bare paper, but most frames must show the page (sharp or blurry).
            assertTrue("steady scroll showed bare paper in ${b1 - b0} of ${f1 - f0} frames", (b1 - b0) * 10 <= (f1 - f0))
            // Leave the app as other tests expect it: the sample Bible open, the heavy copy gone.
            on(s) { a -> a.study!!.onOpenBible?.invoke(like) }
            waitFor("sample Bible open") { on(s) { a -> a.study?.bible?.id == like.id } }
            // Disposed, not just trashed: other tests count the Bibles in the wastebasket.
            graph.onSaveThread { st -> BibleShelf.trash(st, heavy, null, System.currentTimeMillis()); BibleShelf.dispose(st, BibleShelf.trashed(st, heavy.bag).first { b -> b.id == heavy.id }) }
            assertTrue("fling showed bare paper in ${b2 - b1} of ${f2 - f1} frames", (b2 - b1) * 4 <= (f2 - f1).coerceAtLeast(1))
        }
    }
}
