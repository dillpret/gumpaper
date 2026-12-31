package app.gumpaper.app

// Spec: NOTE-03, NOTE-05, NOTE-11, NOTE-12, NAV-02, NAV-04, AC-51

import android.graphics.Bitmap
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
import app.gumpaper.app.notebook.NotebookSheets
import app.gumpaper.core.Id
import app.gumpaper.core.MmRect
import app.gumpaper.core.model.Book
import app.gumpaper.store.NotebookShelf
import app.gumpaper.store.Settings
import app.gumpaper.text.layout.NotebookBinding
import java.io.File
import java.io.FileOutputStream
import kotlin.math.sin
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith

/** A notebook whose every page is endless, turned with the arrows at the top, and pages of a set size read either way. */
@RunWith(AndroidJUnit4::class)
class EndlessPagesTest {
    private val inst = InstrumentationRegistry.getInstrumentation()
    private val graph get() = AppGraph.get(inst.targetContext)
    private val made = ArrayList<Book>()
    private fun <T> on(s: ActivityScenario<MainActivity>, f: (MainActivity) -> T): T { var r: T? = null; s.onActivity { r = f(it) }; @Suppress("UNCHECKED_CAST") return r as T }
    private fun <T> ActivityScenario<MainActivity>.n(f: NotebookMode.() -> T): T = on(this) { a -> a.study!!.notebook!!.f() }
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

    /** Other tests count the notebooks in the bag and the places in the history. */
    @After fun leaveNothing() = graph.onSaveThread { s ->
        s.db.exec("DELETE FROM meta WHERE key LIKE 'study.notebook.%'")
        made.forEach { s.setBookTrashed(it.id, 1L); s.disposeBook(it.id) }
    }

    private fun open(b: NotebookBinding): Pair<ActivityScenario<MainActivity>, Book> {
        if (BibleSetup.firstBible(graph) == null) graph.onSaveThread { BibleSetup.importAndBind(graph, SamplePackage.files) { _, _ -> } }
        graph.onSaveThread { s -> s.db.exec("DELETE FROM meta WHERE key LIKE 'study.notebook.%'") }
        val book = graph.onSaveThread { st ->
            NotebookShelf.newDraft(st, BibleSetup.firstBible(graph)!!.bag, b, 1L, Id::new).also { NotebookShelf.bind(st, it.id, 1L, Id::new) }
        }
        made += book
        val s = ActivityScenario.launch(MainActivity::class.java)
        waitFor("study screen") { on(s) { it.study != null && it.study!!.width > 0 } }
        on(s) { a -> a.study!!.openNotebook(book) }
        waitFor("the notebook") { s.n { view.pxPerMm > 0f } }
        return s to book
    }

    /** A wavy pen line at height share [fy] of the screen. */
    private fun write(s: ActivityScenario<MainActivity>, fy: Float) = on(s) { a ->
        val v = a.study!!.ipv; val from = SystemClock.uptimeMillis()
        val props = arrayOf(MotionEvent.PointerProperties().apply { id = 0; toolType = MotionEvent.TOOL_TYPE_STYLUS })
        for (i in 0..40) {
            val c = arrayOf(MotionEvent.PointerCoords().apply { x = v.width * (0.35f + i * 0.0075f); y = v.height * fy + 18f * sin(i / 3f); pressure = 0.6f; size = 0.01f })
            val action = when (i) { 0 -> MotionEvent.ACTION_DOWN; 40 -> MotionEvent.ACTION_UP; else -> MotionEvent.ACTION_MOVE }
            MotionEvent.obtain(from, from + i * 8L, action, 1, props, c, 0, 0, 1f, 1f, 0, 0, InputDevice.SOURCE_STYLUS, 0).let { v.dispatchTouchEvent(it); it.recycle() }
        }
    }

    private fun turn(s: ActivityScenario<MainActivity>, by: Int) = on(s) { a -> a.study!!.topRow.let { if (by > 0) it.next else it.prev }.performClick() }
    private fun ink(s: ActivityScenario<MainActivity>, i: Int): MmRect = s.n { writtenOn(pages.all[i].id) }

