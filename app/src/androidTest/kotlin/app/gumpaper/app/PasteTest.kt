package app.gumpaper.app

// Spec: PASTE-01, PASTE-02, PASTE-03, PASTE-04, PASTE-05, PASTE-06, ENG-16

import android.content.ClipData
import android.content.ClipboardManager
import android.content.Intent
import android.graphics.Bitmap
import android.os.SystemClock
import android.util.Log
import android.view.InputDevice
import android.view.MotionEvent
import android.view.View
import android.view.ViewGroup
import android.widget.EditText
import androidx.test.core.app.ActivityScenario
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import app.gumpaper.app.create.BibleSetup
import app.gumpaper.app.create.NotebookWorkshop
import app.gumpaper.app.graph.AppGraph
import app.gumpaper.app.pictures.SheetCell
import app.gumpaper.app.study.SharedText
import app.gumpaper.app.ui.Ui
import app.gumpaper.core.Id
import app.gumpaper.core.MmRect
import app.gumpaper.core.model.Book
import app.gumpaper.core.model.SheetPattern
import app.gumpaper.core.model.SurfaceKind
import app.gumpaper.store.NotebookShelf
import app.gumpaper.store.pastedText
import app.gumpaper.text.layout.BibleBinding
import app.gumpaper.text.layout.NotebookBinding
import app.gumpaper.text.layout.PageSize
import app.gumpaper.text.paste.PasteStyle
import java.io.File
import java.io.FileOutputStream
import kotlin.math.sin
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith

/**
 * Pasted text end to end (WU-33, paste half): copied from a web page, previewed over the page,
 * laid down, scaled without rewrapping, written on, taken off and brought back; two thousand
 * words on an endless canvas, scrolled; and text shared from another app.
 */
@RunWith(AndroidJUnit4::class)
class PasteTest {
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

    private fun shot(name: String) {
        inst.waitForIdleSync(); Thread.sleep(700)
        val bmp: Bitmap = inst.uiAutomation.takeScreenshot() ?: return
        val dir = File(inst.targetContext.getExternalFilesDir(null), "screenshots").apply { mkdirs() }
        FileOutputStream(File(dir, "$name.png")).use { bmp.compress(Bitmap.CompressFormat.PNG, 90, it) }
    }

    private var t0 = 0L
    private fun ev(action: Int, x: Float, y: Float, t: Long, stylus: Boolean = false): MotionEvent {
        val props = arrayOf(MotionEvent.PointerProperties().apply { id = 0; toolType = if (stylus) MotionEvent.TOOL_TYPE_STYLUS else MotionEvent.TOOL_TYPE_FINGER })
        val c = MotionEvent.PointerCoords().apply { this.x = x; this.y = y; pressure = 0.5f; size = 0.01f; touchMajor = 12f; touchMinor = 12f }
        return MotionEvent.obtain(t0, t, action, 1, props, arrayOf(c), 0, 0, 1f, 1f, 0, 0, if (stylus) InputDevice.SOURCE_STYLUS else InputDevice.SOURCE_TOUCHSCREEN, 0)
    }

    /** A finger pressed at ([x], [y]), held [holdMs], moved by ([dx], [dy]) in steps, then lifted. */
    private fun press(s: ActivityScenario<MainActivity>, x: Float, y: Float, holdMs: Long, dx: Float = 0f, dy: Float = 0f) {
        t0 = SystemClock.uptimeMillis()
        on(s) { a -> a.study!!.ipv.dispatchTouchEvent(ev(MotionEvent.ACTION_DOWN, x, y, t0)) }
        Thread.sleep(holdMs)
        if (dx != 0f || dy != 0f) for (i in 1..12) {
            on(s) { a -> a.study!!.ipv.dispatchTouchEvent(ev(MotionEvent.ACTION_MOVE, x + dx * i / 12, y + dy * i / 12, SystemClock.uptimeMillis())) }
            Thread.sleep(16)
        }
        on(s) { a -> a.study!!.ipv.dispatchTouchEvent(ev(MotionEvent.ACTION_UP, x + dx, y + dy, SystemClock.uptimeMillis())) }
    }

