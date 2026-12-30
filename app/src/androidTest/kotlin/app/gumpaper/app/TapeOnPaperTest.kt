package app.gumpaper.app

// Spec: OBJECT-01, OBJECT-02, OBJECT-03, OBJECT-04, OBJECT-07, OBJECT-10, OBJECT-11, OBJECT-12, OBJECT-13, OBJECT-14, OBJECT-22, OBJECT-23, OBJECT-24, OBJECT-25, OBJECT-26, AC-10, AC-11, BAG-16, BAG-18, PERF-06

import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.os.SystemClock
import android.util.Log
import android.view.InputDevice
import android.view.MotionEvent
import android.view.View
import android.view.ViewGroup
import androidx.test.core.app.ActivityScenario
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import app.gumpaper.app.create.BibleSetup
import app.gumpaper.app.graph.AppGraph
import app.gumpaper.app.pictures.ObjectArt
import app.gumpaper.core.Id
import app.gumpaper.core.MmRect
import app.gumpaper.core.MmSize
import app.gumpaper.core.edit.Edit
import app.gumpaper.core.edit.Op
import app.gumpaper.core.model.Book
import app.gumpaper.core.model.ContainerKind
import app.gumpaper.core.model.Finish
import app.gumpaper.core.model.FrameStyle
import app.gumpaper.core.model.Material
import app.gumpaper.core.model.ObjectLook
import app.gumpaper.core.model.Placed
import app.gumpaper.core.model.PlacedObject
import app.gumpaper.core.model.Sheet
import app.gumpaper.core.model.Surface
import app.gumpaper.core.model.SurfaceKind
import app.gumpaper.core.model.TapeEnd
import app.gumpaper.core.model.ToolType
import app.gumpaper.ink.Beneath
import app.gumpaper.ink.LyingArt
import app.gumpaper.ink.PageDrawing
import app.gumpaper.ink.SurfaceArt
import app.gumpaper.ink.TileContent
import app.gumpaper.ink.TileRenderer
import app.gumpaper.store.NotebookShelf
import app.gumpaper.store.StarterBag
import app.gumpaper.text.layout.NotebookBinding
import java.io.File
import java.io.FileOutputStream
import kotlin.math.abs
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith

/**
 * Tape end to end (WU-27): strips pulled off a roll with the pen, what they join, hold down and
 * let go, one stroke across everything, the eraser over them, every material over print and
 * ink, and a notebook full of washi scrolling.
 */
@RunWith(AndroidJUnit4::class)
class TapeOnPaperTest {
    private val inst = InstrumentationRegistry.getInstrumentation()
    private val everywhere = MmRect(-1e5, -1e5, 1e5, 1e5)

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

    private fun save(bmp: Bitmap, name: String) {
        val dir = File(inst.targetContext.getExternalFilesDir(null), "screenshots").apply { mkdirs() }
        FileOutputStream(File(dir, "$name.png")).use { bmp.compress(Bitmap.CompressFormat.PNG, 90, it) }
    }

    private fun shot(name: String) { inst.waitForIdleSync(); Thread.sleep(600); inst.uiAutomation.takeScreenshot()?.let { save(it, name) } }

    private var t0 = 0L
    private fun ev(action: Int, x: Float, y: Float, t: Long, stylus: Boolean): MotionEvent {
        val props = arrayOf(MotionEvent.PointerProperties().apply { id = 0; toolType = if (stylus) MotionEvent.TOOL_TYPE_STYLUS else MotionEvent.TOOL_TYPE_FINGER })
        val c = MotionEvent.PointerCoords().apply { this.x = x; this.y = y; pressure = 0.5f; size = 0.01f; touchMajor = 12f; touchMinor = 12f }
        return MotionEvent.obtain(t0, t, action, 1, props, arrayOf(c), 0, 0, 1f, 1f, 0, 0, if (stylus) InputDevice.SOURCE_STYLUS else InputDevice.SOURCE_TOUCHSCREEN, 0)
    }

