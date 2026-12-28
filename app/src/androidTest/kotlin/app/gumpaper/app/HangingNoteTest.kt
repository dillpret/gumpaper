package app.gumpaper.app

// Spec: OBJECT-01, OBJECT-05, OBJECT-07, OBJECT-27, EXPORT-01, AC-45

import android.graphics.Bitmap
import android.graphics.Color
import android.os.SystemClock
import android.view.InputDevice
import android.view.MotionEvent
import androidx.test.core.app.ActivityScenario
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import app.gumpaper.app.create.BibleSetup
import app.gumpaper.app.export.Exporter
import app.gumpaper.app.graph.AppGraph
import app.gumpaper.app.notebook.NotebookSheets
import app.gumpaper.app.ui.Ui
import app.gumpaper.core.Id
import app.gumpaper.core.MmRect
import app.gumpaper.core.MmSize
import app.gumpaper.core.edit.Edit
import app.gumpaper.core.edit.Op
import app.gumpaper.core.model.ObjectLook
import app.gumpaper.core.model.Placed
import app.gumpaper.core.model.PlacedObject
import app.gumpaper.core.model.Surface
import app.gumpaper.core.model.SurfaceKind
import app.gumpaper.store.Document
import app.gumpaper.store.NotebookShelf
import app.gumpaper.text.layout.NotebookBinding
import java.io.File
import java.io.FileOutputStream
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith

/** Sticky notes hanging off the edges of notebook and Bible pages: seen, written on, moved and exported whole (OBJECT-27). */
@RunWith(AndroidJUnit4::class)
class HangingNoteTest {
    private val inst = InstrumentationRegistry.getInstrumentation()
    private val everywhere = MmRect(-1e5, -1e5, 1e5, 1e5)

    private fun <T> on(s: ActivityScenario<MainActivity>, f: (MainActivity) -> T): T { var r: T? = null; s.onActivity { r = f(it) }; return r!! }

    private fun waitFor(what: String, timeoutMs: Long = 20_000, cond: () -> Boolean) {
        val end = SystemClock.uptimeMillis() + timeoutMs
        while (SystemClock.uptimeMillis() < end) { if (cond()) return; Thread.sleep(50) }
        throw AssertionError("timed out waiting for $what")
    }

    private fun screen(name: String): Bitmap {
        inst.waitForIdleSync(); Thread.sleep(700)
        val bmp = inst.uiAutomation.takeScreenshot().copy(Bitmap.Config.ARGB_8888, false)
        val dir = File(inst.targetContext.getExternalFilesDir(null), "screenshots").apply { mkdirs() }
        FileOutputStream(File(dir, "$name.png")).use { bmp.compress(Bitmap.CompressFormat.PNG, 90, it) }
        return bmp
    }

    private var t0 = 0L
    private fun send(s: ActivityScenario<MainActivity>, action: Int, x: Float, y: Float, stylus: Boolean) = on(s) { a ->
        val now = SystemClock.uptimeMillis(); if (action == MotionEvent.ACTION_DOWN) t0 = now
        val props = arrayOf(MotionEvent.PointerProperties().apply { id = 0; toolType = if (stylus) MotionEvent.TOOL_TYPE_STYLUS else MotionEvent.TOOL_TYPE_FINGER })
        val c = arrayOf(MotionEvent.PointerCoords().apply { this.x = x; this.y = y; pressure = 0.5f; size = 0.01f; touchMajor = 12f; touchMinor = 12f })
        a.study!!.ipv.dispatchTouchEvent(MotionEvent.obtain(t0, now, action, 1, props, c, 0, 0, 1f, 1f, 0, 0, if (stylus) InputDevice.SOURCE_STYLUS else InputDevice.SOURCE_TOUCHSCREEN, 0))
    }