    private fun stroke(s: ActivityScenario<MainActivity>, pts: List<FloatArray>) {
        t0 = SystemClock.uptimeMillis()
        on(s) { a ->
            val v = a.study!!.ipv
            pts.forEachIndexed { i, p ->
                val action = when (i) { 0 -> MotionEvent.ACTION_DOWN; pts.lastIndex -> MotionEvent.ACTION_UP; else -> MotionEvent.ACTION_MOVE }
                v.dispatchTouchEvent(ev(action, p[0], p[1], t0 + i * 8L, stylus = true))
            }
        }
    }

    private fun find(root: View?, test: (View) -> Boolean): View? {
        if (root == null) return null
        if (test(root)) return root
        if (root is ViewGroup) for (i in 0 until root.childCount) find(root.getChildAt(i), test)?.let { return it }
        return null
    }

    private fun clickDesc(s: ActivityScenario<MainActivity>, root: (MainActivity) -> View?, desc: String) = on(s) { a ->
        val v = find(root(a)) { it.contentDescription?.toString() == desc } ?: throw AssertionError("no '$desc'")
        v.performClick()
    }

    private val graph by lazy { AppGraph.get(inst.targetContext) }
    private val made = ArrayList<Id>()

    private fun notebook(binding: NotebookBinding = NotebookBinding()) = graph.onSaveThread { store ->
        val bible = BibleSetup.firstBible(graph)!!
        val d = NotebookShelf.newDraft(store, bible.bag, binding, System.currentTimeMillis(), Id::new)
        NotebookShelf.bind(store, d.id, System.currentTimeMillis(), Id::new); d
    }.also { made += it.id }

    private fun prepare() {
        if (BibleSetup.firstBible(graph) == null) graph.onSaveThread { BibleSetup.importAndBind(graph, SamplePackage.files) { _, _ -> } }
        graph.onSaveThread { s -> s.db.exec("DELETE FROM meta WHERE key LIKE 'study.notebook.%' OR key LIKE 'paste.style.%'") }
    }

    /** Leaves nothing behind for the tests that expect a fresh start. */
    @After fun tidy() {
        inst.runOnMainSync { Ui.setThemeChoice(inst.targetContext, Ui.ThemeChoice.SYSTEM); SharedText.waiting = null }
        Thread.sleep(1800)
        graph.onSaveThread { s ->
            graph.saves.flush()
            s.db.exec("DELETE FROM meta WHERE key LIKE 'study.position.%' OR key LIKE 'study.notebook.%' OR key LIKE 'paste.style.%'")
            made.forEach { s.disposeBook(it) }
        }
    }

    private fun open(s: ActivityScenario<MainActivity>, book: Book) {
        waitFor("study screen") { on(s) { it.study != null && it.study!!.width > 0 } }
        on(s) { a -> a.study!!.openNotebook(book) }
        waitFor("notebook tiles") { on(s) { a -> a.study!!.notebook!!.view.let { it.tiles.busy == 0 && it.pxPerMm > 0f } } }
    }

    private fun waitPreview(s: ActivityScenario<MainActivity>) = waitFor("the preview is set") { on(s) { a -> a.study!!.pasting.pastePreview?.layout != null } }
    private fun clips(s: ActivityScenario<MainActivity>) = on(s) { a -> a.study!!.notebook!!.view.clips.values.flatten() }
    private fun drawn(s: ActivityScenario<MainActivity>) = waitFor("clipping drawn") { on(s) { a -> !a.study!!.notebook!!.view.clipPainter!!.behind } }

    private val html = """<html><body><h2>On prayer</h2>
        <p>Prayer is not <i>overcoming</i> God’s reluctance, but <b>laying hold</b> of His willingness, and it is learned slowly, as a child learns to speak.</p>
        <ul><li>Begin with silence, and let the noise of the day settle</li><li>Then ask <i>plainly</i></li></ul>
        <blockquote>Tyger Tyger, burning bright,<br>In the forests of the night;</blockquote></body></html>"""

