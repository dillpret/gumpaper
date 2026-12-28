package app.gumpaper.app

// Spec: TOOL-06, TOOL-07, TAG-01, TAG-03, TAG-04, TAG-05, TAG-06, TAG-07, TAG-08, TAG-11, TAG-12, TAG-13, TAG-14, SAFE-13, SAFE-14, NAV-08, NAV-11, AC-12, AC-13, AC-14, AC-15, AC-16, AC-20, AC-27, PERF-13

import android.app.AlertDialog
import android.graphics.Bitmap
import android.os.Debug
import android.os.SystemClock
import android.util.Log
import android.view.InputDevice
import android.view.MotionEvent
import android.view.View
import androidx.test.core.app.ActivityScenario
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import app.gumpaper.app.create.BibleSetup
import app.gumpaper.app.graph.AppGraph
import app.gumpaper.core.Id
import app.gumpaper.core.MmSize
import app.gumpaper.core.model.Book
import app.gumpaper.core.model.ToolType
import app.gumpaper.core.nav.BackPriority
import app.gumpaper.store.HeavyDataset
import app.gumpaper.store.KeepsakeUses
import app.gumpaper.store.NotebookShelf
import app.gumpaper.text.layout.NotebookBinding
import java.io.File
import java.io.FileOutputStream
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith

/**
 * A Keepsake from the bench to its collection (WU-28): made for good, written with in a Bible, a
 * note and a notebook, its clippings opened and gone back from, and thrown away; then a
 * collection of 2,000 uses under a full fling.
 */
@RunWith(AndroidJUnit4::class)
class KeepsakeCollectionTest {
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

    private fun shot(name: String, settleMs: Long = 600) {
        inst.waitForIdleSync(); Thread.sleep(settleMs)
        val bmp: Bitmap = inst.uiAutomation.takeScreenshot() ?: return
        val dir = File(inst.targetContext.getExternalFilesDir(null), "screenshots").apply { mkdirs() }
        FileOutputStream(File(dir, "$name.png")).use { bmp.compress(Bitmap.CompressFormat.PNG, 90, it) }
    }

    private fun touch(v: View, tool: Int, pts: List<Pair<Float, Float>>) {
        val props = arrayOf(MotionEvent.PointerProperties().apply { id = 0; toolType = tool })
        val t0 = SystemClock.uptimeMillis()
        pts.forEachIndexed { i, (x, y) ->
            val c = MotionEvent.PointerCoords().apply { this.x = x; this.y = y; pressure = 0.6f; size = 0.01f }
            val action = when (i) { 0 -> MotionEvent.ACTION_DOWN; pts.lastIndex -> MotionEvent.ACTION_UP; else -> MotionEvent.ACTION_MOVE }
            v.dispatchTouchEvent(MotionEvent.obtain(t0, t0 + i * 8L, action, 1, props, arrayOf(c), 0, 0, 1f, 1f, 0, 0,
                if (tool == MotionEvent.TOOL_TYPE_STYLUS) InputDevice.SOURCE_STYLUS else InputDevice.SOURCE_TOUCHSCREEN, 0))
        }
    }

    /** A pen stroke [w] pixels long over the page or notebook from ([x], [y]). */
    private fun draw(s: ActivityScenario<MainActivity>, x: Float, y: Float, w: Float = 200f) {
        on(s) { a -> touch(a.study!!.ipv, MotionEvent.TOOL_TYPE_STYLUS, (0..20).map { x + w * it / 20 to y }) }
        inst.waitForIdleSync(); Thread.sleep(300)
    }

    private fun tap(v: View, x: Float, y: Float) = touch(v, MotionEvent.TOOL_TYPE_FINGER, listOf(x to y, x to y))

    private fun notebook(graph: AppGraph, bag: Id): Book = graph.onSaveThread { store ->
        val now = System.currentTimeMillis()
        NotebookShelf.newDraft(store, bag, NotebookBinding(), now, Id::new).also { NotebookShelf.bind(store, it.id, now, Id::new) }
    }

