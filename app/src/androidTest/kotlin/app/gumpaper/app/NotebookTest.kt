package app.gumpaper.app

// Spec: NOTE-06, NOTE-07, NOTE-08, NOTE-09, AC-19, NOTE-01, NOTE-02, NOTE-03, NOTE-04, NOTE-05, CREATE-02, CREATE-05, CREATE-11, SAFE-02, NAV-02

import android.graphics.Bitmap
import android.graphics.Matrix
import android.os.SystemClock
import android.view.InputDevice
import android.view.MotionEvent
import android.view.View
import androidx.test.core.app.ActivityScenario
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import app.gumpaper.app.create.BibleSetup
import app.gumpaper.app.graph.AppGraph
import app.gumpaper.app.notebook.NotebookMode
import app.gumpaper.core.Id
import app.gumpaper.core.edit.Edit
import app.gumpaper.core.edit.Op
import app.gumpaper.core.model.Book
import app.gumpaper.core.model.BookKind
import app.gumpaper.core.model.ToolType
import app.gumpaper.store.NotebookShelf
import app.gumpaper.text.layout.NotebookBinding
import app.gumpaper.text.layout.PageSize
import java.io.File
import java.io.FileOutputStream
import kotlin.math.sin
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith

/**
 * Extra notebooks end to end (WU-21): the creation workshop, a paged notebook full screen with
 * writing, the waiting blank page, the page overview, an endless canvas, and Back to the Bible.
 * Screenshots go to screenshots/ like the study screen's.
 */
@RunWith(AndroidJUnit4::class)
class NotebookTest {
    private val inst = InstrumentationRegistry.getInstrumentation()

    private fun <T> on(s: ActivityScenario<MainActivity>, f: (MainActivity) -> T): T {
        var r: T? = null
        s.onActivity { r = f(it) }
        return r!!
    }

    private fun waitFor(what: String, timeoutMs: Long = 20_000, cond: () -> Boolean) {
        val end = SystemClock.uptimeMillis() + timeoutMs
        while (SystemClock.uptimeMillis() < end) { if (cond()) return; Thread.sleep(50) }
        throw AssertionError("timed out waiting for $what")
    }

    private fun shot(name: String) {
        inst.waitForIdleSync(); Thread.sleep(700)
        val bmp: Bitmap = inst.uiAutomation.takeScreenshot() ?: return
        val dir = File(inst.targetContext.getExternalFilesDir(null), "screenshots").apply { mkdirs() }
        FileOutputStream(File(dir, "$name.png")).use { bmp.compress(Bitmap.CompressFormat.PNG, 90, it) }
    }

    private fun stylus(s: ActivityScenario<MainActivity>, pts: List<FloatArray>) {
        val props = arrayOf(MotionEvent.PointerProperties().apply { id = 0; toolType = MotionEvent.TOOL_TYPE_STYLUS })
        val t0 = SystemClock.uptimeMillis()
        fun ev(action: Int, i: Int): MotionEvent {
            val c = MotionEvent.PointerCoords().apply { x = pts[i][0]; y = pts[i][1]; pressure = 0.6f; size = 0.01f }
            return MotionEvent.obtain(t0, t0 + i * 8L, action, 1, props, arrayOf(c), 0, 0, 1f, 1f, 0, 0, InputDevice.SOURCE_STYLUS, 0)
        }
        on(s) { a ->
            val v = a.study!!.ipv
            v.dispatchTouchEvent(ev(MotionEvent.ACTION_DOWN, 0))
            for (i in 1 until pts.size - 1) v.dispatchTouchEvent(ev(MotionEvent.ACTION_MOVE, i))
            v.dispatchTouchEvent(ev(MotionEvent.ACTION_UP, pts.size - 1))
        }
    }

    /** A wavy line across the middle of the screen at height fraction [fy]. */
    private var t0 = 0L
    private fun finger(action: Int, x: Float, y: Float, t: Long): MotionEvent {
        val props = arrayOf(MotionEvent.PointerProperties().apply { id = 0; toolType = MotionEvent.TOOL_TYPE_FINGER })
        val c = MotionEvent.PointerCoords().apply { this.x = x; this.y = y; pressure = 0.5f; size = 0.01f; touchMajor = 12f; touchMinor = 12f }
        return MotionEvent.obtain(t0, t, action, 1, props, arrayOf(c), 0, 0, 1f, 1f, 0, 0, InputDevice.SOURCE_TOUCHSCREEN, 0)
    }