    @Test fun copiedTextIsPreviewedLaidDownScaledAndWrittenOn() {
        prepare()
        val book = notebook()
        ActivityScenario.launch(MainActivity::class.java).use { s ->
            open(s, book)
            on(s) { a -> a.getSystemService(ClipboardManager::class.java).setPrimaryClip(ClipData.newHtmlText("quote", "On prayer", html)) }
            // Android shows its own "copied" card for a few seconds.
            Thread.sleep(7_000)
            shot("50-paste-button")
            clickDesc(s, { it.study }, "Paste")
            waitPreview(s)
            on(s) { a -> (find(a.study!!.pasting.pastePreview) { it.contentDescription?.toString() == "Source" } as EditText).setText("Attributed to Martin Luther") }
            waitPreview(s)
            shot("51-paste-preview")
            on(s) { a -> a.study!!.pasting.pastePreview!!.let { p -> p.change { it.copy(family = "lexend", sizeMm = 5f) } } }
            waitPreview(s); shot("52-paste-preview-larger")
            // Dark paper turns the letters light, so they stay readable.
            val dark = NotebookWorkshop.PAPERS.first { BibleBinding.dark(it) }
            val chart = on(s) { a -> find(a.study!!.pasting.pastePreview) { it.contentDescription?.toString() == "Paper" }!! }
            on(s) { _ ->
                val i = NotebookWorkshop.PAPERS.indexOf(dark)
                val step = Ui.dp(chart.context, 38f); val per = ((chart.width + Ui.dp(chart.context, 8f)) / step).toInt()
                t0 = SystemClock.uptimeMillis()
                for (act in listOf(MotionEvent.ACTION_DOWN, MotionEvent.ACTION_UP)) chart.dispatchTouchEvent(ev(act, (i % per) * step + step / 3, (i / per) * step + step / 3, t0))
            }
            assertEquals(dark, on(s) { a -> a.study!!.pasting.pastePreview!!.style.paperArgb })
            assertTrue(on(s) { a -> !BibleBinding.dark(a.study!!.pasting.pastePreview!!.style.inkArgb) })
            shot("52b-paste-preview-dark-paper")
            on(s) { a -> a.study!!.pasting.pastePreview!!.let { p -> p.change { PasteStyle(source = it.source) } } }
            waitPreview(s)
            clickDesc(s, { it.study!!.pasting.pastePreview }, "Place it")
            // PASTE-02: it lies on the page at once, unfinished, with Done beside it.
            val (w, h) = on(s) { a -> a.window.decorView.width.toFloat() to a.window.decorView.height.toFloat() }
            waitFor("laid down") { clips(s).size == 1 }
            waitFor("Done beside it") { on(s) { a -> a.study!!.things.looseBar.visibility == View.VISIBLE } }
            drawn(s); shot("54-paste-laid")
            val c = clips(s).single()
            assertEquals(SurfaceKind.TEXT_CLIPPING, c.surface.kind)
            assertEquals(90.0, c.widthMm, 1e-6)
            assertTrue(c.unfinished)
            on(s) { a -> a.study!!.undo() }; waitFor("undone") { clips(s).isEmpty() }
            on(s) { a -> a.study!!.redo() }; waitFor("redone") { clips(s).size == 1 }
            waitFor("its words are saved") { graph.reader.pastedText(c.pasted!!) != null }

            fun centre(): FloatArray = on(s) { a ->
                val v = a.study!!.notebook!!.view
                val x = v.clips.values.flatten().single()
                val p = x.placement.toView(x.widthMm / 2, x.heightMm / 2)
                v.pageScreen(v.indexOf(x.parent), p.x, p.y).let { (px, py) -> floatArrayOf(px, py) }
            }
            fun ink() = on(s) { a -> a.study!!.notebook!!.doc.inkIn(c.id, MmRect(-1e5, -1e5, 1e5, 1e5)).size }
            fun writeOnIt() { val m = centre(); stroke(s, (0..30).map { i -> floatArrayOf(m[0] - 120f + i * 8f, m[1] + 10f * sin(i / 3f)) }) }
            fun grip() = on(s) { a -> a.study!!.notebook!!.input.clipGestures.gripAt() }!!
            // PASTE-03: until it is finished the grip wraps its words again, with no hold first,
            // and the pen leaves nothing on it.
            grip().let { (x, y) -> press(s, x, y, 40, dx = -160f) }
            waitFor("narrower") { clips(s).single().widthMm < 86 }
            clips(s).single().let { n -> assertTrue("its words wrap again", n.heightMm > c.heightMm); assertEquals(1f, n.scale, 1e-6f) }
            drawn(s); shot("54a-paste-narrowed")
            writeOnIt()
            Thread.sleep(400)
            assertEquals("no ink on an unfinished piece", 0, ink())
            assertTrue(clips(s).single().unfinished)
            // Its words can still be edited, in the same box.
            clickDesc(s, { it.study!!.things.looseBar }, "Edit words")
            waitPreview(s)
            on(s) { a -> a.study!!.pasting.pastePreview!!.box.let { b -> b.text.insert(b.text.indexOf("slowly"), "very ") } }
            waitPreview(s); shot("54b-paste-edit-words")
            clickDesc(s, { it.study!!.pasting.pastePreview }, "Done")
            waitFor("its new words") { clips(s).single().pasted != c.pasted }
            waitFor("its new words are saved") { graph.reader.pastedText(clips(s).single().pasted!!) != null }

            clickDesc(s, { it.study!!.things.looseBar }, "Done")
            waitFor("finished") { !clips(s).single().unfinished }
            on(s) { a -> a.study!!.undo() }; assertTrue("Undo makes it loose again", clips(s).single().unfinished)
            on(s) { a -> a.study!!.redo() }; assertTrue(!clips(s).single().unfinished)
            val done = clips(s).single()
            val stored = graph.reader.pastedText(done.pasted!!)!!.layout

            val c1 = centre()
            press(s, c1[0], c1[1], 750)
            waitFor("menu") { on(s) { a -> a.study!!.things.clipMenuView != null } }
            shot("55-paste-menu")
            // PASTE-05: nothing of scripture in its menu.
            for (word in listOf("Edit words", "Change verses", "Cross references", "Read it in its Bible"))
                assertTrue(word, on(s) { a -> find(a.study!!.things.clipMenuView) { it.contentDescription?.toString() == word } == null })
            // PASTE-03: finished, the grip scales it; its words never wrap again.
            grip().let { (x, y) -> press(s, x, y, 40, dx = -160f) }
            waitFor("smaller") { clips(s).single().scale < 0.95f }
            assertEquals(done.surface.size, clips(s).single().surface.size)
            // The pen writes on it now.
            writeOnIt()
            waitFor("ink on it") { ink() > 0 }
            drawn(s); shot("56-paste-scaled-written")
            assertTrue("its stored layout never changes", stored.contentEquals(graph.reader.pastedText(done.pasted!!)!!.layout))

            // PASTE-01: printed on one of the bag's papers, which it keeps, pattern and all.
            clickDesc(s, { it.study }, "Paste")
            waitPreview(s)
            on(s) { a -> find(a.study!!.pasting.pastePreview) { it is SheetCell }!!.performClick() }
            val paper = on(s) { a -> a.study!!.pasting.pastePreview!!.paper }!!
            assertEquals(paper.paperArgb, on(s) { a -> a.study!!.pasting.pastePreview!!.style.paperArgb })
            shot("57-paste-on-bag-paper")
            clickDesc(s, { it.study!!.pasting.pastePreview }, "Place it")
            waitFor("second one laid") { clips(s).size == 2 }
            val d = clips(s).first { it.id != c.id }
            // PASTE-06: a touch of the page elsewhere finishes it.
            press(s, w * 0.95f, h * 0.6f, 40)
            waitFor("finished by touching elsewhere") { clips(s).none { it.unfinished } }
            assertEquals(paper, d.look); assertTrue(paper.pattern != SheetPattern.PLAIN)
            drawn(s); shot("58-paste-laid-on-bag-paper")
            waitFor("its paper is saved") { graph.reader.clipById(d.id)?.look == paper }
        }
    }