    @Test fun everySermonOnAnEndlessPageOfItsOwn() {
        val (s, book) = open(NotebookBinding(heightMm = null))
        s.use {
            // Page 1 is written on at the top and far down; it has no foot, and the next page is not below it.
            write(s, 0.4f); waitFor("the first line") { !ink(s, 0).isEmpty }
            s.n { view.panBy(0f, -view.pxPerMm * 900f) }
            Thread.sleep(200); write(s, 0.5f)
            waitFor("a line far down page 1") { ink(s, 0).maxY > 900.0 }
            assertEquals("still page 1", 0, s.n { view.currentPage })
            assertTrue(on(s) { a -> a.study!!.topRow.next.isShown })
            val down = s.n { view.oy }
            // The arrow turns to a fresh page, from its top.
            turn(s, 1)
            assertEquals("Page 2 of 2", s.n { pageText() })
            assertTrue("at its top", s.n { view.oy } < 0.0)
            shot("60-endless-page-2-blank")
            write(s, 0.4f); waitFor("page 2 written on, and another waiting") { s.n { stored.size == 2 && pages.all.size == 3 } }
            assertTrue(ink(s, 1).maxY < 300.0)
            on(s) { a -> a.study!!.undo() }
            waitFor("page 2 undone") { s.n { stored.size == 1 } }
            assertEquals("still looking at page 2", 1, s.n { view.currentPage })
            on(s) { a -> a.study!!.redo() }
            waitFor("page 2 redone") { s.n { stored.size == 2 } }
            // And back, to where page 1 was left.
            turn(s, -1)
            assertEquals(0, s.n { view.currentPage }); assertEquals(down, s.n { view.oy }, 0.5)
            waitFor("drawn") { s.n { view.tiles.busy == 0 } }
            shot("61-endless-page-1-far-down")

            // The overview shows them all, without a choice that endless pages don't have.
            on(s) { a -> a.study!!.notebookOver.openPages() }
            Thread.sleep(800); shot("62-endless-overview")
            assertNull(find(s, "One page at a time"))
            on(s) { a -> a.study!!.notebookOver.closePages() }

            // Exported, each page is cut round its writing.
            val sheets = s.n { NotebookSheets.pages(this, 1..2) }
            assertEquals(2, sheets.size); assertTrue(sheets[0].heightMm > 850.0); assertTrue(sheets[1].heightMm < 300.0)

            // NAV-02, NAV-04: closed on page 2, it opens there again; the history knows its page too.
            turn(s, 1)
            val page2 = s.n { pages.all[1].id }
            on(s) { a -> a.study!!.closeNotebook() }
            waitFor("its place kept") { graph.reader.meta(Settings.notebookPlace(book.id))?.endsWith(page2.toString()) == true }
            on(s) { a -> a.study!!.openNotebook(book) }
            waitFor("open again") { s.n { view.pxPerMm > 0f } }
            assertEquals("Page 2 of 3", s.n { pageText() })
            on(s) { a -> a.study!!.closeNotebook() }
        }
    }

    @Test fun pagesOfASetSizeReadEitherWay() {
        val (s, book) = open(NotebookBinding())
        s.use {
            write(s, 0.45f); waitFor("page 1") { !ink(s, 0).isEmpty }
            s.n { view.showPage(1, animate = false) }; Thread.sleep(200)
            write(s, 0.45f); waitFor("page 2") { s.n { stored.size == 2 } }
            val was = listOf(ink(s, 0), ink(s, 1))
            assertTrue("one under another", s.n { view.pageY(1) > view.pageY(0) })
            // Switched from the overview: the same page, in the same place on the screen.
            val at = s.n { view.pageScreen(1, 0.0, 0.0) }
            on(s) { a -> a.study!!.notebookOver.openPages() }
            Thread.sleep(300)
            on(s) { find(s, "One page at a time")!!.performClick() }
            assertNotNull("says it is on", find(s, "\u2713 One page at a time"))
            on(s) { a -> a.study!!.notebookOver.closePages() }
            assertEquals(1, s.n { view.currentPage })
            assertEquals(at.second, s.n { view.pageScreen(1, 0.0, 0.0) }.second, 1f)
            assertFalse("page 1 is out of sight", s.n { view.shows(0) })
            shot("63-one-page-at-a-time")
            turn(s, -1); assertEquals(0, s.n { view.currentPage })
            assertEquals("nothing written has moved", was, listOf(ink(s, 0), ink(s, 1)))
            waitFor("kept") { NotebookShelf.binding(graph.reader, book.id)!!.onePage }
            s.n { showOnePage(false) }
            assertTrue("one under another again", s.n { view.pageY(1) > view.pageY(0) })
            assertEquals(was, listOf(ink(s, 0), ink(s, 1)))
            on(s) { a -> a.study!!.closeNotebook() }
        }
    }

