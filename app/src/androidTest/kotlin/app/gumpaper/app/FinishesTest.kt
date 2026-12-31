package app.gumpaper.app

// Spec: FINISH-01, FINISH-03, FINISH-05, GATE-08, PERF-11, TOOL-03, ACC-01

import android.animation.ValueAnimator
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.LinearGradient
import android.graphics.Paint
import android.graphics.Shader
import android.os.ParcelFileDescriptor
import android.os.SystemClock
import android.util.Log
import android.view.InputDevice
import android.view.MotionEvent
import android.view.View
import android.view.ViewGroup
import android.widget.TextView
import androidx.test.core.app.ActivityScenario
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import app.gumpaper.app.bag.WorkshopView
import app.gumpaper.app.create.BibleSetup
import app.gumpaper.app.graph.AppGraph
import app.gumpaper.app.study.StudyScreen
import app.gumpaper.core.Id
import app.gumpaper.core.MmRect
import app.gumpaper.core.MmSize
import app.gumpaper.core.edit.Edit
import app.gumpaper.core.edit.Op
import app.gumpaper.core.model.BrushStyle
import app.gumpaper.core.model.Finish
import app.gumpaper.core.model.Material
import app.gumpaper.core.model.ObjectLook
import app.gumpaper.core.model.Placed
import app.gumpaper.core.model.PlacedObject
import app.gumpaper.core.model.RulerStyle
import app.gumpaper.core.model.Sheet
import app.gumpaper.core.model.Surface
import app.gumpaper.core.model.SurfaceKind
import app.gumpaper.core.model.TapeEnd
import app.gumpaper.core.model.ToolType
import app.gumpaper.ink.FinishInk
import app.gumpaper.ink.Flecks
import app.gumpaper.store.HeavyDataset
import app.gumpaper.store.NotebookShelf
import app.gumpaper.text.layout.NotebookBinding
import app.gumpaper.text.layout.PageSize
import java.io.File
import java.io.FileOutputStream
import kotlin.math.sin
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith

/**
 * Finishes in the app (WU-32): chosen on the benches, kept by what was already made, lit only as
 * the page moves, and light enough to scroll through a page full of them.
 */
@RunWith(AndroidJUnit4::class)
class FinishesTest {
    private val inst = InstrumentationRegistry.getInstrumentation()

    private fun <T> on(s: ActivityScenario<MainActivity>, f: (MainActivity) -> T): T {
        var r: Result<T>? = null
        s.onActivity { a -> r = runCatching { f(a) } }
        return r!!.getOrThrow()
    }

