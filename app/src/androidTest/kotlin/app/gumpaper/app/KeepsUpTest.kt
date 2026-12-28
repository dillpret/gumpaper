package app.gumpaper.app

// Spec: PERF-01, PERF-02, PERF-11

import android.os.Debug
import android.os.Handler
import android.os.SystemClock
import android.util.Log
import android.view.InputDevice
import android.view.MotionEvent
import android.view.View
import android.view.ViewGroup
import android.view.ViewTreeObserver
import androidx.test.core.app.ActivityScenario
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import app.gumpaper.app.bag.WorkshopView
import app.gumpaper.core.Id
import app.gumpaper.core.MmSize
import app.gumpaper.core.bag.BagInk
import app.gumpaper.core.bag.LabelInk
import app.gumpaper.core.edit.Edit
import app.gumpaper.core.edit.Op
import app.gumpaper.core.model.Book
import app.gumpaper.core.model.BrushStyle
import app.gumpaper.core.model.ObjectLook
import app.gumpaper.core.model.Place
import app.gumpaper.core.model.Placed
import app.gumpaper.core.model.PlacedObject
import app.gumpaper.core.model.ScriptureClip
import app.gumpaper.core.model.Surface
import app.gumpaper.core.model.SurfaceKind
import app.gumpaper.core.model.ToolType
import app.gumpaper.ink.text.PaintMeasurer
import app.gumpaper.store.BibleShelf
import app.gumpaper.store.HeavyDataset
import app.gumpaper.store.NotebookShelf
import app.gumpaper.text.layout.BibleBinding
import app.gumpaper.text.layout.NotebookBinding
import java.io.File
import kotlin.math.sin
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith

/**
 * Every tool and object keeps up with the hand (owner 2026-12-28: slow erasing "should not have
 * flown under the radar for so long"). Every such fault so far was work for each frame that grew
 * with the length of the stroke or with what was already on the page. So each one is used here at
 * the pace of a hand, and the UI thread's own processor time for a frame must not grow as the
 * stroke does, nor on a full page. An emulator can't say how long a frame takes on the tablet, but
 * it can say that. A new tool or object belongs in this test.
 */
@RunWith(AndroidJUnit4::class)
class KeepsUpTest {
    private val inst = InstrumentationRegistry.getInstrumentation()
    private val graph by lazy { AppGraph.get(inst.targetContext) }
    private val slow = ArrayList<String>()
    /** A frame was drawn since the last moves. */
    @Volatile private var shown = false

    private fun <T> on(s: ActivityScenario<MainActivity>, f: (MainActivity) -> T): T { var r: T? = null; s.onActivity { r = f(it) }; return r!! }
    private fun waitFor(what: String, timeoutMs: Long = 60_000, cond: () -> Boolean) {
        val end = SystemClock.uptimeMillis() + timeoutMs
        while (SystemClock.uptimeMillis() < end) { if (cond()) return; Thread.sleep(50) }
        throw AssertionError("timed out waiting for $what")
    }

    private fun event(t0: Long, t: Long, action: Int, x: Float, y: Float, pen: Boolean): MotionEvent = MotionEvent.obtain(t0, t, action, 1,
        arrayOf(MotionEvent.PointerProperties().apply { id = 0; toolType = if (pen) MotionEvent.TOOL_TYPE_STYLUS else MotionEvent.TOOL_TYPE_FINGER }),
        arrayOf(MotionEvent.PointerCoords().apply { this.x = x; this.y = y; pressure = 0.5f; size = 0.01f }), 0, 0, 1f, 1f, 0, 0, if (pen) InputDevice.SOURCE_STYLUS else InputDevice.SOURCE_TOUCHSCREEN, 0)

    /** UI thread milliseconds a frame: near the start of the gesture, near its end, and of it all. */
    private class Cost(val early: Double, val late: Double, val all: Double)

