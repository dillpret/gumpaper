package app.gumpaper.app

// Spec: OBJECT-09, CTRL-03, CTRL-04, XREF-01, NOTE-07, UX-15

import android.os.SystemClock
import android.view.InputDevice
import android.view.MotionEvent
import android.view.View
import androidx.test.core.app.ActivityScenario
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import app.gumpaper.app.create.BibleSetup
import app.gumpaper.app.graph.AppGraph
import app.gumpaper.app.surface.ClipGestures
import app.gumpaper.app.surface.PaperTouch
import app.gumpaper.app.surface.PaperView
import app.gumpaper.core.Id
import app.gumpaper.core.MmRect
import app.gumpaper.core.MmSize
import app.gumpaper.core.model.Placed
import app.gumpaper.core.model.ScriptureClip
import app.gumpaper.core.model.Surface
import app.gumpaper.core.model.SurfaceKind
import app.gumpaper.store.NotebookShelf
import app.gumpaper.text.layout.NotebookBinding
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Test
import org.junit.runner.RunWith

/**
 * The same touch does the same on the Bible and in a notebook. The two once had their own copies of
 * the touch code, and these are the places where the copies had come to differ.
 */
@RunWith(AndroidJUnit4::class)
class SameTouchTest {
    private val inst = InstrumentationRegistry.getInstrumentation()
    private fun <T> on(s: ActivityScenario<MainActivity>, f: (MainActivity) -> T): T { var r: T? = null; s.onActivity { r = f(it) }; return r!! }
    private fun waitFor(what: String, timeoutMs: Long = 30_000, cond: () -> Boolean) {
        val end = SystemClock.uptimeMillis() + timeoutMs
        while (SystemClock.uptimeMillis() < end) { if (cond()) return; Thread.sleep(50) }
        throw AssertionError("timed out waiting for $what")
    }

    /** One open book, and hands on it. */
    private inner class Hands(val s: ActivityScenario<MainActivity>, val name: String, val paper: PaperView, val touch: PaperTouch) {
        val dp = paper.resources.displayMetrics.density
        /** A place on the paper itself, away from the controls. */
        val x = paper.left + paper.width * 0.45f
        val y = paper.height * 0.55f
        private var downAt = 0L
        private var lastAt = 0L

        fun send(action: Int, vararg at: Pair<Float, Float>, pen: Boolean = false) = on(s) { a ->
            val now = maxOf(SystemClock.uptimeMillis(), lastAt + 10); lastAt = now; if (action == MotionEvent.ACTION_DOWN) downAt = now
            val e = event(action, now, at.toList(), pen)
            if (action == MotionEvent.ACTION_HOVER_ENTER || action == MotionEvent.ACTION_HOVER_EXIT) touch.onHover(e) else a.study!!.ipv.dispatchTouchEvent(e)
            true
        }

        /** Sends what [act] sends in one turn of the main thread, so on a slow machine no hold can come in between. */
        fun atOnce(act: () -> Unit) { on(s) { act(); true } }

        private fun event(action: Int, now: Long, at: List<Pair<Float, Float>>, pen: Boolean): MotionEvent {
            val props = Array(at.size) { i -> MotionEvent.PointerProperties().apply { id = i; toolType = if (pen) MotionEvent.TOOL_TYPE_STYLUS else MotionEvent.TOOL_TYPE_FINGER } }
            val points = Array(at.size) { i -> MotionEvent.PointerCoords().apply { x = at[i].first; y = at[i].second; pressure = 0.5f; size = 0.01f } }
            return MotionEvent.obtain(downAt, now, action, at.size, props, points, 0, 0, 1f, 1f, 0, 0, if (pen) InputDevice.SOURCE_STYLUS else InputDevice.SOURCE_TOUCHSCREEN, 0)
        }

        /** How many taps on bare paper [act] made. */
        fun taps(act: () -> Unit): Int {
            var n = 0; val was = touch.onTap
            on(s) { touch.onTap = { n++ }; true }
            try { act() } finally { on(s) { touch.onTap = was; true } }
            return n
        }

        fun wobble(byDp: Float) {
            atOnce {
                send(MotionEvent.ACTION_DOWN, x to y)
                send(MotionEvent.ACTION_MOVE, x + byDp * dp to y)
                send(MotionEvent.ACTION_UP, x + byDp * dp to y)
            }
            Thread.sleep(200)
        }

        /** Two fingers land, spread to [by] times as far apart, and lift. */
        fun pinch(by: Float) {
            val r = 60 * dp
            atOnce {
                send(MotionEvent.ACTION_DOWN, x - r to y)
                send(SECOND_DOWN, x - r to y, x + r to y)
                for (i in 1..6) { val d = r * (1 + (by - 1) * i / 6); send(MotionEvent.ACTION_MOVE, x - d to y, x + d to y) }
                send(SECOND_UP, x - r * by to y, x + r * by to y)
                send(MotionEvent.ACTION_UP, x - r * by to y)
            }
            waitFor("$name: the pinch to be over") { on(s) { paper.gestureLevel == null } }
        }
    }

