package app.gumpaper.app

// Spec: CREATE-12, CREATE-14, SAFE-07

import android.graphics.Bitmap
import android.os.SystemClock
import android.view.InputDevice
import android.view.MotionEvent
import android.view.View
import android.view.ViewGroup
import androidx.test.core.app.ActivityScenario
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import app.gumpaper.app.create.BibleChange
import app.gumpaper.app.create.BibleSetup
import app.gumpaper.app.create.NotebookChange
import app.gumpaper.app.create.PageSizes
import app.gumpaper.app.create.onPaper
import app.gumpaper.app.create.screenMm
import app.gumpaper.app.graph.AppGraph
import app.gumpaper.app.study.StudyScreen
import app.gumpaper.app.ui.Ui
import app.gumpaper.core.Id
import app.gumpaper.core.MmRect
import app.gumpaper.core.MmSize
import app.gumpaper.core.model.Book
import app.gumpaper.core.model.BrushStyle
import app.gumpaper.core.model.Legible
import app.gumpaper.core.model.ToolType
import app.gumpaper.store.BibleShelf
import app.gumpaper.store.NotebookShelf
import app.gumpaper.store.Reach
import app.gumpaper.text.layout.NotebookBinding
import app.gumpaper.text.layout.PageSize
import java.io.File
import java.io.FileOutputStream
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith

/** A bound book gets another paper and cover: its writing stays, can still be read, and Undo takes it all back. */
@RunWith(AndroidJUnit4::class)
class ChangeBookTest {
    private val inst = InstrumentationRegistry.getInstrumentation()
    private val graph get() = AppGraph.get(inst.targetContext)
    private lateinit var s: ActivityScenario<MainActivity>
    private var made: Book? = null

    private fun <T> on(f: MainActivity.() -> T): T { var r: T? = null; s.onActivity { r = it.f() }; @Suppress("UNCHECKED_CAST") return r as T }
    private fun <T> st(f: StudyScreen.() -> T): T = on { study!!.f() }
    private fun waitFor(what: String, f: () -> Boolean) { val end = SystemClock.uptimeMillis() + 30_000; while (!f()) { check(SystemClock.uptimeMillis() < end) { "timed out waiting for $what" }; Thread.sleep(50) } }
    private fun find(v: View, named: String): View? =
        if (v.contentDescription == named || (v as? android.widget.TextView)?.text?.toString() == named) v else (v as? ViewGroup)?.let { g -> (0 until g.childCount).firstNotNullOfOrNull { find(g.getChildAt(it), named) } }
    private fun tap(named: String) = on { find(window.decorView, named).let { assertNotNull("no \"$named\" to tap", it); it!!.performClick() } }

    private fun shot(name: String) {
        inst.waitForIdleSync(); Thread.sleep(700)
        val bmp: Bitmap = inst.uiAutomation.takeScreenshot() ?: return
        val dir = File(inst.targetContext.getExternalFilesDir(null), "screenshots").apply { mkdirs() }
        FileOutputStream(File(dir, "$name.png")).use { bmp.compress(Bitmap.CompressFormat.PNG, 90, it) }
    }

    @After fun leaveNothing(): Unit = graph.onSaveThread { s ->
        s.db.exec("DELETE FROM meta WHERE key LIKE 'study.notebook.%'")
        made?.let { s.setBookTrashed(it.id, 1L); s.disposeBook(it.id) }; Unit
    }

    private fun launch(f: () -> Unit) {
        if (BibleSetup.firstBible(graph) == null) graph.onSaveThread { BibleSetup.importAndBind(graph, SamplePackage.files) { _, _ -> } }
        graph.onSaveThread { s -> s.db.exec("DELETE FROM meta WHERE key LIKE 'study.notebook.%'") }
        ActivityScenario.launch(MainActivity::class.java).use { a -> s = a; ready(); writeIn(NAVY) { st { hand.selectPen() }; f() } }
    }
    /** Does [f] with a pen of colour [argb], whichever other tests left in the bag. */
    private fun writeIn(argb: Int, f: () -> Unit) {
        val pen = st { bag.openWorkshop().workshop.contents.inkTools().first { it.stationery.tool == ToolType.PEN }.stationery }
        val was = graph.reader.style(pen.style!!)!!
        fun inked(style: BrushStyle) { st { bag.openWorkshop().workshop.setStyle(pen.id, style); bag.closeWorkshop() } }
        inked(was.copy(argb = argb))
        f(); inked(was)
    }
    private fun ready() = waitFor("study screen") { on { study?.let { it.width > 0 && it.page.pxPerMm > 0f && it.page.tiles.busy == 0 } == true } }