    private fun median(l: List<Double>) = l.sorted().let { if (it.isEmpty()) 0.0 else it[it.size / 2] }

    /**
     * Moves over [at] on [view] and logs what each frame costs: the few moves that come in one, and
     * everything else the UI thread does from one drawing to the next. It goes at the pace of a hand,
     * or slower, waiting for each of about [FRAMES] frames to be drawn: the emulator in the cloud
     * draws only five a second, too few to say anything of a gesture that doesn't wait. So more moves
     * come in a frame than on a tablet, and they are counted by themselves.
     */
    private fun use(s: ActivityScenario<MainActivity>, what: String, view: (MainActivity) -> View, at: List<Pair<Float, Float>>, pen: Boolean = true, holdMs: Long = 0): Cost {
        val moves = ArrayList<Double>(); val frames = ArrayList<Double>()
        var since = 0L; var moving = 0L
        val drawn = ViewTreeObserver.OnDrawListener { val now = Debug.threadCpuTimeNanos(); frames += (now - since - moving) / 1e6; since = now; moving = 0L; shown = true }
        val v = on(s) { a -> view(a) }
        val tiles0 = tileWork(); val t0 = SystemClock.uptimeMillis()
        inst.runOnMainSync { v.dispatchTouchEvent(event(t0, t0, MotionEvent.ACTION_DOWN, at[0].first, at[0].second, pen)) }
        Thread.sleep(maxOf(MOVE_MS, holdMs))
        on(s) { a -> a.window.decorView.viewTreeObserver.addOnDrawListener(drawn); since = Debug.threadCpuTimeNanos(); true }
        var next = SystemClock.uptimeMillis(); val h = Handler(v.context.mainLooper)
        for (some in at.drop(1).let { it.chunked(maxOf(MOVES_A_FRAME, it.size / FRAMES)) }) {
            val t = next; shown = false
            h.post {
                shown = false; val from = Debug.threadCpuTimeNanos()
                some.forEachIndexed { i, (x, y) -> v.dispatchTouchEvent(event(t0, t + (i + 1) * MOVE_MS, MotionEvent.ACTION_MOVE, x, y, pen)) }
                val took = Debug.threadCpuTimeNanos() - from; moves += took / 1e6 / some.size; moving += took
                // Jetpack Ink draws a plain pen by itself: its frames are asked for, to go at the same pace.
                v.invalidate()
            }
            val end = SystemClock.uptimeMillis() + FRAME_WAIT_MS; while (!shown && SystemClock.uptimeMillis() < end) Thread.sleep(2)
            next = maxOf(next + some.size * MOVE_MS, SystemClock.uptimeMillis()); Thread.sleep((next - SystemClock.uptimeMillis()).coerceAtLeast(0))
        }
        on(s) { a -> a.window.decorView.viewTreeObserver.removeOnDrawListener(drawn); true }
        inst.runOnMainSync { v.dispatchTouchEvent(event(t0, SystemClock.uptimeMillis(), MotionEvent.ACTION_UP, at.last().first, at.last().second, pen)) }
        Thread.sleep(900)
        fun part(l: List<Double>, from: Int, to: Int) = median(l.subList(l.size * from / 4, l.size * to / 4))
        fun cost(from: Int, to: Int) = MOVES_A_FRAME * part(moves, from, to) + part(frames, from, to)
        val c = Cost(cost(0, 1), cost(3, 4), cost(0, 4))
        Log.i("GumPaperTest", "KEEPS %-44s %5.2f > %5.2f ms a frame, all %5.2f, a move %.2f, frames %d, tiles %d ms".format(what, c.early, c.late, c.all, median(moves), frames.size, tileWork() - tiles0))
        return c
    }

    /** Processor time the tile threads have had, in milliseconds. */
    private fun tileWork(): Long = File("/proc/self/task").listFiles().orEmpty().sumOf { t ->
        val stat = runCatching { File(t, "stat").readText() }.getOrNull() ?: return@sumOf 0L
        if (!stat.contains("(gumpaper-tile")) 0L else stat.substringAfterLast(") ").split(' ').let { (it[11].toLong() + it[12].toLong()) * 10 }
    }