    /** The pen drawn straight from ([x0], [y0]) to ([x1], [y1]). */
    private fun pen(s: ActivityScenario<MainActivity>, x0: Float, y0: Float, x1: Float, y1: Float, n: Int = 30) {
        t0 = SystemClock.uptimeMillis()
        on(s) { a -> for (i in 0..n) a.study!!.ipv.dispatchTouchEvent(ev(when (i) { 0 -> MotionEvent.ACTION_DOWN; n -> MotionEvent.ACTION_UP; else -> MotionEvent.ACTION_MOVE }, x0 + (x1 - x0) * i / n, y0 + (y1 - y0) * i / n, t0 + i * 8L, true)) }
        Thread.sleep(250)
    }

    /** A finger held on ([x], [y]) until the thing lifts, moved by ([dx], [dy]), then let go. */
    private fun drag(s: ActivityScenario<MainActivity>, x: Float, y: Float, dx: Float = 0f, dy: Float = 0f, midway: (() -> Unit)? = null) {
        t0 = SystemClock.uptimeMillis()
        on(s) { a -> a.study!!.ipv.dispatchTouchEvent(ev(MotionEvent.ACTION_DOWN, x, y, t0, false)) }
        Thread.sleep(750)
        if (dx != 0f || dy != 0f) for (i in 1..12) {
            on(s) { a -> a.study!!.ipv.dispatchTouchEvent(ev(MotionEvent.ACTION_MOVE, x + dx * i / 12, y + dy * i / 12, SystemClock.uptimeMillis(), false)) }
            Thread.sleep(16)
        }
        midway?.invoke()
        on(s) { a -> a.study!!.ipv.dispatchTouchEvent(ev(MotionEvent.ACTION_UP, x + dx, y + dy, SystemClock.uptimeMillis(), false)) }
        Thread.sleep(250)
    }

    private fun find(root: View?, test: (View) -> Boolean): View? {
        if (root == null) return null
        if (test(root)) return root
        if (root is ViewGroup) for (i in 0 until root.childCount) find(root.getChildAt(i), test)?.let { return it }
        return null
    }

    private fun setUp(graph: AppGraph): Book {
        if (BibleSetup.firstBible(graph) == null) graph.onSaveThread { BibleSetup.importAndBind(graph, SamplePackage.files) { _, _ -> } }
        graph.onSaveThread { s -> s.db.exec("DELETE FROM meta WHERE key LIKE 'study.notebook.%'") }
        return BibleSetup.firstBible(graph)!!
    }

    private fun MainActivity.take(pick: (List<Pair<Id, Sheet?>>) -> Id) = study!!.let { st ->
        val rolls = st.bag.workshopContents().items.filter { it.stationery.tool == ToolType.TAPE && it.stationery.trashedAt == null }
        val id = pick(rolls.map { it.stationery.id to AppGraph.get(this).reader.look(it.stationery.style!!) as? Sheet })
        st.hand.pickFromBag(st.bag.workshopContents().item(id)!!)
    }
    /** Takes the first roll of [m] in hand. */
    private fun roll(s: ActivityScenario<MainActivity>, m: Material) { on(s) { a -> a.take { all -> all.first { it.second?.look?.material == m }.first } }; Thread.sleep(150) }
    private fun tool(s: ActivityScenario<MainActivity>, t: ToolType) { on(s) { a -> a.study!!.let { st -> st.hand.pickFromBag(st.bag.workshopContents().items.first { it.stationery.tool == t && it.stationery.trashedAt == null }) } }; Thread.sleep(150) }

