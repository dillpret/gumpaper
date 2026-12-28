package app.gumpaper.app

// Spec: TOOL-01, RULER-01, RULER-02, RULER-03, RULER-04, RULER-05, CTRL-04

import android.graphics.Bitmap
import android.os.SystemClock
import android.view.InputDevice
import android.view.MotionEvent
import android.view.View
import androidx.test.core.app.ActivityScenario
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import app.gumpaper.app.bag.WorkshopView
import app.gumpaper.app.create.BibleSetup
import app.gumpaper.app.graph.AppGraph
import app.gumpaper.app.study.StudyScreen
import app.gumpaper.core.Id
import app.gumpaper.core.MmRect
import app.gumpaper.core.StrokeCodec
import app.gumpaper.core.bag.BagContents
import app.gumpaper.core.bag.BagInk
import app.gumpaper.core.bag.LabelInk
import app.gumpaper.core.input.Straightedge
import app.gumpaper.core.model.EraserKind
import app.gumpaper.core.model.EraserStyle
import app.gumpaper.core.model.PlacedObject
import app.gumpaper.core.model.RulerMaterial
import app.gumpaper.core.model.RulerStyle
import app.gumpaper.core.model.SheetPattern
import app.gumpaper.core.model.SurfaceKind
import app.gumpaper.core.model.ToolType
import app.gumpaper.store.NotebookShelf
import app.gumpaper.text.decor.Decor
import app.gumpaper.text.layout.NotebookBinding
import java.io.File
import java.io.FileOutputStream
import kotlin.math.abs
import kotlin.math.atan2
import kotlin.math.cos
import kotlin.math.sin
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith

/**
 * The ruler end to end (WU-31): it comes out of the bag under the pen, is set down and turned with
 * fingers, holds every drawing tool to its edge, and leaves panning, palms and the page alone.
 */
@RunWith(AndroidJUnit4::class)
class RulerTest {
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

    private fun shot(name: String) {
        inst.waitForIdleSync(); Thread.sleep(600)
        val bmp = inst.uiAutomation.takeScreenshot() ?: return
        val dir = File(inst.targetContext.getExternalFilesDir(null), "screenshots").apply { mkdirs() }
        FileOutputStream(File(dir, "$name.png")).use { bmp.compress(Bitmap.CompressFormat.PNG, 90, it) }
    }

    private var t0 = 0L
    private fun ev(action: Int, at: List<Pair<Float, Float>>, tool: Int, major: Float = 12f): MotionEvent {
        val props = Array(at.size) { i -> MotionEvent.PointerProperties().apply { id = i; toolType = tool } }
        val c = Array(at.size) { i -> MotionEvent.PointerCoords().apply { x = at[i].first; y = at[i].second; pressure = 0.5f; size = 0.01f; touchMajor = major; touchMinor = major } }
        return MotionEvent.obtain(t0, SystemClock.uptimeMillis(), action, at.size, props, c, 0, 0, 1f, 1f, 0, 0, if (tool == MotionEvent.TOOL_TYPE_FINGER) InputDevice.SOURCE_TOUCHSCREEN else InputDevice.SOURCE_STYLUS, 0)
    }
    private val ink = { a: MainActivity -> a.study!!.ipv as View }
    private fun send(s: ActivityScenario<MainActivity>, v: (MainActivity) -> View, action: Int, at: List<Pair<Float, Float>>, tool: Int, major: Float = 12f) {
        if (action == MotionEvent.ACTION_DOWN) t0 = SystemClock.uptimeMillis()
        on(s) { a -> ev(action, at, tool, major).let { v(a).dispatchTouchEvent(it); it.recycle() } }
        Thread.sleep(8)
    }
    /** One contact drawn through [at]. */
    private fun draw(s: ActivityScenario<MainActivity>, at: List<Pair<Float, Float>>, tool: Int = MotionEvent.TOOL_TYPE_STYLUS, major: Float = 12f, v: (MainActivity) -> View = ink) {
        at.forEachIndexed { i, p -> send(s, v, when (i) { 0 -> MotionEvent.ACTION_DOWN; at.lastIndex -> MotionEvent.ACTION_UP; else -> MotionEvent.ACTION_MOVE }, listOf(p), tool, major) }
        Thread.sleep(250)
    }
    private fun finger(s: ActivityScenario<MainActivity>, at: List<Pair<Float, Float>>, major: Float = 12f) = draw(s, at, MotionEvent.TOOL_TYPE_FINGER, major)
    private fun hover(s: ActivityScenario<MainActivity>, x: Float, y: Float, action: Int = MotionEvent.ACTION_HOVER_MOVE) {
        t0 = SystemClock.uptimeMillis()
        on(s) { a -> ev(action, listOf(x to y), MotionEvent.TOOL_TYPE_STYLUS).let { a.study!!.ipv.dispatchGenericMotionEvent(it); it.recycle() } }
    }
    /** The pen goes away, and long enough passes that a finger is a finger again. */
    private fun penAway(s: ActivityScenario<MainActivity>, x: Float, y: Float) { hover(s, x, y, MotionEvent.ACTION_HOVER_EXIT); Thread.sleep(450) }