    private fun check(h: Hands, held: () -> Boolean) {
        // A tap is a tap up to the same distance, whatever the screen's density.
        assertEquals("${h.name}: a finger that wobbles taps", 1, h.taps { h.wobble(9.5f) })
        assertEquals("${h.name}: one that moves does not", 0, h.taps { h.wobble(10.5f) })
        on(h.s) { h.paper.stopFling(); true }
        // Two fingers never tap, even when they don't move.
        assertEquals("${h.name}: two fingers don't tap", 0, h.taps { h.pinch(1f) })

        // A pinch zooms by as much as the fingers spread, and lets go of its tile level afterwards (which [Hands.pinch] waits for).
        val was = on(h.s) { h.paper.pxPerMm }
        h.pinch(1.3f)
        assertEquals("${h.name}: a pinch", 1.3f, on(h.s) { h.paper.pxPerMm } / was, 0.02f)
        h.pinch(1 / 1.3f)

        // CTRL-04: the pen coming near turns a resting finger into a palm, so nothing is held.
        h.atOnce {
            h.send(MotionEvent.ACTION_DOWN, h.x to h.y)
            h.send(MotionEvent.ACTION_HOVER_ENTER, h.x to h.y, pen = true)
        }
        Thread.sleep(700)
        assertFalse("${h.name}: a palm holds nothing", on(h.s) { held() })
        h.send(MotionEvent.ACTION_HOVER_EXIT, h.x to h.y, pen = true)
        h.send(MotionEvent.ACTION_CANCEL, h.x to h.y); Thread.sleep(500)

        // A finger alone does hold, and a second one landing meanwhile leaves no pinch behind.
        val oy = on(h.s) { h.paper.oy }
        h.send(MotionEvent.ACTION_DOWN, h.x to h.y)
        waitFor("${h.name}: a finger to hold") { on(h.s) { held() } }
        h.send(SECOND_DOWN, h.x to h.y, h.x + 90 * h.dp to h.y)
        h.send(SECOND_UP, h.x to h.y, h.x + 90 * h.dp to h.y)
        h.send(MotionEvent.ACTION_UP, h.x to h.y); Thread.sleep(400)
        assertNull("${h.name}: no pinch after a hold", h.paper.gestureLevel)
        assertEquals("${h.name}: the paper stays put under a hold", oy, on(h.s) { h.paper.oy }, 1e-6)
    }

    /** CTRL-04 in the margin beside the Bible: a hand resting there while the pen is near pans nothing. */
    private fun marginLeavesPalmsAlone(s: ActivityScenario<MainActivity>) {
        on(s) { a -> a.study!!.marginPanel.open(); true }
        waitFor("the margin") { on(s) { a -> a.study!!.let { it.margin.width > 0 && it.input.marginLeft < it.width } } }
        Thread.sleep(500)
        val h = on(s) { a -> Hands(s, "margin", a.study!!.page, a.study!!.input) }
        val x = on(s) { a -> a.study!!.input.marginLeft + a.study!!.margin.width / 2f }
        var drags = 0
        val was = on(s) { a -> val m = a.study!!.margin; val d = m.onFingerDrag; m.onFingerDrag = { drags++ }; listOf(d) }
        fun drag() { for ((action, dy) in listOf(MotionEvent.ACTION_DOWN to 0f, MotionEvent.ACTION_MOVE to 40f, MotionEvent.ACTION_MOVE to 80f, MotionEvent.ACTION_UP to 80f)) h.send(action, x to h.y - dy * h.dp) }
        try {
            h.send(MotionEvent.ACTION_HOVER_ENTER, x to h.y, pen = true); drag()
            assertEquals("margin: a palm pans nothing", 0, drags)
            h.send(MotionEvent.ACTION_HOVER_EXIT, x to h.y, pen = true); Thread.sleep(500); drag()
            assertEquals("margin: a finger pans", 1, drags)
        } finally { on(s) { a -> a.study!!.margin.onFingerDrag = was[0]; true } }
    }