    /** WU-27 1 to 4: join, anchor, one stroke across it all, peel, and one undo for each. */
    @Test fun tapeJoinsHoldsAndLetsGo() {
        val graph = AppGraph.get(inst.targetContext)
        val bible = setUp(graph)
        val book = graph.onSaveThread { store ->
            val d = NotebookShelf.newDraft(store, bible.bag, NotebookBinding(), System.currentTimeMillis(), Id::new)
            NotebookShelf.bind(store, d.id, System.currentTimeMillis(), Id::new); d
        }
        ActivityScenario.launch(MainActivity::class.java).use { s ->
            waitFor("study screen") { on(s) { it.study != null } }
            on(s) { a -> a.study!!.openNotebook(book) }
            waitFor("notebook tiles") { on(s) { a -> a.study!!.notebook!!.view.let { it.tiles.busy == 0 && it.pxPerMm > 0f } } }
            fun lying(): List<PlacedObject> = on(s) { a -> a.study!!.notebook!!.view.lying.values.flatten().filterIsInstance<PlacedObject>().filter { it.trashedAt == null } }
            fun now(id: Id) = lying().single { it.id == id }
            fun screen(id: Id, dy: Double = 0.0): FloatArray = now(id).let { o -> on(s) { a -> val v = a.study!!.notebook!!.view; val (x, y) = v.pageScreen(v.indexOf(o.parent), o.centre.x, o.centre.y + dy); floatArrayOf(x, y) } }
            fun ink(id: Id) = on(s) { a -> a.study!!.notebook!!.doc.inkIn(id, everywhere).size }
            fun settled() = waitFor("page drawn") { on(s) { a -> a.study!!.notebook!!.view.tiles.busy == 0 } }
            fun undo() { on(s) { a -> a.study!!.undo() }; Thread.sleep(150) }
            val k = on(s) { a -> a.study!!.notebook!!.view.pxPerMm }

            // Two pieces of paper side by side.
            val page = on(s) { a -> a.study!!.notebook!!.pages.all[0].id }
            fun card(x: Double, y: Double, w: Double, h: Double, argb: Long, n: Long): Id {
                val t = System.currentTimeMillis() + n; val look = ObjectLook(paperArgb = argb.toInt())
                val f = Surface(Id.new(), book.id, SurfaceKind.SCRAP, parent = page, orderKey = Placed.stackKeyOf(t), size = MmSize(w, h), createdAt = t, modifiedAt = t)
                on(s) { a -> a.study!!.notebook!!.doc.perform(Edit(Id.new(), book.id, listOf(Op.AddObject(PlacedObject(f, look, x, y).looking(look))))) }
                return f.id
            }
            val left = card(18.0, 20.0, 42.0, 50.0, 0xFFB9D3C4, 0); val right = card(59.0, 26.0, 42.0, 40.0, 0xFFE6B8A2, 1)
            waitFor("two papers") { lying().size == 2 }
            val l0 = now(left); val r0 = now(right)

            // A strip across both joins them (OBJECT-13).
            roll(s, Material.WASHI)
            val seam = screen(left).let { p -> floatArrayOf(p[0] + 21 * k, p[1]) }
            pen(s, seam[0] - 14 * k, seam[1], seam[0] + 14 * k, seam[1] + 3f)
            waitFor("a strip") { lying().size == 3 }
            val strip = lying().single { it.surface.kind == SurfaceKind.TAPE }
            assertEquals("a nearly level pull lies level", 0f, strip.rotDeg, 0.001f)
            assertEquals("as long as the pull", 28.0, strip.widthMm, 1.0)
            settled(); shot("100-tape-joins")

            // Either one brings the other and the tape, as one step.
            val p = screen(left, 17.0)
            drag(s, p[0], p[1], 0f, 24 * k) { shot("101-tape-lifted") }
            waitFor("moved") { now(left).yMm > l0.yMm + 10 }
            val dy = now(left).yMm - l0.yMm
            assertEquals("the other came along", dy, now(right).yMm - r0.yMm, 0.01); assertEquals("and the tape", dy, now(strip.id).yMm - strip.yMm, 0.01)
            undo()
            assertEquals("one undo", l0.yMm, now(left).yMm, 0.01); assertEquals(r0.yMm, now(right).yMm, 0.01); assertEquals(strip.yMm, now(strip.id).yMm, 0.01)

            // A strip over the edge onto the page holds them all down (OBJECT-10, OBJECT-11).
            roll(s, Material.CLEAR)
            val edge = screen(right).let { q -> floatArrayOf(q[0] + 21 * k, q[1] - 6 * k) }
            pen(s, edge[0] - 9 * k, edge[1], edge[0] + 9 * k, edge[1])
            waitFor("the second strip") { lying().size == 4 }
            val holds = lying().single { it.surface.kind == SurfaceKind.TAPE && it.id != strip.id }
            drag(s, p[0], p[1], 0f, 24 * k)
            assertEquals("held down", l0.yMm, now(left).yMm, 0.01)
            press(s); settled(); shot("102-tape-holds")

            // AC-10: one line across paper, paper, tape and page; every part belongs to what it is on.
            tool(s, ToolType.PEN)
            val a0 = screen(left); val pageBefore = ink(page)
            pen(s, a0[0] - 8 * k, a0[1] - 3 * k, edge[0] + 20 * k, edge[1] + 2 * k, 60)
            waitFor("ink") { ink(left) > 0 }
            for (id in listOf(left, right, strip.id, holds.id)) assertEquals("one part on each", 1, ink(id))
            assertTrue("and the page", ink(page) > pageBefore)
            settled(); shot("103-one-stroke")
            undo()
            assertEquals("one undo takes the whole stroke", listOf(0, 0, 0, 0, pageBefore), listOf(left, right, strip.id, holds.id, page).map(::ink))
            on(s) { a -> a.study!!.redo() }; Thread.sleep(150)

            // Peeled off, it lets them go, and its own ink goes with it (OBJECT-14).
            val h = screen(holds.id)
            drag(s, h[0] + 4 * k, h[1], 14 * k, 45 * k)
            waitFor("peeled") { now(holds.id).yMm > holds.yMm + 20 }
            assertEquals(1, ink(holds.id))
            drag(s, p[0], p[1], 0f, 18 * k)
            waitFor("free again") { now(left).yMm > l0.yMm + 8 }
            settled(); shot("104-tape-peeled")

            // Held and let go, its menu.
            val m = screen(strip.id)
            drag(s, m[0], m[1])
            waitFor("tape menu") { on(s) { a -> a.study!!.things.clipMenuView != null } }
            shot("105-tape-menu")
            on(s) { a -> find(a.study!!.things.clipMenuView) { it.contentDescription?.toString() == "Peel it off" }!!.performClick() }
            waitFor("off") { lying().none { it.id == strip.id } }
            undo(); assertTrue(lying().any { it.id == strip.id })
            waitFor("saved") { graph.reader.objectsInBook(book.id).count { it.trashedAt == null } == 4 }
        }
        Thread.sleep(1500)
        graph.onSaveThread { st -> graph.saves.flush(); st.db.exec("DELETE FROM meta WHERE key LIKE 'study.position.%'"); st.setMeta("study.notebook.${bible.id}", ""); st.disposeBook(book.id) }
    }