    /** Endless only to the right, pages still lie one under another, and a line may cross from one to the next. */
    @Test fun endlessToTheRightStillScrolls() {
        val (s, _) = open(NotebookBinding(widthMm = null, heightMm = 60.0))
        s.use {
            assertFalse(s.n { view.turned })
            s.n { view.panBy(-view.pxPerMm * 700f, 0f) }; Thread.sleep(200)
            val y = s.n { (view.pageScreen(1, 0.0, 0.0).second + view.pageScreen(0, 0.0, 60.0).second) / 2 / view.height }
            write(s, y - 0.12f)
            waitFor("written far to the right") { ink(s, 0).maxX > 700.0 }
            assertNotNull(s.n { view.pageAt(view.width - 1f, view.height * (y - 0.12f)) })
            waitFor("drawn") { s.n { view.tiles.busy == 0 } }
            shot("64-endless-to-the-right")
            on(s) { a -> a.study!!.closeNotebook() }
        }
    }

    /** One finger from share [from] to [to] of the width, over [ms]. */
    private fun swipe(s: ActivityScenario<MainActivity>, from: Float, to: Float, ms: Long = 160, dy: Float = 0f, lift: Boolean = true) {
        Thread.sleep(1200) // long after the pen (CTRL-04)
        val t0 = SystemClock.uptimeMillis()
        val props = arrayOf(MotionEvent.PointerProperties().apply { id = 0; toolType = MotionEvent.TOOL_TYPE_FINGER })
        for (i in 0..12) on(s) { a ->
            val v = a.study!!.ipv
            val c = arrayOf(MotionEvent.PointerCoords().apply { x = v.width * (from + (to - from) * i / 12); y = v.height * (0.6f + dy * i / 12); pressure = 0.5f; size = 0.01f; touchMajor = 12f; touchMinor = 12f })
            val action = when (i) { 0 -> MotionEvent.ACTION_DOWN; 12 -> if (lift) MotionEvent.ACTION_UP else MotionEvent.ACTION_MOVE; else -> MotionEvent.ACTION_MOVE }
            MotionEvent.obtain(t0, t0 + i * ms / 12, action, 1, props, c, 0, 0, 1f, 1f, 0, 0, InputDevice.SOURCE_TOUCHSCREEN, 0).let { v.dispatchTouchEvent(it); it.recycle() }
        }
    }

    // Spec: NOTE-11
    @Test fun aFingerPastTheEdgeTurnsThePage() {
        val (s, _) = open(NotebookBinding(onePage = true))
        s.use {
            write(s, 0.4f); waitFor("page 1 kept") { s.n { stored.size == 1 && pages.all.size == 2 } }
            val at = s.n { view.ox to view.oy }
            swipe(s, 0.8f, 0.45f); assertEquals("the next page", 1, s.n { view.currentPage })
            waitFor("in its place") { !s.n { view.slide.moving } }
            swipe(s, 0.8f, 0.3f); assertEquals("there is no third page", 1, s.n { view.currentPage })
            swipe(s, 0.3f, 0.7f); assertEquals("back", 0, s.n { view.currentPage })
            waitFor("in its place again") { !s.n { view.slide.moving } }
            assertEquals("where it was left", at, s.n { view.ox to view.oy })
            swipe(s, 0.55f, 0.45f, ms = 1200); assertEquals("a small slow pull is no turn", 0, s.n { view.currentPage })
            swipe(s, 0.6f, 0.4f, dy = -0.4f); assertEquals("nor is scrolling", 0, s.n { view.currentPage })
            // Half way, both pages show; the pen may start at once.
            s.n { view.panBy(0f, view.height.toFloat()) }
            swipe(s, 0.8f, 0.35f, lift = false); assertTrue(s.n { view.slide.moving }); shot("63-page-pulled")
            write(s, 0.6f); assertFalse(s.n { view.slide.moving }); assertEquals(0, s.n { view.currentPage })
            on(s) { a -> a.study!!.closeNotebook() }
        }
    }

    private fun find(s: ActivityScenario<MainActivity>, words: String): View? = on(s) { a ->
        val v = ArrayList<View>(); a.window.decorView.findViewsWithText(v, words, View.FIND_VIEWS_WITH_TEXT)
        v.firstOrNull { (it as? android.widget.TextView)?.text?.toString() == words }
    }
}
