package app.gumpaper.app

// Spec: CREATE-04, CREATE-08, MARGIN-15

import android.os.SystemClock
import android.view.InputDevice
import android.view.MotionEvent
import android.view.View
import android.view.ViewGroup
import androidx.test.core.app.ActivityScenario
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import app.gumpaper.app.create.BibleSetup
import app.gumpaper.app.graph.AppGraph
import app.gumpaper.store.BibleShelf
import app.gumpaper.store.NotebookShelf
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import java.io.File

/** A binding's samples: beside the options, and full screen in the reader itself. */
@RunWith(AndroidJUnit4::class)
class BindingTryOutTest {
    private val inst = InstrumentationRegistry.getInstrumentation()
    private val graph get() = AppGraph.get(inst.targetContext)
    private fun <T> on(s: ActivityScenario<MainActivity>, f: (MainActivity) -> T): T { var r: T? = null; s.onActivity { r = f(it) }; @Suppress("UNCHECKED_CAST") return r as T }
    private fun waitFor(what: String, timeoutMs: Long = 40_000, cond: () -> Boolean) {
        val end = SystemClock.uptimeMillis() + timeoutMs
        while (SystemClock.uptimeMillis() < end) { if (cond()) return; Thread.sleep(50) }
        throw AssertionError("timed out waiting for $what")
    }

    /** An unbound book is kept for the next time a workshop opens: the tests after this one start without one. */
    @After fun noBookLeftUnbound() = graph.onSaveThread { s ->
        graph.saves.flush()
        s.bags().forEach { bag -> (BibleShelf.drafts(s, bag.id) + NotebookShelf.drafts(s, bag.id)).forEach { s.disposeBook(it.id) } }
    }

    private fun open(): ActivityScenario<MainActivity> {
        if (BibleSetup.firstBible(graph) == null) graph.onSaveThread { BibleSetup.importAndBind(graph, SamplePackage.files) { _, _ -> } }
        graph.onSaveThread { it.db.exec("DELETE FROM meta WHERE key LIKE 'study.notebook.%'") }
        return ActivityScenario.launch(MainActivity::class.java).also { s -> waitFor("study screen") { on(s) { it.study != null } } }
    }

    private fun press(root: View, described: String) = checkNotNull(find(root, described)) { "no $described" }.performClick()
    private fun find(v: View, described: String): View? = if (v.contentDescription?.toString() == described) v
        else (v as? ViewGroup)?.let { g -> (0 until g.childCount).firstNotNullOfOrNull { find(g.getChildAt(it), described) } }

    /** Two fingers spread on [v], round [x] across it, to twice as far apart. */
    private fun spread(v: View, x: Float = v.width * 0.4f) {
        val from = SystemClock.uptimeMillis(); val y = v.height * 0.6f
        fun send(action: Int, at: Long, vararg xs: Float) {
            val props = Array(xs.size) { i -> MotionEvent.PointerProperties().apply { id = i; toolType = MotionEvent.TOOL_TYPE_FINGER } }
            val points = Array(xs.size) { i -> MotionEvent.PointerCoords().apply { this.x = xs[i]; this.y = y; pressure = 0.5f; size = 0.01f } }
            MotionEvent.obtain(from, from + at, action, xs.size, props, points, 0, 0, 1f, 1f, 0, 0, InputDevice.SOURCE_TOUCHSCREEN, 0).let { v.dispatchTouchEvent(it); it.recycle() }
        }
        val second = 1 shl MotionEvent.ACTION_POINTER_INDEX_SHIFT
        send(MotionEvent.ACTION_DOWN, 0, x - 60); send(MotionEvent.ACTION_POINTER_DOWN or second, 8, x - 60, x + 60)
        for (i in 1..12) send(MotionEvent.ACTION_MOVE, 8L + i * 16, x - 60 - i * 5, x + 60 + i * 5)
        send(MotionEvent.ACTION_POINTER_UP or second, 210, x - 120, x + 120); send(MotionEvent.ACTION_UP, 220, x - 120)
    }

    private fun trialGone() = File(inst.targetContext.cacheDir, "trial").list().isNullOrEmpty()