    /** A wobbly pull from ([x], [y]), [dx] by [dy] away, as a hand draws it. */
    private fun wobbly(x: Float, y: Float, dx: Float, dy: Float, n: Int = 40) = (0..n).map { i -> val w = if (i == 0) 0f else 14f * sin(i * 0.7f); x + dx * i / n - w * dy / 400 to y + dy * i / n + w }

    /** Two fingers on it, turned by [deg] about the point between them. */
    private fun twist(s: ActivityScenario<MainActivity>, x: Float, y: Float, deg: Float, spread: Float = 160f, n: Int = 24) {
        fun two(d: Float): List<Pair<Float, Float>> { val r = Math.toRadians(d.toDouble()); val ux = cos(r).toFloat() * spread; val uy = sin(r).toFloat() * spread; return listOf(x - ux to y - uy, x + ux to y + uy) }
        val f = MotionEvent.TOOL_TYPE_FINGER; val second = 1 shl MotionEvent.ACTION_POINTER_INDEX_SHIFT
        send(s, ink, MotionEvent.ACTION_DOWN, two(0f).take(1), f)
        send(s, ink, MotionEvent.ACTION_POINTER_DOWN or second, two(0f), f)
        for (i in 1..n) send(s, ink, MotionEvent.ACTION_MOVE, two(deg * i / n), f)
        send(s, ink, MotionEvent.ACTION_POINTER_UP or second, two(deg), f)
        send(s, ink, MotionEvent.ACTION_UP, two(deg).take(1), f)
        Thread.sleep(100)
    }

    private fun setUp(graph: AppGraph) = run {
        if (BibleSetup.firstBible(graph) == null) graph.onSaveThread { BibleSetup.importAndBind(graph, SamplePackage.files) { _, _ -> } }
        graph.onSaveThread { s -> s.db.exec("DELETE FROM meta WHERE key LIKE 'study.notebook.%'") }
        BibleSetup.firstBible(graph)!!
    }
    /** The Bible opens at its beginning again, for the tests that come after. */
    private fun tidy(graph: AppGraph) {
        inst.runOnMainSync { graph.workshop(BibleSetup.firstBible(graph)!!.bag).run { setStyle(contents.ruler!!.stationery.id, RulerStyle()); setStyle(contents.eraser!!.stationery.id, EraserStyle()) } }
        graph.onSaveThread { s -> graph.saves.flush(); s.db.exec("DELETE FROM meta WHERE key LIKE 'study.position.%' OR key LIKE 'study.notebook.%'") }
    }
    private fun StudyScreen.item(t: ToolType): BagContents.Item = table.bagTools.contents.let { c -> (c.quickSlots + c.items).first { it.stationery.tool == t && it.stationery.trashedAt == null && it.stationery.keepsake == null } }
    /** The bag's ruler, made of [m] first. */
    private fun StudyScreen.ruler(m: RulerMaterial): BagContents.Item = table.bagTools.run { setStyle(contents.ruler!!.stationery.id, RulerStyle(m)); contents.ruler!! }

