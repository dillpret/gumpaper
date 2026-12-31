package app.gumpaper.app

// Spec: PERF-01, PERF-05

import android.os.Handler
import android.os.HandlerThread
import android.os.SystemClock
import android.util.Log
import android.view.FrameMetrics
import android.view.InputDevice
import android.view.MotionEvent
import android.view.Window
import androidx.test.core.app.ActivityScenario
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import app.gumpaper.app.create.BibleSetup
import app.gumpaper.app.graph.AppGraph
import app.gumpaper.app.surface.Rehearsal
import app.gumpaper.core.model.ToolType
import java.util.Collections
import kotlin.math.sin
import org.junit.Test
import org.junit.runner.RunWith

/** How long Android's drawing thread takes over the first strokes of each ink. Logs FIRST lines; `-e rehearse off` goes without [Rehearsal]. */
@RunWith(AndroidJUnit4::class)
class FirstStrokeTest {
    private val inst = InstrumentationRegistry.getInstrumentation()
    private val graph by lazy { AppGraph.get(inst.targetContext) }
    private fun <T> on(s: ActivityScenario<MainActivity>, f: (MainActivity) -> T): T { var r: T? = null; s.onActivity { r = f(it) }; return r!! }

    @Test fun firstStrokes() {
        Rehearsal.on = InstrumentationRegistry.getArguments().getString("rehearse") != "off"
        if (BibleSetup.firstBible(graph) == null) graph.onSaveThread { BibleSetup.importAndBind(graph, SamplePackage.files) { _, _ -> } }
        val issue = Collections.synchronizedList(ArrayList<Double>())
        val desk = Handler(HandlerThread("first").apply { start() }.looper)
        ActivityScenario.launch(MainActivity::class.java).use { s ->
            val end = SystemClock.uptimeMillis() + 60_000
            while (SystemClock.uptimeMillis() < end && !on(s) { it.study != null && it.study!!.page.pxPerMm > 0f }) Thread.sleep(100)
            Thread.sleep(4000)
            on(s) { it.window.addOnFrameMetricsAvailableListener(Window.OnFrameMetricsAvailableListener { _, m, _ -> issue += m.getMetric(FrameMetrics.COMMAND_ISSUE_DURATION) / 1e6 }, desk); true }
            for (tool in listOf(ToolType.WAX, ToolType.HIGHLIGHTER, ToolType.PENCIL)) {
                on(s) { a -> a.study!!.let { st -> st.hand.pickFromBag(st.bag.workshopContents().items.first { it.stationery.tool == tool }) }; true }
                Thread.sleep(2000)
                repeat(3) { n ->
                    issue.clear()
                    val v = on(s) { it.study!!.ipv }; val w = v.width; val h = v.height; val t0 = SystemClock.uptimeMillis()
                    fun send(action: Int, i: Int) = inst.runOnMainSync {
                        v.dispatchTouchEvent(MotionEvent.obtain(t0, t0 + i * 8L, action, 1, arrayOf(MotionEvent.PointerProperties().apply { id = 0; toolType = MotionEvent.TOOL_TYPE_STYLUS }),
                            arrayOf(MotionEvent.PointerCoords().apply { x = w * .2f + i * 5f; y = h * .5f + n * 40 + 25 * sin(i / 8f); pressure = .5f; size = .01f }), 0, 0, 1f, 1f, 0, 0, InputDevice.SOURCE_STYLUS, 0))
                    }
                    send(MotionEvent.ACTION_DOWN, 0)
                    for (i in 1..90) { send(MotionEvent.ACTION_MOVE, i); Thread.sleep(6) }
                    send(MotionEvent.ACTION_UP, 91); Thread.sleep(900)
                    val l = issue.toList()
                    Log.i("GumPaperTest", "FIRST ${if (Rehearsal.on) "rehearsed" else "cold"} $tool stroke ${n + 1}: frames ${l.size}, drawing thread middle %.1f, slowest %s".format(l.sorted().let { if (it.isEmpty()) 0.0 else it[it.size / 2] }, l.sortedDescending().take(5).joinToString { "%.1f".format(it) }))
                }
            }
        }
    }

    /** What opening a pen's bench costs: the call itself, and the slowest frames of the half second after it. The first time counts most. */
    @Test fun aBenchOpens() {
        if (BibleSetup.firstBible(graph) == null) graph.onSaveThread { BibleSetup.importAndBind(graph, SamplePackage.files) { _, _ -> } }
        val total = Collections.synchronizedList(ArrayList<Double>())
        val desk = Handler(HandlerThread("bench").apply { start() }.looper)
        ActivityScenario.launch(MainActivity::class.java).use { s ->
            val end = SystemClock.uptimeMillis() + 60_000
            while (SystemClock.uptimeMillis() < end && !on(s) { it.study != null && it.study!!.page.pxPerMm > 0f }) Thread.sleep(100)
            Thread.sleep(4000)
            on(s) { a -> a.study!!.bag.openWorkshop(); true }; Thread.sleep(2500)
            on(s) { it.window.addOnFrameMetricsAvailableListener(Window.OnFrameMetricsAvailableListener { _, m, _ -> total += m.getMetric(FrameMetrics.TOTAL_DURATION) / 1e6 }, desk); true }
            repeat(3) { n ->
                total.clear()
                val call = on(s) { a ->
                    val w = a.study!!.bag.workshop!!; val pen = w.workshop.contents.items.first { it.stationery.tool == ToolType.PEN && it.stationery.keepsake == null }.stationery.id
                    val t = SystemClock.elapsedRealtimeNanos(); w.openBench(pen); (SystemClock.elapsedRealtimeNanos() - t) / 1e6
                }
                Thread.sleep(1200)
                Log.i("GumPaperTest", "FIRST bench opened ${n + 1}: call %.1f, slowest frames %s".format(call, total.toList().sortedDescending().take(4).joinToString { "%.1f".format(it) }))
                on(s) { a -> a.study!!.bag.workshop!!.closeBench(); true }; Thread.sleep(500)
            }
            on(s) { a -> a.study!!.bag.closeWorkshop(); true }
        }
    }
}