    /** Closes a hold menu left open by a drag that went nowhere. */
    private fun press(s: ActivityScenario<MainActivity>) { on(s) { a -> if (a.study!!.things.clipMenuView != null) a.study!!.back() else false }; Thread.sleep(150) }

    /** The same rolls on the Bible page: over scripture, and the eraser reaches only what is on top (AC-11). */
    @Test fun tapeOverScripture() {
        val graph = AppGraph.get(inst.targetContext); setUp(graph)
        ActivityScenario.launch(MainActivity::class.java).use { s ->
            waitFor("study screen") { on(s) { it.study != null && it.study!!.width > 0 } }
            val study = on(s) { a -> a.study!! }; val page = study.page
            on(s) { _ -> study.jumpTo(0, 1); study.hand.selectPen() }
            waitFor("page drawn") { on(s) { _ -> page.tiles.busy == 0 && page.pxPerMm > 0f } }
            fun strips() = on(s) { _ -> page.layer.lying.values.flatten().filter { it.surface.kind == SurfaceKind.TAPE } }
            fun width(id: Id) = on(s) { _ -> study.doc.inkIn(id, everywhere).sumOf { it.portion.bounds.width } }
            val paper = on(s) { _ -> page.surface!! }
            val before = strips().map { it.id }.toSet(); var steps = 0
            val x = page.left + page.width * 0.35f; val y = page.top + page.height * 0.42f; val k = on(s) { _ -> page.pxPerMm }
            val was = width(paper)
            pen(s, x, y, x + 50 * k, y); steps++
            waitFor("ink on the page") { width(paper) > was + 40 }
            roll(s, Material.CLEAR)
            // Well past the eraser's sweep each way: ink beside the tape is rubbed out, as it should be.
            pen(s, x + 8 * k, y, x + 42 * k, y); steps++
            waitFor("tape on the page") { strips().size == before.size + 1 }
            val tape = strips().single { it.id !in before }
            tool(s, ToolType.PEN)
            pen(s, x + 18 * k, y + 1.5f * k, x + 32 * k, y + 1.5f * k); steps++
            waitFor("ink on the tape") { width(tape.id) > 12 }
            val under = width(paper)
            waitFor("drawn") { on(s) { _ -> page.tiles.busy == 0 } }; shot("106-tape-scripture")
            tool(s, ToolType.ERASER)
            pen(s, x + 17 * k, y + 1 * k, x + 33 * k, y + 1 * k, 60); steps++
            waitFor("rubbed off the tape") { width(tape.id) < 3 }
            assertEquals("the line beneath is still there", under, width(paper), 0.2)
            // The rest of the starter rolls, one under the other.
            on(s) { _ -> study.hand.selectPen() }
            StarterBag.TAPES.indices.filter { it % 2 == 0 }.forEachIndexed { row, i ->
                on(s) { a -> a.take { it[i].first } }; Thread.sleep(150)
                pen(s, x - 20 * k, y + (row + 1) * 17 * k, x + 50 * k, y + (row + 1) * 17 * k); steps++
            }
            waitFor("drawn again") { on(s) { _ -> page.tiles.busy == 0 } }; shot("107-tape-rolls")
            repeat(steps) { on(s) { _ -> study.undo() }; Thread.sleep(150) }
            waitFor("all undone") { strips().map { it.id }.toSet() == before }
        }
        Thread.sleep(1500)
        graph.onSaveThread { st -> graph.saves.flush(); st.db.exec("DELETE FROM meta WHERE key LIKE 'study.position.%'") }
    }