    /** How far the points in [xy] stray from the straight line through their two farthest ends, and that line's angle. */
    private fun straight(xy: List<Pair<Double, Double>>): Pair<Double, Double> {
        val a = xy.first(); val b = xy.maxByOrNull { (it.first - a.first).let { d -> d * d } + (it.second - a.second).let { d -> d * d } }!!
        val t = atan2(b.second - a.second, b.first - a.first)
        return xy.maxOf { abs((it.second - a.second) * cos(t) - (it.first - a.first) * sin(t)) } to Math.toDegrees(t)
    }
    /** The strokes on [surface], as their points in millimetres. */
    private fun strokes(s: ActivityScenario<MainActivity>, surface: Id): List<List<Pair<Double, Double>>> = on(s) { a ->
        (a.study!!.notebook?.doc ?: a.study!!.doc).inkIn(surface, everywhere).map { i -> StrokeCodec.decode(i.portion.points).let { p -> p.xs.indices.map { (p.xs[it] + i.portion.origin.x) to (p.ys[it] + i.portion.origin.y) } } }
    }

    /** The one line on [surface] that wasn't in [known], which then holds it too: ink made in the same millisecond comes in any order. */
    private fun added(s: ActivityScenario<MainActivity>, surface: Id, known: MutableSet<List<Pair<Double, Double>>>) = strokes(s, surface).single { it !in known }.also { known += it }