    @Test fun twoThousandWordsLieOnACanvasAndScroll() {
        prepare()
        val canvas = notebook(NotebookBinding(paged = false).withSize(PageSize.A4).copy(widthMm = null, heightMm = null))
        inst.runOnMainSync { Ui.setThemeChoice(inst.targetContext, Ui.ThemeChoice.DARK) }
        val para = "Prayer is not overcoming God's reluctance, but *laying hold* of His **willingness**; and so we ask, and wait, and ask again, as children do. "
        val long = "# On prayer\n\n" + (para.repeat(8) + "\n\n").repeat(11)
        ActivityScenario.launch(MainActivity::class.java).use { s ->
            open(s, canvas)
            on(s) { a -> a.study!!.pasting.pasteText(null, long, "A long letter") }
            waitPreview(s); shot("57-paste-long-preview-dark")
            on(s) { a -> a.study!!.pasting.pastePreview!!.scroller.let { it.scrollTo(0, it.getChildAt(0).height / 2) } }
            shot("58-paste-long-preview-scrolled")
            clickDesc(s, { it.study!!.pasting.pastePreview }, "Place it")
            waitFor("laid down") { clips(s).size == 1 }
            drawn(s); shot("59-paste-long-laid")
            assertTrue(clips(s).single().heightMm > 800)
            fun frames() = on(s) { a -> a.study!!.notebook!!.view.stats.frames }
            val f0 = frames(); val t = SystemClock.uptimeMillis()
            var slowest = 0L
            for (i in 0 until 240) {
                val n = System.nanoTime()
                on(s) { a -> a.study!!.notebook!!.view.panBy(0f, -a.study!!.notebook!!.view.height / 60f) }
                slowest = maxOf(slowest, (System.nanoTime() - n) / 1_000_000)
                if (i == 120) shotNow("60-paste-long-scrolling")
                Thread.sleep(16)
            }
            Log.i("GumPaperTest", "PASTE-04 scroll: frames=${frames() - f0} ms=${SystemClock.uptimeMillis() - t} slowestStep=$slowest; " +
                on(s) { a -> a.study!!.notebook!!.view.let { v -> v.stats.summary(v.tiles.busy, 0.0, 0, v.pxPerMm).replace('\n', ';') } })
            drawn(s); shot("61-paste-long-landed")
        }
    }

