package app.gumpaper.app

// Spec: LETTER-01, LETTER-02, LETTER-03, LETTER-04, LETTER-05, LETTER-07, ENG-16, BAG-03, BAG-17

import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.os.SystemClock
import android.util.Log
import android.util.TypedValue
import android.view.InputDevice
import android.view.MotionEvent
import android.view.View
import android.view.ViewGroup
import android.widget.EditText
import androidx.test.core.app.ActivityScenario
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import app.gumpaper.app.bag.BookArt
import app.gumpaper.app.bag.WorkshopView
import app.gumpaper.app.create.BibleSetup
import app.gumpaper.app.graph.AppGraph
import app.gumpaper.app.pictures.LetterArt
import app.gumpaper.core.Id
import app.gumpaper.core.MmRect
import app.gumpaper.core.bag.BagInk
import app.gumpaper.core.bag.Kept
import app.gumpaper.core.bag.KeptOn
import app.gumpaper.core.model.Book
import app.gumpaper.core.model.LetterStyle
import app.gumpaper.core.model.LetterTreatment
import app.gumpaper.core.model.PastedText
import app.gumpaper.core.model.PlacedObject
import app.gumpaper.core.model.SurfaceKind
import app.gumpaper.core.model.ToolType
import app.gumpaper.store.NotebookShelf
import app.gumpaper.store.kept
import app.gumpaper.text.decor.Decor
import app.gumpaper.text.layout.NotebookBinding
import app.gumpaper.text.letter.LetterSetting
import app.gumpaper.text.paste.TypedText
import java.io.File
import java.io.FileOutputStream
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith

/**
 * Lettering end to end (WU-33): typed, retyped and rewrapped on a notebook page with ink passing
 * under it, a long text that stays quick to type in, stored lettering that never changes its look,
 * and titles on a Bible's cover and spine and a divider.
 */
@RunWith(AndroidJUnit4::class)
class LetteringTest {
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
    private fun ev(action: Int, x: Float, y: Float, t: Long, stylus: Boolean): MotionEvent {
        val props = arrayOf(MotionEvent.PointerProperties().apply { id = 0; toolType = if (stylus) MotionEvent.TOOL_TYPE_STYLUS else MotionEvent.TOOL_TYPE_FINGER })
        val c = MotionEvent.PointerCoords().apply { this.x = x; this.y = y; pressure = 0.5f; size = 0.01f; touchMajor = 12f; touchMinor = 12f }
        return MotionEvent.obtain(t0, t, action, 1, props, arrayOf(c), 0, 0, 1f, 1f, 0, 0, if (stylus) InputDevice.SOURCE_STYLUS else InputDevice.SOURCE_TOUCHSCREEN, 0)
    }

    private fun pen(s: ActivityScenario<MainActivity>, x0: Float, y0: Float, x1: Float, y1: Float, n: Int = 30) {
        t0 = SystemClock.uptimeMillis()
        on(s) { a -> for (i in 0..n) a.study!!.ipv.dispatchTouchEvent(ev(when (i) { 0 -> MotionEvent.ACTION_DOWN; n -> MotionEvent.ACTION_UP; else -> MotionEvent.ACTION_MOVE }, x0 + (x1 - x0) * i / n, y0 + (y1 - y0) * i / n, t0 + i * 8L, true)) }
        Thread.sleep(250)
    }

    /** A finger held on ([x], [y]) for [holdMs], moved by ([dx], [dy]) and let go. */
    private fun finger(s: ActivityScenario<MainActivity>, x: Float, y: Float, dx: Float = 0f, holdMs: Long = 750) {
        t0 = SystemClock.uptimeMillis()
        on(s) { a -> a.study!!.ipv.dispatchTouchEvent(ev(MotionEvent.ACTION_DOWN, x, y, t0, false)) }
        Thread.sleep(holdMs)
        if (dx != 0f) for (i in 1..12) { on(s) { a -> a.study!!.ipv.dispatchTouchEvent(ev(MotionEvent.ACTION_MOVE, x + dx * i / 12, y, SystemClock.uptimeMillis(), false)) }; Thread.sleep(16) }
        on(s) { a -> a.study!!.ipv.dispatchTouchEvent(ev(MotionEvent.ACTION_UP, x + dx, y, SystemClock.uptimeMillis(), false)) }
        Thread.sleep(250)
    }

