package app.gumpaper.app

// Spec: PERF-13, IMPORT-03, IMPORT-04, IMPORT-05, SCRAP-01

import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.LinearGradient
import android.graphics.Paint
import android.graphics.Rect
import android.graphics.Shader
import android.os.Debug
import android.os.SystemClock
import android.util.Log
import android.view.View
import android.view.ViewGroup
import android.widget.TextView
import androidx.test.core.app.ActivityScenario
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import app.gumpaper.app.ui.sizeInWords
import app.gumpaper.app.create.BibleSetup
import app.gumpaper.app.graph.AppGraph
import app.gumpaper.app.graph.BagStorage
import app.gumpaper.core.Id
import app.gumpaper.core.MmSize
import app.gumpaper.core.model.CutEdge
import app.gumpaper.core.model.FrameStyle
import app.gumpaper.core.model.ObjectLook
import app.gumpaper.core.model.Placed
import app.gumpaper.core.model.PlacedObject
import app.gumpaper.core.model.Surface
import app.gumpaper.core.model.SurfaceKind
import app.gumpaper.store.NotebookShelf
import app.gumpaper.text.layout.NotebookBinding
import java.io.ByteArrayOutputStream
import java.io.File
import java.io.FileOutputStream
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith

/**
 * A scrapbook as full as WU-26 asks for: 1,000 photos laid down, from 400 pictures of 12
 * megapixels. Each is stored once, scrolling never waits for a photo, every cache together stays
 * in its byte budget, the bag says what they take, and the cleanup frees only what nothing uses.
 */
@RunWith(AndroidJUnit4::class)
class PhotoHeavyTest {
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

    private fun find(root: View, start: String): TextView? {
        if (root is TextView && root.text.startsWith(start)) return root
        if (root is ViewGroup) for (i in 0 until root.childCount) find(root.getChildAt(i), start)?.let { return it }
        return null
    }

    /** A made-up 12 MP landscape as a JPEG file's bytes, in the colours of [i]. */
    private fun photo(i: Int): ByteArray {
        val w = 4000; val h = 3000
        val b = Bitmap.createBitmap(w, h, Bitmap.Config.ARGB_8888); val c = Canvas(b); val p = Paint(Paint.ANTI_ALIAS_FLAG)
        val hue = i * 45f
        p.shader = LinearGradient(0f, 0f, 0f, h * 0.7f, Color.HSVToColor(floatArrayOf(hue % 360, 0.4f, 0.9f)), Color.HSVToColor(floatArrayOf((hue + 60) % 360, 0.2f, 1f)), Shader.TileMode.CLAMP)
        c.drawRect(0f, 0f, w.toFloat(), h.toFloat(), p); p.shader = null
        for (n in 0 until 14) { p.color = Color.HSVToColor(200, floatArrayOf((hue + 90 + n * 7) % 360, 0.45f, 0.75f - n * 0.03f)); c.drawOval(w * (n * 0.13f - 0.5f), h * (0.45f + n * 0.03f), w * (n * 0.13f + 0.4f), h * 1.5f, p) }
        return ByteArrayOutputStream().also { b.compress(Bitmap.CompressFormat.JPEG, 80, it); b.recycle() }.toByteArray()
    }