    /** Words by pen from ([x], [y]) of the screen. */
    private fun write(words: String, x: Float, y: Float, tall: Float) = Handwriting.strokes(words, x, y, tall).forEach { pts ->
        st {
            val t0 = SystemClock.uptimeMillis()
            val props = arrayOf(MotionEvent.PointerProperties().apply { id = 0; toolType = MotionEvent.TOOL_TYPE_STYLUS })
            pts.forEachIndexed { i, p ->
                val at = arrayOf(MotionEvent.PointerCoords().apply { this.x = p[0]; this.y = p[1]; pressure = 0.6f; size = 0.01f })
                val action = when (i) { 0 -> MotionEvent.ACTION_DOWN; pts.lastIndex -> MotionEvent.ACTION_UP; else -> MotionEvent.ACTION_MOVE }
                MotionEvent.obtain(t0, t0 + i * 8L, action, 1, props, at, 0, 0, 1f, 1f, 0, 0, InputDevice.SOURCE_STYLUS, 0).let { ipv.dispatchTouchEvent(it); it.recycle() }
            }
        }
    }

    /** Waits until every stroke of [words] is saved on [page]: a stroke lands a moment after the pen lifts. */
    private fun kept(page: Id, words: String) = waitFor("the writing kept") { graph.saves.unsaved == 0 && inkOf(page).size >= Handwriting.strokes(words, 0f, 0f, 1f).size }

    @Test fun aWrittenNotebookGoesOntoDarkPaperAndBack() = launch {
        val book = graph.onSaveThread { st -> NotebookShelf.newDraft(st, BibleSetup.firstBible(graph)!!.bag, NotebookBinding(), 1L, Id::new).also { NotebookShelf.bind(st, it.id, 1L, Id::new) } }
        made = book
        st { openNotebook(book) }
        waitFor("the notebook") { st { notebook!!.view.pxPerMm > 0f } }
        val (x, y) = st { ipv.width * 0.3f to ipv.height * 0.35f }
        write("notes on the psalm", x, y, 24f)
        val page = st { notebook!!.pages.all[0].id }
        kept(page, "notes on the psalm")
        val ink = inkOf(page)

        st { notebookOver.openPages() }; tap("Change this notebook")
        waitFor("the workshop") { on { (change as? NotebookChange)?.preview?.settled == true } }
        shot("90-change-notebook-light")
        // Trying changes nothing, and leaving keeps the book as it was.
        on { (change as NotebookChange).let { c -> c.change { it.onPaper(DARK, it) } } }
        waitFor("the dark page") { on { (change as NotebookChange).preview.settled } }
        assertNull("the writing follows the paper", on { (change as NotebookChange).hard.takeIf { it.visibility == View.VISIBLE } })
        shot("91-change-notebook-dark")
        // Without that, the workshop says what can't be read, and puts it right with one tap.
        on { (change as NotebookChange).let { c -> c.change { it.copy(inkReads = false) } } }
        waitFor("the warning") { on { (change as NotebookChange).hard.visibility == View.VISIBLE } }
        shot("92-change-notebook-warning")
        tap("Fix the colours"); assertTrue(on { (change as NotebookChange).binding.inkReads })
        assertEquals(NotebookBinding(), NotebookShelf.binding(graph.reader, book.id))
        tap("Not now"); ready()
        waitFor("the notebook again") { st { notebook?.book?.id == book.id } }
        assertEquals(NotebookBinding(), NotebookShelf.binding(graph.reader, book.id))

        st { desk.change(book) }
        waitFor("the workshop again") { on { (change as? NotebookChange)?.preview?.settled == true } }
        on { (change as NotebookChange).let { c -> c.change { it.onPaper(DARK, it).copy(coverArgb = 0xFF2F4A3D.toInt()) } } }
        tap("Use this"); ready()
        waitFor("the dark notebook") { st { notebook?.view?.let { it.pxPerMm > 0f && it.tiles.busy == 0 } == true } }
        assertEquals(DARK, st { notebook!!.binding.paperArgb })
        assertEquals("what is kept is the ink as written", ink, inkOf(page))
        val style = graph.reader.style(ink[0].third)!!
        val shown = st { notebook!!.binding.ink.of(style).argb }
        assertTrue(Legible.contrast(shown, DARK) >= Legible.MARKS && Legible.contrast(style.argb, DARK) < Legible.MARKS)
        write("and on dark", x, y + 120f, 24f)
        kept(page, "notes on the psalmand on dark")
        shot("93-notebook-on-dark-paper")

        // Undo takes the new writing off, then the whole change; Redo gives it back.
        st { while (notebook!!.binding.paperArgb == DARK && undo()) if (notebook!!.doc.lastStep?.rebinds == true) break }
        waitFor("the light notebook") { on { study?.notebook?.let { it.binding == NotebookBinding() && it.view.pxPerMm > 0f } == true } }
        shot("94-notebook-undone")
        st { redo() }
        waitFor("dark once more") { on { study?.notebook?.binding?.paperArgb == DARK } }
    }