    private fun setUp(graph: AppGraph): Book {
        if (BibleSetup.firstBible(graph) == null) graph.onSaveThread { BibleSetup.importAndBind(graph, SamplePackage.files) { _, _ -> } }
        graph.onSaveThread { s -> s.db.exec("DELETE FROM meta WHERE key LIKE 'study.notebook.%'") }
        return BibleSetup.firstBible(graph)!!
    }

    private fun tool(s: ActivityScenario<MainActivity>, t: ToolType, k: Int = 0) { on(s) { a -> a.study!!.let { st -> st.hand.pickFromBag(st.bag.workshopContents().items.filter { it.stationery.tool == t && it.stationery.trashedAt == null }[k]) } }; Thread.sleep(150) }
    /** Takes the first lettering style that [fits] in hand. */
    private fun style(s: ActivityScenario<MainActivity>, fits: (LetterStyle) -> Boolean) {
        on(s) { a -> a.study!!.let { st -> st.hand.pickFromBag(st.bag.workshopContents().lettering().first { i -> fits(AppGraph.get(a).reader.look(i.stationery.style!!) as LetterStyle) }) } }; Thread.sleep(150)
    }
    private fun type(s: ActivityScenario<MainActivity>, words: String) = on(s) { a -> a.study!!.lettering.letterEditor!!.box.let { it.text.insert(it.selectionEnd, words) }; Unit }
    private fun done(s: ActivityScenario<MainActivity>) { on(s) { a -> a.study!!.lettering.finishLetters() }; Thread.sleep(250) }

    private fun inNotebook(graph: AppGraph, act: (ActivityScenario<MainActivity>) -> Unit) {
        val bible = setUp(graph)
        val book = graph.onSaveThread { store ->
            val d = NotebookShelf.newDraft(store, bible.bag, NotebookBinding(), System.currentTimeMillis(), Id::new)
            NotebookShelf.bind(store, d.id, System.currentTimeMillis(), Id::new); d
        }
        ActivityScenario.launch(MainActivity::class.java).use { s ->
            waitFor("study screen") { on(s) { it.study != null } }
            on(s) { a -> a.study!!.openNotebook(book) }
            waitFor("notebook tiles") { on(s) { a -> a.study!!.notebook!!.view.let { it.tiles.busy == 0 && it.pxPerMm > 0f } } }
            act(s)
        }
    }

