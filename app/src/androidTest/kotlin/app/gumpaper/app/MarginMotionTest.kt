package app.gumpaper.app

// Spec: MARGIN-02, MARGIN-09, MARGIN-11, OBJECT-19, UX-05

import android.os.SystemClock
import android.view.InputDevice
import android.view.MotionEvent
import androidx.test.core.app.ActivityScenario
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import app.gumpaper.app.bible.MarginView
import app.gumpaper.app.create.BibleSetup
import app.gumpaper.app.graph.AppGraph
import app.gumpaper.app.study.StudyScreen
import app.gumpaper.core.Id
import app.gumpaper.core.model.Annotation
import app.gumpaper.core.notes.MarginLayout
import app.gumpaper.core.notes.NoteFocus
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith

/** The magic margin's moves: a tap on the divider closes and opens it, and a growing note and the one below it move as one. */
@RunWith(AndroidJUnit4::class)
class MarginMotionTest {
    private val inst = InstrumentationRegistry.getInstrumentation()

    private fun <T> on(s: ActivityScenario<MainActivity>, f: (MainActivity) -> T): T { var r: T? = null; s.onActivity { r = f(it) }; @Suppress("UNCHECKED_CAST") return r as T }
    private fun waitFor(what: String, f: () -> Boolean) { val end = SystemClock.uptimeMillis() + 60_000; while (!f()) { check(SystemClock.uptimeMillis() < end) { "timed out waiting for $what" }; Thread.sleep(50) } }

    private fun launch(f: (ActivityScenario<MainActivity>) -> Unit) {
        val graph = AppGraph.get(inst.targetContext)
        if (BibleSetup.firstBible(graph) == null) graph.onSaveThread { BibleSetup.importAndBind(graph, SamplePackage.files) { _, _ -> } }
        graph.onSaveThread { s -> s.db.exec("DELETE FROM meta WHERE key LIKE 'study.notebook.%'") }
        ActivityScenario.launch(MainActivity::class.java).use { s -> waitFor("study screen") { on(s) { it.study != null && it.study!!.width > 0 } }; f(s) }
    }

    @Test fun aTapOnTheDividerClosesAndOpensTheMarginAtTheSameShare() = launch { s ->
        fun touch(points: List<Float>) = on(s) { a ->
            val d = a.study!!.marginPanel.divider; val t = SystemClock.uptimeMillis(); val at = IntArray(2).also(d::getLocationOnScreen)
            val from = at[0] + d.width / 2f
            points.forEachIndexed { i, dx ->
                val action = if (i == 0) MotionEvent.ACTION_DOWN else if (i == points.lastIndex) MotionEvent.ACTION_UP else MotionEvent.ACTION_MOVE
                // The divider moves under the finger: where the finger is on the screen is what counts.
                val now = IntArray(2).also(d::getLocationOnScreen)
                MotionEvent.obtain(t, t + i * 16L, action, from + dx, at[1] + d.height / 2f, 0).let { it.offsetLocation(-now[0].toFloat(), -now[1].toFloat()); d.dispatchTouchEvent(it); it.recycle() }
            }
        }
        fun shown() = on(s) { a -> a.study!!.let { st -> st.width - st.page.width - st.marginPanel.divider.width } }
        fun still(want: Int) = waitFor("the margin $want wide, not ${shown()}") { shown() == want && on(s) { a -> a.study!!.margin.translationX == 0f } }
        on(s) { a -> a.study!!.marginPanel.setSplit(0.4, collapsed = false) }
        val open = shown(); assertTrue(open > 0)
        touch(listOf(0f, 2f, 1f)); assertTrue(on(s) { a -> a.study!!.marginPanel.collapsed }); still(0)
        touch(listOf(0f, 1f, 0f)); assertTrue(on(s) { a -> !a.study!!.marginPanel.collapsed }); still(open)
        assertEquals(open, on(s) { a -> a.study!!.margin.width })
        // Dragged closed, it still opens where it was.
        touch((0..20).map { open * it / 20f }); assertTrue(on(s) { a -> a.study!!.marginPanel.collapsed }); still(0)
        touch(listOf(0f, 1f, 0f)); still(open)
        // And after the app was closed.
        on(s) { a -> a.study!!.marginPanel.close() }; still(0)
        s.recreate(); waitFor("study screen again") { on(s) { it.study != null && it.study!!.width > 0 } }
        assertTrue(on(s) { a -> a.study!!.marginPanel.collapsed })
        on(s) { a -> a.study!!.marginPanel.open() }; still(open)
        on(s) { a -> a.study!!.marginPanel.setSplit(0.5, collapsed = true) }
    }