    /** A drag from ([x0], [y0]) to ([x1], [y1]): by the pen, or by a finger that first rests [holdMs]. */
    private fun drag(s: ActivityScenario<MainActivity>, x0: Float, y0: Float, x1: Float, y1: Float, stylus: Boolean, holdMs: Long = 0) {
        send(s, MotionEvent.ACTION_DOWN, x0, y0, stylus); if (holdMs > 0) Thread.sleep(holdMs)
        for (i in 1..20) { send(s, MotionEvent.ACTION_MOVE, x0 + (x1 - x0) * i / 20, y0 + (y1 - y0) * i / 20, stylus); Thread.sleep(8) }
        send(s, MotionEvent.ACTION_UP, x1, y1, stylus)
    }

    private fun note(book: Id, page: Id, x: Double, y: Double): PlacedObject {
        val now = System.currentTimeMillis()
        val look = ObjectLook(paperArgb = YELLOW)
        return PlacedObject(Surface(Id.new(now), book, SurfaceKind.STICKY_NOTE, parent = page, orderKey = Placed.stackKeyOf(now), size = MmSize(50.0, 50.0), createdAt = now, modifiedAt = now), look, x, y).looking(look)
    }

    private fun yellow(c: Int) = Color.red(c) > 200 && Color.green(c) > 180 && Color.blue(c) < 170
    private fun ink(d: Document, id: Id) = d.inkIn(id, everywhere)

    private fun graph(): AppGraph {
        val graph = AppGraph.get(inst.targetContext)
        if (BibleSetup.firstBible(graph) == null) graph.onSaveThread { BibleSetup.importAndBind(graph, SamplePackage.files) { _, _ -> } }
        graph.onSaveThread { s -> s.db.exec("DELETE FROM meta WHERE key LIKE 'study.notebook.%'") }
        return graph
    }