    @Test fun lettersOnAPage() {
        val graph = AppGraph.get(inst.targetContext)
        inNotebook(graph) { s ->
            fun lying(): List<PlacedObject> = on(s) { a -> a.study!!.notebook!!.view.lying.values.flatten().filterIsInstance<PlacedObject>().filter { it.trashedAt == null && it.surface.kind == SurfaceKind.LETTERING } }
            fun now() = lying().single()
            fun set(o: PlacedObject = now()) = graph.letters.of(o.letters!!)!!.lettering
            fun screen(o: PlacedObject, x: Double, y: Double) = o.placement.toView(x, y).let { p -> on(s) { a -> val v = a.study!!.notebook!!.view; v.pageScreen(v.indexOf(o.parent), p.x, p.y) } }
            fun undo() { on(s) { a -> a.study!!.undo() }; Thread.sleep(150) }
            fun ink(id: Id) = on(s) { a -> a.study!!.notebook!!.doc.inkIn(id, everywhere).sumOf { it.portion.bounds.width } }
            val page = on(s) { a -> a.study!!.notebook!!.pages.all[0].id }
            val at = on(s) { a -> a.study!!.notebook!!.view.let { it.width * 0.5f to it.height * 0.35f } }

            // Tapped down, typed, and there.
            style(s) { it.treatment == LetterTreatment.FOIL }
            pen(s, at.first, at.second, at.first + 1, at.second, 2)
            waitFor("typing box") { on(s) { it.study!!.lettering.letterEditor != null } }
            type(s, "In the beginning"); shot("110-typing"); done(s)
            waitFor("lettering") { lying().size == 1 }
            val first = now(); assertEquals("In the beginning", set().text.plain)

            // One stroke through the words lands on the page, whole (LETTER-04).
            tool(s, ToolType.PEN)
            val a = screen(first, -8.0, first.heightMm * 0.5); val b = screen(first, first.widthMm + 8, first.heightMm * 0.5)
            pen(s, a.first, a.second, b.first, b.second, 60)
            waitFor("ink on the page") { ink(page) > first.widthMm }
            assertEquals("none on the letters", 0.0, ink(first.id), 0.0)
            waitFor("drawn") { on(s) { it.study!!.notebook!!.view.tiles.busy == 0 } }; shot("111-ink-under-letters")

            // The eraser never erases through a letter.
            val shapes = graph.letters.of(first.letters!!)!!.shapes
            val mid = first.heightMm * 0.5
            val on = generateSequence(0.0) { it + 0.1 }.takeWhile { it < first.widthMm }.filter { shapes.on(it, mid) }.toList()
            assertTrue(on.isNotEmpty())
            val before = ink(page)
            tool(s, ToolType.ERASER)
            val up = screen(first, 0.0, mid); val far = screen(first, first.widthMm, mid)
            pen(s, up.first, up.second, far.first, far.second, 80)
            val left = ink(page)
            assertTrue("rubbed out between the letters", left < before - 3); assertTrue("not under them: $left mm left", left > 16 + on.size * 0.1 * 0.3)
            undo(); assertEquals(before, ink(page), 0.5)

            // The tweezers' tap types in it again; the whole visit is one step (LETTER-03).
            tool(s, ToolType.TWEEZERS)
            val letter = screen(first, on[on.size / 2], mid)
            pen(s, letter.first, letter.second, letter.first, letter.second, 2)
            waitFor("typing box again") { on(s) { it.study!!.lettering.letterEditor != null } }
            type(s, " God"); type(s, " created"); on(s) { it.study!!.lettering.letterEditor!!.box.toggleBold() }; type(s, " the heavens and the earth"); done(s)
            assertEquals("In the beginning God created the heavens and the earth", set().text.plain); assertTrue("bold by the run", set().text.paragraphs[0].runs.last().bold)
            undo(); assertEquals("one undo", "In the beginning", set().text.plain); on(s) { it.study!!.redo() }; Thread.sleep(150)

            // Its side handle rewraps it.
            val was = now(); val lines = set().layout.lines.size
            on(s) { it.study!!.notebook!!.view.selected = was.id }
            val g = screen(was, was.widthMm, was.heightMm / 2); val k = on(s) { it.study!!.notebook!!.view.pxPerMm }
            finger(s, g.first, g.second, -(was.widthMm * 0.4).toFloat() * k, 20)
            waitFor("rewrapped") { set().layout.lines.size > lines }
            assertEquals("nothing retyped", "In the beginning God created the heavens and the earth", set().text.plain)
            undo(); assertEquals(lines, set().layout.lines.size); assertEquals(was.xMm, now().xMm, 0.01)

            // Held beside its letters nothing happens; on a letter it lifts (LETTER-04).
            on(s) { it.study!!.notebook!!.view.selected = null }
            on(s) { a2 -> val v = a2.study!!.notebook!!.view
                assertNotNull("on a letter", v.lyingAt(letter.first, letter.second).firstOrNull())
                val (x, y) = v.pageScreen(v.indexOf(was.parent), was.xMm - 6, was.yMm); assertNull("beside it", v.lyingAt(x, y).firstOrNull()) }
        }
    }