    @Test fun aGrowingNoteAndTheNextOneMoveTogether() = launch { s ->
        fun note() = Id.new().let { Annotation(it, Id.new(), Id.new(), Id.new(), null, 0, 1L) }
        val a = note(); val b = note()
        fun sections(depth: Double) = MarginLayout.place(listOf(MarginLayout.Input(a.id, "a", 1L, 10.0, depth), MarginLayout.Input(b.id, "b", 2L, 10.0, 5.0)))
            .map { p -> MarginView.Section(if (p.note == a.id) a else b, p, emptyList()) }
        on(s) { act -> val m = act.study!!.margin
            m.setSections(sections(20.0)); m.setSections(sections(60.0)); m.setSections(sections(75.0)) }
        repeat(12) {
            on(s) { act -> val (one, two) = act.study!!.margin.let { m -> m.sections.let { l -> m.shownEnd(l[0]) to m.shownTop(l[1]) } }
                assertEquals("the end of one is the start of the next", two, one, 1e-6) }
            Thread.sleep(30)
        }
        on(s) { act -> act.study!!.marginNotes.refreshMargin() }
    }

    /**
     * MARGIN-11 (owner, 2026-12-27): a note comes after the one before it along the line and before the
     * one after it, at once while it is still being written in, and is sorted again when that ends.
     */
    @Test fun aNewNoteTakesItsPlaceAlongTheLine() = launch { s ->
        fun <T> st(f: StudyScreen.() -> T): T = on(s) { a -> a.study!!.f() }
        st { if (notebook != null) closeNotebook(); jumpTo(0, 1); marginPanel.open() }; Thread.sleep(300)
        // A line on screen of words long enough to underline by hand.
        val words = st { page.layout!!.let { l -> l.linesIn(page.oy + page.height / page.pxPerMm * 0.4, page.oy + page.height / page.pxPerMm * 0.8).map { li -> l.lines[li] }
            .map { ln -> (ln.firstRun until ln.firstRun + ln.runCount).map { l.runs[it] }.filter { it.charLength > 0 && it.width > 4.0 } }.first { it.size >= 5 } } }
        val made = ArrayList<Id>()
        fun note(word: Int): Id {
            st { hand.selectInk(2); notes.clear(NoteFocus.Reason.BACK); notes.newNotePressed() }
            val r = words[word]; val t = SystemClock.uptimeMillis()
            val x = (0..20).map { r.x - 0.3 + (r.width + 0.3) * it / 20 }; val y = r.baseline + 0.7
            st {
                val props = arrayOf(MotionEvent.PointerProperties().apply { id = 0; toolType = MotionEvent.TOOL_TYPE_STYLUS })
                x.forEachIndexed { i, mm ->
                    val at = arrayOf(MotionEvent.PointerCoords().apply { this.x = page.left + ((mm - page.ox) * page.pxPerMm).toFloat(); this.y = page.top + ((y - page.oy) * page.pxPerMm).toFloat(); pressure = 0.6f; size = 0.01f })
                    val action = when (i) { 0 -> MotionEvent.ACTION_DOWN; x.lastIndex -> MotionEvent.ACTION_UP; else -> MotionEvent.ACTION_MOVE }
                    MotionEvent.obtain(t, t + i * 8L, action, 1, props, at, 0, 0, 1f, 1f, 0, 0, InputDevice.SOURCE_STYLUS, 0).let { e -> ipv.dispatchTouchEvent(e); e.recycle() }
                }
            }
            waitFor("a note") { st { notes.focused.let { it != null && it !in made } } }
            return st { notes.focused!! }.also { made += it }
        }
        fun order() = st { margin.sections.map { it.note.id }.filter { it in made } }
        try {
            val last = note(4); waitFor("one") { order() == listOf(last) }
            val first = note(0); waitFor("the first word's note above it") { order() == listOf(first, last) }
            val middle = note(2); waitFor("the note between them, while it is still in hand") { order() == listOf(first, middle, last) }
            assertEquals(middle, st { margin.focused })
            st { notes.clear(NoteFocus.Reason.BACK) }; Thread.sleep(800)
            assertEquals(listOf(first, middle, last), order())
        } finally {
            st { repeat(made.size) { undo() }; marginNotes.refreshMargin() }
        }
    }
}