    @Test fun offNotebookPages() {
        val graph = graph()
        val bible = BibleSetup.firstBible(graph)!!
        val book = graph.onSaveThread { store ->
            val d = NotebookShelf.newDraft(store, bible.bag, NotebookBinding(), System.currentTimeMillis(), Id::new)
            NotebookShelf.bind(store, d.id, System.currentTimeMillis(), Id::new); d
        }
        try {
            ActivityScenario.launch(MainActivity::class.java).use { s ->
                waitFor("study screen") { on(s) { it.study != null } }
                on(s) { a -> a.study!!.openNotebook(book) }
                waitFor("notebook") { on(s) { a -> a.study!!.notebook!!.view.let { it.tiles.busy == 0 && it.pxPerMm > 0f } } }
                fun settled() = waitFor("drawn") { on(s) { a -> a.study!!.notebook!!.view.tiles.busy == 0 } }.also { Thread.sleep(400) } // the last tiles are on screen
                val w = on(s) { a -> a.study!!.notebook!!.binding.widthMm!! }; val h = on(s) { a -> a.study!!.notebook!!.binding.heightMm!! }
                // The first page, and a second one below it so its foot hangs over other paper.
                val (first, second) = on(s) { a ->
                    val n = a.study!!.notebook!!
                    val p = n.view.pages[0].id
                    n.doc.perform(Edit(Id.new(), book.id, n.input.materialize(p) + Op.AddObject(note(book.id, p, w - 14.0, 40.0))))
                    val q = n.view.pages[1].id
                    n.doc.perform(Edit(Id.new(), book.id, n.input.materialize(q) + Op.AddObject(note(book.id, q, 90.0, 120.0))))
                    p to q
                }
                fun notes() = on(s) { a -> a.study!!.notebook!!.view.lying.values.flatten().filterIsInstance<PlacedObject>() }
                waitFor("notes there") { notes().size == 2 }
                val side = notes().first { it.parent == first }

                // It is out of sight past the edge, so the page can be panned to it, though it fits the screen.
                on(s) { a -> val v = a.study!!.notebook!!.view; v.panBy(-2000f, v.height * 0.4f - v.pageScreen(0, 0.0, side.yMm + 30).second) }
                settled()
                fun at(p: Id, x: Double, y: Double) = on(s) { a -> val v = a.study!!.notebook!!.view; v.pageScreen(v.indexOf(p), x, y).let { floatArrayOf(it.first, it.second) } }
                val end = at(first, side.xMm + 48, side.yMm + 25)
                assertTrue("panned to its far edge, at ${end[0]}", end[0] < on(s) { a -> a.study!!.notebook!!.view.width })
                val b0 = screen("hang-1-note-off-the-side")
                assertTrue("the note shows past the page", yellow(b0.getPixel(end[0].toInt(), end[1].toInt())))
                val desk = at(first, side.xMm + 40, side.yMm + 65)
                assertTrue("nothing but desk below it", !yellow(b0.getPixel(desk[0].toInt(), desk[1].toInt())))
                assertEquals("not paper past the edge", Ui.DESK or 0xFF000000.toInt(), b0.getPixel(desk[0].toInt(), desk[1].toInt()) or 0xFF000000.toInt())

                // The pen begins past the edge: the ink is the note's.
                val doc = on(s) { a -> a.study!!.notebook!!.doc }
                val l0 = at(first, side.xMm + 20, side.yMm + 15); val l1 = at(first, side.xMm + 45, side.yMm + 15)
                drag(s, l0[0], l0[1], l1[0], l1[1], stylus = true)
                waitFor("ink on the note") { ink(doc, side.id).size == 1 }
                assertEquals(0, ink(doc, first).size)
                // One stroke from the page over the note and off onto the desk: page, note, and nothing for the desk.
                val m0 = at(first, w - 40, side.yMm + 35); val m1 = at(first, side.xMm + 49.5, side.yMm + 35)
                drag(s, m0[0], m0[1], m1[0], m1[1], stylus = true)
                waitFor("split at the note") { ink(doc, side.id).size == 2 && ink(doc, first).size == 1 }
                settled(); screen("hang-2-written-on")

                // Its foot over the next page: that part is on top there and takes the ink.
                val foot = on(s) { a -> note(book.id, first, 40.0, h - 12.0).also { a.study!!.notebook!!.doc.perform(Edit(Id.new(), book.id, listOf(Op.AddObject(it)))) } }
                waitFor("third note") { notes().size == 3 }
                on(s) { a -> val v = a.study!!.notebook!!.view; v.panBy(2000f, v.height / 2f - v.pageScreen(1, 0.0, 0.0).second) }
                settled()
                val over = at(first, foot.xMm + 25, h + 25.0)
                val b1 = screen("hang-3-over-the-next-page")
                assertTrue("a page number does not show through it", !on(s) { a -> a.study!!.notebook!!.view.numberShows(0) })
                assertTrue("on top of the next page", yellow(b1.getPixel(over[0].toInt(), over[1].toInt())))
                drag(s, over[0] - 60, over[1], over[0] + 60, over[1], stylus = true)
                waitFor("its ink") { ink(doc, foot.id).size == 1 }
                assertEquals("not the page beneath", 0, ink(doc, second).size)

                // Held by the part past the edge it lifts, and let go with little on the page it is drawn in just enough.
                val f0 = at(first, foot.xMm + 10, h + 5.0)
                val k = on(s) { a -> a.study!!.notebook!!.view.pxPerMm }
                Thread.sleep(1500) // A finger straight after the pen is a palm (CTRL-04).
                drag(s, f0[0], f0[1], f0[0] - 88f * k, f0[1] - 60f * k, stylus = false, holdMs = 750)
                waitFor("moved") { notes().first { it.id == foot.id }.yMm < h - 40 }
                val moved = notes().first { it.id == foot.id }
                assertEquals("still on its page", first, moved.parent)
                assertEquals("drawn in until an eighth of it holds", -50 * 7 / 8.0, moved.xMm, 0.1)
                assertEquals("with its ink", 1, ink(doc, moved.id).size)

                // EXPORT-01: the sheet makes room for all of it.
                val sheet = on(s) { a -> NotebookSheets.pages(a.study!!.notebook!!, 1..1).single() }
                assertTrue("wider than the page: ${sheet.widthMm}", sheet.widthMm > side.xMm + 50 - moved.xMm - 1)
                val pic = Exporter.picture(graph.meshes, sheet, 3.0)
                val px = ((side.xMm + 45 - moved.area(1.0).minX) * 3).toInt()
                assertTrue("the hanging part is in it", yellow(pic.getPixel(px, ((side.yMm + 45) * 3).toInt())))
                assertEquals("clean around it", Color.WHITE, pic.getPixel(px, ((side.yMm + 70) * 3).toInt()))
                FileOutputStream(File(File(inst.targetContext.getExternalFilesDir(null), "screenshots"), "hang-4-exported.png")).use { pic.compress(Bitmap.CompressFormat.PNG, 90, it) }

                // Undone, the page is what it was.
                on(s) { a -> a.study!!.undo(); a.study!!.undo(); a.study!!.undo() }
                waitFor("gone") { notes().none { it.id == foot.id } }
            }
        } finally {
            graph.onSaveThread { st -> st.db.exec("DELETE FROM meta WHERE key LIKE 'study.notebook.%'") }
        }
    }