    @Test fun aThousandPhotosScroll() {
        val graph = AppGraph.get(inst.targetContext)
        if (BibleSetup.firstBible(graph) == null) graph.onSaveThread { BibleSetup.importAndBind(graph, SamplePackage.files) { _, _ -> } }
        graph.onSaveThread { s -> s.db.exec("DELETE FROM meta WHERE key LIKE 'study.notebook.%'") }
        val bag = BibleSetup.firstBible(graph)!!.bag
        val before = BagStorage(graph, bag) { emptySet() }.read()
        val t0 = SystemClock.uptimeMillis()
        // Eight drawings, fifty files of each: bytes after a JPEG's end make another file of the
        // same picture, so 400 different 12 MP files exist without encoding 400 times.
        val kinds = (0 until 8).map(::photo)
        val pictures = (0 until 400).map { i -> graph.pictures.import(bag, kinds[i % 8] + byteArrayOf((i shr 8).toByte(), i.toByte()), 1L + i) }
        assertEquals(400, pictures.map { it.hash }.toSet().size)
        assertEquals("the same file again is the same picture", pictures[7].hash, graph.pictures.import(bag, kinds[7] + byteArrayOf(0, 7), 5).hash)
        val book = graph.onSaveThread { store ->
            val now = System.currentTimeMillis()
            val d = NotebookShelf.newDraft(store, bag, NotebookBinding(), now, Id::new)
            NotebookShelf.bind(store, d.id, now, Id::new)
            store.db.transaction {
                pictures.forEach(store::insertPicture)
                val size = MmSize(NotebookBinding().widthMm!!, NotebookBinding().heightMm!!)
                val first = store.surfaces(d.id).filter { it.kind == SurfaceKind.PAGE }.maxOfOrNull { it.orderKey } ?: "a"
                // Eight to a page, turned a little and overlapping, some framed or torn.
                for (n in 0 until 125) {
                    val page = Surface(Id.new(), d.id, SurfaceKind.PAGE, orderKey = first + "z" + "%04d".format(n), size = size, createdAt = now, modifiedAt = now)
                    store.insertSurface(page)
                    for (j in 0 until 8) {
                        val i = n * 8 + j
                        val look = ObjectLook(picture = pictures[i % 400].hash).let { when (i % 5) { 1 -> it.copy(frame = FrameStyle.POLAROID, frameMm = 3.0); 3 -> it.copy(edge = CutEdge.TORN, seed = i); else -> it } }
                        val o = PlacedObject(Surface(Id.new(), d.id, SurfaceKind.PHOTO, parent = page.id, orderKey = Placed.stackKeyOf(now + i), size = MmSize(64.0, 48.0), createdAt = now + i, modifiedAt = now),
                            look, 8.0 + (j % 2) * (size.width / 2 - 4), 8.0 + (j / 2) * (size.height - 60) / 3.4, rotDeg = (i * 37 % 17 - 8).toFloat())
                        store.insertObject(o.looking(look))
                    }
                }
            }
            d
        }
        Log.i("GumPaperTest", "PERF-13 made 400 photos, 1000 laid down, ms=${SystemClock.uptimeMillis() - t0}")
        try {
            val use = BagStorage(graph, bag) { emptySet() }.read()
            assertEquals("each stored once", before.pictures + 400, use.pictures)
            assertEquals("all of them in use", before.unused, use.unused)
            Log.i("GumPaperTest", "IMPORT-04 bag ${sizeInWords(use.totalBytes)}, pictures ${sizeInWords(use.pictureBytes)}")
            ActivityScenario.launch(MainActivity::class.java).use { s ->
                waitFor("study screen") { on(s) { it.study != null && it.study!!.width > 0 } }
                on(s) { a -> a.study!!.openNotebook(book) }
                waitFor("notebook tiles") { on(s) { a -> a.study!!.notebook?.view?.let { it.tiles.busy == 0 && it.pxPerMm > 0f } == true } }
                fun view() = on(s) { a -> a.study!!.notebook!!.view }
                fun counts() = on(s) { a -> a.study!!.notebook!!.view.stats.let { Triple(it.frames, it.blurryFrames, it.blankFrames) } }
                val v = view(); val step = v.height / 60f
                on(s) { _ -> v.panBy(0f, -v.height * 2f) }
                waitFor("photos drawn") { on(s) { _ -> v.tiles.busy == 0 } }
                Thread.sleep(400); quickShot("90-photo-pages")
                val (f0, u0, b0) = counts()
                for (i in 0 until 300) {
                    on(s) { _ -> v.panBy(0f, -step) }
                    if (i == 150) quickShot("91-photo-scroll")
                    Thread.sleep(16)
                }
                val (f1, u1, b1) = counts()
                Log.i("GumPaperTest", "PERF-13 steady: frames=${f1 - f0} blurry=${u1 - u0} blank=${b1 - b0}")
                // Three hard flings, one straight after the other, from where the reader had paused.
                waitFor("stand-ins", 40_000) { on(s) { _ -> v.tiles.aheadReady } }
                val (fp, up, bp) = counts()
                repeat(3) { on(s) { _ -> v.fling(0f, -9_000f) }; Thread.sleep(1500) }
                val (f2, u2, b2) = counts()
                val pss = Debug.MemoryInfo().also { Debug.getMemoryInfo(it) }.totalPss / 1024
                Log.i("GumPaperTest", "PERF-13 flings: frames=${f2 - fp} blurry=${u2 - up} blank=${b2 - bp}; caches ${graph.budget.usedBytes / 1048576} + ${graph.standIns.usedBytes / 1048576} MB; pss $pss MB; tiles: " + on(s) { _ -> v.tiles.timing.summary().replace('\n', ';') })
                waitFor("the landing page is drawn", 20_000) { on(s) { _ -> v.tiles.busy == 0 } }
                quickShot("92-photo-landing")
                assertTrue("caches ${graph.budget.usedBytes} within ${graph.budget.maxBytes}", graph.budget.usedBytes <= graph.budget.maxBytes)
                // The emulator draws and uploads in software, so a little bare paper is allowed; the tablet gives the real figure.
                assertTrue("steady scroll showed bare paper in ${b1 - b0} of ${f1 - f0} frames", (b1 - b0) * 5 <= (f1 - f0))
                assertTrue("flings showed bare paper in ${b2 - bp} of ${f2 - fp} frames", (b2 - bp) * 20 <= (f2 - fp))
                assertTrue("stand-ins ${graph.standIns.usedBytes} within ${graph.standIns.maxBytes}", graph.standIns.usedBytes <= graph.standIns.maxBytes)
                on(s) { a -> a.study!!.back() }
            }
        } finally {
            graph.onSaveThread { st -> graph.saves.flush(); st.setMeta("study.notebook.${BibleSetup.firstBible(graph)!!.id}", ""); st.disposeBook(book.id) }
        }
        // IMPORT-05: with the notebook gone for good nothing uses them, and only they go.
        val storage = BagStorage(graph, bag) { emptySet() }
        assertEquals(before.unused + 400, storage.read().unused)
        assertTrue(graph.pictures.file(bag, pictures[0].hash).exists())
        ActivityScenario.launch(MainActivity::class.java).use { s ->
            waitFor("study screen again") { on(s) { it.study != null && it.study!!.width > 0 } }
            on(s) { a -> a.study!!.bag.openBag(); a.study!!.bag.openBagSettings() }
            fun shows(start: String) = on(s) { a -> find(a.study!!.bag.bagSettings!!.contentView, start) != null }
            fun press(start: String) = on(s) { a -> find(a.study!!.bag.bagSettings!!.contentView, start)!!.let { it.requestRectangleOnScreen(Rect(0, 0, it.width, it.height), true); it.performClick() } }
            waitFor("the storage it takes") { shows("Free up") }
            on(s) { a -> find(a.study!!.bag.bagSettings!!.contentView, "Free up")!!.let { it.requestRectangleOnScreen(Rect(0, 0, it.width, it.height), true) } }
            Thread.sleep(700); quickShot("93-storage")
            press("Free up"); Thread.sleep(400); quickShot("94-storage-confirm")
            assertEquals("nothing goes before the yes", before.unused + 400, storage.read().unused)
            press("Delete them")
            waitFor("freed") { shows("Freed ${before.unused + 400} pictures") }
            on(s) { a -> a.study!!.bag.bagSettings!!.dismiss(); a.study!!.bag.closeBag() }
        }
        assertEquals(0, storage.read().unused); assertTrue(!graph.pictures.file(bag, pictures[0].hash).exists())
    }
}