    @Test fun rulesEveryToolOnThePage() {
        val graph = AppGraph.get(inst.targetContext); setUp(graph)
        ActivityScenario.launch(MainActivity::class.java).use { s ->
            waitFor("study screen") { on(s) { it.study != null } }
            waitFor("tiles") { on(s) { a -> a.study!!.page.let { it.tiles.busy == 0 && it.pxPerMm > 0f && it.width > 0 } } }
            fun <T> st(f: StudyScreen.() -> T): T = on(s) { a -> a.study!!.f() }
            fun edge(): Straightedge = st { hand.ruler.overlay.edge!! }
            val (w, h) = st { width.toFloat() to height.toFloat() }; val k = st { resources.displayMetrics.xdpi / 25.4f }
            val paper = st { page.surface!! }; val known = strokes(s, paper).toMutableSet(); val before = known.size; var made = 0
            try {
                // Out of the bag: level, under the hovering pen, the tool in hand unchanged.
                val pen = st { item(ToolType.PEN) }; val wood = st { ruler(RulerMaterial.WOOD) }
                st { hand.pickFromBag(pen) }
                hover(s, w * 0.4f, h * 0.5f)
                st { hand.pickFromBag(wood) }
                assertEquals(pen.stationery.id, st { satchel.chosen }); assertEquals(wood.stationery.id, st { satchel.out })
                for ((x, y) in listOf(w * 0.4f to h * 0.5f, w * 0.42f to h * 0.6f, w * 0.7f to h * 0.4f)) {
                    hover(s, x, y); val e = edge()
                    assertEquals("level", 0f, e.deg); assertTrue("just under the nib", e.y - y in 0f..k)
                    assertTrue("the nib is over it", abs(x - e.x) < e.length / 2)
                }
                shot("150-ruler-follows-the-pen")

                // A line along it: through where the pen landed, however the hand wobbles.
                draw(s, wobbly(w * 0.55f, h * 0.4f, w * 0.2f, 10f)); made++
                waitFor("a ruled line") { strokes(s, paper).size == before + made }
                straight(added(s, paper, known)).let { (off, deg) -> assertEquals("straight", 0.0, off, 0.05); assertEquals("and level", 0.0, deg % 180, 0.1) }

                // A palm on it moves nothing; a finger takes it and sets it down, and there it stays.
                penAway(s, w * 0.7f, h * 0.4f)
                val was = edge(); val offset = st { page.oy }
                finger(s, (0..12).map { was.midX to was.midY + it * 20f }, major = 20 * k)
                assertEquals("a palm", was, edge())
                finger(s, (0..12).map { was.midX - it * 10f to was.midY + it * 12f })
                assertEquals(was.x - 120, edge().x, 0.5f); assertEquals(was.y + 144, edge().y, 0.5f)
                assertEquals("the page stayed", offset, st { page.oy }, 1e-9)
                val set = edge()
                hover(s, w * 0.3f, h * 0.3f); assertEquals("set down", set, edge()); penAway(s, w * 0.3f, h * 0.3f); assertEquals(set, edge())

                // Two fingers turn it; near level and upright it catches.
                twist(s, set.midX, set.midY, 3f); assertEquals("slight snap", 0f, edge().deg)
                twist(s, set.midX, set.midY, 30f); assertEquals(30f, edge().deg, 0.2f)
                shot("151-ruler-turned")
                val turned = edge()

                // Every drawing tool runs along it, also where the pen lands well clear of the ruler.
                for (t in listOf(ToolType.PEN, ToolType.PENCIL, ToolType.HIGHLIGHTER, ToolType.WAX)) {
                    st { hand.pickFromBag(item(t)) }
                    draw(s, wobbly(w * 0.2f + made * 30, h * 0.24f, w * 0.22f, 30f)); made++
                    waitFor("$t") { strokes(s, paper).size == before + made }
                    straight(added(s, paper, known)).let { (off, deg) -> assertEquals("$t is straight", 0.0, off, 0.05); assertEquals("$t runs along the ruler", 30.0, deg, 0.4) }
                }
                // Landing on the ruler itself, the line runs along the nearer edge, clear of it, not hidden underneath.
                st { hand.pickFromBag(item(ToolType.PEN)) }
                val r = Math.toRadians(30.0); val inside = 6f
                val on = (turned.midX + turned.width / 2 * sin(r).toFloat()) to (turned.midY - turned.width / 2 * cos(r).toFloat())
                val start = (on.first - inside * sin(r).toFloat()) to (on.second + inside * cos(r).toFloat())
                assertTrue("on the ruler", turned.contains(start.first, start.second))
                draw(s, wobbly(start.first, start.second, w * 0.1f, 30f)); made++
                waitFor("a line along the edge") { strokes(s, paper).size == before + made }
                val edgeMm = st { (on.first - page.left) / page.pxPerMm + page.ox to (on.second - page.top) / page.pxPerMm + page.oy }
                val half = st { hand.ink!!.style.sizeMm / 2.0 }
                for ((x, y) in added(s, paper, known)) assertEquals("clear of the edge", half, (x - edgeMm.first) * sin(r) - (y - edgeMm.second) * cos(r), 0.1)
                assertEquals("drawing never moves it", turned, edge())
                shot("152-ruled-lines")

                // Beside it a finger pans the page and two zoom it; the ruler stays where it lies.
                Thread.sleep(400)
                val from = st { page.oy }
                finger(s, (0..12).map { w * 0.15f to h * 0.85f - it * 15f }); Thread.sleep(500)
                assertTrue("panned", st { page.oy } > from); assertEquals(turned, edge())

                // Put away, the pen is free again.
                st { hand.pickFromBag(item(ToolType.PEN)); hand.pickFromBag(wood) }
                assertNull(st { satchel.out }); assertNull(st { hand.ruler.overlay.edge })
                draw(s, wobbly(w * 0.2f, h * 0.5f, w * 0.2f, 30f)); made++
                waitFor("a free line") { strokes(s, paper).size == before + made }
                assertTrue("wobbles as it was drawn", straight(added(s, paper, known)).first > 0.5)

                // Taken out again it is level and with the pen once more.
                st { hand.pickFromBag(wood) }; assertEquals(0f, edge().deg); assertTrue(st { hand.ruler.overlay.following })
                // A tool that doesn't draw goes where it likes.
                st { hand.pickFromBag(item(ToolType.TWEEZERS)) }; assertFalse(st { hand.ruler.overlay.rules() }); st { hand.inkAgain() }; assertTrue(st { hand.ruler.overlay.rules() })
            } finally {
                st { hand.ruler.putAway() }
                repeat(made) { st { undo() }; Thread.sleep(80) }
            }
        }
        tidy(graph)
    }