    /**
     * A finger pressed at window ([x], [y]), held [holdMs], wobbled a little like a real finger,
     * moved to ([tx], [ty]) in steps, then lifted: through the window, as a hand would.
     */
    private fun press(s: ActivityScenario<MainActivity>, x: Float, y: Float, holdMs: Long, tx: Float = x, ty: Float = y) {
        t0 = SystemClock.uptimeMillis()
        fun send(a: Int, px: Float, py: Float) = on(s) { act -> act.window.decorView.dispatchTouchEvent(finger(a, px, py, SystemClock.uptimeMillis())) }
        send(MotionEvent.ACTION_DOWN, x, y)
        Thread.sleep(holdMs)
        // A held finger drifts a few pixels; that must not count as a drag (owner 2026-12-21: fiddly holds).
        val wob = 6f * inst.targetContext.resources.displayMetrics.density
        send(MotionEvent.ACTION_MOVE, x + wob, y + wob * 0.5f); Thread.sleep(16)
        if (tx != x || ty != y) for (i in 1..14) { send(MotionEvent.ACTION_MOVE, x + (tx - x) * i / 14, y + (ty - y) * i / 14); Thread.sleep(16) }
        send(MotionEvent.ACTION_UP, if (tx != x || ty != y) tx else x + wob, if (tx != x || ty != y) ty else y + wob * 0.5f)
    }

    private fun wave(s: ActivityScenario<MainActivity>, fy: Float): List<FloatArray> = on(s) { a ->
        val w = a.window.decorView.width.toFloat(); val h = a.window.decorView.height.toFloat()
        (0..40).map { i -> floatArrayOf(w * (0.35f + i * 0.0075f), h * fy + 18f * sin(i / 3f)) }
    }

    private fun notebook(graph: AppGraph, bag: Id, b: NotebookBinding): Book = graph.onSaveThread { store ->
        val d = NotebookShelf.newDraft(store, bag, b, System.currentTimeMillis(), Id::new)
        NotebookShelf.bind(store, d.id, System.currentTimeMillis(), Id::new)
        d
    }