    /** A frame may not cost much more late in a long stroke than early in it. */
    private fun steady(what: String, c: Cost) { if (c.late > maxOf(FLOOR_MS, c.early * MORE)) slow += "$what grows from %.1f to %.1f ms a frame as it goes on".format(c.early, c.late) }
    /** Nor on a full page than on an empty one. */
    private fun same(what: String, empty: Cost, full: Cost) { if (full.all > maxOf(FLOOR_MS, empty.all * MORE)) slow += "$what takes %.1f ms a frame where there is much, %.1f where there is little".format(full.all, empty.all) }

    private fun loops(x: Float, y: Float, w: Float, n: Int, row: Int = 200) = (0 until n).map { i -> (x + w * (i % row) / row) to (y + i / row * 40f + 12f * sin(i * 0.5f)) }
    private fun line(x0: Float, y0: Float, x1: Float, y1: Float, n: Int = 180) = (0..n).map { (x0 + (x1 - x0) * it / n) to (y0 + (y1 - y0) * it / n) }

    private fun bible(): Book {
        if (BibleSetup.firstBible(graph) == null) graph.onSaveThread { BibleSetup.importAndBind(graph, SamplePackage.files) { _, _ -> } }
        graph.onSaveThread { s -> s.db.exec("DELETE FROM meta WHERE key LIKE 'study.notebook.%'") }
        return BibleSetup.firstBible(graph)!!
    }
    /** The next test finds the Bible as it opens at first: at its beginning, the margin as wide as ever. */
    private fun tidy() = graph.onSaveThread { s -> graph.saves.flush(); s.db.exec("DELETE FROM meta WHERE key LIKE 'study.position.%' OR key LIKE 'study.split.%' OR key LIKE 'study.nav.%' OR key LIKE 'study.notebook.%'") }
    private fun failIfSlow() = assertTrue(slow.joinToString("\n", "\n"), slow.isEmpty())

    private val ipv = { a: MainActivity -> a.study!!.ipv as View }
    private fun hold(s: ActivityScenario<MainActivity>, tool: ToolType) {
        on(s) { a -> a.study!!.let { st -> st.hand.pickFromBag(st.bag.workshopContents().items.first { it.stationery.tool == tool }) }; true }; Thread.sleep(300)
    }
    private fun undo(s: ActivityScenario<MainActivity>) { on(s) { a -> a.study!!.undo(); true }; Thread.sleep(400) }

