package app.gumpaper.app

// Spec: TOOL-10, AC-49

import android.os.SystemClock
import android.view.InputDevice
import android.view.MotionEvent
import android.view.MotionEvent.PointerCoords
import android.view.MotionEvent.PointerProperties
import androidx.test.core.app.ActivityScenario
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import app.gumpaper.app.create.BibleSetup
import app.gumpaper.app.graph.AppGraph
import app.gumpaper.app.surface.Pen
import app.gumpaper.core.MmRect
import app.gumpaper.core.StrokeCodec
import app.gumpaper.core.model.BrushStyle
import app.gumpaper.core.model.ToolType
import kotlin.math.abs
import kotlin.math.hypot
import kotlin.math.sqrt
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith

/** A trembling, glitching pen on the page, from the touch screen to the stored ink, with every tool that writes. */
@RunWith(AndroidJUnit4::class)
class SmoothingTest {
    private val inst = InstrumentationRegistry.getInstrumentation()
    private val everywhere = MmRect(-1e5, -1e5, 1e5, 1e5)

    private fun <T> on(s: ActivityScenario<MainActivity>, f: (MainActivity) -> T): T {
        var r: Result<T>? = null
        s.onActivity { a -> r = runCatching { f(a) } }
        return r!!.getOrThrow()
    }

    private fun waitFor(what: String, timeoutMs: Long = 20_000, cond: () -> Boolean) {
        val end = SystemClock.uptimeMillis() + timeoutMs
        while (SystemClock.uptimeMillis() < end) { if (cond()) return; Thread.sleep(50) }
        throw AssertionError("timed out waiting for $what")
    }

    /** Where the pen reports to be at each of its [POINTS] points, [k] pixels to the millimetre: level, trembling, and once far away. */
    private fun report(i: Int, x0: Float, y0: Float, k: Float): Pair<Float, Float> {
        val tremble = if (i == 0 || i == POINTS - 1) 0f else if (i % 2 == 0) TREMBLE else -TREMBLE
        val jump = if (i == POINTS / 2) 25f else 0f
        return x0 + (i * 0.2f + jump) * k to y0 + (tremble + jump) * k
    }

    /** One stroke, 4 ms from point to point, two to an event as a fast pen's are. */
    private fun write(a: MainActivity, x0: Float, y0: Float, k: Float) {
        val v = a.study!!.ipv
        val who = arrayOf(PointerProperties().apply { id = 0; toolType = MotionEvent.TOOL_TYPE_STYLUS })
        val t0 = SystemClock.uptimeMillis()
        fun at(i: Int) = arrayOf(PointerCoords().apply { val (px, py) = report(i, x0, y0, k); x = px; y = py; pressure = 0.5f; size = 0.01f })
        fun event(i: Int, action: Int) = MotionEvent.obtain(t0, t0 + i * 4L, action, 1, who, at(i), 0, 0, 1f, 1f, 0, 0, InputDevice.SOURCE_STYLUS, 0)
        fun send(e: MotionEvent) { v.dispatchTouchEvent(e); e.recycle() }
        send(event(0, MotionEvent.ACTION_DOWN))
        for (i in 1 until POINTS - 1 step 2) send(event(i, MotionEvent.ACTION_MOVE).apply { if (i + 1 < POINTS - 1) addBatch(t0 + (i + 1) * 4L, at(i + 1), 0) })
        send(event(POINTS - 1, MotionEvent.ACTION_UP))
    }

    @Test fun everyToolCalmsTheLineAndDropsTheJump() {
        val graph = AppGraph.get(inst.targetContext)
        if (BibleSetup.firstBible(graph) == null) graph.onSaveThread { BibleSetup.importAndBind(graph, SamplePackage.files) { _, _ -> } }
        graph.onSaveThread { s -> s.db.exec("DELETE FROM meta WHERE key LIKE 'study.notebook.%'") }
        ActivityScenario.launch(MainActivity::class.java).use { s ->
            waitFor("study screen") { on(s) { it.study != null } }
            waitFor("tiles") { on(s) { a -> a.study!!.page.let { it.tiles.busy == 0 && it.pxPerMm > 0f && it.width > 0 } } }
            fun strokes() = on(s) { a -> a.study!!.let { st -> st.doc.inkIn(st.page.surface!!, everywhere).map { it.portion } } }
            val k = on(s) { it.resources.displayMetrics.xdpi / 25.4f }
            var made = 0
            try {
                for (tool in listOf(ToolType.PEN, ToolType.PENCIL, ToolType.HIGHLIGHTER, ToolType.WAX)) for (smoothing in listOf(0f, BrushStyle.LIGHT_SMOOTHING)) {
                    val known = strokes().mapTo(HashSet()) { it.id }
                    val (x0, y0) = on(s) { a ->
                        val st = a.study!!; val c = st.table.bagTools.contents
                        st.hand.pickFromBag((c.quickSlots + c.items).first { it.stationery.tool == tool && it.stationery.trashedAt == null })
                        val pen = st.input.pen!!
                        st.input.pen = Pen(pen.style.copy(smoothing = smoothing), pen.styleId)
                        val at = st.ipv.width * 0.3f to st.ipv.height * (0.3f + 0.05f * made)
                        write(a, at.first, at.second, k); at
                    }
                    waitFor("$tool kept") { strokes().any { it.id !in known } }; made++
                    // Back to millimetres of glass from where the stroke began.
                    val (left, top, scale) = on(s) { a -> a.study!!.page.let { p -> Triple((x0 - p.left) / p.pxPerMm + p.ox, (y0 - p.top) / p.pxPerMm + p.oy, p.pxPerMm / k) } }
                    val line = strokes().filter { it.id !in known }.flatMap { ink -> StrokeCodec.decode(ink.points).let { p ->
                        p.xs.indices.map { i -> (p.xs[i] + ink.origin.x - left) * scale to (p.ys[i] + ink.origin.y - top) * scale } } }
                    val far = line.maxOf { abs(it.second) }
                    if (smoothing == 0f) { assertTrue("$tool as the pen says, jump and all: $far", far > 20); continue }
                    assertTrue("$tool drops the jump: $far", far < TREMBLE + 0.01)
                    // Beside the dropped point two like shakes follow each other, so one point alone may stray more.
                    val calm = sqrt(line.drop(10).dropLast(2).map { it.second * it.second }.average())
                    assertTrue("$tool calms the trembling of $TREMBLE mm: $calm", calm < TREMBLE * 0.5)
                    val end = line.maxByOrNull { it.first }!!
                    assertEquals("$tool ends where the pen lifts", 0.0, hypot(end.first - (POINTS - 1) * 0.2, end.second), 0.05)
                }
            } finally { on(s) { a -> repeat(made) { a.study!!.table.doc.undo() } } }
        }
    }

    private companion object { const val POINTS = 81; const val TREMBLE = 0.12f }
}