    /** BAG-16, TOOL-02: the ring fans its rolls out, and a roll has its own bench. */
    @Test fun rollsInTheBag() {
        val graph = AppGraph.get(inst.targetContext); val bible = setUp(graph); var made: Id? = null
        ActivityScenario.launch(MainActivity::class.java).use { s ->
            waitFor("study screen") { on(s) { it.study != null && it.study!!.width > 0 } }
            on(s) { a -> a.study!!.bag.openWorkshop().let { w -> w.showDivider(w.workshop.contents.liveDividers.first { it.icon == "tape" }.id) } }
            shot("108-tape-ring")
            on(s) { a -> a.study!!.bag.workshop!!.let { w -> w.openContainer = w.workshop.contents.containers.first { it.container.kind == ContainerKind.TAPE_RING && it.container.trashedAt == null }.container.id; w.invalidateBooks() } }
            shot("109-tape-ring-open")
            made = on(s) { a -> a.study!!.bag.workshop!!.makePad(ToolType.TAPE)!! }
            waitFor("tape bench") { on(s) { a -> a.study!!.bag.workshop!!.padBench != null } }
            shot("110-tape-bench")
            on(s) { a ->
                val b = a.study!!.bag.workshop!!.padBench!!
                find(b) { it.contentDescription?.toString() == "Frosted" }!!.performClick()
                assertEquals(Material.FROSTED, b.made.look.material)
                assertNotNull("in the open ring", a.study!!.bag.workshopContents().item(made!!)!!.place.container)
                b.scrollControls(0.6f)
            }
            shot("111-tape-bench-more")
            on(s) { a -> a.study!!.bag.workshop!!.closeBench(); assertTrue(a.study!!.bag.workshop!!.workshop.toggleQuickSlot(made!!)) }
            shot("112-tape-quick-slot")
        }
        Thread.sleep(800)
        inst.runOnMainSync { graph.workshop(bible.bag).let { w -> made?.let { w.trash(it); w.dispose(it) } } }
        graph.onSaveThread { graph.saves.flush() }
    }

    // ---- Materials ----

    private val pageArgb = 0xFFF6F1E4.toInt()
    private val print = 0xFF2A2622.toInt(); private val yellow = 0xFFFFE27A.toInt()

    /** Print and a broad highlighter band crossing the strip, top to bottom, on plain paper. */
    private val under = object : SurfaceArt {
        private val p = Paint(Paint.ANTI_ALIAS_FLAG)
        override fun drawPaper(canvas: Canvas, local: MmRect, pxPerMm: Double) { canvas.drawColor(pageArgb); p.color = yellow; canvas.drawRect(20f, 0f, 30f, 100f, p) }
        override fun drawPrinted(canvas: Canvas, local: MmRect, pxPerMm: Double) { p.color = print; canvas.drawRect(40f, 0f, 41.2f, 100f, p); for (i in 0..8) canvas.drawRect(50f + i, 0f, 50.35f + i, 100f, p) }
        override val opaque = true
    }