    @Test fun inANotebook() {
        val bible = bible()
        val book = graph.onSaveThread { s ->
            val d = NotebookShelf.newDraft(s, bible.bag, NotebookBinding(), System.currentTimeMillis(), Id::new); NotebookShelf.bind(s, d.id, System.currentTimeMillis(), Id::new)
            // Three hundred pages: the first is empty, the third is full.
            val first = s.surfaces(d.id).first { it.kind == SurfaceKind.PAGE }
            s.db.transaction { for (i in 0 until 300) s.insertSurface(Surface(Id.new(), d.id, SurfaceKind.PAGE, orderKey = first.orderKey + "k%05d".format(i), size = first.size, createdAt = 1, modifiedAt = 1)) }
            HeavyDataset.populateCanvas(s, s.surfaces(d.id).filter { it.kind == SurfaceKind.PAGE }.sortedBy { it.orderKey }[FULL], first.size!!.height - 10, first.size!!.width)
            d
        }
        try {
            ActivityScenario.launch(MainActivity::class.java).use { s ->
                waitFor("study") { on(s) { it.study != null && it.study!!.width > 0 } }
                on(s) { a -> a.study!!.openNotebook(book); true }
                val nb = { a: MainActivity -> a.study!!.notebook!!.view }
                fun settled() { waitFor("tiles") { on(s) { a -> a.study!!.notebook?.view?.let { it.invalidate(); it.tiles.busy == 0 && it.pxPerMm > 0f } == true } }; Thread.sleep(300) }
                fun page(i: Int) { on(s) { a -> nb(a).showPage(i, animate = false); true }; settled() }
                settled()
                val (w, h) = on(s) { a -> nb(a).let { it.width.toFloat() to it.height.toFloat() } }
                val inks = on(s) { a -> a.study!!.let { st -> st.bag.workshopContents().items.filter { it.stationery.tool in BrushStyle.INK_TOOLS }.map { it to st.page.style(it.stationery.style!!) } } }
                    .distinctBy { (_, st) -> listOf(st.tool, st.texturedEdges, st.finish.flecked) }

                page(0); hold(s, ToolType.PEN); repeat(2) { use(s, "(warming up)", ipv, loops(w * .3f, h * .3f, w * .4f, 200)); undo(s) }
                for ((item, st) in inks) {
                    val name = "${st.tool.name.lowercase()}${if (st.texturedEdges) ", textured" else ""}${if (st.finish.flecked) ", flecked" else ""}"
                    on(s) { a -> a.study!!.hand.pickFromBag(item); true }; Thread.sleep(300)
                    page(0); steady(name, use(s, "$name, long stroke", ipv, loops(w * .3f, h * .25f, w * .4f, 1000))); undo(s)
                    val empty = use(s, "$name, empty page", ipv, loops(w * .3f, h * .4f, w * .4f, 200)); undo(s)
                    page(FULL); same(name, empty, use(s, "$name, full page", ipv, loops(w * .3f, h * .4f, w * .4f, 200))); undo(s)
                }

                page(0); hold(s, ToolType.PEN); use(s, "(something to rub out)", ipv, loops(w * .3f, h * .4f, w * .4f, 200))
                on(s) { a -> a.study!!.hand.selectEraser(); true }
                val little = use(s, "eraser, nearly empty page", ipv, loops(w * .3f, h * .4f, w * .4f, 400, row = 100)); undo(s); undo(s)
                page(FULL); val much = use(s, "eraser, full page", ipv, loops(w * .3f, h * .3f, w * .4f, 400, row = 100)); undo(s)
                same("the eraser", little, much); steady("the eraser", much)

                hold(s, ToolType.TAPE); page(0)
                val strip = use(s, "tape, empty page", ipv, line(w * .3f, h * .5f, w * .7f, h * .52f)); undo(s)
                page(FULL); same("tape", strip, use(s, "tape, full page", ipv, line(w * .3f, h * .5f, w * .7f, h * .52f))); undo(s)

                // A note and a clipping, carried about by a finger.
                hold(s, ToolType.PEN)
                val now = System.currentTimeMillis()
                fun lay(i: Int, x: Double, y: Double, clip: Boolean) {
                    val on = on(s) { a -> nb(a).pages[i].id }; val size = MmSize(50.0, 35.0)
                    val op = if (clip) Op.AddClipping(ScriptureClip(Surface(Id.new(), book.id, SurfaceKind.SCRIPTURE_CLIPPING, parent = on, orderKey = Placed.stackKeyOf(now + i), size = size, createdAt = now, modifiedAt = now, division = "bible:PSA"), bible.id, "PSA", 1, 1, 1, 6, x, y))
                        else ObjectLook(paperArgb = 0xFFF7E58A.toInt()).let { l -> Op.AddObject(PlacedObject(Surface(Id.new(), book.id, SurfaceKind.STICKY_NOTE, parent = on, orderKey = Placed.stackKeyOf(now + i), size = size, createdAt = now, modifiedAt = now), l, x, y).looking(l)) }
                    on(s) { a -> a.study!!.notebook!!.let { n -> n.doc.perform(Edit(Id.new(), book.id, n.input.materialize(on) + op)) }; true }
                }
                for (clip in listOf(false, true)) {
                    val name = if (clip) "carrying a clipping" else "carrying a note"
                    val costs = listOf(0, FULL).map { i ->
                        page(i); lay(i, 30.0, 40.0, clip); settled()
                        val (x, y) = on(s) { a -> nb(a).pageScreen(i, 50.0, 55.0) }
                        Thread.sleep(1500) // A finger straight after the pen is a palm (CTRL-04).
                        use(s, "$name, ${if (i == 0) "empty" else "full"} page", ipv, line(x, y, x + 250, y + 200), pen = false, holdMs = 750).also { undo(s); undo(s) }
                    }
                    same(name, costs[0], costs[1])
                }

                val far = { i: Int -> page(i); use(s, "scrolling, ${if (i == 0) "empty" else "full"} pages", ipv, line(w * .5f, h * .85f, w * .5f, h * .15f), pen = false).also { Thread.sleep(1500) } }
                same("scrolling", far(0), far(FULL))

                // The Pages view has views for the pages on screen, not for all three hundred.
                on(s) { a -> a.study!!.openPageOverview(); true }; Thread.sleep(1500)
                fun views(v: View): Int = 1 + ((v as? ViewGroup)?.let { g -> (0 until g.childCount).sumOf { views(g.getChildAt(it)) } } ?: 0)
                val views = on(s) { a -> views(a.study!!.pageOverview!!) }
                if (views > 900) slow += "the Pages view has $views views"
                val at = on(s) { a -> a.study!!.pageOverview!!.cellCentre(1) }
                steady("carrying a page", use(s, "carrying a page among 300", { it.window.decorView }, line(at[0], at[1], at[0] + 300, at[1] + 200), pen = false, holdMs = 600))
            }
        } finally {
            tidy(); graph.onSaveThread { st -> st.disposeBook(book.id) }
        }
        failIfSlow()
    }