    /** Tape and the eraser along it in a notebook, and a strip that meets the page's edge. */
    @Test fun rulesTapeAndTheEraserInANotebook() {
        val graph = AppGraph.get(inst.targetContext); val bible = setUp(graph)
        val book = graph.onSaveThread { store -> NotebookShelf.newDraft(store, bible.bag, NotebookBinding(), System.currentTimeMillis(), Id::new).also { NotebookShelf.bind(store, it.id, System.currentTimeMillis(), Id::new) } }
        ActivityScenario.launch(MainActivity::class.java).use { s ->
            waitFor("study screen") { on(s) { it.study != null } }
            fun <T> st(f: StudyScreen.() -> T): T = on(s) { a -> a.study!!.f() }
            st { openNotebook(book) }
            waitFor("notebook tiles") { st { notebook!!.view.let { it.tiles.busy == 0 && it.pxPerMm > 0f } } }
            val page = st { notebook!!.pages.all[0].id }; val k = st { notebook!!.view.pxPerMm }
            fun at(x: Double, y: Double) = st { notebook!!.view.pageScreen(0, x, y) }.let { it.first to it.second }
            fun tapes() = st { notebook!!.view.lying.values.flatten().filterIsInstance<PlacedObject>().filter { it.surface.kind == SurfaceKind.TAPE } }
            try {
                st { hand.pickFromBag(ruler(RulerMaterial.ACRYLIC)) }
                val o = st { hand.ruler.overlay.edge!! }
                finger(s, listOf(o.midX to o.midY, o.midX to o.midY)); twist(s, o.midX, o.midY, -40f)
                assertEquals(-40f, st { hand.ruler.overlay.edge!!.deg }, 0.2f)

                // Pulled off the page's edge at a slant, the strip stops there and stays parallel to the ruler.
                st { hand.pickFromBag(item(ToolType.TAPE)) }
                val wide = st { notebook!!.binding.widthMm!! }
                val (x0, y0) = at(wide - 45, 60.0)
                draw(s, wobbly(x0, y0, 90 * k, -20 * k))
                waitFor("a strip") { tapes().size == 1 }
                val strip = tapes().single()
                assertEquals("parallel to the ruler", -40f, strip.rotDeg, 0.2f)
                val r = Math.toRadians(strip.rotDeg.toDouble())
                assertEquals("up to the edge", wide, strip.xMm + strip.widthMm * cos(r) - strip.heightMm / 2 * sin(r), 0.3)
                shot("153-tape-along-the-ruler")

                // A free line, then the eraser along the ruler across it: one clean cut.
                st { hand.ruler.putAway(); hand.pickFromBag(item(ToolType.PEN)) }
                val (lx, ly) = at(30.0, 110.0)
                draw(s, (0..20).map { lx + 60 * k * it / 20 to ly })
                waitFor("a line") { strokes(s, page).size == 1 }
                st { hand.pickFromBag(ruler(RulerMaterial.ACRYLIC)); hand.pickFromBag(item(ToolType.ERASER)) }
                val e = st { hand.ruler.overlay.edge!! }
                finger(s, listOf(e.midX to e.midY, e.midX to e.midY)); twist(s, e.midX, e.midY, 90f)
                assertEquals("upright", 90f, st { hand.ruler.overlay.edge!!.deg })
                draw(s, wobbly(lx + 30 * k, ly - 10 * k, 12 * k, 20 * k))
                waitFor("cut in two") { strokes(s, page).size == 2 }
                val ends = strokes(s, page).sortedBy { l -> l.minOf { it.first } }
                assertEquals("where the pen landed, not where it strayed", 60.0, (ends[0].maxOf { it.first } + ends[1].minOf { it.first }) / 2, 0.6)
            } finally { st { hand.ruler.putAway(); closeNotebook() } }
        }
        // Gone for good, not into the wastebasket: other tests count the books in there.
        tidy(graph); graph.onSaveThread { it.disposeBook(book.id) }
    }