    private fun strip(m: Material, argb: Int): Bitmap =
        // Without texture or shine, so a colour is a colour.
        strip(ObjectLook(paperArgb = argb, tapeEnd = TapeEnd.SQUARE, finish = Finish.MATTE).madeOf(m).copy(texture = 0f), SurfaceKind.TAPE)

    private fun strip(look: ObjectLook, kind: SurfaceKind): Bitmap {
        val k = 8.0; val area = MmRect(0.0, 0.0, 70.0, 20.0)
        val graph = AppGraph.get(inst.targetContext); val bag = Id.new()
        val f = Surface(Id.new(), bag, kind, parent = bag, orderKey = "a", size = MmSize(60.0, 10.0), createdAt = 0, modifiedAt = 0)
        val o = PlacedObject(f, look, 5.0, 5.0).looking(look)
        val lying = object : LyingArt {
            override val seeThrough = !look.opaque
            override val area = o.area(ObjectArt.REACH_MM)
            override fun draw(canvas: Canvas, local: MmRect, pxPerMm: Double, renderer: TileRenderer, beneath: Beneath?) {
                canvas.save(); canvas.translate(5f, 5f)
                graph.objectArt.draw(canvas, o, bag, pxPerMm, MmRect(-5.0, -5.0, 65.0, 15.0), emptyList(), renderer, false, beneath = beneath, pageArgb = pageArgb)
                canvas.restore()
            }
        }
        val b = Bitmap.createBitmap((area.width * k).toInt(), (area.height * k).toInt(), Bitmap.Config.ARGB_8888)
        PageDrawing.draw(Canvas(b), TileRenderer(graph.meshes), area, k, TileContent(under, emptyList(), lying = listOf(lying)))
        return b
    }

    private fun far(a: Int, b: Int) = maxOf(abs(Color.red(a) - Color.red(b)), abs(Color.green(a) - Color.green(b)), abs(Color.blue(a) - Color.blue(b)))

    /** WU-27 6: every preset over paper, highlighter, a bold mark and fine print, against its reference colours. */
    @Test fun everyMaterialLooksLikeItself() {
        val pink = 0xFFF08A98.toInt()
        // What each shows of plain paper, highlighter and a bold printed mark. Drawn by the same
        // code as the approved picture of 2026-12-22; a change here is a change of look.
        val golden = mapOf(
            Material.CLEAR to intArrayOf(0xFFE8838A.toInt(), 0xFFF07C51.toInt(), 0xFF3C2021.toInt()), Material.FROSTED to intArrayOf(0xFFE9848B.toInt(), 0xFFF07D59.toInt(), 0xFF7D4549.toInt()),
            // Thin paper hides the page and pale tints, and lets only what is bold ghost through.
            Material.WASHI to intArrayOf(pink, pink, 0xFF835357.toInt()), Material.MASKING to intArrayOf(pink, pink, 0xFF9D6066.toInt()),
            Material.FABRIC to intArrayOf(pink, pink, pink), Material.VINYL to intArrayOf(pink, pink, pink),
        )
        val sheet = Bitmap.createBitmap(560, 160 * golden.size, Bitmap.Config.ARGB_8888); val c = Canvas(sheet)
        val wrong = ArrayList<String>()
        golden.entries.forEachIndexed { row, (m, want) ->
            val b = strip(m, pink); c.drawBitmap(b, 0f, 160f * row, null)
            val got = intArrayOf(b.getPixel(12 * 8, 80), b.getPixel(25 * 8, 80), b.getPixel((40.6 * 8).toInt(), 80))
            Log.i("GumPaperTest", "OBJECT-22 $m " + got.joinToString { Integer.toHexString(it) })
            got.forEachIndexed { i, g -> if (far(g, want[i]) > 10) wrong += "$m ${listOf("paper", "highlighter", "bold")[i]}: ${Integer.toHexString(g)}, wanted ${Integer.toHexString(want[i])}" }
            assertEquals("the page beside it is untouched", pageArgb, b.getPixel(2 * 8, 80))
        }
        save(sheet, "113-tape-materials")
        assertTrue(wrong.joinToString("\n"), wrong.isEmpty())
    }