    /**
     * LETTER-05: at the end of a thousand words, a letter costs little more than in Android's own text
     * box. Measured against that box, as test machines differ in speed by more than half. Ninety
     * letters in each, as the ratio of medians swings about twice as far with forty-five.
     */
    @Test fun aThousandWordsStayQuickToTypeIn() {
        val graph = AppGraph.get(inst.targetContext)
        inNotebook(graph) { s ->
            style(s) { it.treatment == LetterTreatment.PRINTED && it.sizeMm < 4f }
            val at = on(s) { a -> a.study!!.notebook!!.view.let { it.width * 0.12f to it.height * 0.2f } }
            pen(s, at.first, at.second, at.first + on(s) { it.study!!.notebook!!.view.width } * 0.7f, at.second + 2)
            waitFor("typing box") { on(s) { it.study!!.lettering.letterEditor != null } }
            type(s, List(1000) { listOf("morning", "the", "keeper", "walked", "along", "a", "river", "and")[it % 8] }.joinToString(" "))
            Thread.sleep(500)
            // Android's own text box with the same words, typeface and width, on the same machine at the same time.
            val plain = on(s) { a ->
                val e = a.study!!.lettering.letterEditor!!; val box = e.box
                EditText(a).apply {
                    typeface = box.typeface; setTextSize(TypedValue.COMPLEX_UNIT_PX, box.textSize); inputType = box.inputType
                    breakStrategy = box.breakStrategy; hyphenationFrequency = box.hyphenationFrequency; background = null
                    setText(box.text.toString()); setSelection(text.length); e.addView(this, box.width, ViewGroup.LayoutParams.WRAP_CONTENT)
                }
            }
            fun letter(i: Int, of: (MainActivity) -> EditText) = on(s) { a ->
                val e = a.study!!.lettering.letterEditor!!; val v = of(a); val exactly = View.MeasureSpec.EXACTLY; val t = System.nanoTime()
                v.text.insert(v.selectionEnd, "abc defg "[i % 9].toString())
                e.measure(View.MeasureSpec.makeMeasureSpec(e.width, exactly), View.MeasureSpec.makeMeasureSpec(e.height, exactly))
                e.layout(e.left, e.top, e.right, e.bottom)
                System.nanoTime() - t
            }.also { Thread.sleep(20) }
            val ours = LongArray(90); val theirs = LongArray(90)
            // Turn and turn about, fifteen letters at a time. Each has the cursor while it is typed in: Android does more for the box that has it.
            for (from in ours.indices step 15) for ((times, of) in listOf<Pair<LongArray, (MainActivity) -> EditText>>(ours to { it.study!!.lettering.letterEditor!!.box }, theirs to { plain })) {
                on(s) { assertTrue("cursor", of(it).requestFocus()) }; Thread.sleep(300)
                for (i in from until from + 15) times[i] = letter(i, of)
            }
            on(s) { val e = it.study!!.lettering.letterEditor!!; e.box.requestFocus(); e.removeView(plain) }
            val mine = ours.sorted()[45] / 1e6; val android = theirs.sorted()[45] / 1e6
            Log.i("GumPaperTest", "LETTER-05 typing at the end of 1000 words: median $mine ms, a plain text box $android ms, slowest ${ours.max() / 1e6} ms")
            assertTrue("median $mine ms, a plain text box $android ms", mine < android * 1.5)
            shot("112-long-text")
            val t = SystemClock.uptimeMillis(); done(s); Log.i("GumPaperTest", "LETTER-05 finished in ${SystemClock.uptimeMillis() - t} ms")
            waitFor("drawn") { on(s) { it.study!!.notebook!!.view.tiles.busy == 0 } }; shot("113-long-text-set")
            // The page rests once its tiles show the words, though blurry ones from another zoom are never asked for again.
            waitFor("page at rest") { on(s) { !it.study!!.notebook!!.view.layer.stillLanding } }
        }
    }

    /** ENG-16, LETTER-07: stored lettering is drawn from its stored layout; how words would be set today plays no part. */
    @Test fun storedLetteringKeepsItsLook() {
        val graph = AppGraph.get(inst.targetContext)
        val words = TypedText(listOf(TypedText.Paragraph(listOf(TypedText.Run("Grace and truth")))))
        for (t in LetterTreatment.entries) {
            val made = graph.letters.set(words, LetterSetting(LetterStyle(sizeMm = 10f, argb = LetterStyle.GOLD, treatment = t), wrapMm = 60.0))
            val row = PastedText(Id.new(), Id.new(), made.text.encode(), made.layout.encode(), made.setting.encode())
            // The same words, as a later typesetter would set them: other breaks, so another look.
            val later = graph.letters.set(words, made.setting.copy(wrapMm = 30.0))
            val moved = PastedText(row.id, row.book, row.content, later.layout.encode(), row.look)
            fun picture(r: PastedText): Bitmap {
                val art = LetterArt(graph.fonts) { r }
                return Bitmap.createBitmap(480, 260, Bitmap.Config.ARGB_8888).also { b -> val c = Canvas(b); c.drawColor(Color.WHITE); c.translate(12f, 12f); c.scale(7f, 7f); art.draw(c, art.of(r.id)!!, 7.0, everywhere, Color.WHITE, false) }
            }
            val golden = picture(row)
            assertTrue("$t reads back pixel for pixel", golden.sameAs(picture(row)))
            assertTrue("$t follows what is stored", !golden.sameAs(picture(moved)))
        }
    }