    /** The ruler in the bag: changed on its bench, hung in the satchel, and used on the bag itself. */
    @Test fun isChangedAndUsedInTheBag() {
        val graph = AppGraph.get(inst.targetContext); setUp(graph)
        ActivityScenario.launch(MainActivity::class.java).use { s ->
            waitFor("study screen") { on(s) { it.study != null } }
            fun <T> st(f: StudyScreen.() -> T): T = on(s) { a -> a.study!!.f() }
            fun <T> w(f: WorkshopView.() -> T): T = st { bag.openWorkshop().f() }
            fun look(id: Id) = w { workshop.contents.item(id)!!.stationery.style!!.let { graph.reader.look(it) as RulerStyle } }
            var kept: Pair<Id, LabelInk>? = null
            try {
                val id = w { workshop.contents.items.single { it.stationery.tool == ToolType.RULER }.stationery.id }
                val lights = w { workshop.contents.liveDividers.first { it.icon == "highlighter" } }
                w { showDivider(lights.id) }; shot("154-ruler-in-the-bag")
                w { openBench(id) }
                assertEquals(RulerStyle(), look(id)); shot("156-ruler-bench-wood")
                for (m in listOf(RulerMaterial.ACRYLIC, RulerMaterial.BRASS)) { w { rulerBench!!.commit(rulerBench!!.made.madeOf(m)) }; assertEquals(m, look(id).material); shot("157-ruler-bench-${m.code}") }
                w { rulerBench!!.commit(RulerStyle(RulerMaterial.PATTERN, pattern = SheetPattern.GINGHAM, patternArgb = 0xFF6F92B0.toInt())) }; shot("158-ruler-bench-printed")
                // On the scratch sheet it is held and drawn along as on a page.
                val sheet = { a: MainActivity -> a.study!!.bag.workshop!!.rulerBench!!.scratch as View }
                val e = w { rulerBench!!.ruler.edge!! }
                draw(s, (0..10).map { e.midX to e.midY + it * 10f }, MotionEvent.TOOL_TYPE_FINGER, v = sheet)
                assertEquals(e.y + 100, w { rulerBench!!.ruler.edge!!.y }, 0.5f)
                draw(s, wobbly(e.x - 200, e.y, 400f, 20f), v = sheet); assertEquals(1, w { rulerBench!!.scratch.strokes })
                w { rulerBench!!.commit(rulerBench!!.made.copy(lengthMm = RulerStyle.LONG_MM, ticks = false)) }; shot("159-ruler-bench-long")
                w { closeBench() }; assertEquals(300, look(id).lengthMm)

                // While decorating, tapping one brings it out over the open bag.
                w { showDivider(lights.id); setDecorating(true); hold(st { item(ToolType.PEN) }.stationery.id) }; Thread.sleep(300)
                val face = BagInk.faceOf(lights.id); kept = lights.id to w { workshop.contents.label(face) }
                val wood = w { workshop.setStyle(id, RulerStyle()); workshop.contents.ruler!! }
                w { penOnTable(List(2) { floatArrayOf(wood.place.xMm.toFloat(), wood.place.yMm.toFloat() + 50f) }) }; Thread.sleep(200)
                assertEquals(wood.stationery.id, w { ruler.id })
                val had = w { workshop.contents.label(face).strokes.size }
                val low = floatArrayOf(40f, 140f)
                w { penOnTable((0..30).map { floatArrayOf(low[0] + it * 3, low[1] + 2f * sin(it * 0.6f)) }) }; Thread.sleep(300)
                assertEquals(had + 1, w { workshop.contents.label(face).strokes.size })
                val pts = w { workshop.contents.label(face).strokes.last() }
                assertTrue("straight on the bag too", pts.xy.toList().chunked(2).map { it[1] }.let { it.max() - it.min() } < 0.3f)
                shot("160-ruler-over-the-bag")
                w { workshop.undo(); setDecorating(false) }; assertNull("back in the bag", w { ruler.id })

                // Up close, out of the satchel there.
                w { decorateDivider(workshop.contents.divider(lights.id)!!) }; Thread.sleep(500)
                w { decorBoard!!.atHand.ruler.pick(wood) }; Thread.sleep(200); shot("161-ruler-up-close")
                assertEquals(wood.stationery.id, w { decorBoard!!.atHand.satchel.out })
                w { closeDecorBoard() }
            } finally {
                w { closeDecorBoard(); setDecorating(false); closeBench(); workshop.setStyle(workshop.contents.ruler!!.stationery.id, RulerStyle()); kept?.let { (d, was) -> workshop.setLabel(BagInk.faceOf(d), was); workshop.setDecor(BagInk.faceOf(d), Decor.NONE) } }
                st { bag.closeWorkshop() }
            }

            // Out over the page it hangs beside the satchel, and its icon there puts it away.
            val clear = st { ruler(RulerMaterial.ACRYLIC) }
            st { hand.pickFromBag(clear) }; shot("162-ruler-beside-the-satchel")
            val x = st { satchel.width - satchel.k * 5 }; val y = st { satchel.flapBottom - satchel.k * 4 }
            for (a in listOf(MotionEvent.ACTION_DOWN, MotionEvent.ACTION_UP)) st { MotionEvent.obtain(t0, t0 + 20, a, x, y, 0).let { satchel.dispatchTouchEvent(it); it.recycle() } }
            assertNull(st { satchel.out })
        }
        tidy(graph)
    }

