package app.gumpaper.app

// Spec: WU-10, NOTE-01, MARGIN-10, CREATE-08

import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Path
import android.os.SystemClock
import android.view.InputDevice
import android.view.MotionEvent
import android.view.View
import androidx.test.core.app.ActivityScenario
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import app.gumpaper.app.create.BibleSetup
import app.gumpaper.app.graph.AppGraph
import app.gumpaper.app.notebook.NotebookArt
import app.gumpaper.app.surface.LiveInk
import app.gumpaper.app.surface.WetInk
import app.gumpaper.core.Id
import app.gumpaper.core.MmRect
import app.gumpaper.core.StrokePoints
import app.gumpaper.core.cache.CacheBudget
import app.gumpaper.core.ink.StrokeInput
import app.gumpaper.core.model.BrushStyle
import app.gumpaper.core.model.ToolType
import app.gumpaper.ink.Strokes
import app.gumpaper.store.Document
import app.gumpaper.store.NotebookShelf
import app.gumpaper.text.layout.NotebookBinding
import java.util.concurrent.atomic.AtomicBoolean
import kotlin.concurrent.thread
import kotlin.math.sin
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith

/** Ink never blinks as it dries, and paper never changes as tiles are redrawn round it (owner's tablet check, 2026-12-23). */
@RunWith(AndroidJUnit4::class)
class InkDryingTest {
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

    /** A short stroke, number [i] of a quickly written line. */
    private fun dash(s: ActivityScenario<MainActivity>, i: Int) = on(s) { a ->
        val v = a.study!!.ipv
        val x0 = v.width * (0.3f + 0.03f * i); val y0 = v.height * 0.5f
        val props = arrayOf(MotionEvent.PointerProperties().apply { id = 0; toolType = MotionEvent.TOOL_TYPE_STYLUS })
        val t0 = SystemClock.uptimeMillis()
        for (n in 0..8) {
            val c = MotionEvent.PointerCoords().apply { x = x0 + n * 3f; y = y0 + 12f * sin(n / 2f); pressure = 0.6f; size = 0.01f }
            val action = when (n) { 0 -> MotionEvent.ACTION_DOWN; 8 -> MotionEvent.ACTION_UP; else -> MotionEvent.ACTION_MOVE }
            val e = MotionEvent.obtain(t0, t0 + n * 6L, action, 1, props, arrayOf(c), 0, 0, 1f, 1f, 0, 0, InputDevice.SOURCE_STYLUS, 0)
            v.dispatchTouchEvent(e); e.recycle()
        }
    }

    /** Writes quickly and returns, for each stroke kept, whether it was still on show just then. */
    private fun shownWhenKept(s: ActivityScenario<MainActivity>, doc: Document, live: LiveInk): List<Boolean> {
        val shown = ArrayList<Boolean>()
        val ink = on(s) { it.study!!.ipv }
        val watch = Document.Listener { surface, _ -> shown += live.drawsOn(surface) || ink.getFinishedStrokes().isNotEmpty() }
        val reader = AppGraph.get(inst.targetContext).reader
        on(s) { a ->
            // A pen Ink's own wet layer draws, as most are.
            a.study!!.hand.pickFromBag(a.study!!.bag.workshopContents().items.first { i -> (i.stationery.style?.let(reader::look) as? BrushStyle)?.let { it.tool == ToolType.PEN && !it.texturedEdges } == true })
            doc.addListener(watch)
        }
        for (i in 0 until STROKES) { dash(s, i); Thread.sleep(30) }
        waitFor("strokes kept") { on(s) { shown.size >= STROKES } }
        return on(s) { doc.removeListener(watch); shown.toList() }
    }