    private fun waitFor(what: String, timeoutMs: Long = 40_000, cond: () -> Boolean) {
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

    private fun shell(cmd: String): String =
        ParcelFileDescriptor.AutoCloseInputStream(inst.uiAutomation.executeShellCommand(cmd)).use { it.readBytes().toString(Charsets.UTF_8) }

    private fun find(root: View?, test: (View) -> Boolean): View? {
        if (root == null) return null
        if (test(root)) return root
        if (root is ViewGroup) for (i in 0 until root.childCount) find(root.getChildAt(i), test)?.let { return it }
        return null
    }

    private fun write(s: ActivityScenario<MainActivity>, x: Float, y: Float) {
        val t0 = SystemClock.uptimeMillis(); val n = 60
        on(s) { a ->
            for (i in 0..n) {
                val props = arrayOf(MotionEvent.PointerProperties().apply { id = 0; toolType = MotionEvent.TOOL_TYPE_STYLUS })
                val c = arrayOf(MotionEvent.PointerCoords().apply { this.x = x + i * 6; this.y = y + 40 * sin(i * 0.35f); pressure = 0.5f; size = 0.01f })
                val action = when (i) { 0 -> MotionEvent.ACTION_DOWN; n -> MotionEvent.ACTION_UP; else -> MotionEvent.ACTION_MOVE }
                a.study!!.ipv.dispatchTouchEvent(MotionEvent.obtain(t0, t0 + i * 8L, action, 1, props, c, 0, 0, 1f, 1f, 0, 0, InputDevice.SOURCE_STYLUS, 0))
            }
        }
        Thread.sleep(300)
    }

    private fun bible(graph: AppGraph) = run {
        if (BibleSetup.firstBible(graph) == null) graph.onSaveThread { BibleSetup.importAndBind(graph, SamplePackage.files) { _, _ -> } }
        graph.onSaveThread { s -> s.db.exec("DELETE FROM meta WHERE key LIKE 'study.notebook.%'") }
        BibleSetup.firstBible(graph)!!
    }
    private fun tidy(graph: AppGraph, book: Id) = graph.onSaveThread { s ->
        graph.saves.flush(); s.db.exec("DELETE FROM meta WHERE key LIKE 'study.position.%' OR key LIKE 'study.notebook.%'"); s.disposeBook(book)
    }

    private fun lay(s: ActivityScenario<MainActivity>, kind: SurfaceKind, x: Double, y: Double, w: Double, h: Double, look: ObjectLook) = on(s) { a ->
        val n = a.study!!.notebook!!; val now = System.currentTimeMillis()
        val at = Surface(Id.new(), n.book.id, kind, parent = n.pages.all[0].id, orderKey = Placed.stackKeyOf(now) + "%06d".format((y * 100).toInt()), size = MmSize(w, h), createdAt = now, modifiedAt = now)
        n.doc.perform(Edit(Id.new(), n.book.id, listOf(Op.AddObject(PlacedObject(at, look, x, y).looking(look)))))
    }

    /** Dillon's log of 2026-12-30: the first glitter stroke stopped for a tenth of a second while flecks of a size nobody had made ahead were made. */
    @Test fun flecksOfEverySizeAreReadyBeforeThePen() {
        for (f in listOf(Finish.GLITTER, Finish.METALLIC)) {
            Flecks.warm(BrushStyle(ToolType.PEN, 0xFF1F2A44.toInt(), 0.5f, finish = f))
            val ready = Flecks.ready
            for (k in 1..60) Flecks.look(FinishInk.fieldOf(f)!!, k.toDouble())
            assertEquals("made only when drawn, $f", ready, Flecks.ready)
        }
    }

    @Test fun areChosenOnTheBenchesAndKeptByWhatWasMade() {
        val graph = AppGraph.get(inst.targetContext); val bible = bible(graph)
        val book = graph.onSaveThread { store -> NotebookShelf.newDraft(store, bible.bag, NotebookBinding(), System.currentTimeMillis(), Id::new).also { NotebookShelf.bind(store, it.id, System.currentTimeMillis(), Id::new) } }
        ActivityScenario.launch(MainActivity::class.java).use { s ->
            waitFor("study screen") { on(s) { it.study != null && it.study!!.width > 0 } }
            fun <T> st(f: StudyScreen.() -> T): T = on(s) { a -> a.study!!.f() }
            fun <T> w(f: WorkshopView.() -> T): T = st { bag.openWorkshop().f() }
            fun choose(name: String) = w { find(this) { it.contentDescription?.toString() == name }!!.performClick() }
            fun look(id: Id) = w { workshop.contents.item(id)!!.stationery.style!!.let { graph.reader.look(it) } }
            val made = ArrayList<Id>()
            try {
                val pen = w { makeTool(ToolType.PEN)!! }.also { made += it }
                w { bench!!.commit((look(pen) as BrushStyle).copy(argb = 0xFFB8862B.toInt(), sizeMm = 1.4f)) }
                // The colour mixer is built when it is asked for, straight under its button.
                fun mixer() = w { find(this) { it.contentDescription?.toString() == "Hue" } }
                assertEquals(null, mixer())
                w { find(this) { (it as? TextView)?.text?.toString() == "Mix a colour" }!!.performClick() }
                assertTrue("the mixer opens", mixer() != null)
                w { closeBench() }; st { bag.closeWorkshop(); openNotebook(book) }
                waitFor("notebook") { st { notebook!!.view.let { it.tiles.busy == 0 && it.pxPerMm > 0f } } }
                val page = st { notebook!!.pages.all[0].id }; val (x, y) = st { width * 0.3f to height * 0.35f }
                fun written() = st { notebook!!.doc.inkIn(page, MmRect(-1e5, -1e5, 1e5, 1e5)).map { graph.reader.style(it.style)!!.finish } }
                fun pick() = st { hand.pickFromBag(table.bagTools.contents.item(pen)!!) }
                pick(); write(s, x, y)
                waitFor("matte ink") { written() == listOf(Finish.MATTE) }

                for ((i, f) in listOf(Finish.GLOSSY to "Glossy", Finish.METALLIC to "Metallic", Finish.GLITTER to "Glitter").withIndex()) {
                    w { openBench(pen) }; choose(f.second)
                    assertEquals(f.first, (look(pen) as BrushStyle).finish)
                    if (i == 2) shot("170-pen-bench-glitter")
                    w { closeBench() }; st { bag.closeWorkshop() }
                    pick(); write(s, x, y + 110 * (i + 1))
                    waitFor("${f.second} ink") { written().size == i + 2 }
                }
                assertEquals("what was written keeps its finish", Finish.entries.toSet(), written().toSet())
                waitFor("tiles") { st { notebook!!.view.tiles.busy == 0 } }; shot("171-ink-in-four-finishes")

                val tape = w { makePad(ToolType.TAPE)!! }.also { made += it }
                choose("Metallic"); assertEquals(Finish.METALLIC, (look(tape) as Sheet).look.finish); shot("172-tape-bench-metallic")
                w { closeBench() }
                val ruler = w { workshop.contents.ruler!!.stationery.id.also { openBench(it) } }
                w { rulerBench!!.commit(rulerBench!!.made.copy(finish = Finish.GLITTER)) }; assertEquals(Finish.GLITTER, (look(ruler) as RulerStyle).finish); shot("173-ruler-bench-glitter")
                // Paper notes come in matte and glossy only.
                w { closeBench() }
                made += w { makePad(ToolType.STICKY_NOTE)!! }
                assertEquals(listOf(true, true, false, false), listOf("Matte", "Glossy", "Metallic", "Glitter").map { n -> w { find(this) { it.contentDescription?.toString() == n } != null } })
            } finally {
                w { closeBench(); workshop.setStyle(workshop.contents.ruler!!.stationery.id, RulerStyle()); made.forEach { workshop.trash(it) } }
                st { bag.closeWorkshop(); closeNotebook() }
            }
        }
        tidy(graph, book.id)
    }

    /**
     * GATE-08 on a page as full as PERF-11 has them: about 3,000 strokes from pens of every
     * finish, 6 photos, 10 strips of tape. The tablet's own numbers decide; here it is
     * enough that the light keeps still on a still page, costs no more memory than it may, and
     * leaves the page as whole while scrolling as it is without it.
     */
    @Test fun aPageFullOfThemScrollsAndRestsStill() {
        val graph = AppGraph.get(inst.targetContext); val bible = bible(graph); var strokes = 0
        val book = graph.onSaveThread { store ->
            val now = System.currentTimeMillis()
            val b = NotebookBinding(paged = false, ruling = "lines").withSize(PageSize.A4).copy(widthMm = null, heightMm = null)
            NotebookShelf.newDraft(store, bible.bag, b, now, Id::new).also { strokes = HeavyDataset.populateCanvas(store, NotebookShelf.bind(store, it.id, now, Id::new), lengthMm = 1570.0, finishes = Finish.entries) }
        }
        val photo = graph.pictures.keepBitmap(bible.bag, Bitmap.createBitmap(900, 600, Bitmap.Config.ARGB_8888).also { b ->
            Canvas(b).drawPaint(Paint().apply { shader = LinearGradient(0f, 0f, 900f, 600f, 0xFF6FA8D8.toInt(), 0xFF2F4A2C.toInt(), Shader.TileMode.CLAMP) })
        }, 1L).hash
        ActivityScenario.launch(MainActivity::class.java).use { s ->
            waitFor("study screen") { on(s) { it.study != null && it.study!!.width > 0 } }
            fun <T> st(f: StudyScreen.() -> T): T = on(s) { a -> a.study!!.f() }
            st { openNotebook(book) }
            waitFor("the page") { st { notebook?.view?.let { it.pxPerMm > 0f && it.tiles.busy == 0 } == true } }
            for (i in 0 until 6) lay(s, SurfaceKind.PHOTO, 20.0 + i % 2 * 90, 30.0 + i * 70, 72.0, 48.0, ObjectLook(picture = photo, finish = Finish.GLOSSY))
            for (i in 0 until 10) lay(s, SurfaceKind.TAPE, 15.0 + i % 3 * 50, 20.0 + i * 45, 70.0, 15.0, ObjectLook(paperArgb = 0xFFD98BA0.toInt(), material = Material.WASHI, texture = 0.7f, tapeEnd = TapeEnd.JAGGED, finish = Finish.entries[1 + i % 3]))
            waitFor("everything drawn") { st { notebook!!.view.tiles.busy == 0 } }
            shot("174-page-full-of-finishes")

            // Still: drawing the page again and again never moves the light.
            fun angle() = st { notebook!!.view.painter.light.angle }
            val rest = angle(); repeat(10) { st { notebook!!.view.invalidate() }; Thread.sleep(20) }
            assertEquals("a still page", rest, angle(), 0f)

            fun counts() = st { notebook!!.view.stats.let { Triple(it.frames, it.blurryFrames, it.blankFrames) } }
            val step = st { notebook!!.view.height / 60f }; val top = st { notebook!!.view.oy }
            fun home() = st { notebook!!.view.let { it.panBy(0f, ((it.oy - top) * it.pxPerMm).toFloat()) } }
            fun scroll(what: String, steps: Int = 120): Int {
                shell("dumpsys gfxinfo ${inst.targetContext.packageName} reset")
                val (f0, u0, b0) = counts()
                for (d in listOf(-step, step)) for (i in 0 until steps) { st { notebook!!.view.panBy(0f, d * 120 / steps) }; Thread.sleep(16) }
                home(); st { notebook!!.view.fling(0f, -6_000f) }; Thread.sleep(1500)
                val (f1, u1, b1) = counts()
                val gfx = shell("dumpsys gfxinfo ${inst.targetContext.packageName}").lines().map { it.trim() }
                    .filter { l -> listOf("Total frames", "Janky frames:", "50th", "90th", "95th", "99th", "50th gpu").any { l.startsWith(it) } }.take(10).joinToString("; ")
                Log.i("GumPaperTest", "GATE-08 $what, $strokes strokes: frames=${f1 - f0} blurry=${u1 - u0} blank=${b1 - b0}; $gfx; " + st { notebook!!.view.tiles.timing.summary() })
                home()
                return ((b1 - b0) * 100 / (f1 - f0).coerceAtLeast(1)).toInt()
            }
            // Once over it first, so both runs find the same tiles ready. In long steps: every frame waits for
            // new tiles, and on a slow cloud machine the short ones alone took half of the nine minutes a test has.
            scroll("warming up", steps = 24)
            st { notebook!!.view.painter.gleams = false }; val without = scroll("without the light")
            st { notebook!!.view.painter.gleams = true }; val with = scroll("with the light")
            Thread.sleep(300); val before = angle(); st { notebook!!.view.panBy(0f, -step * 5) }; Thread.sleep(300)
            if (ValueAnimator.areAnimatorsEnabled()) assertNotEquals("scrolling moves the light", before, angle(), 0f) else assertEquals("reduced motion holds it still", before, angle(), 0f)
            home()
            assertTrue("bare paper in $with% of frames, $without% without the light", with <= without + 5)
            waitFor("at rest") { st { notebook!!.view.tiles.busy == 0 } }
            val (all, shine) = st { notebook!!.view.tiles.bytes() }
            Log.i("GumPaperTest", "GATE-08 memory: tiles ${all shr 20} MB, of it shine maps ${shine shr 20} MB")
            assertTrue("there are shine maps", shine > 0); assertTrue("shine maps take ${shine * 100 / all}% of the tiles' memory", shine * 4 <= all)
            shot("175-after-scrolling")
            st { closeNotebook() }
        }
        tidy(graph, book.id)
    }
}