    @Test fun createWriteTurnPagesAndGoBack() {
        val graph = AppGraph.get(inst.targetContext)
        if (BibleSetup.firstBible(graph) == null) graph.onSaveThread { BibleSetup.importAndBind(graph, SamplePackage.files) { _, _ -> } }
        // A fresh start: no notebook left open from an earlier run.
        graph.onSaveThread { s -> s.db.exec("DELETE FROM meta WHERE key LIKE 'study.notebook.%'") }
        ActivityScenario.launch(MainActivity::class.java).use { s ->
            waitFor("study screen") { on(s) { it.study != null } }
            val bible = on(s) { it.study!!.bible }

            // The creation workshop (CREATE-02): defaults ready, a live page beside the options.
            on(s) { a -> a.showNotebookBinding(bible) }
            waitFor("notebook workshop") { on(s) { it.notebookBinding != null } }
            shot("20-notebook-workshop")
            on(s) { a -> a.notebookBinding!!.change { it.copy(ruling = "dots", rulingSpacingMm = 5.0) } }
            shot("20b-notebook-workshop-dots")
            on(s) { a -> a.notebookBinding!!.bind() }
            waitFor("notebook open after binding") { on(s) { it.study?.notebook != null } }
            val book = on(s) { it.study!!.notebook!!.book }
            assertEquals("dots", NotebookShelf.binding(graph.reader, book.id)!!.ruling)
            // CREATE-11: it ends with its cover, ready to write its name on; what is written is on the book in the bag.
            waitFor("its cover") { on(s) { a -> a.study!!.bag.workshop?.decorBoard?.let { it.width > 0 } == true } }
            shot("20c-notebook-cover")
            on(s) { a ->
                val b = a.study!!.bag.workshop!!.decorBoard!!; val props = arrayOf(MotionEvent.PointerProperties().apply { id = 0; toolType = MotionEvent.TOOL_TYPE_STYLUS })
                val from = SystemClock.uptimeMillis()
                for (i in 0..40) {
                    val (px, py) = b.onScreen(9.0 + i * 0.55, 32.0 + 3 * sin(i / 2.0))
                    val c = arrayOf(MotionEvent.PointerCoords().apply { x = px; y = py; pressure = 0.6f; size = 0.01f })
                    val action = when (i) { 0 -> MotionEvent.ACTION_DOWN; 40 -> MotionEvent.ACTION_UP; else -> MotionEvent.ACTION_MOVE }
                    MotionEvent.obtain(from, from + i * 8L, action, 1, props, c, 0, 0, 1f, 1f, 0, 0, InputDevice.SOURCE_STYLUS, 0).let { e -> b.dispatchTouchEvent(e); e.recycle() }
                }
            }
            assertEquals("the name on its cover", 1, on(s) { a -> a.study!!.bag.workshopContents().label(book.id).strokes.size })
            shot("20d-notebook-cover-named")
            on(s) { a -> val v = ArrayList<View>(); a.study!!.bag.workshop!!.decorBoard!!.findViewsWithText(v, "Done", View.FIND_VIEWS_WITH_TEXT); v.single().performClick() }
            assertTrue("open to write in", on(s) { a -> a.study!!.bag.workshop == null && a.study!!.notebook?.book?.id == book.id })
            waitFor("tiles") { on(s) { a -> a.study!!.notebook!!.view.let { it.tiles.busy == 0 && it.pxPerMm > 0f } } }
            shot("21-notebook-open")

            // NOTE-01: writing goes on the page, one undo step in the notebook's own history (SAFE-02).
            stylus(s, wave(s, 0.45f))
            waitFor("stroke kept") { on(s) { a -> a.study!!.notebook!!.history.canUndo } }
            shot("22-notebook-writing")

            // NOTE-05: the blank page after the last one is stored by writing on it.
            assertEquals(1, on(s) { a -> a.study!!.notebook!!.stored.size })
            on(s) { a -> a.study!!.notebook!!.view.showPage(1, animate = false) }
            Thread.sleep(300)
            stylus(s, wave(s, 0.5f))
            waitFor("second page stored") { on(s) { a -> a.study!!.notebook!!.stored.size == 2 } }
            assertEquals(3, on(s) { a -> a.study!!.notebook!!.pages.all.size })
            shot("23-notebook-second-page")
            on(s) { a -> a.study!!.undo() }
            waitFor("page undone") { on(s) { a -> a.study!!.notebook!!.stored.size == 1 } }
            on(s) { a -> a.study!!.redo() }
            waitFor("page redone") { on(s) { a -> a.study!!.notebook!!.stored.size == 2 } }

            // The page overview (NOTE-05).
            on(s) { a -> a.study!!.notebookOver.openPages() }
            Thread.sleep(800)
            shot("24-page-overview")
            // Hold a page and drag it onto the next: it moves there, one undo step (NOTE-05).
            val order = on(s) { a -> a.study!!.notebook!!.stored.map { it.id } }
            val c0 = on(s) { a -> a.study!!.notebookOver.pages!!.cellCentre(0) }
            val c1 = on(s) { a -> a.study!!.notebookOver.pages!!.cellCentre(1) }
            Thread.sleep(400)
            press(s, c0[0], c0[1], 750, c1[0], c1[1])
            waitFor("page dragged later") { on(s) { a -> a.study!!.notebook!!.stored.map { it.id } == order.reversed() } }
            on(s) { a -> a.study!!.undo() }
            waitFor("drag undone") { on(s) { a -> a.study!!.notebook!!.stored.map { it.id } == order } }
            Thread.sleep(500)
            // Hold and let go in place (with a wobble): the shared hold menu, with words.
            press(s, c0[0], c0[1], 750)
            waitFor("page menu") { on(s) { a -> a.study!!.notebookOver.pages!!.menuShown?.isShowing == true } }
            shot("24b-page-hold-menu")
            on(s) { a -> a.study!!.notebookOver.pages!!.menuShown!!.dismiss() }
            assertEquals("holding moved nothing", order, on(s) { a -> a.study!!.notebook!!.stored.map { it.id } })
            on(s) { a -> a.study!!.back() }
            assertTrue(on(s) { a -> a.study!!.notebookOver.pages == null && a.study!!.notebook != null })

            // AC-19 (NOTE-06 to NOTE-09): headings drawn with the stencil in distant areas, titled in ink.
            val stencil = on(s) { a -> a.study!!.bag.workshopContents().items.firstOrNull { it.stationery.tool == ToolType.HEADING } }
            assertTrue("the bag has a heading stencil", stencil != null)
            fun box(fy: Float) = on(s) { a ->
                val w = a.window.decorView.width.toFloat(); val h = a.window.decorView.height.toFloat()
                (0..20).map { i -> floatArrayOf(w * (0.3f + i * 0.02f), h * (fy + i * 0.004f)) }
            }
            on(s) { a -> a.study!!.notebook!!.view.showPage(0, animate = false); a.study!!.hand.pickFromBag(stencil!!) }
            assertTrue(on(s) { a -> a.study!!.hand.stencil != null })
            Thread.sleep(300)
            stylus(s, box(0.36f))
            waitFor("first heading") { on(s) { a -> a.study!!.notebook!!.headings.size == 1 } }
            assertTrue("the pen comes back for the title", on(s) { a -> a.study!!.hand.stencil == null })
            stylus(s, wave(s, 0.4f))
            val h1 = on(s) { a -> a.study!!.notebook!!.headings.single() }
            waitFor("title on the heading") { on(s) { a -> a.study!!.notebook!!.doc.inkIn(h1.id, NotebookShelf.EVERYWHERE).isNotEmpty() } }
            shot("27-heading-drawn")
            // Hold the heading (finger, after the pen has rested) and let go: its menu, level chips and Remove.
            Thread.sleep(400)
            val hc = on(s) { a ->
                val n = a.study!!.notebook!!; val m = Matrix(); n.view.screenToPage(0).invert(m)
                val p = floatArrayOf(((h1.rect.minX + h1.rect.maxX) / 2).toFloat(), (h1.rect.minY + 3.0).toFloat()); m.mapPoints(p)
                val loc = IntArray(2); n.view.getLocationInWindow(loc); floatArrayOf(p[0] + loc[0], p[1] + loc[1])
            }
            press(s, hc[0], hc[1], 750)
            waitFor("heading menu") { on(s) { a -> a.study!!.notebook!!.headingMenuShown?.isShowing == true } }
            shot("27b-heading-hold-menu")
            on(s) { a -> a.study!!.notebook!!.headingMenuShown!!.dismiss() }
            assertEquals("holding did not move the heading", h1.rect, on(s) { a -> a.study!!.notebook!!.headings.single().rect })
            on(s) { a -> a.study!!.notebook!!.view.showPage(1, animate = false); a.study!!.hand.setHeadingLevel(2); a.study!!.hand.pickFromBag(stencil!!) }
            Thread.sleep(300)
            stylus(s, box(0.46f))
            waitFor("second heading") { on(s) { a -> a.study!!.notebook!!.headings.size == 2 } }
            stylus(s, wave(s, 0.5f))
            Thread.sleep(400)

            // The contents (NOTE-08): page order, indented by level; a jump and Back returns in one press.
            on(s) { a -> a.study!!.notebookOver.openContents() }
            Thread.sleep(900)
            shot("28-contents")
            assertEquals(listOf(1, 2), on(s) { a -> a.study!!.notebookOver.contents!!.entries.map { it.level } })
            assertEquals(listOf(0, 1), on(s) { a -> a.study!!.notebookOver.contents!!.entries.map { it.pageIndex } })
            on(s) { a -> a.study!!.notebookOver.contents!!.pick(1) }
            Thread.sleep(600)
            assertTrue(on(s) { a -> a.study!!.notebookOver.contents == null && a.study!!.notebook!!.view.currentPage == 1 })
            on(s) { a -> a.study!!.back() }
            assertTrue("Back returns to the contents", on(s) { a -> a.study!!.notebookOver.contents != null })
            // Editing a heading updates its entry (NOTE-09) while the contents is open.
            on(s) { a -> val n = a.study!!.notebook!!; NotebookShelf.setHeading(n.doc, n.book.id, h1, h1.copy(level = 3), System.currentTimeMillis()) }
            waitFor("entry follows the edit") { on(s) { a -> a.study!!.notebookOver.contents!!.entries.map { it.level } == listOf(3, 2) } }
            Thread.sleep(600)
            shot("29-contents-after-edit")
            on(s) { a -> a.study!!.back() }
            assertTrue(on(s) { a -> a.study!!.notebookOver.contents == null && a.study!!.notebook != null })

            // Back returns to the Bible.
            on(s) { a -> a.study!!.back() }
            assertTrue(on(s) { a -> a.study!!.notebook == null })
            shot("25-back-to-bible")

            // An endless canvas (NOTE-03) at landscape A4 width.
            val canvas = notebook(graph, bible.bag, NotebookBinding(paged = false, widthMm = null, heightMm = null, ruling = "grid").withSize(PageSize.A4).copy(widthMm = null, heightMm = null))
            on(s) { a -> a.study!!.openNotebook(canvas) }
            waitFor("canvas tiles") { on(s) { a -> a.study!!.notebook!!.view.let { it.tiles.busy == 0 && it.pxPerMm > 0f } } }
            stylus(s, wave(s, 0.5f))
            on(s) { a -> a.study!!.notebook!!.view.panBy(-2000f, -1500f) }
            stylus(s, wave(s, 0.4f))
            waitFor("canvas strokes") { on(s) { a -> a.study!!.notebook!!.history.canUndo } }
            shot("26-endless-canvas")
            // Endless to the right and downwards only (owner, 2026-12-30): it has a top and a left edge, and nothing is written past them.
            on(s) { a -> a.study!!.notebook!!.view.panBy(20_000f, 20_000f) }
            Thread.sleep(300); shot("26b-endless-canvas-top")
            on(s) { a ->
                val v = a.study!!.notebook!!.view; val (x, y) = v.pageScreen(0, 0.0, 0.0)
                assertTrue("its top left corner is in view: $x, $y", x > 0f && y > 0f && x < v.width && y < v.height)
                assertNull(v.pageAt(x + 40f, y - 5f)); assertNull(v.pageAt(x - 5f, y + 40f)); assertNotNull(v.pageAt(x + 40f, y + 40f))
                v.panBy(-20_000f, -20_000f); assertNotNull("and no foot or right side", v.pageAt(v.width - 1f, v.height - 1f))
            }

            // NAV-04: one history across notebooks. From the canvas, open the first notebook through
            // the bag; Back returns to the canvas, then to the Bible.
            on(s) { a -> a.study!!.openNotebook(book) }
            Thread.sleep(300)
            on(s) { a -> a.study!!.back() }
            assertEquals("Back returns to the other notebook", canvas.id, on(s) { a -> a.study!!.notebook?.book?.id })
            on(s) { a -> a.study!!.back() }
            assertTrue("then to the Bible", on(s) { a -> a.study!!.notebook == null })

            // SAFE-09, NAV-08: deleting the open notebook closes it into the wastebasket and takes its
            // history places with it; restoring brings the notebook back, not the places.
            on(s) { a -> a.study!!.openNotebook(book) }
            Thread.sleep(300)
            on(s) { a -> a.study!!.desk.trashNotebook(book) }
            assertTrue("the open notebook closes", on(s) { a -> a.study!!.notebook == null })
            assertTrue(on(s) { a -> a.study!!.journey.nav.all().none { it.book.startsWith("${book.id}:") } })
            assertTrue(NotebookShelf.notebooks(graph.reader, bible.bag).none { it.id == book.id })
            on(s) { a -> a.study!!.bag.openWorkshop() }
            on(s) { a -> a.study!!.bag.workshop!!.openWastebasket() }
            Thread.sleep(600)
            assertTrue("the wastebasket holds the notebook", on(s) { a -> a.study!!.desk.trashed().any { it.book.id == book.id } })
            shot("30-notebook-in-wastebasket")
            on(s) { a -> a.study!!.desk.restore(book.id) }
            on(s) { a -> a.study!!.back(); a.study!!.bag.closeWorkshop() }
            assertTrue("restored", NotebookShelf.notebooks(graph.reader, bible.bag).any { it.id == book.id })
            assertTrue(on(s) { a -> a.study!!.journey.nav.all().none { it.book.startsWith("${book.id}:") } })
            // Leave the Bible showing: an open notebook reopens on the next launch (NAV-02), and the
            // other checks expect the Bible.
            on(s) { a -> a.study!!.closeNotebook() }
        }
        graph.onSaveThread { s ->
            s.setMeta("study.notebook.${BibleSetup.firstBible(graph)!!.id}", "")
            // Leave the shelf as it was: later checks count the books on the bag's book divider.
            s.books(BibleSetup.firstBible(graph)!!.bag).filter { it.kind == BookKind.NOTEBOOK }.forEach { s.disposeBook(it.id) }
        }
    }