    private fun start(): Pair<AppGraph, Book> {
        val graph = AppGraph.get(inst.targetContext)
        if (BibleSetup.firstBible(graph) == null) graph.onSaveThread { BibleSetup.importAndBind(graph, SamplePackage.files) { _, _ -> } }
        graph.onSaveThread { s -> s.db.exec("DELETE FROM meta WHERE key LIKE 'study.notebook.%'") }
        return graph to BibleSetup.firstBible(graph)!!
    }

    /** Waits for the open collection to be read and everything on screen in it drawn. */
    private fun settled(s: ActivityScenario<MainActivity>) {
        waitFor("the clippings read") { on(s) { it.study!!.collections.collection?.loaded == true } }
        waitFor("the clippings drawn") { on(s) { it.study!!.collections.collection!!.grid.settled } }
    }

    @Test fun aKeepsakeCollectsItsUses() {
        val (graph, bible) = start()
        val book = notebook(graph, bible.bag)
        try {
            ActivityScenario.launch(MainActivity::class.java).use { s ->
                waitFor("study screen") { on(s) { it.study != null && it.study!!.width > 0 && it.study!!.page.pxPerMm > 0f } }
                // A spare highlighter, so the bag's own stays as it was for the other tests.
                val tool = on(s) { a -> a.study!!.bag.openWorkshop().let { w ->
                    w.workshop.duplicate(w.workshop.contents.items.first { it.stationery.tool == ToolType.HIGHLIGHTER && it.stationery.keepsake == null }.stationery.id)!! } }
                on(s) { a -> a.study!!.bag.workshop!!.openBench(tool) }
                shot("100-keepsake-bench")
                // TOOL-06: it says that this is for good before anything happens.
                val ask = on(s) { a -> a.study!!.bag.workshop!!.confirmKeepsake(tool)!! }
                shot("101-keepsake-confirm")
                assertNull(on(s) { a -> a.study!!.bag.workshopContents().item(tool)!!.stationery.keepsake })
                on(s) { _ -> ask.getButton(AlertDialog.BUTTON_POSITIVE).performClick() }
                waitFor("the Keepsake") { on(s) { a -> a.study!!.bag.workshopContents().item(tool)!!.stationery.keepsake != null } }
                val keepsake = on(s) { a -> a.study!!.bag.workshopContents().item(tool)!!.stationery.keepsake!! }
                shot("102-keepsake-pocket", 1000)
                // TOOL-07: its copy is an ordinary tool.
                val copy = on(s) { a -> a.study!!.bag.workshop!!.workshop.duplicate(tool)!! }
                assertNull(on(s) { a -> a.study!!.bag.workshopContents().item(copy)!!.stationery.keepsake })
                on(s) { a -> a.study!!.bag.workshop!!.workshop.trash(copy); a.study!!.bag.closeWorkshop() }

                // Used on two pages of the Bible, and in a notebook.
                val x = on(s) { a -> a.study!!.jumpTo(0, 1); a.study!!.hand.pickFromBag(a.study!!.bag.workshopContents().item(tool)!!); a.study!!.page.width * 0.4f }
                assertEquals(keepsake, on(s) { a -> a.study!!.hand.pen!!.keepsake })
                Thread.sleep(500)
                val y = on(s) { a -> a.study!!.height * 0.45f }
                draw(s, x, y)
                on(s) { a -> a.study!!.jumpTo(1, 1) }; Thread.sleep(500); draw(s, x, y)
                on(s) { a -> a.study!!.openNotebook(book) }
                waitFor("notebook") { on(s) { a -> a.study!!.notebook!!.view.let { it.pxPerMm > 0f && it.width > 0 } } }
                Thread.sleep(500); draw(s, x, y)
                // TAG-06: the little pocket by the tool in hand opens the collection; the tool itself does not.
                shot("103-keepsake-in-hand")
                on(s) { a -> a.study!!.satchel.let { v -> val r = v.pocketRect()!!; tap(v, r.centerX(), r.centerY()) } }
                settled(s); shot("104-collection")
                val v = on(s) { a -> a.study!!.collections.collection!! }
                val names = on(s) { _ -> v.grid.results.map { v.grid.captionOf(it) } }
                assertEquals("Bible first, in reading order, then the notebook: $names", listOf(bible.id, bible.id, book.id), v.grid.results.map { it.book.id })
                assertTrue("the first says its verse: $names", Regex("Genesis 1:\\d.*").matches(names[0]!!))
                assertEquals("Page 1", names[2])
                on(s) { _ -> v.choose(bible.id, "PSA") }; settled(s)
                assertEquals(1, v.grid.results.size)
                shot("105-collection-filtered")

                // TAG-12, AC-27: a clipping leads to its place, and one Back returns to the collection as it was.
                on(s) { _ -> v.grid.cardAt(0).let { r -> tap(v.grid, r.centerX(), r.centerY()) } }
                assertNull(on(s) { a -> a.study!!.collections.collection }); assertNull(on(s) { a -> a.study!!.notebook })
                assertTrue(on(s) { a -> a.study!!.topRow.referenceText }.startsWith("Psalms"))
                shot("106-collection-opened", 300)
                assertEquals(BackPriority.Action.RETURN_FROM_LINK, on(s) { a -> a.study!!.back() })
                settled(s)
                assertEquals("PSA", on(s) { a -> a.study!!.collections.collection!!.place.scroll })
                assertEquals(BackPriority.Action.DISMISS_OVERLAY, on(s) { a -> a.study!!.back() })
                on(s) { a -> a.study!!.back() }
                assertEquals("then the notebook it was opened over", book.id, on(s) { a -> a.study!!.notebook?.book?.id })

                // TAG-13: undone, the use is gone from the collection; redone, it is back.
                fun places(): Int { on(s) { a -> a.study!!.collections.openCollection(keepsake) }; settled(s); return on(s) { a -> a.study!!.collections.collection!!.grid.results.size.also { _ -> a.study!!.collections.closeCollection() } } }
                on(s) { a -> a.study!!.undo() }; assertEquals(2, places())
                on(s) { a -> a.study!!.redo() }; assertEquals(3, places())

                // NAV-08, SAFE-13: deleted, its collection leaves the history and its marks stay.
                on(s) { a -> a.study!!.collections.openCollection(keepsake) }; settled(s)
                on(s) { a -> a.study!!.collections.collection!!.grid.let { g -> g.cardAt(0).let { r -> tap(g, r.centerX(), r.centerY()) } } }
                assertTrue(on(s) { a -> a.study!!.journey.nav.all().any { it.book.startsWith("$keepsake:") } })
                val ink = on(s) { a -> graph.onSaveThread { graph.saves.flush() }; graph.reader.keepsakeInk(keepsake).size }
                on(s) { a -> a.study!!.bag.openWorkshop().let { w -> w.workshop.trash(tool) }; a.study!!.bag.closeWorkshop() }
                waitFor("history without it") { on(s) { a -> a.study!!.journey.nav.all().none { it.book.startsWith("$keepsake:") } } }
                assertEquals(3, ink); assertEquals(3, on(s) { _ -> graph.onSaveThread { graph.saves.flush() }; graph.reader.keepsakeInk(keepsake).size })
                // SAFE-14: back together with its pocket.
                on(s) { a -> a.study!!.bag.openWorkshop().let { w -> w.workshop.restore(keepsake) }; a.study!!.bag.closeWorkshop() }
                assertNotNull(on(s) { a -> a.study!!.bag.workshopContents().keepsake(keepsake) })
                assertEquals(3, places())
                on(s) { a -> a.study!!.bag.openWorkshop().workshop.trash(tool); a.study!!.bag.closeWorkshop(); a.study!!.closeNotebook(); a.study!!.jumpTo(0, 1); a.study!!.hand.selectPen() }
                // Its marks on the Bible go too: the other tests count what is on these pages. The notebook goes whole.
                fun left() = on(s) { _ -> graph.onSaveThread { graph.saves.flush() }; KeepsakeUses.results(graph.reader, bible.bag, keepsake).count { it.book.id == bible.id } }
                repeat(2) { if (left() > 0) on(s) { a -> a.study!!.undo() } }
                assertEquals("nothing left on the Bible's pages", 0, left())
            }
        } finally {
            graph.onSaveThread { st -> graph.saves.flush(); st.setMeta("study.notebook.${bible.id}", ""); st.disposeBook(book.id) }
        }
    }