    @Test fun offTheBiblePage() {
        val graph = graph()
        ActivityScenario.launch(MainActivity::class.java).use { s ->
            waitFor("study screen") { on(s) { it.study != null && it.study!!.page.layout != null && it.study!!.page.pxPerMm > 0f } }
            fun settled() = waitFor("drawn") { on(s) { a -> a.study!!.page.tiles.busy == 0 } }
            settled()
            val doc = on(s) { a -> a.study!!.doc }
            val laid = on(s) { a ->
                val st = a.study!!; val p = st.page
                note(st.bible.id, p.surface!!, p.layout!!.widthMm - 14.0, p.oy + p.height / p.pxPerMm / 2).also { st.doc.perform(Edit(Id.new(), st.bible.id, listOf(Op.AddObject(it)))) }
            }
            waitFor("note there") { on(s) { a -> a.study!!.page.layer.item(laid.id) != null } }
            val rest = on(s) { a -> a.study!!.page.ox }
            on(s) { a -> a.study!!.page.panBy(-3000f, 0f) }
            settled()
            fun at(x: Double, y: Double) = on(s) { a -> val p = a.study!!.page; floatArrayOf(p.left + ((x - p.ox) * p.pxPerMm).toFloat(), ((y - p.oy) * p.pxPerMm).toFloat()) }
            val end = at(laid.xMm + 45, laid.yMm + 40)
            assertTrue("panned to it", end[0] < on(s) { a -> a.study!!.page.right })
            val b = screen("hang-5-off-the-bible")
            assertTrue("shows past the page", yellow(b.getPixel(end[0].toInt(), end[1].toInt())))
            val before = on(s) { a -> a.study!!.page.labels.size }
            val l0 = at(laid.xMm + 18, laid.yMm + 20); val l1 = at(laid.xMm + 45, laid.yMm + 20)
            drag(s, l0[0], l0[1], l1[0], l1[1], stylus = true)
            waitFor("ink on it") { ink(doc, laid.id).size == 1 }
            assertEquals("no margin note for it", before, on(s) { a -> a.study!!.page.labels.size })
            settled(); screen("hang-6-bible-written-on")
            // Scrolled past it, the page is not pulled back sideways, and can be panned home.
            val here = on(s) { a -> a.study!!.page.ox }
            on(s) { a -> a.study!!.page.panBy(0f, -a.study!!.page.height * 3f) }
            assertEquals("no spring back", here, on(s) { a -> a.study!!.page.ox }, 1e-6)
            on(s) { a -> a.study!!.page.panBy(3000f, 0f) }
            assertTrue("back home", on(s) { a -> a.study!!.page.ox } <= rest + 0.5)
            on(s) { a -> a.study!!.undo(); a.study!!.undo() }
            waitFor("gone") { on(s) { a -> a.study!!.page.layer.on(a.study!!.page.surface!!).none { it.id == laid.id } } }
        }
    }

    private companion object { val YELLOW = 0xFFF7E58A.toInt() }
}