    @Test fun quickStrokesStayOnShowUntilDry() {
        val graph = AppGraph.get(inst.targetContext)
        if (BibleSetup.firstBible(graph) == null) graph.onSaveThread { BibleSetup.importAndBind(graph, SamplePackage.files) { _, _ -> } }
        graph.onSaveThread { s -> s.db.exec("DELETE FROM meta WHERE key LIKE 'study.notebook.%'") }
        val book = graph.onSaveThread { store ->
            val d = NotebookShelf.newDraft(store, BibleSetup.firstBible(graph)!!.bag, NotebookBinding(), System.currentTimeMillis(), Id::new)
            NotebookShelf.bind(store, d.id, System.currentTimeMillis(), Id::new); d
        }
        try {
            ActivityScenario.launch(MainActivity::class.java).use { s ->
                waitFor("study screen") { on(s) { it.study != null } }
                on(s) { a -> a.study!!.openNotebook(book); true }
                waitFor("tiles") { on(s) { a -> a.study!!.notebook!!.view.let { it.tiles.busy == 0 && it.pxPerMm > 0f } } }
                val (doc, live) = on(s) { a -> a.study!!.notebook!!.let { it.doc to it.view.live } }
                assertTrue("in a notebook", shownWhenKept(s, doc, live).all { it })
                assertTrue("nothing is left in Ink's own layer", on(s) { a -> a.study!!.ipv.getFinishedStrokes().isEmpty() })
                // A notebook that has closed lets go of the ink view too.
                on(s) { a -> a.study!!.closeNotebook(); true }
                Thread.sleep(300)
                val (bible, page) = on(s) { a -> a.study!!.let { it.doc to it.page.live } }
                assertTrue("in the Bible afterwards", shownWhenKept(s, bible, page).all { it })
                on(s) { a -> repeat(STROKES) { a.study!!.undo() }; true }
            }
        } finally {
            graph.onSaveThread { s -> s.db.exec("DELETE FROM meta WHERE key LIKE 'study.notebook.%'"); s.disposeBook(book.id) }
        }
    }

    /** Ink drawn into the dead space beside a clipping does not show while it dries. */
    @Test fun dryingInkKeepsInsideTheWritingArea() {
        val style = BrushStyle(ToolType.PEN, Color.BLACK, 2f)
        val surface = Id.new()
        val n = 40
        val xs = FloatArray(n) { 2f + it }
        val stroke = Strokes.build(style, StrokePoints(xs, FloatArray(n) { 10f }, FloatArray(n) { 0.5f }, IntArray(n) { it * 8 }))
        val input = StrokeInput(DoubleArray(n) { xs[it].toDouble() }, DoubleArray(n) { 10.0 }, FloatArray(n) { 0.5f }, IntArray(n) { it * 8 })
        inst.runOnMainSync {
            val live = LiveInk(View(inst.targetContext), Strokes.MeshCache(CacheBudget(1L shl 20)), null)
            // The writing area begins at 20 mm.
            live.holdWet(WetInk.finished(surface, style, input, stroke).apply { clip = Path().apply { addRect(20f, 0f, 100f, 100f, Path.Direction.CW) } })
            val b = Bitmap.createBitmap(200, 80, Bitmap.Config.ARGB_8888).apply { eraseColor(Color.WHITE) }
            live.draw(Canvas(b), surface, 4f, 0.0, 0.0, emptyList())
            assertEquals("beside the writing area", Color.WHITE, b.getPixel(40, 40))
            assertEquals("in the writing area", Color.BLACK, b.getPixel(120, 40))
            live.release()
        }
    }

    /** Tiles of several densities are drawn at once: each keeps its own line width (the thick lines in the notebook). */
    @Test fun ruledLinesKeepTheirWidthWhileOtherTilesAreDrawn() {
        val art = NotebookArt(NotebookBinding.dark())
        val local = MmRect(64.0, 64.0, 128.0, 128.0)
        fun tile(px: Double): Bitmap {
            val b = Bitmap.createBitmap((64 * px).toInt(), (64 * px).toInt(), Bitmap.Config.ARGB_8888)
            val c = Canvas(b); c.scale(px.toFloat(), px.toFloat()); c.translate(-64f, -64f)
            art.drawPaper(c, local, px)
            return b
        }
        val alone = tile(8.0)
        val stop = AtomicBoolean(false)
        val others = List(2) { thread { while (!stop.get()) tile(2.0).recycle() } }
        try {
            var wrong = 0
            repeat(300) { val t = tile(8.0); if (!t.sameAs(alone)) wrong++; t.recycle() }
            assertEquals("tiles whose lines changed", 0, wrong)
        } finally { stop.set(true); others.forEach { it.join() } }
    }

    private companion object { const val STROKES = 8 }
}
