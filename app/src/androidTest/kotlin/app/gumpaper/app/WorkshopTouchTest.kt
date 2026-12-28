package app.gumpaper.app

// Spec: BAG-03, BAG-15, BAG-16, BAG-19, BAG-20

import android.graphics.Bitmap
import android.graphics.RectF
import android.os.SystemClock
import android.util.Log
import android.view.InputDevice
import android.view.MotionEvent
import androidx.test.core.app.ActivityScenario
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import app.gumpaper.app.bag.BagFace
import app.gumpaper.app.bag.CoverFlap
import app.gumpaper.app.bag.WorkshopView
import app.gumpaper.app.create.BibleSetup
import app.gumpaper.app.graph.AppGraph
import app.gumpaper.core.Id
import app.gumpaper.core.bag.BagInk
import app.gumpaper.core.bag.LabelInk
import app.gumpaper.core.model.BrushStyle
import app.gumpaper.core.model.Place
import app.gumpaper.core.model.ToolType
import app.gumpaper.text.decor.Decor
import kotlin.math.abs
import kotlin.math.cos
import kotlin.math.sin
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith

/**
 * What each touch of the worktable does, and above all what becomes of it when a second finger lands,
 * the first one lifts first, or Android calls it off: nothing is left over for the next touch.
 */
@RunWith(AndroidJUnit4::class)
class WorkshopTouchTest {
    private val inst = InstrumentationRegistry.getInstrumentation()
    private fun <T> on(s: ActivityScenario<MainActivity>, f: (MainActivity) -> T): T { var r: Result<T>? = null; s.onActivity { a -> r = runCatching { f(a) } }; return r!!.getOrThrow() }
    private fun waitFor(what: String, timeoutMs: Long = 20_000, cond: () -> Boolean) {
        val end = SystemClock.uptimeMillis() + timeoutMs
        while (SystemClock.uptimeMillis() < end) { if (cond()) return; Thread.sleep(50) }
        throw AssertionError("timed out waiting for $what")
    }

    /** Hands on the worktable, at face points in millimetres. */
    private inner class Hands(val s: ActivityScenario<MainActivity>) {
        private var downAt = 0L
        fun <T> w(f: WorkshopView.() -> T): T = on(s) { a -> a.study!!.bag.openWorkshop().f() }

        fun send(action: Int, vararg mm: Pair<Float, Float>, pen: Boolean = false) = w {
            val now = SystemClock.uptimeMillis(); if (action == MotionEvent.ACTION_DOWN) downAt = now
            val props = Array(mm.size) { i -> MotionEvent.PointerProperties().apply { id = i; toolType = if (pen && i == 0) MotionEvent.TOOL_TYPE_STYLUS else MotionEvent.TOOL_TYPE_FINGER } }
            val at = Array(mm.size) { i -> MotionEvent.PointerCoords().apply { val p = onTable(mm[i].first, mm[i].second); x = p[0]; y = p[1]; pressure = 0.5f; size = 0.01f } }
            MotionEvent.obtain(downAt, now, action, mm.size, props, at, 0, 0, 1f, 1f, 0, 0, InputDevice.SOURCE_TOUCHSCREEN, 0).let { tableView.dispatchTouchEvent(it); it.recycle() }
        }
        fun moveOver(from: Pair<Float, Float>, to: Pair<Float, Float>, pen: Boolean = false) {
            for (i in 1..8) { send(MotionEvent.ACTION_MOVE, from.first + (to.first - from.first) * i / 8 to from.second + (to.second - from.second) * i / 8, pen = pen); Thread.sleep(8) }
        }
        fun tap(at: Pair<Float, Float>) { send(MotionEvent.ACTION_DOWN, at); send(MotionEvent.ACTION_UP, at); Thread.sleep(150) }
        fun settle() = Thread.sleep(150)
    }

    private fun opened(test: Hands.() -> Unit) {
        val graph = AppGraph.get(inst.targetContext)
        if (BibleSetup.firstBible(graph) == null) graph.onSaveThread { BibleSetup.importAndBind(graph, SamplePackage.files) { _, _ -> } }
        ActivityScenario.launch(MainActivity::class.java).use { s ->
            waitFor("study screen") { on(s) { it.study != null && it.study!!.width > 0 } }
            val h = Hands(s)
            h.w { showDivider(workshop.contents.liveDividers.first { it.icon == "pen" }.id); setDecorating(false) }
            waitFor("the worktable") { h.w { width > 0 && tableView.width > 0 } }
            try { h.test() } finally { h.w { setDecorating(false) }; on(s) { a -> a.study!!.bag.closeWorkshop() } }
        }
    }