    @Test fun aNotebooksPagesGrowAndShrinkAroundTheWriting() = launch {
        val book = graph.onSaveThread { st -> NotebookShelf.newDraft(st, BibleSetup.firstBible(graph)!!.bag, NotebookBinding(), 1L, Id::new).also { NotebookShelf.bind(st, it.id, 1L, Id::new) } }
        made = book
        st { openNotebook(book) }
        waitFor("the notebook") { st { notebook!!.view.pxPerMm > 0f } }
        val long = Handwriting.strokes("near the right", 0f, 0f, 24f).maxOf { s -> s.maxOf { it[0] } }
        // Up to 125 mm across: too far for A6 (105 mm wide), not for A6 on its side (148 mm).
        val end = st { notebook!!.view.let { ((125.0 - it.ox) * it.pxPerMm).toFloat() } }
        write("near the right", end - long, st { ipv.height * 0.35f }, 24f)
        val page = st { notebook!!.pages.all[0].id }; kept(page, "near the right"); val ink = inkOf(page)
        val reach = Reach.pages(graph.reader, book.id, NotebookBinding())
        assertTrue("$reach", reach.width in 106.0..147.0 && reach.height < 105.0)

        st { desk.change(book) }
        waitFor("the workshop") { on { (change as? NotebookChange)?.preview?.settled == true } }
        val sizes = on { PageSizes(screenMm(resources), reach) }
        // Too small for the writing: not A6 upright, but A6 sideways.
        val a6 = sizes.ofSize(NotebookBinding(), "a6")
        assertEquals(148.0, a6.widthMm!!, 0.0); assertNull(sizes.turned(a6, false))
        assertTrue(PageSizes(screenMm(on { resources }), MmSize(200.0, 300.0)).offered.none { it == PageSize.A6 || it == PageSize.A5 || it == PageSize.A4 })
        val wide = sizes.ofSize(NotebookBinding(), "a4").copy(ruling = "grid", rulingSpacingMm = 5.0)
        on { (change as NotebookChange).change { wide } }
        waitFor("the larger page") { on { (change as NotebookChange).preview.settled } }
        shot("98-change-notebook-size")
        // Every ruling, for the eye (CREATE-13).
        for ((name, look) in listOf("guides" to wide.copy(ruling = "guides", rulingSpacingMm = 9.0, blankLeftMm = 15.0, headRule = true), "slanted" to wide.copy(ruling = "slanted", rulingSpacingMm = 7.0, blankLeftMm = 12.0),
            "columns" to wide.copy(ruling = "lines", rulingSpacingMm = 8.0, twoColumns = true, headRule = true, footRule = true, blankEven = false, blankTopMm = 25.0, blankFootMm = 20.0), "line" to wide.copy(ruling = "dots", marginLine = true, marginLineMm = 35.0))) {
            on { (change as NotebookChange).change { look } }
            waitFor(name) { on { (change as NotebookChange).preview.settled } }; shot("98b-ruling-$name")
        }
        on { (change as NotebookChange).change { wide } }
        tap("Use this"); ready()
        waitFor("larger pages") { st { notebook?.view?.let { it.pxPerMm > 0f && it.tiles.busy == 0 } == true } }
        assertEquals(wide, st { notebook!!.binding }); assertEquals(ink, inkOf(page))
        // Then endless downwards, and all of it undone again.
        st { desk.change(book) }
        waitFor("the workshop again") { on { (change as? NotebookChange)?.preview?.settled == true } }
        on { (change as NotebookChange).change { sizes.endlessHeight(it, true) } }
        tap("Use this"); ready()
        waitFor("endless pages") { st { notebook?.view?.let { it.pxPerMm > 0f && it.turned } == true } }
        st { assertTrue(undo()) }
        waitFor("A4 again") { on { study?.notebook?.let { it.binding == wide && it.view.pxPerMm > 0f } == true } }
        st { assertTrue(undo()) }
        waitFor("A5 again") { on { study?.notebook?.let { it.binding == NotebookBinding() && it.view.pxPerMm > 0f } == true } }
        assertEquals(ink, inkOf(page))
    }

