package app.gumpaper.app

// Spec: BAG-11, OBJECT-08, PERF-04, SAFE-03

import android.graphics.Bitmap
import android.os.SystemClock
import android.view.InputDevice
import android.view.MotionEvent
import android.view.View
import android.view.ViewGroup
import android.widget.SeekBar
import androidx.test.core.app.ActivityScenario
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import app.gumpaper.app.create.BibleSetup
import app.gumpaper.app.graph.AppGraph
import app.gumpaper.app.notebook.NotebookView
import app.gumpaper.app.surface.Pen
import app.gumpaper.core.Id
import app.gumpaper.core.MmRect
import app.gumpaper.core.model.BrushStyle
import app.gumpaper.core.tiles.TileGrid
import app.gumpaper.core.tiles.TileKey
import app.gumpaper.store.NotebookShelf
import app.gumpaper.text.layout.NotebookBinding
import kotlin.math.abs
import kotlin.math.sin
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith

/** The eraser keeps up with the pen, and is the size it was set to wherever it is used (owner, 2026-12-25). */
@RunWith(AndroidJUnit4::class)
class EraserTest {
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

    /** Moves the pen through [pts], on the screen; [lift] false leaves it down. */
    private fun pen(s: ActivityScenario<MainActivity>, pts: List<Pair<Float, Float>>, lift: Boolean = true) = on(s) { a ->
        val v = a.study!!.ipv
        val props = arrayOf(MotionEvent.PointerProperties().apply { id = 0; toolType = MotionEvent.TOOL_TYPE_STYLUS })
        val t0 = SystemClock.uptimeMillis()
        val steps = pts.mapIndexed { i, p -> (if (i == 0) MotionEvent.ACTION_DOWN else MotionEvent.ACTION_MOVE) to p } + if (lift) listOf(MotionEvent.ACTION_UP to pts.last()) else emptyList()
        steps.forEachIndexed { i, (action, p) ->
            val c = MotionEvent.PointerCoords().apply { x = p.first; y = p.second; pressure = 0.6f; size = 0.01f }
            val e = MotionEvent.obtain(t0, t0 + i * 6L, action, 1, props, arrayOf(c), 0, 0, 1f, 1f, 0, 0, InputDevice.SOURCE_STYLUS, 0)
            v.dispatchTouchEvent(e); e.recycle()
        }
        true
    }

    private fun slider(v: View): SeekBar? = v as? SeekBar ?: (v as? ViewGroup)?.let { g -> (0 until g.childCount).firstNotNullOfOrNull { slider(g.getChildAt(it)) } }

