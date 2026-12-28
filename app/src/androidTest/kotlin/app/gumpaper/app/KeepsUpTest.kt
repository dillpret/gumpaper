package app.gumpaper.app

// Spec: PERF-01, PERF-02, PERF-11

import android.graphics.Bitmap
import android.graphics.Canvas
import android.os.Handler
import android.os.HandlerThread
import android.os.SystemClock
import android.util.Log
import android.view.FrameMetrics
import android.view.InputDevice
import android.view.MotionEvent
import android.view.View
import android.view.Window
import androidx.ink.rendering.android.canvas.CanvasStrokeRenderer
import androidx.test.core.app.ActivityScenario
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import app.gumpaper.core.Id
import app.gumpaper.core.StrokePoints
import app.gumpaper.core.model.BrushStyle
import app.gumpaper.core.model.ToolType
import app.gumpaper.ink.Strokes
import app.gumpaper.store.NotebookShelf
import app.gumpaper.text.layout.NotebookBinding
import java.util.Collections
import kotlin.math.sin
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class KeepsUpTest {
    private val inst = InstrumentationRegistry.getInstrumentation()
    private fun <T> on(s: ActivityScenario<MainActivity>, f: (MainActivity) -> T): T { var r: T? = null; s.onActivity { r = f(it) }; return r!! }
    private fun waitFor(what: String, timeoutMs: Long = 60_000, cond: () -> Boolean) {
        val end = SystemClock.uptimeMillis() + timeoutMs
        while (SystemClock.uptimeMillis() < end) { if (cond()) return; Thread.sleep(50) }
        throw AssertionError("timed out waiting for $what")
    }
    private class F(val ui: Double, val sync: Double, val issue: Double, val total: Double)
    private val thread = HandlerThread("frames").apply { start() }
    private fun log(s: String) { Log.i("GumPaperTest", "KEEPS $s") }
    private fun med(l: List<Double>) = l.sorted().let { if (it.isEmpty()) -1.0 else it[it.size / 2] }

    private fun ev(t0: Long, t: Long, action: Int, x: Float, y: Float, pen: Boolean): MotionEvent = MotionEvent.obtain(t0, t, action, 1,
        arrayOf(MotionEvent.PointerProperties().apply { id = 0; toolType = if (pen) MotionEvent.TOOL_TYPE_STYLUS else MotionEvent.TOOL_TYPE_FINGER }),
        arrayOf(MotionEvent.PointerCoords().apply { this.x = x; this.y = y; pressure = 0.5f; size = 0.01f }), 0, 0, 1f, 1f, 0, 0, if (pen) InputDevice.SOURCE_STYLUS else InputDevice.SOURCE_TOUCHSCREEN, 0)

    private fun pace(s: ActivityScenario<MainActivity>, what: String, view: (MainActivity) -> View, pts: List<Pair<Float, Float>>, pen: Boolean = true, hold: Long = 0) {
        val frames = Collections.synchronizedList(ArrayList<F>())
        val l = Window.OnFrameMetricsAvailableListener { _, m, _ -> fun g(i: Int) = m.getMetric(i) / 1e6
            frames += F(g(FrameMetrics.INPUT_HANDLING_DURATION) + g(FrameMetrics.ANIMATION_DURATION) + g(FrameMetrics.LAYOUT_MEASURE_DURATION) + g(FrameMetrics.DRAW_DURATION), g(FrameMetrics.SYNC_DURATION), g(FrameMetrics.COMMAND_ISSUE_DURATION), g(FrameMetrics.TOTAL_DURATION)) }
        val v = on(s) { a -> a.window.addOnFrameMetricsAvailableListener(l, Handler(thread.looper)); view(a) }
        val moves = Collections.synchronizedList(ArrayList<Double>())
        val t0 = SystemClock.uptimeMillis()
        inst.runOnMainSync { v.dispatchTouchEvent(ev(t0, t0, MotionEvent.ACTION_DOWN, pts[0].first, pts[0].second, pen)) }
        Thread.sleep(maxOf(8, hold)); frames.clear()
        var next = SystemClock.uptimeMillis(); val h = Handler(v.context.mainLooper)
        for ((x, y) in pts.drop(1)) { next += 8; val t = next
            h.post { val n = System.nanoTime(); v.dispatchTouchEvent(ev(t0, t, MotionEvent.ACTION_MOVE, x, y, pen)); moves += (System.nanoTime() - n) / 1e6 }
            Thread.sleep((next - SystemClock.uptimeMillis()).coerceAtLeast(0)) }
        inst.runOnMainSync {}; val late = SystemClock.uptimeMillis() - next
        val f = ArrayList(frames)
        inst.runOnMainSync { v.dispatchTouchEvent(ev(t0, SystemClock.uptimeMillis(), MotionEvent.ACTION_UP, pts.last().first, pts.last().second, pen)) }
        on(s) { a -> a.window.removeOnFrameMetricsAvailableListener(l); true }
        fun q(i: Int, g: (F) -> Double) = med(f.subList(f.size * i / 4, f.size * (i + 1) / 4).map(g))
        fun mq(i: Int) = med(moves.subList(moves.size * i / 4, moves.size * (i + 1) / 4))
        log("%-26s frames %3d move %.2f>%.2f ui %.1f>%.1f sync %.1f>%.1f issue %.1f>%.1f total %.0f>%.0f late %d".format(what, f.size, mq(0), mq(3), q(0) { it.ui }, q(3) { it.ui }, q(0) { it.sync }, q(3) { it.sync }, q(0) { it.issue }, q(3) { it.issue }, q(0) { it.total }, q(3) { it.total }, late))
        Thread.sleep(700)
    }

    private fun loops(w: Float, h: Float, n: Int) = (0 until n).map { i -> val r = i / 200; val c = i % 200; (w * 0.3f + w * 0.4f * c / 200) to (h * 0.25f + r * 40f + 12f * sin(i * 0.5f)) }

    @Test fun build() {
        val r = CanvasStrokeRenderer.create(); val b = Bitmap.createBitmap(1200, 800, Bitmap.Config.ARGB_8888)
        for (tool in listOf(ToolType.PEN, ToolType.HIGHLIGHTER)) for (n in listOf(100, 400, 1600)) {
            val st = BrushStyle(tool, 0xFFE0C040.toInt(), if (tool == ToolType.PEN) 0.5f else 4f, opacity = 0.5f)
            val p = loops(100f, 60f, n).map { (x, y) -> x to y * 0.1f + 5f }
            val pts = StrokePoints(FloatArray(n) { p[it].first }, FloatArray(n) { p[it].second }, FloatArray(n) { 0.5f }, IntArray(n) { it * 4 })
            repeat(20) { Strokes.build(st, pts) }
            val t = System.nanoTime(); repeat(20) { Strokes.build(st, pts) }; val u = System.nanoTime()
            repeat(20) { val c = Canvas(b); c.scale(10f, 10f); r.draw(c, Strokes.build(st, pts), c.matrix) }; val w = System.nanoTime()
            log("build $tool $n points %.2f ms, with software drawing %.2f".format((u - t) / 20e6, (w - u) / 20e6))
        }
    }

    @Test fun tools() {
        val graph = AppGraph.get(inst.targetContext)
        if (BibleSetup.firstBible(graph) == null) graph.onSaveThread { BibleSetup.importAndBind(graph, SamplePackage.files) { _, _ -> } }
        graph.onSaveThread { s -> s.db.exec("DELETE FROM meta WHERE key LIKE 'study.notebook.%'") }
        val bag = BibleSetup.firstBible(graph)!!.bag
        val book = graph.onSaveThread { s -> val d = NotebookShelf.newDraft(s, bag, NotebookBinding(), System.currentTimeMillis(), Id::new); NotebookShelf.bind(s, d.id, System.currentTimeMillis(), Id::new); d }
        ActivityScenario.launch(MainActivity::class.java).use { s ->
            waitFor("study") { on(s) { it.study != null && it.study!!.width > 0 } }
            on(s) { a -> a.study!!.openNotebook(book); true }
            waitFor("notebook") { on(s) { a -> a.study!!.notebook?.view?.let { it.tiles.busy == 0 && it.pxPerMm > 0f } == true } }
            val (w, h) = on(s) { a -> a.study!!.notebook!!.view.let { it.width.toFloat() to it.height.toFloat() } }
            val seen = HashSet<String>(); val view = { a: MainActivity -> a.study!!.ipv as View }
            val items = on(s) { a -> a.study!!.bag.workshopContents().items.filter { it.stationery.tool in BrushStyle.INK_TOOLS } }
            for (i in items) {
                val st = on(s) { a -> a.study!!.page.style(i.stationery.style!!) }
                val key = "${st.tool} edge=${st.texturedEdges} fleck=${st.finish.flecked}"; if (!seen.add(key)) continue
                on(s) { a -> a.study!!.hand.pickFromBag(i); true }; Thread.sleep(300)
                if (seen.size == 1) pace(s, "warm", view, loops(w, h, 200))
                pace(s, key, view, loops(w, h, 1200)); on(s) { a -> a.study!!.undo(); true }; Thread.sleep(500)
            }
            on(s) { a -> a.study!!.hand.selectPen(); true }
            repeat(3) { pace(s, "plain pen, inked page", view, loops(w, h, 400)) }
            on(s) { a -> a.study!!.hand.selectEraser(); true }
            pace(s, "eraser", view, loops(w, h, 800))
            val roll = on(s) { a -> a.study!!.bag.workshopContents().items.first { it.stationery.tool == ToolType.TAPE } }
            on(s) { a -> a.study!!.hand.pickFromBag(roll); true }
            pace(s, "tape", view, (0..200).map { w * .3f + w * .4f * it / 200 to h * .6f })
            pace(s, "scroll", view, (0..200).map { w * .5f to h * .9f - it * 3f }, pen = false)
        }
        graph.onSaveThread { st -> graph.saves.flush(); st.setMeta("study.notebook.${BibleSetup.firstBible(graph)!!.id}", ""); st.disposeBook(book.id) }
    }
}