    @Test fun aBiblesMarginsNarrowToTheWriting() = launch {
        val bible = st { bible }; val was = BibleShelf.binding(graph.reader, bible.id)!!
        st { jumpTo(0, 1); marginPanel.setSplit(0.6, collapsed = true) }
        val words = st { page.layout!!.runs.take(50).map { it.x } }
        st { desk.change(bible) }
        waitFor("the workshop") { on { (change as? BibleChange)?.preview?.settled == true } }
        on { (change as BibleChange).change { it.copy(pageLeftMm = 7.0, pageRightMm = 40.0) } }
        waitFor("the slim margin") { on { (change as BibleChange).preview.settled } }
        shot("99-change-bible-margins")
        tap("Use this"); ready()
        st {
            assertEquals(was.marginLeftMm - 7.0, page.layout!!.leftMm, 0.01); assertEquals(words, page.layout!!.runs.take(50).map { it.x })
            assertEquals("the paper ends there", Ui.DESK, page.paperAt(((page.layout!!.leftMm - 1.0 - page.ox) * page.pxPerMm).toFloat(), page.height * 0.5f))
        }
        shot("99a-bible-slim-margin")
        // Something written at the edge holds the margin where it is.
        write("here", st { ((page.layout!!.widthMm - 12.0 - page.ox) * page.pxPerMm).toFloat() }.coerceAtMost(st { page.width * 0.9f }), st { page.height * 0.4f }, 14f)
        waitFor("the margin held") { Reach.margins(graph.reader, bible.id, BibleShelf.binding(graph.reader, bible.id)!!).right > 6.0 }
        st { while (undo()) if (doc.lastStep?.rebinds == true) break }
        waitFor("the old margins") { BibleShelf.binding(graph.reader, bible.id) == was && on { study?.page?.let { it.pxPerMm > 0f && it.layout?.leftMm == 0.0 } == true } }
        st { while (undo()) Unit }
    }

    @Test fun aBibleAndItsMarginChangeTheirLook() = launch {
        val bible = st { bible }; val was = BibleShelf.binding(graph.reader, bible.id)!!
        st { jumpTo(0, 1); marginPanel.setSplit(0.6, collapsed = false) }
        val had = st { notes.newNotePressed(); margin.sections.map { it.note.id } }
        val (x, y) = st { page.left + page.width * 0.35f to page.height * 0.35f }
        write("here", x, y, 22f)
        waitFor("a note") { st { notes.focused?.let { f -> f !in had && margin.sections.any { it.note.id == f } } == true } }
        Thread.sleep(700)
        val at = st { val sec = margin.sections.first { it.note.id == notes.focused }; margin.left + 60f to margin.screenY(sec.originY + 9.0) }
        write("a new day", at.first, at.second, 20f)
        waitFor("saved") { graph.saves.unsaved == 0 }
        shot("95a-bible-as-it-was")

        st { desk.change(bible) }
        waitFor("the workshop") { on { (change as? BibleChange)?.preview?.settled == true } }
        shot("95-change-bible-light")
        // The other kind of paper: another test may have left a dark Bible here.
        val paper = if (was.night) LIGHT else DARK
        val other = on { (change as BibleChange).let { c -> c.change { it.onPaper(paper, it) }; c.binding } }
        waitFor("the other page") { on { (change as BibleChange).preview.settled } }
        assertTrue(other.night != was.night && other.inkReads)
        shot("96-change-bible-dark")
        tap("Use this"); ready()
        val now = BibleShelf.binding(graph.reader, bible.id)!!
        assertEquals(paper, now.paperArgb); assertEquals("the words stay where they are", was.layoutOnly(), now.layoutOnly())
        waitFor("the note in the margin") { st { margin.sections.any { it.ink.isNotEmpty() } } }
        repeat(5) { st { margin.invalidate() }; Thread.sleep(300) }
        waitFor("the margin drawn") { st { page.tiles.busy == 0 } }
        shot("97-bible-on-dark-paper")
        st { assertTrue(undo()) }
        waitFor("the Bible as it was") { BibleShelf.binding(graph.reader, bible.id) == was && on { study?.page?.let { it.pxPerMm > 0f && it.tiles.busy == 0 } == true } }
        // Leaves the Bible as other tests expect it.
        st { while (undo()) Unit }
    }

    private fun inkOf(page: Id) = graph.reader.inkIn(page, everywhere).map { (p, style) -> Triple(p.id, p.bounds, style) }.sortedBy { it.first.toString() }
    private companion object {
        val DARK = 0xFF1E1F24.toInt()
        val LIGHT = 0xFFFBF7EC.toInt()
        val NAVY = 0xFF1E2A4A.toInt()
        val everywhere = MmRect(-1e5, -1e5, 1e5, 1e5)
    }
}