    /** Runs [f] in a new notebook, on its first page. */
    private fun inNotebook(f: (ActivityScenario<MainActivity>, () -> NotebookView) -> Unit) {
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
                var view: NotebookView? = null
                on(s) { a -> view = a.study!!.notebook!!.view; true }
                waitFor("tiles") { on(s) { view!!.let { it.tiles.busy == 0 && it.pxPerMm > 0f } } }
                f(s) { view!! }
            }
        } finally {
            graph.onSaveThread { s -> s.db.exec("DELETE FROM meta WHERE key LIKE 'study.notebook.%'"); s.disposeBook(book.id) }
        }
    }

    /** The widest gap in the ink of the first page, in screen pixels. */
    private fun gap(a: MainActivity): Double {
        val n = a.study!!.notebook!!
        val at = n.doc.inkIn(n.pages.all[0].id, EVERYWHERE).map { it.portion.bounds }.sortedBy { it.minX }
        return at.zipWithNext { l, r -> r.minX - l.maxX }.max() * n.view.pxPerMm
    }

    @Test fun theSizeSetHoldsInANotebookAlreadyOpen() = inNotebook { s, view ->
        val was = on(s) { a -> a.study!!.input.eraserRadiusPx }
        try {
            val (w, y) = on(s) { view().width.toFloat() to view().height * 0.5f }
            val gaps = listOf(6, 40).map { radius ->
                on(s) { a -> a.study!!.hand.selectPen(); true }
                pen(s, (0..60).map { w * (0.35f + 0.3f * it / 60) to y })
                waitFor("the line kept") { on(s) { a -> a.study!!.notebook!!.let { n -> n.doc.inkIn(n.pages.all[0].id, EVERYWHERE).size == 1 } } }
                on(s) { a ->
                    val hand = a.study!!.hand
                    hand.selectEraser(); hand.offerEraserSizes()
                    slider(hand.eraserPopup!!.contentView)!!.progress = radius - 6
                    hand.eraserPopup!!.dismiss(); true
                }
                pen(s, listOf(w * 0.5f to y, w * 0.5f to y))
                on(s) { a -> val g = gap(a); a.study!!.undo(); a.study!!.undo(); g }.also { waitFor("tiles") { on(s) { view().tiles.busy == 0 } } }
            }
            // The pieces' ends are rounded and cut on a fine grid.
            assertEquals("a small eraser", 12.0, gaps[0], 6.0)
            assertEquals("a large one", 80.0, gaps[1], 6.0)
        } finally { on(s) { a -> a.study!!.input.eraserRadiusPx = was; true } }
    }

    /** After the first word on a tile only where the next ones went is drawn again, and the page looks as if all of it had been. */
    @Test fun writingOnAFullTileLooksTheSameAsAllOfItDrawnAgain() = inNotebook { s, view ->
        val (w, h) = on(s) { view().width.toFloat() to view().height.toFloat() }
        val key = on(s) { a ->
            val v = view(); val (x, y) = v.pageScreen(0, 0.0, 0.0); val level = TileGrid.levelFor(v.pxPerMm.toDouble()); val size = TileGrid.mmSize(level)
            TileKey(a.study!!.notebook!!.pages.all[0].id, level, ((w * 0.5f - x) / v.pxPerMm / size).toInt(), ((h * 0.45f - y) / v.pxPerMm / size).toInt())
        }
        val (x0, y0, side) = on(s) { view().pageScreen(0, key.rect.minX, key.rect.minY).let { (x, y) -> Triple(x, y, (key.rect.width * view().pxPerMm).toFloat()) } }
        fun tile(): Bitmap = on(s) { view().tiles.get(key)!!.bitmap.copy(Bitmap.Config.ARGB_8888, false) }
        fun settled() = waitFor("the tile") { on(s) { a -> a.study!!.notebook!!.view.let { it.invalidate(); !it.live.wetAnywhere && it.tiles.busy == 0 && it.tiles.isFresh(key) } } }
        val inks = on(s) { a -> a.study!!.bag.workshopContents().items.filter { it.stationery.tool in BrushStyle.INK_TOOLS }.distinctBy { it.stationery.tool } }
        var strokes = 0
        for (round in 0..2) for ((i, ink) in inks.withIndex()) {
            on(s) { a -> a.study!!.hand.pickFromBag(ink); true }
            // Lines that cross those before them, and the tile's edges.
            val y = y0 + side * (0.15f + 0.6f * ((round * inks.size + i) % 7) / 7f)
            pen(s, (0..60).map { (x0 + side * (0.1f + 0.35f * round + 0.6f * it / 60)) to y + side * 0.2f * sin(it / 5f) })
            strokes++
            waitFor("stroke $strokes kept") { on(s) { a -> a.study!!.notebook!!.let { n -> n.doc.inkIn(n.pages.all[0].id, EVERYWHERE).size >= strokes } } }
            settled()
        }
        val mended = tile()
        on(s) { view().tiles.invalidate(key.surface, key.rect); true }
        settled()
        val whole = tile()
        assertTrue("written on", on(s) { true } && (0 until 512 * 512).count { whole.getPixel(it % 512, it / 512) != whole.getPixel(0, 0) } > 5_000)
        assertEquals("pixels that change when all of it is drawn", 0, differ(mended, whole))
        // Taking a stroke back draws again only where it was, too.
        on(s) { a -> a.study!!.undo(); true }; Thread.sleep(200); settled()
        val back = tile()
        on(s) { view().tiles.invalidate(key.surface, key.rect); true }; settled()
        assertEquals("after undo", 0, differ(back, tile()))
    }

    /** While the eraser is down only the part it touched is drawn again, and the page looks as if all of it had been. */
    @Test fun rubbingOutShowsWhileThePenIsDown() = rubbingOutShows(BrushStyle.LIGHT_SMOOTHING)
    @Test fun rubbingOutUnsmoothedInkShowsToo() = rubbingOutShows(0f)

    private fun rubbingOutShows(smoothing: Float) = inNotebook { s, view ->
        val (w, h) = on(s) { view().width.toFloat() to view().height.toFloat() }
        on(s) { a -> a.study!!.hand.selectPen(); a.study!!.input.eraserRadiusPx = 12f
            val hand = a.study!!.notebook!!.input; hand.pen = hand.pen!!.let { Pen(it.style.copy(smoothing = smoothing), it.styleId, it.keepsake) }; true }
        for (r in 0 until 6) pen(s, (0..120).map { w * (0.3f + 0.4f * it / 120) to h * (0.4f + 0.03f * r) + 10f * sin(it / 3f) })
        waitFor("lines kept") { on(s) { a -> a.study!!.notebook!!.let { n -> n.doc.inkIn(n.pages.all[0].id, EVERYWHERE).size == 6 } } }
        Thread.sleep(300)
        waitFor("tiles") { on(s) { view().let { it.invalidate(); it.tiles.busy == 0 } } }
        val key = on(s) { a ->
            val v = view(); val (x, y) = v.pageScreen(0, 0.0, 0.0); val level = TileGrid.levelFor(v.pxPerMm.toDouble()); val size = TileGrid.mmSize(level)
            TileKey(a.study!!.notebook!!.pages.all[0].id, level, ((w * 0.5f - x) / v.pxPerMm / size).toInt(), ((h * 0.45f - y) / v.pxPerMm / size).toInt())
        }
        fun tile(): Bitmap = on(s) { view().tiles.get(key)!!.bitmap.copy(Bitmap.Config.ARGB_8888, false) }
        fun fresh() = on(s) { view().let { it.invalidate(); it.tiles.busy == 0 && it.tiles.isFresh(key) } }
        waitFor("the tile") { fresh() }
        val before = tile()
        on(s) { a -> a.study!!.hand.selectEraser(); true }
        val bit = on(s) { view().pageScreen(0, key.rect.minX, key.rect.minY).let { (x, _) -> x + 0.5f * (key.rect.width * view().pxPerMm).toFloat() } }
        pen(s, (0..30).map { bit to h * (0.38f + 0.2f * it / 30) }, lift = false)
        waitFor("the rubbed part, pen still down") { fresh() }
        val during = tile()
        assertTrue("the ink went while the pen was down", differ(before, during) > 50)
        on(s) { a -> val v = a.study!!.ipv; val t = SystemClock.uptimeMillis()
            val c = MotionEvent.PointerCoords().apply { x = bit; y = h * 0.58f; pressure = 0.6f; size = 0.01f }
            val e = MotionEvent.obtain(t, t, MotionEvent.ACTION_UP, 1, arrayOf(MotionEvent.PointerProperties().apply { id = 0; toolType = MotionEvent.TOOL_TYPE_STYLUS }), arrayOf(c), 0, 0, 1f, 1f, 0, 0, InputDevice.SOURCE_STYLUS, 0)
            v.dispatchTouchEvent(e); e.recycle(); true }
        waitFor("the whole tile drawn again once the eraser rests") { on(s) { !view().tiles.mending } && fresh() }
        // A line that now starts at the cut is laid out anew along its whole length, within Ink's tolerance (Brushes.EPSILON_MM).
        // That moves its edge by about a tenth of a pixel, which nobody can see. Ink left behind or missing is far stronger.
        val after = tile(); val off = differ(during, after, STRONG)
        val said = "pixels changed when the whole tile was drawn: ${listOf(24, 40, STRONG, 100, 160).associateWith { differ(during, after, it) }} by strength, ${where(during, after)}"
        android.util.Log.i("GumPaperTest", "ERASER smoothing $smoothing: $said")
        assertTrue("$off $said", off <= 40)
        on(s) { a -> a.study!!.undo(); true }
        waitFor("undone") { fresh() }
        assertEquals("undo brings it all back", 0, differ(before, tile()))
    }

    /** Where they are, counted in squares of 16 pixels, to find out why. */
    private fun where(a: Bitmap, b: Bitmap): Map<String, Int> = (0 until a.width / 16 * (a.height / 16)).mapNotNull { i ->
        val x = i % (a.width / 16) * 16; val y = i / (a.width / 16) * 16
        differ(Bitmap.createBitmap(a, x, y, 16, 16), Bitmap.createBitmap(b, x, y, 16, 16)).takeIf { it > 0 }?.let { "$x,$y" to it }
    }.toMap()

    /** How many pixels differ by more than [by] of 255 in any colour. */
    private fun differ(a: Bitmap, b: Bitmap, by: Int = 24): Int {
        val p = IntArray(a.width * a.height); val q = IntArray(p.size)
        a.getPixels(p, 0, a.width, 0, 0, a.width, a.height); b.getPixels(q, 0, b.width, 0, 0, b.width, b.height)
        fun far(x: Int, y: Int, shift: Int) = abs((x ushr shift and 0xFF) - (y ushr shift and 0xFF)) > by
        return p.indices.count { far(p[it], q[it], 0) || far(p[it], q[it], 8) || far(p[it], q[it], 16) }
    }

    private companion object {
        val EVERYWHERE = MmRect(-1e6, -1e6, 1e6, 1e6)
        /** A change of a quarter of a pixel in a black line's edge. */
        const val STRONG = 64
    }
}