    @Test fun inABible() {
        val like = bible()
        val heavy = graph.onSaveThread { store ->
            graph.saves.flush(); val now = System.currentTimeMillis()
            val draft = BibleShelf.newDraft(store, like.bag, like.textSource!!, BibleShelf.binding(store, like.id) ?: BibleBinding(), now, Id::new)
            BibleShelf.bindDraft(store, draft.id, PaintMeasurer(graph.fonts), now, Id::new).also { HeavyDataset.populate(store, it, HeavyDataset.Spec(markedVerseShare = 0.9, notes = 300, longNotes = 5), now = now) }
        }
        try {
            ActivityScenario.launch(MainActivity::class.java).use { s ->
                fun measure(book: Book, full: Boolean): Map<String, Cost> {
                    waitFor("study") { on(s) { it.study != null && it.study!!.width > 0 } }
                    on(s) { a -> a.study!!.onOpenBible?.invoke(book); true }
                    fun settled() { waitFor("the page") { on(s) { a -> a.study?.let { it.page.invalidate(); it.bible.id == book.id && it.page.pxPerMm > 0f && it.page.tiles.busy == 0 && it.page.isFresh(it.page.visibleMm()) } == true } }; Thread.sleep(300) }
                    waitFor("the Bible") { on(s) { a -> a.study?.bible?.id == book.id && a.study!!.page.pxPerMm > 0f } }
                    on(s) { a -> a.study!!.setSplit(0.4, collapsed = true); true }
                    on(s) { a -> a.study!!.let { st -> val p = st.bookIndex("PSA"); st.jumpTo(p.coerceAtLeast(0), 1) }; true }; Thread.sleep(500); settled()
                    val which = if (full) "full Bible" else "little written"; val out = LinkedHashMap<String, Cost>()
                    val (w, h) = on(s) { a -> a.study!!.page.let { it.width.toFloat() to it.height.toFloat() } }
                    fun go(name: String, at: List<Pair<Float, Float>>, pen: Boolean = true, undo: Boolean = pen) { out[name] = use(s, "$name, $which", ipv, at, pen); if (undo) undo(s) else Thread.sleep(1200); settled() }
                    hold(s, ToolType.PEN); use(s, "(warming up)", ipv, loops(w * .3f, h * .5f, w * .3f, 200)); undo(s)
                    go("writing in the Bible", loops(w * .3f, h * .5f, w * .3f, 200))
                    hold(s, ToolType.HIGHLIGHTER); go("highlighting in the Bible", loops(w * .2f, h * .4f, w * .5f, 200))
                    on(s) { a -> a.study!!.hand.selectEraser(); true }; go("rubbing out in the Bible", loops(w * .2f, h * .3f, w * .5f, 400, row = 100), undo = full)
                    Thread.sleep(1500)
                    go("scrolling the Bible", line(w * .5f, h * .85f, w * .5f, h * .2f), pen = false)
                    on(s) { a -> a.study!!.openMargin(); true }; Thread.sleep(1500); settled()
                    val m = on(s) { a -> a.study!!.margin.let { floatArrayOf(it.left.toFloat(), it.width.toFloat(), it.height.toFloat()) } }
                    go("scrolling the margin", line(m[0] + m[1] / 2, m[2] * .85f, m[0] + m[1] / 2, m[2] * .2f), pen = false)
                    val x = on(s) { a -> a.study!!.page.right + 6f }
                    go("sliding the divider", line(x, h * .2f, x - 200, h * .2f, 120), pen = false)
                    return out
                }
                val little = measure(like, full = false); val much = measure(heavy, full = true)
                for ((name, c) in much) same(name, little.getValue(name), c)
                on(s) { a -> a.study!!.onOpenBible?.invoke(like); true }
                waitFor("sample Bible open") { on(s) { a -> a.study?.bible?.id == like.id } }
            }
        } finally {
            tidy()
            // Disposed, not just trashed: other tests count the Bibles in the wastebasket.
            graph.onSaveThread { st -> BibleShelf.trash(st, heavy, null, System.currentTimeMillis()); BibleShelf.dispose(st, BibleShelf.trashed(st, heavy.bag).first { b -> b.id == heavy.id }) }
        }
        failIfSlow()
    }