    /** A loose pen of its own, clear of the others, thrown away again afterwards. */
    private fun Hands.withPen(test: (Id, place: () -> Place) -> Unit) {
        val id = w { val pen = workshop.contents.items.first { it.stationery.tool == ToolType.PEN && it.stationery.keepsake == null && it.stationery.trashedAt == null }
            workshop.duplicate(pen.stationery.id)!!.also { workshop.move(it, Place(divider!!, 110.0, 20.0)) } }
        settle()
        try { test(id) { w { workshop.contents.item(id)!!.place } } } finally { w { workshop.trash(id) } }
    }
    private val pen = 110f to 60f

    @Test fun carriesTurnsAndPutsBack() = opened { withPen { id, place ->
        // A tap leaves it where it is and shows its menu.
        tap(pen)
        assertTrue("its menu", w { menuShown?.isShowing == true }); w { menuShown!!.dismiss() }
        assertEquals(20.0, place().yMm, 0.0)

        // Carried, and let go: it lies there.
        send(MotionEvent.ACTION_DOWN, pen); moveOver(pen, 118f to 66f); send(MotionEvent.ACTION_UP, 118f to 66f); settle()
        assertEquals(118.0, place().xMm, 3.0); assertEquals(26.0, place().yMm, 3.0)
        w { workshop.move(id, Place(divider!!, 110.0, 20.0)) }

        // Called off, it is back where it was, and so is whatever comes next.
        send(MotionEvent.ACTION_DOWN, pen); moveOver(pen, 150f to 90f); send(MotionEvent.ACTION_CANCEL, 150f to 90f); settle()
        assertEquals(110.0, place().xMm, 0.0); assertNull(w { wastebasket })

        // A second finger turns it, and may lift: the first carries it on.
        fun second(deg: Double) = pen.first + 40f * cos(Math.toRadians(deg)).toFloat() to pen.second + 40f * sin(Math.toRadians(deg)).toFloat()
        send(MotionEvent.ACTION_DOWN, pen); send(SECOND_DOWN, pen, second(0.0))
        for (i in 1..6) send(MotionEvent.ACTION_MOVE, pen, second(5.0 * i))
        send(SECOND_UP, pen, second(30.0))
        assertEquals("not yet let go", 0f, place().rotDeg, 0f)
        send(MotionEvent.ACTION_UP, pen); settle()
        assertEquals(30f, place().rotDeg, 1f)

        // When the carrying finger lifts first, it lies there, and the finger left does nothing with it.
        w { workshop.move(id, Place(divider!!, 110.0, 20.0)) }
        send(MotionEvent.ACTION_DOWN, pen); send(SECOND_DOWN, pen, second(0.0))
        for (i in 1..6) send(MotionEvent.ACTION_MOVE, pen, second(5.0 * i))
        send(MotionEvent.ACTION_POINTER_UP, pen, second(30.0)); settle()
        val lies = place(); assertEquals(30f, lies.rotDeg, 1f)
        moveOver(second(30.0), 60f to 100f); send(MotionEvent.ACTION_UP, 60f to 100f); settle()
        assertEquals("left alone", lies, place()); assertEquals(1f, w { zoom }, 0f)
    } }