    private fun shotNow(name: String) {
        val bmp: Bitmap = inst.uiAutomation.takeScreenshot() ?: return
        val dir = File(inst.targetContext.getExternalFilesDir(null), "screenshots").apply { mkdirs() }
        FileOutputStream(File(dir, "$name.png")).use { bmp.compress(Bitmap.CompressFormat.PNG, 90, it) }
    }

    @Test fun textSharedFromAnotherAppOpensThePreviewInTheNotebook() {
        prepare()
        val book = notebook()
        ActivityScenario.launch(MainActivity::class.java).use { s ->
            open(s, book)
            on(s) { a ->
                a.startActivity(Intent(Intent.ACTION_SEND).setClassName(a, "app.gumpaper.app.ShareInActivity").setType("text/plain")
                    .putExtra(Intent.EXTRA_TEXT, "Shared words, *plain* and simple.").putExtra(Intent.EXTRA_SUBJECT, "A good article"))
            }
            waitPreview(s)
            assertEquals("A good article", on(s) { a -> a.study!!.pasting.pastePreview!!.style.source })
            shot("62-share-in-preview")
            on(s) { a -> a.study!!.back() }
            assertTrue(on(s) { a -> a.study!!.pasting.pastePreview == null && a.study!!.notebook != null })
        }
    }
}