    /** The open bag: writing, rubbing out, tape and carrying things about, on a bare divider and on one written full. */
    @Test fun onTheBag() {
        bible()
        ActivityScenario.launch(MainActivity::class.java).use { s ->
            waitFor("study") { on(s) { it.study != null && it.study!!.width > 0 } }
            fun <T> w(f: WorkshopView.() -> T): T = on(s) { a -> a.study!!.bag.openWorkshop().f() }
            val table = { a: MainActivity -> a.study!!.bag.workshop!!.tableView }
            val (bare, much) = w { workshop.contents.liveDividers.filter { it.icon != "book" && it.icon != "notebook" }.let { it[0].id to it[1].id } }
            val was = w { listOf(bare, much).map { BagInk.faceOf(it) }.associateWith { workshop.contents.label(it) } }
            waitFor("the worktable") { w { tableView.width > 0 } }
            // Along the foot of the divider, clear of the tools standing on it.
            val foot = w { onTable(20f, 126f) + onTable(230f, 148f) }; val wide = foot[2] - foot[0]
            fun along(n: Int, row: Int = 200) = loops(foot[0], foot[1] + 14f, wide, n, row).map { (x, y) -> x to foot[1] + 14f + (y - foot[1]) % (foot[3] - foot[1] - 28f) }
            fun go(what: String, on: Id, at: List<Pair<Float, Float>>, pen: Boolean = true, holdMs: Long = 0): Cost {
                w { showDivider(on) }; Thread.sleep(300)
                val steps = w { workshop.contents.label(BagInk.faceOf(on)).strokes.size }
                return use(s, "$what, ${if (on == bare) "bare" else "full"} divider", table, at, pen, holdMs).also { w { workshop.undo() }; Thread.sleep(300); assertEquals("$what undone", steps, w { workshop.contents.label(BagInk.faceOf(on)).strokes.size }) }
            }
            try {
                val inks = w { workshop.contents.items.filter { it.stationery.tool in BrushStyle.INK_TOOLS && it.stationery.trashedAt == null }.distinctBy { it.stationery.tool } }
                w {
                    workshop.setLabel(BagInk.faceOf(bare), LabelInk.BLANK)
                    // Four hundred lines, with each tool in turn.
                    workshop.setLabel(BagInk.faceOf(much), LabelInk(List(400) { i ->
                        val x0 = 8f + (i % 20) * 11.5f; val y0 = 6f + i / 20 * 7f; val tool = inks[i % inks.size].stationery
                        LabelInk.Stroke(0xFF1F2A44.toInt(), 0.5f, FloatArray(60) { n -> if (n % 2 == 0) x0 + n * 0.17f else y0 + 2f * sin(n * 0.4f) }, tool.style, FloatArray(30) { 0.5f }, IntArray(30) { n -> n * 8 })
                    }, LabelInk.Space.OBJECT))
                    setDecorating(true); hold(inks.first().stationery.id)
                }
                repeat(2) { go("(warming up)", bare, along(200)) }
                for (item in inks) {
                    val name = "${item.stationery.tool.name.lowercase()} on the bag"
                    w { hold(item.stationery.id) }
                    steady(name, go("$name, long stroke", bare, along(1000)))
                    same(name, go(name, bare, along(200)), go(name, much, along(200)))
                }
                w { hold(workshop.contents.eraser!!.stationery.id); workshop.setLabel(BagInk.faceOf(bare), LabelInk(workshop.contents.label(BagInk.faceOf(much)).strokes.takeLast(20).map { LabelInk.Stroke(it.argb, it.widthMm, it.xy, it.style, it.pressure, it.timeMs) }, LabelInk.Space.OBJECT)) }
                same("the eraser on the bag", go("eraser on the bag", bare, along(400, row = 100)), go("eraser on the bag", much, along(400, row = 100)))
                w { hold(workshop.contents.items.first { it.stationery.tool == ToolType.TAPE && it.stationery.trashedAt == null }.stationery.id) }
                val pull = line(foot[0], foot[1] + 20f, foot[2], foot[1] + 24f)
                same("tape on the bag", go("tape on the bag", bare, pull), go("tape on the bag", much, pull))
                // A tool carried about by a finger.
                val carried = listOf(bare, much).map { on ->
                    val id = w { setDecorating(false); showDivider(on); workshop.duplicate(inks.first().stationery.id)!!.also { workshop.move(it, Place(on, 125.0, 20.0)) } }; Thread.sleep(300)
                    val at = w { onTable(125f, 50f) }
                    go("carrying a tool", on, line(at[0], at[1], at[0] + 250f, at[1] + 60f), pen = false).also { w { workshop.trash(id) } }
                }
                same("carrying a tool", carried[0], carried[1])
            } finally {
                w { setDecorating(false); was.forEach { (face, ink) -> workshop.setLabel(face, ink) } }; on(s) { a -> a.study!!.bag.closeWorkshop() }
            }
        }
        failIfSlow()
    }

    private companion object {
        const val MOVE_MS = 5L
        /** A pen reports about this often in a frame of the tablet's. */
        const val MOVES_A_FRAME = 3
        /** Frames a gesture is spread over, at the most, and how long one is waited for. */
        const val FRAMES = 40
        const val FRAME_WAIT_MS = 2_000L
        /** The full page of the notebook. */
        const val FULL = 2
        /** Costs under this are never too slow, on an emulator. */
        const val FLOOR_MS = 6.0
        const val MORE = 1.8
    }
}