    @Test fun bibleAndNotebookAnswerAlike() {
        val graph = AppGraph.get(inst.targetContext)
        if (BibleSetup.firstBible(graph) == null) graph.onSaveThread { BibleSetup.importAndBind(graph, SamplePackage.files) { _, _ -> } }
        graph.onSaveThread { s -> s.db.exec("DELETE FROM meta WHERE key LIKE 'study.notebook.%'") }
        val book = graph.onSaveThread { store ->
            NotebookShelf.newDraft(store, BibleSetup.firstBible(graph)!!.bag, NotebookBinding(), System.currentTimeMillis(), Id::new).also { NotebookShelf.bind(store, it.id, System.currentTimeMillis(), Id::new) }
        }
        ActivityScenario.launch(MainActivity::class.java).use { s ->
            waitFor("the Bible") { on(s) { a -> a.study?.let { it.width > 0 && it.page.layout != null && it.page.pxPerMm > 0f } == true } }
            Thread.sleep(500) // Long enough since the pen was last near.
            var verse = false
            on(s) { a -> val st = a.study!!; st.input.canHold = { _, _ -> true }; st.input.onHold = { _, _ -> verse = true; true }; true }
            check(on(s) { a -> Hands(s, "Bible", a.study!!.page, a.study!!.input) }, { verse })

            marginLeavesPalmsAlone(s)

            on(s) { a -> a.study!!.openNotebook(book); true }
            waitFor("the notebook") { on(s) { a -> a.study!!.notebook?.view?.let { it.width > 0 && it.pxPerMm > 0f && it.pages.isNotEmpty() } == true } }
            val h = on(s) { a -> Hands(s, "notebook", a.study!!.notebook!!.view, a.study!!.notebook!!.input) }
            // A heading where the finger will be.
            on(s) { a ->
                val n = a.study!!.notebook!!; val (page, x, y) = n.view.pageAt(h.x, h.y)!!
                n.input.onStencil!!(page, MmRect(x - 30, y - 20, x + 30, y + 20)); true
            }
            waitFor("the heading") { on(s) { a -> a.study!!.notebook!!.view.let { v -> v.headingsOn(v.pages[0].id).isNotEmpty() } } }
            check(h, { on(s) { a -> a.study!!.notebook!!.view.held != null } })
            on(s) { a -> a.study!!.closeNotebook(); true }
        }
        // Nothing is left behind for the tests after this one: not the notebook, the open margin or the place in the Bible.
        graph.saves.flush()
        graph.onSaveThread { st ->
            st.db.exec("DELETE FROM meta WHERE key LIKE 'study.notebook.%' OR key LIKE 'study.split.%' OR key LIKE 'study.position.%' OR key LIKE 'study.journey.nav.%'")
            st.disposeBook(book.id)
        }
    }

    /**
     * What is carried ends up right under the finger, however small its steps are: the
     * first ones don't drag yet (UX-15), and their way must not be lost.
     */
    @Test fun carryingLosesNoneOfTheWay() = inst.runOnMainSync {
        val on = Id.new()
        val clip = ScriptureClip(Surface(Id.new(), Id.new(), SurfaceKind.SCRIPTURE_CLIPPING, parent = on, orderKey = "a", size = MmSize(60.0, 30.0), createdAt = 1, modifiedAt = 1, division = "bible:PSA"), Id.new(), "PSA", 1, 1, 1, 2, 20.0, 20.0)
        val host = object : ClipGestures.Host {
            override val view = View(inst.targetContext)
            override val pxPerMm = 10f
            override var held: Placed? = null
            override var selected: Id? = null
            override fun clipAt(x: Float, y: Float) = clip
            override fun clipById(id: Id) = clip
            override fun fixed(c: Placed) = false
            override fun toParent(c: Placed, x: Float, y: Float) = x / 10.0 to y / 10.0
            override fun toView(c: Placed, xMm: Double, yMm: Double) = (xMm * 10).toFloat() to (yMm * 10).toFloat()
        }
        val hands = ClipGestures(host)
        val dp = host.view.resources.displayMetrics.density
        var laid: Placed? = null
        hands.onDropped = { _, to -> laid = to }
        fun send(action: Int, y: Float) = MotionEvent.obtain(0, 1_000, action, 300f, y, 0).let { hands.touch(it); it.recycle() }
        hands.hold(300f, 300f)
        for (i in 1..20) send(MotionEvent.ACTION_MOVE, 300f + i * 3 * dp)
        send(MotionEvent.ACTION_UP, 300f + 60 * dp)
        assertEquals("as far as the finger went", clip.yMm + 60 * dp / 10, laid!!.yMm, 0.01)
    }

    private companion object {
        const val SECOND_DOWN = MotionEvent.ACTION_POINTER_DOWN or (1 shl MotionEvent.ACTION_POINTER_INDEX_SHIFT)
        const val SECOND_UP = MotionEvent.ACTION_POINTER_UP or (1 shl MotionEvent.ACTION_POINTER_INDEX_SHIFT)
    }
}