    /** WU-33 1: a foil title and a blind one on a Bible, front out and spine out, and a stitched divider label. */
    @Test fun titlesOnBooksAndDividers() {
        val graph = AppGraph.get(inst.targetContext); setUp(graph)
        ActivityScenario.launch(MainActivity::class.java).use { s ->
            waitFor("study screen") { on(s) { it.study != null } }
            fun <T> w(f: WorkshopView.() -> T): T = on(s) { a -> a.study!!.bag.openWorkshop().f() }
            w { showDivider(workshop.contents.liveDividers.first { it.icon == "book" }.id) }; Thread.sleep(400)
            fun letter(t: LetterTreatment, words: String, stack: Boolean = false) {
                w { decorBoard!!.let { if (it.editor == null) it.begin() } }
                waitFor("typing box") { w { decorBoard!!.editor != null } }
                w {
                    val e = decorBoard!!.editor!!
                    val st = workshop.contents.lettering().map { graph.reader.look(it.stationery.style!!) as LetterStyle }.first { it.treatment == t }
                    e.box.takeStyle(st.copy(sizeMm = e.box.setting.style.sizeMm, align = e.box.setting.style.align)); e.box.text.insert(0, words)
                    if (stack) e.turnStack()
                }
                shot("114-${words.lowercase().replace(' ', '-')}"); w { decorBoard!!.finishTyping() }; Thread.sleep(400)
            }
            val bible = w { desk!!.covers()[0] }.book
            fun cover() = w { desk!!.covers().first { it.book.id == bible.id } }
            w { decorateBook(desk!!.covers()[0], spine = false) }; letter(LetterTreatment.FOIL, "Holy Bible")
            w { decorBoard!!.begin(21.0, 88.0) }; letter(LetterTreatment.EMBOSSED, "Grace"); shot("115-cover"); w { closeDecorBoard() }
            w { decorateBook(desk!!.covers()[0], spine = true) }; letter(LetterTreatment.FOIL, "The Holy Bible", stack = true); shot("116-spine"); w { closeDecorBoard() }
            assertEquals(2, Decor.decode(cover().decor, bible.id).pieces.size)
            val on = Decor.decode(cover().spineDecor, bible.id).pieces.single().item; val spine = Decor.decode(cover().spineDecor, bible.id).pieces.single().lettering!!
            assertTrue(spine.setting.stacked); assertEquals("stands across the spine", 0f, on.rotDeg, 0.01f)
            assertTrue("fits on it", spine.widthMm <= BookArt.SPINE_W); assertEquals("in its middle", BookArt.SPINE_W / 2.0, on.xMm + spine.widthMm / 2, 0.2)
            shot("117-front-out"); w { workshop.standSpineOut(bible.id, true) }; shot("118-spine-out")
            assertTrue(cover().spineOut); w { workshop.undo() }; assertTrue(!cover().spineOut)
            w { workshop.undo() }; assertNull("one step for the spine's words", cover().spineDecor); w { workshop.redo(); workshop.redo() }
            val d = w { workshop.contents.liveDividers.first { it.icon != "book" } }
            w { showDivider(d.id); decorateDivider(d) }; letter(LetterTreatment.STITCHED, "Prayer"); w { closeDecorBoard() }; shot("119-divider")
            graph.onSaveThread { }; assertNotEquals("saved", null, graph.onSaveThread { it.kept(bible.bag)[KeptOn(BagInk.faceOf(d.id), Kept.LAID)] })
        }
    }
}