    /** TOOL-01: the eraser's looks are changed on its own bench, where it rubs out as it does on a page. */
    @Test fun theEraserIsRestyledOnItsBench() {
        val graph = AppGraph.get(inst.targetContext); setUp(graph)
        ActivityScenario.launch(MainActivity::class.java).use { s ->
            waitFor("study screen") { on(s) { it.study != null } }
            fun <T> w(f: WorkshopView.() -> T): T = on(s) { a -> a.study!!.bag.openWorkshop().f() }
            val id = w { workshop.contents.eraser!!.stationery.id }
            fun look() = w { workshop.contents.item(id)!!.stationery.style!!.let { graph.reader.look(it) } }
            try {
                w { openBench(id) }; shot("180-eraser-bench")
                for (k in listOf(EraserKind.BLOCK, EraserKind.PENCIL_TOP)) { w { eraserBench!!.commit(eraserBench!!.made.ofKind(k)) }; assertEquals(EraserStyle(k), look()); shot("181-eraser-bench-${k.code}") }
                val fancy = EraserStyle(sleeveArgb = 0xFFF6EEDD.toInt(), pattern = SheetPattern.FLORAL, patternArgb = 0xFFC46A7A.toInt())
                w { eraserBench!!.commit(fancy) }; assertEquals(fancy, look())
                w { eraserBench!!.scrollControls(0.5f) }
                val sheet = { a: MainActivity -> a.study!!.bag.workshop!!.eraserBench!!.scratch as View }
                val k = w { eraserBench!!.scratch.pxPerMm }
                draw(s, (0..30).map { 30f * k to it * 3f * k }, v = sheet); assertEquals(1, w { eraserBench!!.scratch.strokes }); shot("182-eraser-bench-printed")
                w { eraserBench!!.scratch.undo() }; assertEquals(0, w { eraserBench!!.scratch.strokes })
                w { closeBench() }; shot("183-eraser-on-the-flap")
            } finally { w { closeBench() }; on(s) { it.study!!.bag.closeWorkshop() } }
        }
        tidy(graph)
    }
}