    @Test fun aBibleIsTriedInTheReaderItself() = open().use { s ->
        val bible = on(s) { it.study!!.bible.id }
        on(s) { it.study!!.onNewBible!!.invoke() }
        waitFor("the sample") { on(s) { it.binding?.preview?.pages?.isNotEmpty() == true } }
        on(s) { a -> a.binding!!.change { it.copy(chapterPages = true, marginLikePage = true, paperArgb = 0xFFEFE6D2.toInt(), paperTexture = "linen") } }
        assertEquals("the margin's paper follows the page's", 0xFFEFE6D2.toInt() to "linen", on(s) { a -> a.binding!!.binding.let { it.marginPaperArgb to it.marginTexture } })
        // A page at a time, turned as in the reader.
        waitFor("chapter pages") { on(s) { it.binding!!.preview.places.take(2) == listOf("Psalms 1", "Psalms 2") } }
        on(s) { a -> press(a.binding!!, "Next page of the sample") }
        assertEquals(1, on(s) { it.binding!!.preview.page })
        val small = on(s) { it.binding!!.preview.pxPerMm }
        on(s) { a -> spread(a.binding!!.preview) }
        assertTrue("two fingers zoom the sample", on(s) { it.binding!!.preview.pxPerMm } > small * 1.5f)

        graph.onSaveThread { graph.saves.flush() }
        val before = graph.contents()
        on(s) { it.binding!!.showTryOut(true) }
        waitFor("the reader") { on(s) { a -> a.trying?.study?.let { it.page.pxPerMm > 0f && it.page.tiles.busy == 0 && it.reading.scroll?.chapter == 2 } == true } }
        on(s) { a ->
            val t = a.trying!!.study!!
            assertEquals("open where the sample was", 2, t.reading.scroll!!.chapter)
            t.journey.step(1)
            assertEquals("the arrows turn the page", "MAT", t.reading.scroll!!.bookId)
            val k = t.page.pxPerMm
            spread(t.ipv, t.page.left + t.page.width * 0.5f)
            assertTrue("it zooms", t.page.pxPerMm > k * 1.2f)
            t.marginPanel.setSplit(0.4, collapsed = false)
        }
        // Back undoes the turned page first, then goes back to the options.
        on(s) { it.onBackPressed() }
        assertNotNull(on(s) { it.trying })
        on(s) { it.onBackPressed() }
        assertNull(on(s) { it.trying })
        assertEquals("the margin's width comes back with it", 0.4, on(s) { it.binding!!.marginShare }, 0.02)
        assertEquals("nothing done there is in the bag", before, graph.contents())
        waitFor("the copy is thrown away") { trialGone() }
        on(s) { it.binding!!.back() }
        waitFor("the Bible again") { on(s) { it.study?.bible?.id == bible } }
    }

    @Test fun aNotebookHasTheSameTools() = open().use { s ->
        on(s) { a -> a.showNotebookBinding(a.study!!.bible) }
        waitFor("the sample") { on(s) { it.notebookBinding!!.preview.pxPerMm > 0f } }
        val upright = on(s) { it.notebookBinding!!.preview.pxPerMm }
        on(s) { a -> a.notebookBinding!!.change { it.copy(paged = true, sizeCode = "custom", widthMm = 400.0, heightMm = 300.0) } }
        waitFor("the bigger page shrunk to fit") { on(s) { it.notebookBinding!!.preview.pxPerMm } < upright }
        on(s) { a -> spread(a.notebookBinding!!.preview) }
        assertTrue("zoomed", on(s) { !it.notebookBinding!!.preview.wholeShown })
        on(s) { it.notebookBinding!!.showTryOut(true) }
        waitFor("the notebook in the reader") { on(s) { a -> a.trying?.study?.notebook?.view?.let { it.pxPerMm > 0f && it.tiles.busy == 0 } == true } }
        assertEquals(400.0, on(s) { it.trying!!.study!!.notebook!!.view.binding.widthMm!! }, 0.01)
        on(s) { it.onBackPressed() }
        assertNull(on(s) { it.trying })
        assertNotNull("still choosing", on(s) { it.notebookBinding })
        waitFor("the copy is thrown away") { trialGone() }
        on(s) { it.notebookBinding!!.back() }
        waitFor("the Bible again") { on(s) { it.study != null } }
    }
}