    /** WU-28 (5): 2,000 uses open quickly, are drawn live, and stay in memory bounds through a full fling. */
    @Test fun twoThousandUsesFling() {
        val (graph, bible) = start()
        val book = notebook(graph, bible.bag)
        try {
            ActivityScenario.launch(MainActivity::class.java).use { s ->
                waitFor("study screen") { on(s) { it.study != null && it.study!!.width > 0 } }
                val keepsake = on(s) { a -> a.study!!.bag.openWorkshop().let { w ->
                    val t = w.workshop.duplicate(w.workshop.contents.items.first { it.stationery.tool == ToolType.PENCIL && it.stationery.keepsake == null }.stationery.id)!!
                    w.makeKeepsake(t)!!.also { a.study!!.bag.closeWorkshop() } } }
                val size = NotebookBinding().let { MmSize(it.widthMm!!, it.heightMm!!) }
                // The Keepsake itself is saved first: its marks refer to it.
                val uses = graph.onSaveThread { graph.saves.flush(); HeavyDataset.populateKeepsakePages(it, book.id, keepsake, size) }
                assertEquals(2000, uses)
                // What the tests before this one left to be collected isn't memory the collection takes.
                repeat(2) { Runtime.getRuntime().gc(); Runtime.getRuntime().runFinalization() }
                val t0 = SystemClock.uptimeMillis()
                on(s) { a -> a.study!!.collections.openCollection(keepsake) }
                settled(s)
                val opened = SystemClock.uptimeMillis() - t0
                val grid = on(s) { a -> a.study!!.collections.collection!!.grid }
                assertTrue("most uses are a clipping of their own: ${grid.results.size}", grid.results.size > 1500)
                shot("107-collection-2000")
                val before = on(s) { _ -> grid.timings.size }
                repeat(4) { on(s) { _ -> grid.fling(9_000) }; Thread.sleep(1200) }
                val pss = Debug.MemoryInfo().also { Debug.getMemoryInfo(it) }.totalPss / 1024
                waitFor("landing drawn") { on(s) { _ -> !grid.flinging && grid.settled } }
                shot("108-collection-fling")
                val ms = grid.timings.toList().sorted()
                Log.i("GumPaperTest", "PERF-13 collection: ${grid.results.size} clippings from $uses uses, first screen $opened ms; ${ms.size} drawn (${ms.size - before} in the fling), " +
                    "median ${"%.0f".format(ms[ms.size / 2])} ms, p95 ${"%.0f".format(ms[(ms.size - 1) * 95 / 100])} ms; caches ${graph.budget.usedBytes / 1048576} MB; pss $pss MB")
                assertTrue("rows were ${grid.scrollRows} down", grid.scrollRows > 5)
                assertTrue("caches ${graph.budget.usedBytes} within ${graph.budget.maxBytes}", graph.budget.usedBytes <= graph.budget.maxBytes)
                assertTrue("memory: $pss MB", pss < 350)
                assertTrue("first screen took $opened ms", opened < 4_000) // software drawing on the emulator; the tablet's budget is a tenth of it
                on(s) { a -> a.study!!.collections.closeCollection(); a.study!!.bag.openWorkshop().workshop.trashContainer(keepsake); a.study!!.bag.closeWorkshop() }
            }
        } finally {
            graph.onSaveThread { st -> graph.saves.flush(); st.disposeBook(book.id) }
        }
    }
}