    @Test fun twoFingersPinchAndNothingElse() = opened { withPen { _, place ->
        val divider = w { divider }; val open = w { openContainer }
        fun pinch(from: Pair<Float, Float>, by: Float, last: Pair<Float, Float> = from) {
            send(MotionEvent.ACTION_DOWN, from); send(SECOND_DOWN, from, from.first + 40f to from.second)
            // In the view's own pixels, which stay the same as the bag comes closer.
            val at = w { onTable(from.first, from.second) + onTable(from.first + 40f, from.second) }
            for (i in 1..6) w {
                val far = (at[2] - at[0]) * (1 + (by - 1) * i / 6)
                val props = Array(2) { n -> MotionEvent.PointerProperties().apply { id = n; toolType = MotionEvent.TOOL_TYPE_FINGER } }
                val c = Array(2) { n -> MotionEvent.PointerCoords().apply { x = at[0] + n * far; y = at[1]; pressure = 0.5f; size = 0.01f } }
                val t = SystemClock.uptimeMillis()
                MotionEvent.obtain(t, t, MotionEvent.ACTION_MOVE, 2, props, c, 0, 0, 1f, 1f, 0, 0, InputDevice.SOURCE_TOUCHSCREEN, 0).let { tableView.dispatchTouchEvent(it); it.recycle() }
            }
            send(SECOND_UP, from, from.first + 40f to from.second); send(MotionEvent.ACTION_MOVE, last); send(MotionEvent.ACTION_UP, last); settle()
        }
        // On bare face; the finger that stays down longest neither taps nor drags.
        pinch(160f to 146f, 2f, last = 110f to 60f)
        assertEquals(2f, w { zoom }, 0.05f)
        assertFalse("no menu", w { menuShown?.isShowing == true })
        assertEquals(20.0, place().yMm, 0.0); assertEquals(divider, w { this.divider }); assertEquals(open, w { openContainer })
        pinch(160f to 146f, 0.45f); assertEquals("nearly the whole bag is the whole bag", 1f, w { zoom }, 0f)

        // A pinch begun on a tab slides no tab.
        val tab = w { workshop.contents.divider(divider!!)!! }
        val at = (BagFace.FACE_W - BagFace.TAB_W).toFloat() * tab.tabX + 14f to -5f
        send(MotionEvent.ACTION_DOWN, at); moveOver(at, at.first + 12f to at.second); send(SECOND_DOWN, at.first + 12f to at.second, at.first + 60f to 40f)
        send(SECOND_UP, at.first + 12f to at.second, at.first + 60f to 40f); send(MotionEvent.ACTION_UP, at); settle()
        assertEquals("the tab stays", tab.tabX, w { workshop.contents.divider(divider!!)!!.tabX }, 0f)
        // The buckle still opens the bag's look.
        tap(CoverFlap.STAR_W / 2f to WorkshopView.HINGE + 2f)
        assertTrue(w { satchelPicker?.isShowing == true }); w { satchelPicker!!.dismiss() }
    } }

    @Test fun aLineOrStripCalledOffLeavesNothing() = opened {
        val face = w { BagInk.faceOf(divider!!) }; val was = w { workshop.contents.label(face) }
        fun strokes() = w { workshop.contents.label(face).strokes.size }
        fun laid() = w { Decor.decode(workshop.contents.decorOn(face), face).pieces.size }
        val a = 60f to 146f; val b = 120f to 146f
        try {
            w { workshop.setLabel(face, LabelInk.BLANK); setDecorating(true); hold(workshop.contents.items.first { it.stationery.tool == ToolType.PEN && it.stationery.trashedAt == null }.stationery.id) }; settle()
            send(MotionEvent.ACTION_DOWN, a, pen = true); moveOver(a, b, pen = true); send(MotionEvent.ACTION_CANCEL, b, pen = true); settle()
            assertEquals("called off", 0, strokes())

            // A finger's line gives way to a pinch; a pen's goes on, the hand having come to rest.
            send(MotionEvent.ACTION_DOWN, a); moveOver(a, b); send(SECOND_DOWN, b, 160f to 100f); send(SECOND_UP, b, 160f to 100f); send(MotionEvent.ACTION_UP, b); settle()
            assertEquals("a pinch", 0, strokes())
            send(MotionEvent.ACTION_DOWN, a, pen = true); moveOver(a, b, pen = true); send(SECOND_DOWN, b, 160f to 100f, pen = true); send(SECOND_UP, b, 160f to 100f, pen = true)
            moveOver(b, 150f to 146f, pen = true); send(MotionEvent.ACTION_UP, 150f to 146f, pen = true); settle()
            assertEquals("one line", 1, strokes())
            assertEquals("to where the pen lifted", 150f, w { workshop.contents.label(face).strokes.single().xy.let { it[it.size - 2] } }, 0.5f)

            w { hold(workshop.contents.items.first { it.stationery.tool == ToolType.TAPE && it.stationery.trashedAt == null }.stationery.id) }; settle()
            val before = laid()
            send(MotionEvent.ACTION_DOWN, a, pen = true); moveOver(a, b, pen = true); send(MotionEvent.ACTION_CANCEL, b, pen = true); settle()
            assertEquals("no strip", before, laid())
            send(MotionEvent.ACTION_DOWN, a, pen = true); moveOver(a, b, pen = true); send(MotionEvent.ACTION_UP, b, pen = true); settle()
            assertEquals("a strip", before + 1, laid()); w { workshop.undo() }; assertEquals(before, laid())
        } finally { w { workshop.setLabel(face, was) } }
    }