    /** NOTE-05 (owner, 2026-12-27: blank pages piled up): one blank page waits, and none goes while it is being looked at. */
    @Test fun emptiedPagesGoOnceTheyAreOutOfSight() {
        val graph = AppGraph.get(inst.targetContext)
        if (BibleSetup.firstBible(graph) == null) graph.onSaveThread { BibleSetup.importAndBind(graph, SamplePackage.files) { _, _ -> } }
        graph.onSaveThread { s -> s.db.exec("DELETE FROM meta WHERE key LIKE 'study.notebook.%'") }
        val book = notebook(graph, BibleSetup.firstBible(graph)!!.bag, NotebookBinding(pageEdges = "gilt", coverArgb = 0xFF7A3B2E.toInt()))
        ActivityScenario.launch(MainActivity::class.java).use { s ->
            waitFor("study screen") { on(s) { it.study != null } }
            on(s) { a -> a.study!!.openNotebook(book) }
            waitFor("notebook") { on(s) { a -> a.study!!.notebook?.view?.let { it.pxPerMm > 0f } == true } }
            fun <T> n(f: NotebookMode.() -> T): T = on(s) { a -> a.study!!.notebook!!.f() }
            for (i in 0..3) {
                n { view.showPage(i, animate = false) }; Thread.sleep(200)
                stylus(s, wave(s, 0.5f)); waitFor("page ${i + 1} written") { n { doc.hasInkOn(pages.stored.last().id) && stored.size == i + 1 } }
            }
            val ids = n { stored.map { it.id } }
            shot("25-notebook-edges")
            // The strokes of the last two pages are undone and redone out of the way: rubbed out, the pages stay stored.
            fun rubOut(page: Id) = n { doc.inkIn(page, NotebookShelf.EVERYWHERE).map { it.portion }.let { doc.perform(Edit(Id.new(), book.id, listOf(Op.ReplacePortions(it, emptyList())))) } }
            rubOut(ids[3]); rubOut(ids[2])
            Thread.sleep(300)
            assertEquals("the page on screen stays", ids, n { pages.all.map { it.id } })
            n { view.showPage(0, animate = false) }
            waitFor("one blank page after the last used one") { n { pages.all.map { it.id } } == ids.take(3) }
            // Writing on it goes on the stored page and brings the next blank one.
            n { view.showPage(2, animate = false) }; Thread.sleep(300)
            stylus(s, wave(s, 0.5f))
            waitFor("written on again") { n { stored.map { it.id } } == ids.take(3) && n { pages.waiting!!.id } == ids[3] }
            // Undo finds what was on a page out of sight.
            on(s) { a -> repeat(3) { a.study!!.undo() } }
            waitFor("all four back") { n { stored.map { it.id } } == ids }
            on(s) { a -> a.study!!.closeNotebook() }
        }
        // Thrown away, not just trashed: other tests count what is in the wastebasket.
        graph.onSaveThread { it.setBookTrashed(book.id, System.currentTimeMillis()); it.disposeBook(book.id) }
        assertTrue(graph.reader.books(book.bag!!).none { it.id == book.id })
    }
}