    /** OBJECT-22 (owner, 2026-12-30: a sticker was see-through on the bench and solid on the page): a border or frame hides only what is under itself. */
    @Test fun aBorderedStickerShowsThePageThroughIt() {
        for (m in listOf(Material.CLEAR, Material.FROSTED)) {
            val plain = ObjectLook().madeOf(m).copy(texture = 0f); val without = strip(plain, SurfaceKind.STICKER)
            for (look in listOf(plain.copy(borderMm = 1.5), plain.copy(frame = FrameStyle.PRINT, frameMm = 1.5))) {
                val b = strip(look, SurfaceKind.STICKER)
                save(b, "115-bordered-sticker-$m-${look.frame}")
                // Highlighter and a bold printed mark, well inside it.
                for (x in intArrayOf(25 * 8, (40.6 * 8).toInt())) assertTrue("$m at $x: ${Integer.toHexString(b.getPixel(x, 80))}, without a border ${Integer.toHexString(without.getPixel(x, 80))}", far(b.getPixel(x, 80), without.getPixel(x, 80)) <= 6)
            }
        }
    }

    /** WU-04's rule with see-through tape everywhere: forty pages, a dozen strips on each. */
    @Test fun aNotebookFullOfWashiScrolls() {
        val graph = AppGraph.get(inst.targetContext); val bible = setUp(graph)
        val book = graph.onSaveThread { store ->
            val now = System.currentTimeMillis()
            val d = NotebookShelf.newDraft(store, bible.bag, NotebookBinding(), now, Id::new); NotebookShelf.bind(store, d.id, now, Id::new)
            store.db.transaction {
                val size = MmSize(NotebookBinding().widthMm!!, NotebookBinding().heightMm!!)
                val first = store.surfaces(d.id).filter { it.kind == SurfaceKind.PAGE }.maxOfOrNull { it.orderKey } ?: "a"
                for (n in 0 until 40) {
                    val page = Surface(Id.new(), d.id, SurfaceKind.PAGE, orderKey = first + "z" + "%04d".format(n), size = size, createdAt = now, modifiedAt = now)
                    store.insertSurface(page)
                    for (j in 0 until 12) {
                        val r = StarterBag.TAPES[(n + j) % StarterBag.TAPES.size]
                        val f = Surface(Id.new(), d.id, SurfaceKind.TAPE, parent = page.id, orderKey = Placed.stackKeyOf(now + n * 12 + j), size = MmSize(size.width * 0.6, r.size.height), createdAt = now, modifiedAt = now)
                        store.insertObject(PlacedObject(f, r.look, 10.0 + j % 3 * 12, 10.0 + j * (size.height - 40) / 12, rotDeg = (j * 5 % 13 - 6).toFloat()).looking(r.look))
                    }
                }
            }
            d
        }
        try {
            ActivityScenario.launch(MainActivity::class.java).use { s ->
                waitFor("study screen") { on(s) { it.study != null && it.study!!.width > 0 } }
                on(s) { a -> a.study!!.openNotebook(book) }
                waitFor("notebook tiles", 60_000) { on(s) { a -> a.study!!.notebook?.view?.let { it.tiles.busy == 0 && it.pxPerMm > 0f } == true } }
                val v = on(s) { a -> a.study!!.notebook!!.view }; val step = v.height / 60f
                fun counts() = on(s) { _ -> v.stats.let { Triple(it.frames, it.blurryFrames, it.blankFrames) } }
                on(s) { _ -> v.panBy(0f, -v.height * 2f) }
                waitFor("tape drawn", 60_000) { on(s) { _ -> v.tiles.busy == 0 } }
                shot("114-washi-pages")
                val (f0, u0, b0) = counts()
                repeat(300) { on(s) { _ -> v.panBy(0f, -step) }; Thread.sleep(16) }
                val (f1, u1, b1) = counts()
                Log.i("GumPaperTest", "OBJECT-26 steady: frames=${f1 - f0} blurry=${u1 - u0} blank=${b1 - b0}; tiles: " + on(s) { _ -> v.tiles.timing.summary().replace('\n', ';') })
                assertTrue("steady scroll showed bare paper in ${b1 - b0} of ${f1 - f0} frames", (b1 - b0) * 5 <= (f1 - f0))
                on(s) { a -> a.study!!.back() }
            }
        } finally {
            graph.onSaveThread { st -> graph.saves.flush(); st.setMeta("study.notebook.${bible.id}", ""); st.disposeBook(book.id) }
        }
    }
}