    /** The screen's own picture: a view drawn into a bitmap doesn't go through what is kept while the pen is down. */
    private fun Hands.seen(box: RectF): IntArray {
        inst.waitForIdleSync(); Thread.sleep(500)
        val at = w { val o = IntArray(2); tableView.getLocationOnScreen(o); onTable(box.left, box.top) + onTable(box.right, box.bottom) + floatArrayOf(o[0].toFloat(), o[1].toFloat()) }
        val shot = inst.uiAutomation.takeScreenshot()!!.copy(Bitmap.Config.ARGB_8888, false)
        val width = (at[2] - at[0]).toInt(); val height = (at[3] - at[1]).toInt()
        return IntArray(width * height).also { shot.getPixels(it, 0, width, (at[0] + at[4]).toInt(), (at[1] + at[5]).toInt(), width, height) }
    }
    /** How many of a hundred pixels clearly differ, and how it all differs, for the log. */
    private class Apart(a: IntArray, b: IntArray) {
        private val by = IntArray(a.size) { i -> listOf(0, 8, 16).maxOf { abs((a[i] shr it and 0xFF) - (b[i] shr it and 0xFF)) } }
        val percent = by.count { it > CLEARLY } * 100.0 / by.size
        override fun toString() = "%.2f%% (mean %.2f, worst %d, over 4: %.2f%%)".format(percent, by.average(), by.max(), by.count { it > 4 } * 100.0 / by.size)
    }

    @Test fun aLineOrRubOutShowsUnderThePenAsItStays() = opened {
        val face = w { BagInk.faceOf(divider!!) }; val was = w { workshop.contents.label(face) }
        try {
            // Among much that is there already, by each tool in turn, and each over the ones before it.
            w {
                val inks = workshop.contents.items.filter { it.stationery.tool in BrushStyle.INK_TOOLS && it.stationery.trashedAt == null }.distinctBy { it.stationery.tool }.map { it.stationery }
                workshop.setLabel(face, LabelInk(List(160) { i -> val x = 62f + i % 40 * 1.4f; val y = 143f + i / 40 * 1.4f
                    LabelInk.Stroke(0xFF1F2A44.toInt(), 0.5f, floatArrayOf(x, y, x + 1f, y + 0.6f, x + 2f, y), inks[i % inks.size].style) }, LabelInk.Space.OBJECT)); setDecorating(true)
            }
            for ((tool, y) in listOf(ToolType.WAX to 146f, ToolType.PEN to 146f, ToolType.HIGHLIGHTER to 146f, ToolType.PENCIL to 146f, ToolType.WAX to 143.5f, ToolType.ERASER to 146f)) {
                w { hold(workshop.contents.items.first { it.stationery.tool == tool && it.stationery.trashedAt == null }.stationery.id) }; settle()
                val a = 60f to y; val b = 124f to y; val box = RectF(64f, 142.5f, 116f, 149f); val before = seen(box)
                send(MotionEvent.ACTION_DOWN, a, pen = true); moveOver(a, b, pen = true); val wet = seen(box)
                send(MotionEvent.ACTION_UP, b, pen = true); val dry = seen(box)
                val drew = Apart(before, dry); val changed = Apart(wet, dry)
                Log.i("GumPaperTest", "LINE $tool drew $drew, changed by $changed as it dried")
                assertTrue("$tool shows when the pen is up", drew.percent > 1.0)
                assertTrue("$tool changes by $changed of $drew", changed.percent < drew.percent / 10)
            }
        } finally { w { workshop.setLabel(face, was) } }
    }

    private companion object {
        /** Levels of 255 between two colours that an eye may tell apart in a thin line. */
        const val CLEARLY = 12
        const val SECOND_DOWN = MotionEvent.ACTION_POINTER_DOWN or (1 shl MotionEvent.ACTION_POINTER_INDEX_SHIFT)
        const val SECOND_UP = MotionEvent.ACTION_POINTER_UP or (1 shl MotionEvent.ACTION_POINTER_INDEX_SHIFT)
    }
}
