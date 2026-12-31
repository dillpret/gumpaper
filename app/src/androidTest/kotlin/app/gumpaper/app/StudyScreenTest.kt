package app.gumpaper.app

// Spec: TOOL-05, CREATE-07, BAG-17, CTRL-02, AC-38, AC-40, AC-41, ENG-09, SAFE-10, SAVE-05, SAVE-06, LABEL-02, LABEL-05, MARGIN-04, CTRL-01, MARGIN-03, AC-05, SAFE-07, AC-36, BAG-08, BAG-13, ACC-01, SAFE-06, ENG-08, UX-10, UX-11, SAFE-09, SAFE-15, CREATE-04, CREATE-05, CREATE-06, BAG-02, NAV-02, NAV-03, NAV-04, NAV-07, NAV-11, AC-26, AC-30, AC-32, BAG-01, BAG-05, BAG-06, BAG-07, BAG-11, BAG-15, BAG-16, TOOL-01, TOOL-02, ANNO-11, MARGIN-10, BIBLE-08, BIBLE-09, BIBLE-10, NAV-10, AC-34, SAFE-09, BIBLE-03, CREATE-08, CREATE-10, CREATE-11, XREF-05

import android.content.Intent
import android.content.pm.ApplicationInfo
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.RectF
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
import app.gumpaper.app.bag.BookArt
import app.gumpaper.app.bag.CoverFlap
import app.gumpaper.app.bag.LabelArt
import app.gumpaper.app.bag.TestPaper
import app.gumpaper.app.bag.ToolSize
import app.gumpaper.app.bag.WorkshopView
import app.gumpaper.app.bible.BibleSheets
import app.gumpaper.app.create.BibleSetup
import app.gumpaper.app.create.BindingWorkshop
import app.gumpaper.app.graph.AppGraph
import app.gumpaper.app.settings.CrashLog
import app.gumpaper.app.settings.CrashLogView
import app.gumpaper.app.ui.Ui
import app.gumpaper.core.MmRect
import app.gumpaper.core.bag.BagInk
import app.gumpaper.core.bag.CoverPen
import app.gumpaper.core.bag.LabelInk
import app.gumpaper.core.bag.SatchelLook
import app.gumpaper.core.export.ExportPlan
import app.gumpaper.core.model.ContainerKind
import app.gumpaper.core.model.Place
import app.gumpaper.core.model.ToolType
import app.gumpaper.core.nav.BackPriority
import app.gumpaper.store.SaveStatus
import app.gumpaper.text.layout.Clipping
import app.gumpaper.text.layout.Markers
import java.io.File
import java.io.FileOutputStream
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith

/**
 * End to end on an emulator: bind a sample Bible, open the study screen, write with an injected
 * stylus stroke, undo, jump and zoom. Screenshots go to the app's external files (screenshots/)
 * and CI publishes them to the ci-results branch for visual checks.
 */
@RunWith(AndroidJUnit4::class)
class StudyScreenTest {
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
        try {
            for (cmd in listOf("settings put global hide_error_dialogs 1", "am broadcast -a android.intent.action.CLOSE_SYSTEM_DIALOGS"))
                ParcelFileDescriptor.AutoCloseInputStream(inst.uiAutomation.executeShellCommand(cmd)).use { it.readBytes() }
        } catch (_: Throwable) {}
        inst.waitForIdleSync(); Thread.sleep(500)
        val bmp: Bitmap = inst.uiAutomation.takeScreenshot() ?: return
        val dir = File(inst.targetContext.getExternalFilesDir(null), "screenshots").apply { mkdirs() }
        FileOutputStream(File(dir, "$name.png")).use { bmp.compress(Bitmap.CompressFormat.PNG, 90, it) }
    }

    /** A screenshot taken at once, without waiting for the screen to settle (to catch an animation). */
    private fun quickShot(name: String) {
        val bmp: Bitmap = inst.uiAutomation.takeScreenshot() ?: return
        val dir = File(inst.targetContext.getExternalFilesDir(null), "screenshots").apply { mkdirs() }
        FileOutputStream(File(dir, "$name.png")).use { bmp.compress(Bitmap.CompressFormat.PNG, 90, it) }
    }

    /** Screens where printed text sat under the satchel or a chrome button, gathered over the run. */
    private val covered = ArrayList<String>()

    /**
     * Owner (2026-12-19): flag text under the satchel or buttons. Takes the screenshot, then
     * notes every word the chrome covers on a resting study screen (StudyScreen.textUnderChrome).
     * The test fails at its end with every offending screen listed, so one bad screen never
     * hides the screenshots after it.
     */
    private fun restingShot(s: ActivityScenario<MainActivity>, name: String, withTop: Boolean = false) {
        shot(name)
        val words = on(s) { a -> a.study?.takeIf { it.bag.workshop == null && it.bag.openBagView == null }?.topRow?.textUnderChrome(withTop).orEmpty() }
        if (words.isNotEmpty()) {
            Log.i("GumPaperTest", "text under chrome in $name: ${words.size} words, e.g. ${words.take(5)}")
            covered += "$name: ${words.size} words (${words.take(3).joinToString()})"
        }
    }

    private fun tilesSettled(s: ActivityScenario<MainActivity>) = try {
        waitFor("tiles") { on(s) { a -> a.study!!.page.let { p -> p.tiles.busy == 0 && p.isFresh(p.visibleMm()) } } }
    } catch (e: AssertionError) {
        val g = AppGraph.get(inst.targetContext)
        val state = on(s) { a -> a.study!!.page.let { p -> "busy=${p.tiles.busy} used=${g.budget.usedBytes shr 20}MB max=${g.budget.maxBytes shr 20}MB view=${p.left},${p.width}x${p.height} shown=${p.isShown} attached=${p.isAttachedToWindow} ox=${p.ox} oy=${p.oy} visible=${p.visibleMm()} layoutW=${p.layout?.widthMm} layoutH=${p.layout?.heightMm} " + p.stats.summary(p.tiles.busy, 0.0, 0, p.pxPerMm).replace('\n', ';') } }
        throw AssertionError("tiles never settled: $state", e)
    }

    /** Visible views with a click handler smaller than 48 dp either way, described for the failure message. */
    private fun smallTargets(root: View): List<String> {
        val min = 48f * root.resources.displayMetrics.density - 1f
        val out = ArrayList<String>()
        fun walk(v: View) {
            if (v.visibility != View.VISIBLE) return
            if (v.hasOnClickListeners() && (v.width < min || v.height < min))
                out += "${v.javaClass.simpleName}(${v.contentDescription ?: (v as? TextView)?.text}) ${v.width}x${v.height}"
            if (v is ViewGroup) for (i in 0 until v.childCount) walk(v.getChildAt(i))
        }
        walk(root)
        return out
    }

    private fun undoCentreX(root: View): Int {
        if (root.contentDescription == "Undo" && root.isShown) { val l = IntArray(2).also(root::getLocationOnScreen); return l[0] + root.width / 2 }
        if (root is ViewGroup) for (i in 0 until root.childCount) undoCentreX(root.getChildAt(i)).let { if (it > 0) return it }
        return 0
    }

    /** Taps the control under [root] called [description]. */
    private fun tapWith(root: View, description: String) {
        fun find(v: View): View? = if (v.contentDescription == description) v else (v as? ViewGroup)?.let { g -> (0 until g.childCount).firstNotNullOfOrNull { find(g.getChildAt(it)) } }
        checkNotNull(find(root)) { "nothing called $description" }.performClick()
    }

    private fun visibleWith(root: View, description: String): Boolean {
        if (root.visibility != View.VISIBLE) return false
        if (root.contentDescription == description && root.isShown && root.width > 0) return true
        return root is ViewGroup && (0 until root.childCount).any { visibleWith(root.getChildAt(it), description) }
    }

    @Test fun bindReadWriteUndoJumpZoom() {
        val graph = AppGraph.get(inst.targetContext)
        if (BibleSetup.firstBible(graph) == null) {
            val started = SystemClock.uptimeMillis()
            graph.onSaveThread { BibleSetup.importAndBind(graph, SamplePackage.files) { _, _ -> } }
            Log.i("GumPaperTest", "bind ms=${SystemClock.uptimeMillis() - started}")
        }
        ActivityScenario.launch(MainActivity::class.java).use { s ->
            waitFor("study screen") { on(s) { it.study != null } }
            tilesSettled(s)
            restingShot(s, "01-genesis-opening", withTop = true)
            // ACC-01: every tappable control in the study chrome is at least 48 dp both ways.
            assertEquals(emptyList<String>(), on(s) { a -> smallTargets(a.window.decorView) })
            // CTRL-01 (owner, 2026-12-20): the controls are along the top edge, New note, Undo and Redo
            // at the Bible panel's writing-hand corner (right for the right-handed default).
            assertTrue(on(s) { a -> undoCentreX(a.window.decorView) > a.window.decorView.width * 3 / 4 })
            assertTrue(on(s) { a -> a.study!!.satchel.top < a.window.decorView.height / 10 && a.study!!.satchel.left < a.window.decorView.width / 4 })
            // SAFE-06: Undo and Redo are always on screen.
            assertTrue(on(s) { a -> listOf("Undo", "Redo").all { d -> visibleWith(a.window.decorView, d) } })
            // ENG-08: Android Auto Backup never copies the documents.
            assertEquals(0, inst.targetContext.applicationInfo.flags and ApplicationInfo.FLAG_ALLOW_BACKUP)
            on(s) { a -> a.study!!.grids.open() }
            assertEquals(emptyList<String>(), on(s) { a -> smallTargets(a.window.decorView) })
            shot("01b-book-picker")
            on(s) { a -> a.study!!.picker.close() }

            // A stylus stroke under the first prose line.
            val (doc, page) = on(s) { a -> a.study!!.doc to a.study!!.page }
            val pts = on(s) { _ ->
                val y = 70.0; (0 until 40).map { i -> floatArrayOf(((30.0 + i * 2.0 - page.ox) * page.pxPerMm).toFloat(), ((y + Math.sin(i / 3.0) * 1.5 - page.oy) * page.pxPerMm).toFloat()) }
            }
            stylus(s, pts)
            waitFor("ink saved") { on(s) { _ -> page.surface?.let { graph.reader.inkIn(it, MmRect(0.0, 0.0, 400.0, 400.0)).isNotEmpty() } ?: false } }
            tilesSettled(s)
            shot("02-pen-stroke")
            assertEquals(1, on(s) { _ -> doc.inkIn(page.surface!!, MmRect(0.0, 0.0, 400.0, 400.0)).size })

            on(s) { _ -> doc.undo() }
            tilesSettled(s)
            restingShot(s, "03-undone")
            assertTrue(on(s) { _ -> doc.inkIn(page.surface!!, MmRect(0.0, 0.0, 400.0, 400.0)).isEmpty() })
            on(s) { _ -> doc.redo() }
            tilesSettled(s)

            // Live erasing: the stroke is cut while the eraser is still down.
            on(s) { a -> a.study!!.hand.selectEraser() }
            val cut = on(s) { _ -> (0 until 12).map { i -> floatArrayOf(((50.0 - page.ox) * page.pxPerMm).toFloat(), ((64.0 + i - page.oy) * page.pxPerMm).toFloat()) } }
            val up = stylus(s, cut, lift = false)
            val during = on(s) { _ -> doc.inkIn(page.surface!!, MmRect(0.0, 0.0, 400.0, 400.0)).size }
            shot("03b-erasing-live")
            on(s) { _ -> up() }
            Log.i("GumPaperTest", "pieces while erasing=$during after=${on(s) { _ -> doc.inkIn(page.surface!!, MmRect(0.0, 0.0, 400.0, 400.0)).size }}")
            assertEquals("cut in two during the stroke", 2, during)
            on(s) { a -> a.study!!.hand.selectPen() }
            tilesSettled(s)
            shot("03c-erased")

            // Pencil, highlighter and wax across the next lines: tints must sit beneath the text.
            for ((tool, frac) in listOf(1 to 0.31, 2 to 0.385, 3 to 0.46)) {
                on(s) { a -> a.study!!.hand.selectInk(tool) }
                val y = on(s) { _ -> page.oy + page.height / page.pxPerMm * frac }
                val line = on(s) { _ -> (0 until 50).map { i -> floatArrayOf(((30.0 + i * 2.4 - page.ox) * page.pxPerMm).toFloat(), ((y + Math.sin(i / 5.0) * 0.6 - page.oy) * page.pxPerMm).toFloat()) } }
                stylus(s, line)
            }
            // W1: wax over the text is under the text while still wet, not only once dry.
            on(s) { a -> a.study!!.hand.selectInk(3) }
            val wetY = on(s) { _ -> page.oy + page.height / page.pxPerMm * 0.53 }
            val wetUp = stylus(s, on(s) { _ -> (0 until 50).map { i -> floatArrayOf(((30.0 + i * 2.4 - page.ox) * page.pxPerMm).toFloat(), ((wetY - page.oy) * page.pxPerMm).toFloat()) } }, lift = false)
            assertTrue("the page draws the wet tint", on(s) { _ -> page.wet != null })
            shot("03d2-wax-wet-under-text")
            on(s) { _ -> wetUp() }
            // Owner 2026-12-19: a rectangular highlighter nib stays upright on the paper while wet,
            // even on a diagonal stroke, and wet pencil shows its grain.
            on(s) { a -> a.study!!.hand.selectInk(2) }
            val diagY = on(s) { _ -> page.oy + page.height / page.pxPerMm * 0.6 }
            val diagUp = stylus(s, on(s) { _ -> (0 until 40).map { i -> floatArrayOf(((40.0 + i * 1.5 - page.ox) * page.pxPerMm).toFloat(), ((diagY + i * 0.9 - page.oy) * page.pxPerMm).toFloat()) } }, lift = false)
            assertTrue("the page draws the wet highlighter", on(s) { _ -> page.wet != null })
            shot("03d3-highlighter-wet-diagonal")
            on(s) { _ -> diagUp() }
            on(s) { a -> a.study!!.hand.selectInk(1) }
            val pencilY = on(s) { _ -> page.oy + page.height / page.pxPerMm * 0.7 }
            val pencilUp = stylus(s, on(s) { _ -> (0 until 50).map { i -> floatArrayOf(((30.0 + i * 1.6 - page.ox) * page.pxPerMm).toFloat(), ((pencilY + Math.sin(i / 3.0) * 2.0 - page.oy) * page.pxPerMm).toFloat()) } }, lift = false)
            assertTrue("the page draws the wet pencil with its grain", on(s) { _ -> page.wet != null })
            shot("03d4-pencil-wet-grain")
            on(s) { _ -> pencilUp() }
            // Zooming right after writing never shows a tile without the new ink (owner 2026-12-19).
            on(s) { _ -> page.zoomBy(2.1f, page.width / 2f, page.height / 2f) }
            shot("03d5-zoomed-after-writing")
            on(s) { _ -> page.zoomBy(1 / 2.1f, page.width / 2f, page.height / 2f) }
            on(s) { a -> a.study!!.hand.selectPen() }
            waitFor("tool strokes saved") { on(s) { _ -> graph.reader.inkIn(page.surface!!, MmRect(0.0, 0.0, 400.0, 400.0)).size >= 6 } }
            tilesSettled(s)
            shot("03d-pencil-highlighter-wax")

            // WU-12: New note arms; the next mark creates the note and focuses it; later marks join.
            val study = on(s) { a -> a.study!! }
            on(s) { _ -> study.hand.selectInk(2); study.notes.newNotePressed() }
            shot("03e-new-note-armed")
            // Page millimetres, fixed before the margin opens (the Bible panel refits when it does).
            val (y54, y60) = on(s) { _ -> (page.oy + page.height / page.pxPerMm * 0.54) to (page.oy + page.height / page.pxPerMm * 0.6) }
            fun underline(frac: Double) = on(s) { _ -> val y = if (frac == 0.54) y54 else if (frac == 0.6) y60 else page.oy + page.height / page.pxPerMm * frac; (0 until 30).map { i -> floatArrayOf(((40.0 + i * 2.0 - page.ox) * page.pxPerMm).toFloat(), ((y - page.oy) * page.pxPerMm).toFloat()) } }
            stylus(s, underline(0.54))
            waitFor("note created") { on(s) { _ -> study.notes.focused != null } }
            val note = on(s) { _ -> study.notes.focused!! }
            stylus(s, underline(0.6))
            waitFor("notes saved") { on(s) { _ -> graph.reader.annotations(page.surface!!).size == 1 } }
            tilesSettled(s)
            shot("03f-note-focused")
            assertEquals("the second mark joined the note", 2, on(s) { _ ->
                graph.reader.inkIn(page.surface!!, MmRect(0.0, 0.0, 400.0, 400.0)).map { graph.reader.mark(it.first.mark)!! }.count { it.annotation == note }
            })
            // WU-13: the new note opened the margin with its section, clipping and Bible label.
            waitFor("margin shows the note") { on(s) { _ -> !study.marginPanel.collapsed && study.margin.sections.size == 1 && page.labels.size == 1 } }
            assertEquals(1, on(s) { _ -> study.margin.sections[0].fragments.size })
            // LABEL-02: the first linked mark's ink colour is the label colour.
            val inkArgb = on(s) { _ -> graph.reader.inkIn(page.surface!!, MmRect(0.0, 0.0, 400.0, 400.0)).map { graph.reader.mark(it.first.mark)!! }
                .first { it.annotation == note }.let { graph.reader.style(it.style)!!.argb } }
            assertEquals(inkArgb or 0xFF000000.toInt(), on(s) { _ -> page.labels.single().argb } or 0xFF000000.toInt())
            // LABEL-05: the focused note's label is the raised one.
            assertEquals(note, on(s) { _ -> page.focusedNote })
            tilesSettled(s); Thread.sleep(600)
            restingShot(s, "03g-margin-open")
            // MARGIN-04: the margin scrolls on its own; the Bible stays put.
            val bibleY = on(s) { _ -> page.oy }
            val marginY = on(s) { _ -> study.margin.scrollY }
            on(s) { _ -> study.margin.scrollToY(marginY + 40.0) }
            assertEquals(bibleY, on(s) { _ -> page.oy }, 1e-6)
            on(s) { _ -> study.margin.scrollToY(marginY) }

            // Writing in the section lands on its own surface; writing in the buffer grows it.
            val m = study.margin
            fun inSection(dxMm: Double, depthMm: Double, len: Int = 25) = on(s) { _ ->
                val sec = m.sections[0]
                (0 until len).map { i -> floatArrayOf(m.left + ((sec.originX + 4.0 + dxMm + i * 1.2 - m.ox) * m.pxPerMm).toFloat(), ((sec.originY + depthMm + Math.sin(i / 3.0) - m.scrollY) * m.pxPerMm).toFloat()) }
            }
            val sectionId = on(s) { _ -> m.sections[0].note.section }
            val before = on(s) { _ -> m.sections[0].placed.height }
            stylus(s, inSection(6.0, 8.0))
            waitFor("section ink") { on(s) { _ -> doc.inkIn(sectionId, MmRect(-1e4, -1e4, 1e4, 1e4)).isNotEmpty() } }
            stylus(s, inSection(6.0, on(s) { _ -> m.sections[0].let { it.placed.bottom - it.originY } } - 4.0))
            waitFor("section grew") { on(s) { _ -> m.sections.firstOrNull()?.placed?.height ?: 0.0 } > before + 1.0 }
            // Owner 2026-12-19: a highlighter in the margin is drawn by the margin, inside the
            // section and under its writing, while wet.
            on(s) { a -> a.study!!.hand.selectInk(2) }
            val hlUp = stylus(s, inSection(4.0, 8.5, 20), lift = false)
            assertTrue("the margin draws the wet highlighter", on(s) { _ -> m.wet != null })
            shot("03h2-margin-highlighter-wet")
            on(s) { _ -> hlUp() }
            on(s) { a -> a.study!!.hand.selectPen() }
            tilesSettled(s); Thread.sleep(600)
            shot("03h-margin-writing")

            // EXPORT-01: a note shares as it looks in the margin, clipping and writing included.
            on(s) { _ -> study.sharing.openNoteExport(m.sections[0]) }
            shot("03h3-share-note-card")
            val noteSheet = on(s) { _ -> m.exportSheet(m.sections[0])!! }
            var noteFiles: List<File>? = null
            on(s) { _ -> study.sharing.exportCard!!.onWritten = { noteFiles = it }; study.sharing.exportCard!!.go() }
            waitFor("note pdf", 60_000) { noteFiles != null }
            assertTrue(noteFiles!!.single().name, noteFiles!!.single().name.startsWith("gumpaper-note-genesis-1-"))
            val nr = ExportChecks.comparePdf(noteFiles!!.single(), listOf(noteSheet), graph.meshes, File(inst.targetContext.getExternalFilesDir(null), "screenshots/export"), "note")
            assertTrue("note PDF has the clipping and writing: ${nr.darkPdf} vs ${nr.darkPng}", nr.darkPng[0] > 50 && nr.darkPdf[0] > nr.darkPng[0] / 2)
            assertTrue("note PDF differs by ${nr.meanDiff}", nr.meanDiff[0] < 10.0)
            // EXPORT-04: the chapter as bound with its marks, and its margin notes beside it.
            on(s) { _ -> study.grids.open() }
            shot("03h4-book-picker-share")
            on(s) { _ -> study.sharing.openBibleExport() }
            shot("03h5-share-chapters-card")
            val chapter = on(s) { _ -> page.layout!!.chapters.indexOfFirst { it.chapter == study.reading.currentChapter() } + 1 }
            on(s) { _ -> study.sharing.exportCard!!.choose(chapter, chapter, ExportPlan.Format.PDF, withOption = true) }
            shot("03h6-share-chapters-with-notes")
            val bibleSheets = on(s) { _ -> BibleSheets.chapters(page, m, chapter..chapter, true) }
            var bibleFiles: List<File>? = null
            on(s) { _ -> study.sharing.exportCard!!.onWritten = { bibleFiles = it }; study.sharing.exportCard!!.go() }
            waitFor("bible pdf", 60_000) { bibleFiles != null }
            assertTrue(bibleFiles!!.single().name, Regex("gumpaper-genesis-1-with-notes-.*\\.pdf").matches(bibleFiles!!.single().name))
            val br = ExportChecks.comparePdf(bibleFiles!!.single(), bibleSheets, graph.meshes, File(inst.targetContext.getExternalFilesDir(null), "screenshots/export"), "bible")
            assertEquals(bibleSheets.size, br.pages)
            assertTrue("bible PDF has its print: ${br.darkPdf} vs ${br.darkPng}", br.darkPdf.zip(br.darkPng).all { (p, q) -> q > 100 && p > q / 2 })
            assertTrue("bible PDF differs by ${br.meanDiff}", br.meanDiff.all { it < 10.0 })
            // MARGIN-07: a reference line names the verses under the clipping.
            assertTrue(on(s) { _ -> Clipping.reference(page.layout!!, m.sections[0].fragments[0], m.bookName) }!!.startsWith("Genesis 1:"))
            // AC-38, AC-41: tapping the clipping glides the Bible so the passage lines up with it; neither zoom changes.
            val zooms = on(s) { _ -> page.pxPerMm to m.pxPerMm }
            on(s) { _ -> page.jumpTo(page.oy + 30.0); m.onSectionTapped!!.invoke(m.sections[0], 0) }
            Thread.sleep(500)
            on(s) { _ ->
                val sec = m.sections[0]
                val want = m.screenY(sec.fragmentTops()[0]).toDouble()
                // Unless the page is already at its top edge, the passage sits level with the clipping.
                if (sec.fragments[0].top - want / page.pxPerMm > 0.5) {
                    val bibleY = (sec.fragments[0].top - page.oy) * page.pxPerMm
                    assertEquals(want, bibleY, 3.0)
                }
            }
            assertEquals(zooms, on(s) { _ -> page.pxPerMm to m.pxPerMm })
            // AC-40: collapsing the margin clears focus; new marks are standalone.
            on(s) { _ -> study.notes.focus(note) }
            on(s) { _ -> study.marginPanel.close() }
            assertTrue("focus cleared", on(s) { _ -> study.notes.focused == null })
            on(s) { _ -> study.marginPanel.open() }

            // MARGIN-03, AC-05: moving the divider, collapsing and reopening never rescale the Bible.
            val scale0 = on(s) { _ -> page.pxPerMm }
            for ((share, collapsed) in listOf(0.45 to false, 0.65 to false, 0.65 to true, 0.55 to false)) {
                on(s) { _ -> study.marginPanel.setSplit(share, collapsed) }
                assertEquals("Bible scale at split $share collapsed=$collapsed", scale0.toDouble(), on(s) { _ -> page.pxPerMm }.toDouble(), 1e-4)
            }
            // MARGIN-03 (owner 2026-12-19): dragging the divider trims blank paper before text and
            // retraces the same positions on the way back; the line starts never go under the satchel.
            val sweep = (20..70).map { it / 100.0 }.let { it + it.reversed() }
            fun dragSweep(): Double = on(s) { _ ->
                val lineStart = page.layout!!.runs.asSequence().take(400).minOf { it.x }
                for (share in sweep) {
                    study.marginPanel.setSplit(share, false, drag = true)
                    val startPx = (lineStart - page.ox) * page.pxPerMm
                    assertTrue("line starts clear of the satchel at $share", startPx >= page.chromeLeftPx - 1.0)
                }
                page.ox
            }
            val afterFirst = dragSweep()
            assertEquals("no drift after dragging back and forth", afterFirst, dragSweep(), 0.05)
            // Screenshots of the divider at three places, dragged there step by step, zoomed out
            // so the text column first fits with paper to spare.
            val zoomBefore = on(s) { _ -> study.marginPanel.setSplit(0.20, false, drag = true); page.pxPerMm.also { page.zoomBy(0.62f, 0f, 0f) } }
            for ((share, name) in listOf(0.25 to "03g2-divider-narrow-margin", 0.45 to "03g3-divider-paper-trimmed", 0.62 to "03g4-divider-text-covered")) {
                on(s) { _ -> for (i in 20..(share * 100).toInt()) study.marginPanel.setSplit(i / 100.0, false, drag = true) }
                shot(name)
            }
            on(s) { _ -> study.marginPanel.setSplit(0.20, false, drag = true); page.zoomBy(zoomBefore / page.pxPerMm, 0f, 0f) }
            on(s) { _ -> study.marginPanel.setSplit(0.55, false) }
            // SAFE-07, AC-36: undoing a section stroke while the margin is collapsed opens the margin.
            on(s) { _ -> study.marginPanel.close() }
            assertTrue(on(s) { _ -> study.undo() })
            assertTrue("the margin opened to show the undo", on(s) { _ -> !study.marginPanel.collapsed })
            assertTrue(on(s) { _ -> study.redo() })

            // Erasing in a section cuts only the section's ink.
            on(s) { _ -> study.hand.selectEraser() }
            val cutPts = on(s) { _ -> val sec = m.sections[0]; (0 until 12).map { i -> floatArrayOf(m.left + ((sec.originX + 4.0 + 18.0 - m.ox) * m.pxPerMm).toFloat(), ((sec.originY + 4.0 + i - m.scrollY) * m.pxPerMm).toFloat()) } }
            stylus(s, cutPts)
            waitFor("section ink cut") { on(s) { _ -> doc.inkIn(sectionId, MmRect(-1e4, -1e4, 1e4, 1e4)).size >= 3 } }
            on(s) { _ -> study.hand.selectInk(2) }

            // MARGIN-14: deleting a note is one undoable step; its marks stay as plain marks.
            on(s) { _ -> study.marginNotes.deleteNote(note) }
            waitFor("note deleted") { on(s) { _ -> m.sections.isEmpty() && page.labels.isEmpty() } }
            on(s) { _ -> doc.undo() }
            waitFor("note restored") { on(s) { _ -> m.sections.size == 1 } }
            // SAFE-09: a deleted note waits in the wastebasket and comes back with its links.
            on(s) { _ -> study.marginNotes.deleteNote(note) }
            waitFor("note deleted again") { on(s) { _ -> m.sections.isEmpty() } }
            val binned = on(s) { _ -> study.desk.trashedNotes() }
            assertEquals(listOf(note), binned.map { it.id })
            on(s) { _ -> study.desk.restoreNote(binned[0]) }
            waitFor("note back from the wastebasket") { on(s) { _ -> m.sections.size == 1 && page.labels.isNotEmpty() } }
            assertTrue("its marks are linked again", on(s) { _ -> doc.marksOf(note).isNotEmpty() })
            repeat(2) { on(s) { _ -> doc.undo() } }
            waitFor("same state as before") { on(s) { _ -> m.sections.size == 1 } }
            // One more step than the section's writing: the margin highlighter stroke (03h2).
            repeat(6) { on(s) { _ -> doc.undo() } }
            assertTrue("undoing the first mark removes the note", on(s) { _ -> study.notes.focused == null })
            assertTrue(on(s) { _ -> doc.annotations(page.surface!!).isEmpty() })

            // WU-11: the bag workshop. Make a pen, restyle it on the bench, try it on the sheet.
            val penCount = { on(s) { a -> a.study!!.bag.openWorkshop().workshop.contents.items.count { it.stationery.tool == ToolType.PEN } } }
            val pensBefore = penCount()
            Thread.sleep(600) // the workshop slides in; the shot used to catch the study screen
            shot("03i-workshop")
            val w = on(s) { a -> a.study!!.bag.workshop!! }
            on(s) { _ -> w.openDividerStyle() }
            Thread.sleep(500)
            shot("03i2-divider-style-card")
            on(s) { _ -> w.stylePicker?.dismiss() }
            val made = on(s) { _ -> w.makeTool(ToolType.PEN)!! }
            on(s) { _ -> val st = graph.reader.style(w.workshop.contents.item(made)!!.stationery.style!!)!!; w.bench!!.commit(st.copy(argb = 0xFF2F6B4F.toInt(), sizeMm = 1.4f)) }
            assertEquals(pensBefore + 1, penCount())
            val k = inst.targetContext.resources.displayMetrics.xdpi / 25.4f
            for (row in listOf(2.5f, 4.5f)) {
                val sheetPts = on(s) { _ -> val sh = w.bench!!.scratch; (0 until 30).map { i -> floatArrayOf(sh.width * (0.12f + i * 0.025f), row * sh.sheetH.toFloat() / 5 * k + (Math.sin(i / 3.0) * 6).toFloat()) } }
                touch(s, { w.bench!!.scratch }, sheetPts)
            }
            assertEquals(2, on(s) { _ -> w.bench!!.scratch.strokes })
            shot("03j-bench")
            // TOOL-02: the papers above the sheet change what it is drawn on and keep what was drawn, on the next bench too.
            val sheetAt = { on(s) { _ -> val sh = w.bench!!.scratch; val b = Bitmap.createBitmap(sh.width, sh.height, Bitmap.Config.ARGB_8888); sh.draw(Canvas(b)); b.getPixel(sh.width / 2, 8) } }
            assertTrue("every strip of the sheet shows", on(s) { _ -> w.bench!!.scratch.let { it.sheetH * k <= it.height + 1 } })
            for (p in TestPaper.PRESETS.reversed()) {
                on(s) { _ -> tapWith(w.bench!!, p.name) }
                assertEquals(p.name, p.paperArgb, sheetAt())
                assertEquals(2, on(s) { _ -> w.bench!!.scratch.strokes })
                if (p.name.startsWith("Grey")) { Thread.sleep(300); shot("03j1-bench-dark-paper") }
            }
            on(s) { _ -> tapWith(w.bench!!, "Grey paper, light print"); w.openBench(made) }
            assertTrue("the next bench starts on the same paper", on(s) { _ -> w.bench!!.scratch.paper.dark })
            // F9: the lower groups (body and finish) are reachable by scrolling the controls.
            on(s) { _ -> w.bench!!.scrollControlsToEnd() }
            Thread.sleep(400)
            shot("03j2-bench-lower-groups")
            on(s) { _ -> w.closeBench() }
            shot("03k-workshop-new-pen")
            // UX-10, CTRL-01: light/dark and the writing hand are on the settings card, in words, never one tap away.
            assertTrue(on(s) { a -> visibleWith(a.window.decorView, "Settings") && !visibleWith(a.window.decorView, "Writing hand: right") })
            on(s) { _ -> w.openSettings() }
            Thread.sleep(400)
            shot("03k2-settings-card")
            on(s) { _ -> w.settings!!.dismiss() }
            // One "Make new" button opens a grouped card (owner, 2026-12-19).
            on(s) { _ -> w.openMakeCard() }
            Thread.sleep(400)
            shot("03k3-make-card")
            on(s) { _ -> w.makeCard!!.dismiss() }
            // UX-15: a tool's menu is the shared hold menu, with words.
            on(s) { _ -> w.openItemMenu(w.workshop.contents.items.last { it.stationery.tool == ToolType.PEN }.stationery.id) }
            Thread.sleep(400)
            assertTrue("tool menu open", on(s) { _ -> w.menuShown?.isShowing == true })
            shot("03k4-tool-menu")
            on(s) { _ -> w.menuShown!!.dismiss() }
            // BAG-16: the starter pen roll opens in place; a new pouch takes a pencil.
            val roll = on(s) { _ -> w.workshop.contents.containers.first { it.container.kind == ContainerKind.PEN_ROLL }.container.id }
            val pouch = on(s) { _ -> w.makeContainer(ContainerKind.POUCH)!! }
            on(s) { _ -> w.workshop.putIn(w.workshop.contents.inkTools().first { it.stationery.tool == ToolType.PENCIL }.stationery.id, pouch) }
            Thread.sleep(400)
            shot("03m-workshop-pouch-open")
            // A pouch opens and closes without moving where it sits (owner, 2026-12-19).
            val closedAt = on(s) { _ -> w.workshop.contents.container(pouch)!!.place.xMm }
            on(s) { _ -> w.openContainer = null }
            Thread.sleep(400)
            assertEquals(closedAt, on(s) { _ -> w.workshop.contents.container(pouch)!!.place.xMm }, 0.001)
            on(s) { _ -> w.openContainer = roll }
            Thread.sleep(400)
            shot("03n-workshop-pen-roll-open")
            assertEquals(3, on(s) { _ -> w.workshop.contents.itemsIn(roll).size })
            // WU-18: deleting a tool and the new pouch puts them in the wastebasket; the bin opens it.
            val gone = on(s) { _ -> w.workshop.contents.inkTools().first { it.stationery.tool == ToolType.WAX }.stationery.id }
            val binnedBefore = on(s) { _ -> w.workshop.contents.trashed().size } // what other tests threw away
            on(s) { _ -> w.workshop.trash(gone); w.workshop.trashContainer(pouch) }
            on(s) { _ -> w.openWastebasket() }
            assertEquals(binnedBefore + 2, on(s) { _ -> w.wastebasket!!.entries.size })
            // SAFE-10: the wastebasket says how much storage it holds.
            assertTrue(on(s) { _ -> w.wastebasket!!.size.text.toString() }.startsWith("holds "))
            shot("03q-wastebasket")
            on(s) { _ -> w.workshop.restore(gone) }
            assertEquals(binnedBefore + 1, on(s) { _ -> w.wastebasket!!.entries.size })
            assertTrue("Back closes the wastebasket first", on(s) { a -> a.study!!.back() == BackPriority.Action.DISMISS_OVERLAY && w.wastebasket == null })
            // BAG-06 (owner, 2026-12-20): quick slots are loops on the cover flap. Drag a pen off the
            // face into the flap, and a slotted one out onto the face; pockets and loops hold tools.
            val hinge = WorkshopView.HINGE
            val loosePen = on(s) { _ -> w.workshop.contents.itemsOn(w.divider!!).first { it.stationery.tool == ToolType.PEN } }
            val slotsBefore = on(s) { _ -> w.workshop.contents.quickSlots.size }
            on(s) { _ -> w.dragOnTable(floatArrayOf(loosePen.place.xMm.toFloat(), loosePen.place.yMm.toFloat() + 40f), floatArrayOf(CoverFlap.slotX(1), hinge - 4f)) }
            assertEquals("the pen went into the flap's second slot", loosePen.stationery.id, on(s) { _ -> w.workshop.contents.quickSlots[1].stationery.id })
            assertEquals(slotsBefore + 1, on(s) { _ -> w.workshop.contents.quickSlots.size })
            on(s) { _ -> w.dragOnTable(floatArrayOf(CoverFlap.slotX(1), hinge - 4f), floatArrayOf(200f, 60f)) }
            assertTrue("and back out onto the face", on(s) { _ -> !w.workshop.contents.inQuickSlot(loosePen.stationery.id) && w.workshop.contents.item(loosePen.stationery.id)!!.place.divider == w.divider })
            val eraserSlot = on(s) { _ -> w.workshop.contents.quickSlots.indexOfFirst { it.stationery.tool == ToolType.ERASER } }
            on(s) { _ -> w.dragOnTable(floatArrayOf(CoverFlap.slotX(eraserSlot), hinge - 4f), floatArrayOf(120f, 80f)) }
            assertTrue("the eraser always keeps a slot", on(s) { _ -> w.workshop.contents.inQuickSlot(w.workshop.contents.eraser!!.stationery.id) })
            on(s) { _ -> w.showDivider(w.workshop.contents.liveDividers[1].id) }
            val pocket = on(s) { _ -> w.makeContainer(ContainerKind.POCKET)!! }
            val loop = on(s) { _ -> w.makeContainer(ContainerKind.LOOP)!! }
            on(s) { _ -> w.workshop.move(pocket, w.workshop.contents.container(pocket)!!.place.copy(xMm = 20.0, yMm = 20.0)); w.workshop.move(loop, w.workshop.contents.container(loop)!!.place.copy(xMm = 120.0, yMm = 20.0))
                val tints = w.workshop.contents.liveDividers[3].id
                val loose = w.workshop.contents.itemsOn(tints)
                w.workshop.putIn(loose[0].stationery.id, pocket); w.workshop.putIn(loose[1].stationery.id, pocket); w.workshop.putIn(loose[2].stationery.id, loop) }
            assertEquals(2, on(s) { _ -> w.workshop.contents.itemsIn(pocket).size })
            assertEquals(1, on(s) { _ -> w.workshop.contents.itemsIn(loop).size })
            Thread.sleep(300)
            shot("03r-workshop-flap-pocket-loop")
            on(s) { _ -> w.showDivider(w.workshop.contents.liveDividers[2].id) }
            // SAVE-06: a failing save shows a persistent, non-blocking notice; normal saving shows none (SAVE-05).
            assertEquals(View.GONE, on(s) { a -> a.saveWarning.visibility })
            on(s) { a -> a.saveWarning.show(SaveStatus.Failing(3, 0, "disk is full", diskFull = true)) }
            assertEquals(View.VISIBLE, on(s) { a -> a.saveWarning.visibility })
            // The notice is large enough to notice at arm's length (critique 2026-12-19).
            assertTrue(on(s) { a -> a.saveWarning.textSize >= 18f * a.resources.displayMetrics.scaledDensity })
            shot("03s-save-warning")
            on(s) { a -> a.saveWarning.show(SaveStatus.Saved) }
            assertEquals(View.GONE, on(s) { a -> a.saveWarning.visibility })
            // ENG-09: crash logs are listed newest first and shared by hand as plain text.
            on(s) { a ->
                File(CrashLog.dir(a), "gumpaper-crash-2026-01-01-000000.txt").writeText("old")
                File(CrashLog.dir(a), "gumpaper-crash-2026-02-01-000000.txt").writeText("newer trace")
            }
            val logs = on(s) { a -> CrashLogView.logs(a) }
            assertEquals("gumpaper-crash-2026-02-01-000000.txt", logs.first().name)
            val share = CrashLogView.shareIntent(logs.first().name, logs.first().readText())
            assertEquals("newer trace", share.getStringExtra(Intent.EXTRA_TEXT))
            on(s) { _ -> logs.forEach { it.delete() } }
            // BAG-17: the satchel's material and colour are chosen in the workshop, with no words.
            on(s) { _ -> w.openSatchelPicker() }
            Thread.sleep(400)
            shot("03t-satchel-picker")
            // TOOL-05, BAG-02, BAG-17: handwritten labels on a tab, and a tool's name tape; each is one undo step.
            val pensWord = listOf(
                floatArrayOf(6f, 6f, 6f, 18f), floatArrayOf(6f, 7f, 10f, 5.5f, 12f, 8f, 10.5f, 11f, 6f, 11f),
                floatArrayOf(15f, 10f, 19f, 9.5f, 19.5f, 7f, 16.5f, 6.5f, 14.5f, 9f, 15f, 12f, 18f, 13f, 21f, 11.5f),
                floatArrayOf(23f, 13f, 23f, 7f, 24f, 8f, 26f, 6.3f, 28f, 7.5f, 28.3f, 13f),
                floatArrayOf(35.5f, 7f, 32.5f, 6.8f, 31.8f, 8.8f, 35.5f, 10f, 36f, 12f, 33f, 13.2f, 31f, 12.5f))
            on(s) { _ -> w.satchelPicker!!.dismiss(); w.showDivider(w.workshop.contents.liveDividers[2].id); val pad = w.openLabelPad(w.divider!!, w.workshop.contents.divider(w.divider!!)!!.argb); pensWord.forEach { pad.write(*it) } }
            Thread.sleep(300)
            shot("03u-label-pad")
            on(s) { _ -> w.labelPad!!.done() }
            assertTrue("the tab wears its label", on(s) { _ -> w.workshop.contents.label(w.divider!!).strokes.size == 5 })
            on(s) { _ -> val tool = w.workshop.contents.itemsOn(w.divider!!).first().stationery.id; val pad = w.openLabelPad(tool, LabelArt.TAPE); pensWord.forEach { pad.write(*it) }; pad.done() }
            shot("03v-labels-on-tab-and-tool")
            on(s) { _ -> w.workshop.undo() }
            assertTrue("undo takes the name tape back", on(s) { _ -> w.workshop.contents.label(w.workshop.contents.itemsOn(w.divider!!).first().stationery.id).isEmpty })
            on(s) { _ -> w.workshop.redo() }
            // Owner, 2026-12-19: real stationery on the bag in Decorate mode. Off, a pen does nothing to
            // the bag; on, it writes on the face and a tool's name tape, a finger draws too and nothing
            // moves; the eraser rubs bag ink out; all undoable.
            val face = on(s) { _ -> BagInk.faceOf(w.divider!!) }
            assertTrue("tab pictures are starter ink", on(s) { _ -> w.workshop.contents.label(w.workshop.contents.liveDividers[3].id).let { it.space == LabelInk.Space.OBJECT && it.hasInk } })
            on(s) { _ -> w.openContainer = null }
            val swirl = (0..30).map { i -> floatArrayOf(120f + i * 3f, 140f + (Math.sin(i / 3.0) * 5).toFloat()) }
            on(s) { _ -> w.penOnTable(swirl) }
            assertEquals("no drawing outside Decorate mode", 0, on(s) { _ -> w.workshop.contents.label(face).strokes.size })
            on(s) { _ -> w.setDecorating(true) }
            assertFalse("no holder edit pill while decorating", on(s) { _ -> w.editPillsShown })
            on(s) { _ -> w.penOnTable(swirl) }
            assertEquals(1, on(s) { _ -> w.workshop.contents.label(face).strokes.size })
            assertTrue("bag ink keeps the tool's look", on(s) { _ -> w.workshop.contents.label(face).strokes[0].style != null })
            // A pencil laid loose on this face (the drags above may have clipped it onto the flap).
            val tapeTool = on(s) { _ -> val c = w.workshop.contents; val p = c.inkTools().first { it.stationery.tool == ToolType.PENCIL }.stationery.id
                w.workshop.move(p, Place(w.divider!!, 134.0, 30.0)); c.item(p)!! }
            on(s) { _ -> w.workshop.setLabel(tapeTool.stationery.id, LabelInk.BLANK) }
            val tx = tapeTool.place.xMm.toFloat(); val ty = tapeTool.place.yMm.toFloat() + ToolSize.of(tapeTool.stationery.tool).lengthMm * 0.6f
            on(s) { _ -> w.penOnTable((0..10).map { i -> floatArrayOf(tx - 2.5f + i * 0.5f, ty + (i % 3) * 0.6f) }) }
            assertTrue("the pen wrote on the name tape", on(s) { _ -> w.workshop.contents.label(tapeTool.stationery.id).hasInk })
            // Starts on the second starter pen (no name tape) and runs down-right, well clear of the swirl.
            val fingerTool = on(s) { _ -> w.workshop.contents.itemsOn(w.divider!!).filter { it.stationery.tool == ToolType.PEN }.minByOrNull { Math.abs(it.place.xMm - 46.0) + Math.abs(it.place.yMm - 30.0) }!! }
            val fx0 = fingerTool.place.xMm.toFloat()
            on(s) { _ -> w.penOnTable((0..12).map { i -> floatArrayOf(fx0 + i * 2f, 110f + i * 2.5f) }, finger = true) }
            assertEquals("a finger draws in Decorate mode", 2, on(s) { _ -> w.workshop.contents.label(face).strokes.size })
            assertEquals("and moves nothing", fingerTool.place.xMm, on(s) { _ -> w.workshop.contents.item(fingerTool.stationery.id)!!.place.xMm }, 0.001)
            Thread.sleep(300)
            shot("03w-ink-on-bag")
            on(s) { _ -> w.penOnTable(swirl, eraser = true) }
            assertEquals(1, on(s) { _ -> w.workshop.contents.label(face).strokes.size })
            on(s) { _ -> w.workshop.undo() }
            assertEquals(2, on(s) { _ -> w.workshop.contents.label(face).strokes.size })
            // BAG-20: two fingers zoom the worktable for small writing; the pen still writes, and Back zooms out first.
            on(s) { _ -> w.zoomTo(2.5f, 125f, 75f) }
            assertTrue("the worktable zoomed in", on(s) { _ -> w.zoom > 2f })
            on(s) { _ -> w.penOnTable((0..14).map { i -> floatArrayOf(110f + i * 0.8f, 60f + (i % 4) * 0.5f) }) }
            assertEquals("the pen writes while zoomed", 3, on(s) { _ -> w.workshop.contents.label(face).strokes.size })
            Thread.sleep(300)
            shot("03w2-decorate-zoomed")
            on(s) { _ -> w.back() }
            assertEquals("Back zooms out first", 1f, on(s) { _ -> w.zoom }, 0.001f)
            assertTrue("and still decorating", on(s) { _ -> w.decorating })
            on(s) { _ -> w.setDecorating(false) }
            assertTrue("holder edit pill back after decorating", on(s) { _ -> w.editPillsShown })
            // BAG-20: tools turn (a quarter turn from the menu, or two fingers), and a dragged tool lines
            // up gently with its neighbours. Tried on a spare divider so the starter layout is kept.
            val spare = on(s) { _ -> w.workshop.addDivider(0xFF6E8FA8.toInt(), "star").also { w.showDivider(it) } }
            val (penA, penB) = on(s) { _ -> w.workshop.contents.inkTools().filter { it.stationery.tool == ToolType.PEN && !w.workshop.contents.inQuickSlot(it.stationery.id) }.take(2).let { it[0] to it[1] } }
            on(s) { _ -> w.workshop.move(penA.stationery.id, Place(spare, 40.0, 30.0)); w.workshop.move(penB.stationery.id, Place(spare, 90.0, 38.0)) }
            on(s) { _ -> w.dragOnTable(floatArrayOf(90f, 88f), floatArrayOf(90f, 80.8f)) }
            assertEquals("the dragged pen lined up with its neighbour's top", 30.0, on(s) { _ -> w.workshop.contents.item(penB.stationery.id)!!.place.yMm }, 0.01)
            on(s) { _ -> w.turnTool(penB.stationery.id, 90f) }
            assertEquals(90f, on(s) { _ -> w.workshop.contents.item(penB.stationery.id)!!.place.rotDeg }, 0.01f)
            Thread.sleep(300)
            shot("03w3-turned-and-aligned")
            on(s) { _ -> w.workshop.move(penA.stationery.id, penA.place); w.workshop.move(penB.stationery.id, penB.place); w.workshop.trashDivider(spare); w.showDivider(w.workshop.contents.liveDividers[2].id) }
            // The buckle on the flap opens the satchel's look (it replaced the separate satchel button).
            on(s) { _ -> w.dragOnTable(floatArrayOf(13.5f, WorkshopView.HINGE + 2f), floatArrayOf(13.5f, WorkshopView.HINGE + 2f)) }
            assertTrue("the buckle opens the satchel picker", on(s) { _ -> w.satchelPicker?.isShowing == true })
            on(s) { _ -> w.satchelPicker!!.dismiss() }
            on(s) { a -> a.study!!.satchel.look = SatchelLook(SatchelLook.Material.FELT, SatchelLook.COLOURS[4]) }
            // Done goes back to the open bag, not the page (owner, 2026-12-20).
            on(s) { a -> a.study!!.bag.backToBag() }
            assertTrue("Done returns to the bag", on(s) { a -> a.study!!.bag.workshop == null && a.study!!.bag.openBagView != null })
            on(s) { a -> a.study!!.bag.closeBag() }
            Thread.sleep(400)
            shot("03l00-satchel-at-top")

            // WU-15: the satchel's quick slots and the open bag (picking only).
            on(s) { a -> a.study!!.bag.openBag() }
            // The cover flap swings up as the bag drops out of the satchel; caught part way.
            Thread.sleep(110)
            quickShot("03l0-bag-flap-opening")
            Thread.sleep(400)
            shot("03l-bag-open")
            // Settings and "Edit bag" are on the open bag itself (owner, 2026-12-19).
            assertTrue(on(s) { a -> visibleWith(a.window.decorView, "Edit bag") && visibleWith(a.window.decorView, "Settings") })
            on(s) { a -> a.study!!.bag.openBagSettings() }
            Thread.sleep(400)
            shot("03l2-bag-settings")
            // Owner, 2026-12-21: the cog sits in the bottom corner and its card opened off the page.
            assertTrue("settings card stays on screen", on(s) { a -> val v = a.study!!.bag.bagSettings!!.contentView; val at = IntArray(2).also { v.getLocationOnScreen(it) }
                at[1] >= 0 && at[1] + v.height <= a.window.decorView.height && at[0] >= 0 && at[0] + v.width <= a.window.decorView.width })
            on(s) { a -> a.study!!.bag.bagSettings!!.dismiss() }
            // BAG-13: the study bag is for picking only; nothing in it makes Bibles or stationery.
            assertTrue(on(s) { a -> listOf("New Bible", "New pen", "New pouch").none { d -> visibleWith(a.window.decorView, d) } })
            // BAG-08: tapping outside the bag closes it and changes nothing else.
            val inkBefore = on(s) { _ -> doc.inkIn(page.surface!!, MmRect(0.0, 0.0, 400.0, 2000.0)).size }
            val focusBefore = on(s) { a -> a.study!!.notes.state }
            on(s) { a -> val v = a.study!!.bag.openBagView!!; val t = SystemClock.uptimeMillis()
                for (act in listOf(MotionEvent.ACTION_DOWN, MotionEvent.ACTION_UP)) MotionEvent.obtain(t, t, act, v.width - 4f, 4f, 0).also { v.dispatchTouchEvent(it); it.recycle() } }
            assertTrue("tapping outside closes the bag", on(s) { a -> a.study!!.bag.openBagView == null })
            assertEquals(inkBefore, on(s) { _ -> doc.inkIn(page.surface!!, MmRect(0.0, 0.0, 400.0, 2000.0)).size })
            assertEquals(focusBefore, on(s) { a -> a.study!!.notes.state })
            on(s) { a -> a.study!!.bag.openBag() }
            on(s) { a -> val st = a.study!!; val hl = st.bag.openBagView!!.let { _ -> AppGraph.get(inst.targetContext).workshop(st.bible.bag).contents.quickSlots.first { it.stationery.tool == ToolType.HIGHLIGHTER } }; st.hand.pickFromBag(hl) }
            assertTrue("picking a tool closes the bag", on(s) { a -> a.study!!.bag.openBagView == null })
            // A tool in hand that is not in a quick slot hangs beside them, raised (owner, 2026-12-20),
            // and stands beside the open bag with its home spot faded.
            on(s) { a -> val st = a.study!!; st.hand.pickFromBag(st.bag.workshopContents().inkTools().first { !st.bag.workshopContents().inQuickSlot(it.stationery.id) && it.place.container == null }) }
            assertTrue("the satchel shows the tool in hand", on(s) { a -> a.study!!.satchel.active() != null })
            Thread.sleep(400)
            shot("03l3-active-beside-satchel")
            on(s) { a -> a.study!!.bag.openBag(animate = false) }
            Thread.sleep(300)
            shot("03l4-active-beside-bag")
            on(s) { a -> a.study!!.bag.closeBag() }
            Thread.sleep(400)
            // BAG-05: a pen roll left open in the study bag stays open; its pens can be picked.
            on(s) { a -> a.study!!.bag.openBag().let { v -> v.openContainer = roll; v.invalidate() } }
            shot("03o-bag-pen-roll-open")
            on(s) { a -> val st = a.study!!; st.hand.pickFromBag(st.bag.workshopContents().itemsIn(roll).last()) }
            assertTrue(on(s) { a -> a.study!!.bag.openBagView == null })
            // BAG-11: picking the eraser while it is in hand offers its sizes.
            on(s) { a -> a.study!!.hand.selectEraser() }
            on(s) { a -> val st = a.study!!; st.hand.pickFromBag(st.bag.workshopContents().eraser!!) }
            waitFor("eraser sizes") { on(s) { a -> a.study!!.hand.eraserPopup?.isShowing == true } }
            shot("03p-eraser-sizes")
            on(s) { a -> a.study!!.hand.eraserPopup?.dismiss() }
            on(s) { a -> a.study!!.hand.selectPen() }

            // The bag's one history (NAV-04) may hold places from other tests' books: start clean.
            on(s) { a -> a.study!!.journey.nav.removeIf { true } }
            on(s) { a -> a.study!!.jumpTo(1, 2) }
            tilesSettled(s)
            restingShot(s, "04-psalm-2")

            on(s) { _ -> page.zoomBy(2.5f, page.width / 2f, page.height / 3f) }
            tilesSettled(s)
            shot("05-psalm-zoomed")

            Log.i("GumPaperTest", "stats " + on(s) { _ -> page.stats.summary(page.tiles.busy, 0.0, 0, page.pxPerMm).replace('\n', ';') })
            on(s) { a -> a.study!!.jumpTo(2, 1) }
            tilesSettled(s)
            restingShot(s, "06-matthew")
        }
        // Reopening returns to the same place (WU-09 acceptance 3).
        Thread.sleep(2000)
        ActivityScenario.launch(MainActivity::class.java).use { s ->
            waitFor("study screen again") { on(s) { it.study != null } }
            assertEquals("reopens in Matthew", 2, on(s) { a -> a.study!!.reading.bookIndex })
            tilesSettled(s)
            restingShot(s, "07-reopened")

            // AC-32: the navigation history survives relaunch (Genesis, then Psalms).
            assertEquals(listOf(0, 1), on(s) { a -> a.study!!.journey.nav.all().map { l -> a.study!!.reading.scrollIndex(l.book) } })
            // AC-26 / NAV-11 step 1: Back closes an overlay first and nothing else.
            on(s) { a -> a.study!!.bag.openBag() }
            on(s) { a -> @Suppress("DEPRECATION") a.onBackPressed() }
            assertTrue(on(s) { a -> a.study!!.bag.openBagView == null && a.study!!.reading.bookIndex == 2 })
            // NAV-11 step 4: Back leaves the bag workshop (the bench first), landing on the open bag
            // like Done (owner, 2026-12-20); Back again closes the bag.
            on(s) { a -> a.study!!.bag.openWorkshop() }
            on(s) { a -> @Suppress("DEPRECATION") a.onBackPressed() }
            assertTrue(on(s) { a -> a.study!!.bag.workshop == null && a.study!!.bag.openBagView != null && a.study!!.reading.bookIndex == 2 })
            on(s) { a -> @Suppress("DEPRECATION") a.onBackPressed() }
            assertTrue(on(s) { a -> a.study!!.bag.openBagView == null && a.study!!.reading.bookIndex == 2 })
            // AC-30: Back retraces the history, then does nothing and never exits (NAV-03).
            on(s) { a -> @Suppress("DEPRECATION") a.onBackPressed() }
            assertEquals(1, on(s) { a -> a.study!!.reading.bookIndex })
            on(s) { a -> @Suppress("DEPRECATION") a.onBackPressed() }
            assertEquals(0, on(s) { a -> a.study!!.reading.bookIndex })
            repeat(3) { on(s) { a -> @Suppress("DEPRECATION") a.onBackPressed() } }
            assertEquals(0, on(s) { a -> a.study!!.reading.bookIndex })
            assertTrue("Back never exits", on(s) { a -> !a.isFinishing })
            tilesSettled(s)
            shot("08-back-at-root")

            // WU-17: a new Bible from the bag workshop starts as a draft like this one (CREATE-06);
            // its live preview follows each option (CREATE-04); Bind freezes it (CREATE-05).
            on(s) { a -> a.study!!.bag.openWorkshop() }
            on(s) { a -> a.study!!.onNewBible!!.invoke() }
            waitFor("binding workshop") { on(s) { a -> a.binding?.preview?.pages?.isNotEmpty() == true } }
            shot("09-binding-workshop")
            on(s) { a -> a.binding!!.change { it.copy(paperArgb = 0xFFEFE6D2.toInt(), coverArgb = 0xFF2D4A3E.toInt(), redLetters = true, bodyFamily = "atkinson-hyperlegible", bodySizeMm = 4.2f, chapterPages = true, marginRuling = "dots", paperTexture = "laid") } }
            Thread.sleep(1500)
            shot("09b-binding-changed")
            on(s) { a -> a.binding!!.openHelp("Cross-reference letters") }
            Thread.sleep(800)
            shot("09c-binding-help")
            on(s) { a -> a.binding!!.showActualSize(true) }
            Thread.sleep(500)
            shot("09d-binding-actual-size")
            // Owner (2026-12-19): the light or dark look, markers that show what they stand for,
            // the magic margin with sample notes, and trying it full screen.
            on(s) { a -> a.binding!!.showActualSize(false); a.binding!!.change { it.copy(footnoteMarkers = true, xrefLetters = true, chapterPages = false) } }
            Thread.sleep(1500)
            shot("09e-binding-margin-notes")
            assertTrue("a marker can be pressed", on(s) { a -> a.binding!!.preview.pressFirstMarker() })
            Thread.sleep(300)
            shot("09f-binding-marker-slip")
            on(s) { a -> a.binding!!.chooseLook(true) }
            assertTrue(on(s) { a -> a.binding!!.binding.night })
            Thread.sleep(1500)
            shot("09g-binding-dark-look")
            on(s) { a -> a.binding!!.showTryOut(true) }
            waitFor("the sample in the reader") { on(s) { a -> a.trying?.study?.page?.let { it.pxPerMm > 0f && it.tiles.busy == 0 } == true } }
            Thread.sleep(500)
            shot("09h-binding-try-full-screen")
            on(s) { a -> a.trying!!.study!!.marginPanel.setSplit(0.4, collapsed = false) }
            Thread.sleep(500)
            shot("09i-binding-try-narrow-margin")
            assertTrue("Back closes the try-out first", on(s) { a -> a.binding!!.back() && a.binding != null })
            on(s) { a -> a.binding!!.chooseLook(false); a.binding!!.change { it.copy(paperArgb = 0xFFEFE6D2.toInt(), footnoteMarkers = true, xrefLetters = true, chapterPages = true) } }
            val newBible = on(s) { a -> a.binding!!.draft.id }
            on(s) { a -> a.binding!!.bind() }
            waitFor("second Bible bound", 120_000) { on(s) { a -> a.study != null && a.study!!.bible.id == newBible } }
            // CREATE-11: it ends closed, with a pen in hand that shows up on its cover; one tap leaves it as it is.
            waitFor("its cover") { on(s) { a -> a.study!!.bag.workshop?.decorBoard?.let { it.width > 0 } == true } }
            assertTrue("a pen that can be read there", on(s) { a -> CoverPen.shows(graph.reader.style(a.study!!.bag.workshop!!.decorBoard!!.writing!!.stationery.style!!)!!, 0xFF2D4A3E.toInt()) })
            shot("09j-bound-cover")
            on(s) { a -> val v = ArrayList<View>(); a.study!!.bag.workshop!!.findViewsWithText(v, "Not now", View.FIND_VIEWS_WITH_TEXT); v.single().performClick() }
            assertTrue("open to read", on(s) { a -> a.study!!.bag.workshop == null && a.study!!.bible.id == newBible })
            tilesSettled(s)
            // Owner (2026-12-19): holding a finger on a marker in the Bible shows what it stands for.
            assertTrue("a held marker opens its slip", on(s) { a ->
                val p = a.study!!.page; val l = p.layout!!
                val m = l.runs.first { Markers.isMarker(l, it) }
                val li = l.lines.first { l.runs.indexOf(m) in it.firstRun until it.firstRun + it.runCount }
                a.study!!.xrefs.showMarker(((m.x + m.width / 2 - p.ox) * p.pxPerMm).toFloat(), ((li.top + 0.5 - p.oy) * p.pxPerMm).toFloat())
            })
            Thread.sleep(500)
            shot("10-bible-marker-slip")
            on(s) { a -> a.study!!.xrefs.dismissMarker() }
            // CREATE-10, XREF-05: a cross-reference letter lists its references as printed, and a tap
            // on one opens it, one Back away from the letter.
            fun holdLetter() = on(s) { a ->
                val p = a.study!!.page; val l = p.layout!!
                val i = l.runs.indices.first { Markers.isMarker(l, l.runs[it]) && l.runs[it].text == "b" }
                val m = l.runs[i]; val li = l.lines.first { i in it.firstRun until it.firstRun + it.runCount }
                a.study!!.xrefs.holdAt(((m.x + m.width / 2 - p.ox) * p.pxPerMm).toFloat(), ((li.top + 0.5 - p.oy) * p.pxPerMm).toFloat())
            }
            fun tapSlip(r: RectF) = on(s) { a ->
                val t = SystemClock.uptimeMillis(); val slip = a.study!!.xrefs.slip!!
                for (action in listOf(MotionEvent.ACTION_DOWN, MotionEvent.ACTION_UP)) MotionEvent.obtain(t, t, action, r.centerX(), r.centerY(), 0).let { slip.dispatchTouchEvent(it); it.recycle() }
            }
            assertTrue("a held letter opens its slip", holdLetter())
            waitFor("the letter's references") { on(s) { a -> a.study!!.xrefs.slip?.shownRows?.size == 3 } }
            assertEquals(listOf("Genesis 2:8", "Psalm 1:3", "Revelation 22:2"), on(s) { a -> a.study!!.xrefs.slip!!.shownRows.map { it.label } })
            assertEquals("the sample has no Revelation", listOf(false, false, true), on(s) { a -> a.study!!.xrefs.slip!!.shownRows.map { it.missing } })
            Thread.sleep(500)
            shot("10-bible-letter-slip")
            val pressedAt = on(s) { a -> a.study!!.topRow.referenceText to a.study!!.page.oy }
            tapSlip(on(s) { a -> a.study!!.xrefs.slip!!.rowBounds(1) })
            assertEquals("Psalms 1", on(s) { a -> a.study!!.topRow.referenceText })
            assertTrue("the slip closes", on(s) { a -> a.study!!.xrefs.slip == null })
            shot("10-bible-letter-opened")
            assertEquals(BackPriority.Action.RETURN_FROM_LINK, on(s) { a -> a.study!!.back() })
            assertEquals(pressedAt.first, on(s) { a -> a.study!!.topRow.referenceText })
            assertEquals("back at the letter", pressedAt.second, on(s) { a -> a.study!!.page.oy }, 0.01)
            // Its clip button holds that passage; Back puts it away again.
            assertTrue(holdLetter())
            waitFor("the slip again") { on(s) { a -> a.study!!.xrefs.slip?.shownRows?.size == 3 } }
            tapSlip(on(s) { a -> a.study!!.xrefs.slip!!.clipBounds(0) })
            waitFor("held") { on(s) { a -> a.study!!.inHand.pendingReference == "Genesis 2:8" } }
            waitFor("slip gone") { on(s) { a -> a.study!!.xrefs.slip == null } }
            on(s) { a -> a.study!!.back() }
            assertTrue("put away", on(s) { a -> a.study!!.inHand.pendingReference == null })
            shot("10-second-bible")
            // BIBLE-03: bound by chapter, the reference names the chapter page.
            assertTrue(on(s) { a -> a.study!!.topRow.referenceText.matches(Regex(".+ \\d+")) })
            // The pills beside it turn chapter pages, on into the next book.
            on(s) { a ->
                val st = a.study!!; val hops = st.journey.nav.size; val start = st.reading.bookIndex
                st.reading.openBook(st.reading.scrollIndex("${st.bible.id}:GEN/4"), 0.0)
                st.topRow.next.performClick(); assertEquals("Psalms 1", st.topRow.referenceText)
                st.topRow.prev.performClick(); assertEquals("Genesis 4", st.topRow.referenceText)
                st.reading.openBook(start, 0.0)
                while (st.journey.nav.size > hops) st.journey.nav.pop()
            }
            // BAG-02: both Bibles stand on the bag's book divider; picking the first goes back to it.
            assertEquals(2, on(s) { a -> a.study!!.covers.bibles().size })
            on(s) { a -> val st = a.study!!; st.bag.openBag(); val v = st.bag.openBagView!!; v.divider = st.bag.workshopContents().liveDividers.first().id; v.invalidate() }
            shot("10b-bag-books")
            on(s) { a -> val st = a.study!!; st.onOpenBible!!.invoke(st.covers.bibles().first { !it.open }.book) }
            assertTrue(on(s) { a -> a.study!!.bible.id != newBible })
            // XREF-06: with two Bibles a held passage names its source, and another can be chosen.
            on(s) { a -> a.study!!.inHand.holdPassage("GEN", 1, 1, 1, 3) }
            waitFor("held passage") { on(s) { a -> a.study!!.inHand.pendingReference != null } }
            assertTrue(on(s) { a -> a.study!!.inHand.pendingSourceLabel }!!.startsWith("From "))
            assertTrue(on(s) { a -> a.study!!.inHand.pendingSource != newBible })
            on(s) { a -> a.study!!.inHand.pendingView!!.pressSource() }
            waitFor("source menu") { on(s) { a -> a.study!!.inHand.pendingSourceMenu?.isShowing == true } }
            Thread.sleep(400)
            shot("10c-clip-source-menu")
            on(s) { a -> a.study!!.inHand.pendingSourceMenu!!.dismiss(); a.study!!.inHand.choosePendingSource(newBible) }
            assertEquals(newBible, on(s) { a -> a.study!!.inHand.pendingSource })
            Thread.sleep(400)
            shot("10d-clip-from-second-bible")
            on(s) { a -> a.study!!.back() }
            assertTrue("Back lets go of the held passage", on(s) { a -> a.study!!.inHand.pendingReference == null })

            // WU-18: Bibles on the workshop's book divider. Deleting the default asks for the next
            // default and warns about disposal (BIBLE-09, BIBLE-10); the open Bible moves on (NAV-10).
            on(s) { a -> val st = a.study!!; st.bag.closeBag(); val w = st.bag.openWorkshop(); w.showDivider(st.bag.workshopContents().liveDividers.first().id) }
            // BAG-17: a name written on one cover tells the two Bibles apart on the shelf.
            val esv = listOf(floatArrayOf(6f, 5f, 6f, 15f), floatArrayOf(6f, 5f, 12f, 5f), floatArrayOf(6f, 10f, 11f, 10f), floatArrayOf(6f, 15f, 12f, 15f),
                floatArrayOf(22f, 6f, 18f, 5f, 16f, 7f, 18f, 9.5f, 22f, 11f, 23f, 13.5f, 20f, 15.5f, 16f, 14.5f), floatArrayOf(26f, 5f, 30f, 15f, 34f, 5f))
            on(s) { a -> val st = a.study!!; val w = st.bag.workshop!!; val book = st.covers.bibles().first().book.id
                val pad = w.openLabelPad(book, BookArt.PLATE); esv.forEach { pad.write(*it) } }
            Thread.sleep(400)
            shot("11a-cover-name-pad")
            on(s) { a -> a.study!!.bag.workshop!!.labelPad!!.done() }
            assertTrue(on(s) { a -> !a.study!!.covers.bibles().first().label.isEmpty })
            assertTrue(on(s) { a -> a.study!!.covers.bibles().last().label.isEmpty })
            Thread.sleep(300)
            shot("11-workshop-bibles")
            // CREATE-07: a bound Bible's cover can still change.
            val coverBefore = on(s) { a -> a.study!!.covers.bibles().first().coverArgb }
            on(s) { a -> a.study!!.bag.workshop!!.nextCover(a.study!!.covers.bibles().first()) }
            assertTrue(on(s) { a -> a.study!!.covers.bibles().first().coverArgb } != coverBefore)
            val first = on(s) { a -> a.study!!.bible }
            assertEquals(first.id, on(s) { a -> a.study!!.desk.defaultId() })
            val ask = on(s) { a -> a.study!!.bag.workshop!!.confirmTrashBible(first)!! }
            Thread.sleep(600)
            shot("11b-delete-default")
            on(s) { _ -> ask.dismiss() }
            on(s) { a -> a.study!!.desk.trash(first, newBible) }
            waitFor("lands on the remaining Bible") { on(s) { a -> a.study?.bible?.id == newBible } }
            assertEquals(newBible, on(s) { a -> a.study!!.desk.defaultId() })
            assertEquals(1, on(s) { a -> a.study!!.covers.bibles().size })
            // BIBLE-08: the last Bible can't be deleted, and says why.
            val last = on(s) { a -> a.study!!.bible }
            assertTrue(on(s) { a -> !a.study!!.desk.canTrash(last) })
            on(s) { a -> a.study!!.bag.openWorkshop().openWastebasket() }
            assertEquals(1, on(s) { a -> a.study!!.bag.workshop!!.wastebasket!!.bibles.size })
            shot("11c-wastebasket-bible")
            on(s) { a -> a.study!!.bag.workshop!!.closeWastebasket() }
            val only = on(s) { a -> a.study!!.bag.workshop!!.confirmTrashBible(last)!! }
            Thread.sleep(600)
            shot("11d-only-bible")
            on(s) { _ -> only.dismiss() }
            // Restoring brings it back as a Bible, but not as the default (BIBLE-10).
            on(s) { a -> a.study!!.desk.restore(first.id) }
            assertEquals(2, on(s) { a -> a.study!!.covers.bibles().size })
            assertEquals(newBible, on(s) { a -> a.study!!.desk.defaultId() })

            // UX-10, UX-11: the chrome follows the system's dark setting; the paper never changes.
            on(s) { a -> a.study!!.bag.closeWorkshop() }
            tilesSettled(s)
            val before = paperPatch(s)
            shell("cmd uimode night yes")
            try {
                waitFor("dark chrome") { on(s) { a -> Ui.palette.dark && a.study != null } }
                tilesSettled(s)
                restingShot(s, "12-dark-chrome")
                val after = paperPatch(s)
                for (i in 0..2) assertTrue("paper colour kept: ${before.toList()} vs ${after.toList()}", kotlin.math.abs(before[i] - after[i]) <= 6)

                // Owner (2026-12-18): dark-mode people bind night paper (dark blue) and write in
                // light inks. Choosing dark paper swaps the print to light colours.
                on(s) { a -> a.study!!.bag.openWorkshop() }
                on(s) { a -> a.study!!.onNewBible!!.invoke() }
                waitFor("night binding") { on(s) { a -> a.binding?.preview?.pages?.isNotEmpty() == true } }
                on(s) { a -> a.binding!!.change { b -> a.binding!!.nightOrDay(b.copy(paperArgb = 0xFF232838.toInt(), coverArgb = 0xFF2D3E5A.toInt(), marginRuling = "dots")) } }
                assertTrue(on(s) { a -> !BindingWorkshop.isDark(a.binding!!.binding.bodyArgb) })
                Thread.sleep(1500)
                shot("12b-dark-binding")
                val night = on(s) { a -> a.binding!!.draft.id }
                on(s) { a -> a.binding!!.bind() }
                waitFor("night Bible bound", 120_000) { on(s) { a -> a.study != null && a.study!!.bible.id == night } }
                // Back leaves the cover too, straight to the open Bible (CREATE-11).
                waitFor("its cover") { on(s) { a -> a.study!!.bag.workshop?.decorBoard != null } }
                shot("12b2-dark-bound-cover")
                on(s) { a -> a.study!!.back() }
                assertTrue("Back leaves the cover", on(s) { a -> a.study!!.bag.workshop == null })
                // Light inks: a white gel pen and an ice-blue pencil, in the Soft and Academia bodies.
                on(s) { a ->
                    val w = a.study!!.bag.openWorkshop().workshop
                    val pen = w.contents.inkTools().first { it.stationery.tool == ToolType.PEN }
                    val pencil = w.contents.inkTools().first { it.stationery.tool == ToolType.PENCIL }
                    w.setStyle(pen.stationery.id, graph.reader.style(pen.stationery.style!!)!!.copy(argb = 0xFFF7F4EC.toInt(), sizeMm = 0.6f))
                    w.setStyle(pencil.stationery.id, graph.reader.style(pencil.stationery.style!!)!!.copy(argb = 0xFFCFE3F5.toInt()))
                    a.study!!.bag.closeWorkshop()
                }
                tilesSettled(s)
                val np = on(s) { a -> a.study!!.page }
                for ((tool, frac) in listOf(0 to 0.2, 1 to 0.27, 2 to 0.34, 3 to 0.41)) {
                    on(s) { a -> a.study!!.hand.selectInk(tool) }
                    val y = on(s) { _ -> np.oy + np.height / np.pxPerMm * frac }
                    val line = on(s) { _ -> (0 until 50).map { i -> floatArrayOf(((30.0 + i * 2.4 - np.ox) * np.pxPerMm).toFloat(), ((y + Math.sin(i / 5.0) * 0.8 - np.oy) * np.pxPerMm).toFloat()) } }
                    stylus(s, line)
                }
                on(s) { a -> a.study!!.hand.selectPen() }
                waitFor("night strokes saved") { on(s) { _ -> graph.reader.inkIn(np.surface!!, MmRect(0.0, 0.0, 400.0, 400.0)).size >= 4 } }
                tilesSettled(s)
                restingShot(s, "12c-dark-paper-light-ink", withTop = true)
                on(s) { a -> a.study!!.bag.openBag() }
                Thread.sleep(600)
                shot("12d-dark-bag")
                on(s) { a -> a.study!!.bag.closeBag(); val w = a.study!!.bag.openWorkshop(); w.openBench(w.workshop.contents.inkTools().first { it.stationery.tool == ToolType.PEN }.stationery.id) }
                Thread.sleep(600)
                shot("12e-dark-bench-bodies")
                on(s) { a -> a.study!!.bag.workshop!!.closeBench() }
                Thread.sleep(300)
                shot("12f-dark-workshop")
                on(s) { a -> a.study!!.bag.workshop!!.openMakeCard() }
                Thread.sleep(400)
                shot("12g-dark-make-card")
                on(s) { a -> a.study!!.bag.workshop!!.makeCard!!.dismiss(); a.study!!.bag.closeWorkshop() }
            } finally { shell("cmd uimode night no") }

            // ACC-01: chrome text follows the system font size; the page's scale does not.
            waitFor("light chrome") { on(s) { a -> !Ui.palette.dark && a.study != null } }
            tilesSettled(s)
            val textBefore = on(s) { a -> chromeTextPx(a.window.decorView, a.study!!.topRow.referenceText) }
            val scaleBefore = on(s) { a -> a.study!!.page.pxPerMm }
            shell("settings put system font_scale 1.3")
            try {
                waitFor("larger chrome text") { on(s) { a -> a.study != null && chromeTextPx(a.window.decorView, a.study!!.topRow.referenceText) > textBefore * 1.2f } }
                tilesSettled(s)
                restingShot(s, "13-large-text")
                assertEquals(scaleBefore.toDouble(), on(s) { a -> a.study!!.page.pxPerMm }.toDouble(), 0.01)
                assertEquals(emptyList<String>(), on(s) { a -> smallTargets(a.window.decorView) })
            } finally { shell("settings put system font_scale 1.0") }

            // CTRL-01, CTRL-02: left-handed use mirrors the margin, labels, satchel and cluster; content never mirrors.
            waitFor("normal text again") { on(s) { a -> a.study != null } }
            on(s) { a -> Ui.setLeftHanded(a, true); a.recreate() }
            try {
                waitFor("left-handed study") { on(s) { a -> a.study?.table?.leftHanded == true && a.study!!.width > 0 } }
                on(s) { a -> a.study!!.marginPanel.open() }
                tilesSettled(s); Thread.sleep(600)
                restingShot(s, "14-left-handed", withTop = true)
                // CTRL-02: the page pans far enough to bring its right side clear of the satchel.
                val clear = on(s) { a -> val p = a.study!!.page; p.stopFling(); p.traceOx = true; p.panBy(-100000f, 0f); val l = p.layout!!
                    val ok = (l.widthMm - p.ox) * p.pxPerMm <= p.width - p.chromeRightPx + 1
                    Log.i("GumPaperTest", "left-handed pan: left=${p.left} w=${p.width} chrome=${p.chromeRightPx} k=${p.pxPerMm} ox=${p.ox} layoutW=${l.widthMm}")
                    if (ok) "" else "w=${p.width} chrome=${p.chromeRightPx} k=${p.pxPerMm} ox=${p.ox} layoutW=${l.widthMm}" }
                assertEquals("text can come clear of the chrome", "", clear)
                tilesSettled(s); Thread.sleep(300)
                on(s) { a -> val p = a.study!!.page; Log.i("GumPaperTest", "left-handed before shot: ox=${p.ox} surface=${p.surface}") }
                shot("14b-left-handed-panned")
                on(s) { a ->
                    val st = a.study!!
                    assertTrue("margin left of the Bible", st.margin.right <= st.page.left)
                }
            } finally {
                on(s) { a -> Ui.setLeftHanded(a, false); a.recreate() }
                waitFor("right-handed again") { on(s) { a -> a.study?.table?.leftHanded == false } }
            }
        }
        assertEquals("no text under the satchel or buttons at rest", emptyList<String>(), covered)
    }

    /** Text size in pixels of the chrome label showing [text] (the reference pill), or 0. */
    private fun chromeTextPx(root: View, text: String): Float {
        if (root is TextView && root.text.toString() == text && root.isShown) return root.textSize
        if (root is ViewGroup) for (i in 0 until root.childCount) chromeTextPx(root.getChildAt(i), text).let { if (it > 0f) return it }
        return 0f
    }

    private fun shell(cmd: String) {
        ParcelFileDescriptor.AutoCloseInputStream(inst.uiAutomation.executeShellCommand(cmd)).use { it.readBytes() }
    }

    /** The mean colour of a small patch of blank Bible paper, in the strip left of the text half way down, clear of the controls along the top. */
    private fun paperPatch(s: ActivityScenario<MainActivity>): IntArray {
        val (cx, cy) = on(s) { a -> val p = a.study!!.page; val loc = IntArray(2).also(p::getLocationOnScreen)
            (loc[0] + Ui.dp(a, 6f).toInt()) to (loc[1] + (p.height * 0.5).toInt()) }
        try { shell("settings put global hide_error_dialogs 1"); shell("am broadcast -a android.intent.action.CLOSE_SYSTEM_DIALOGS") } catch (_: Throwable) {}
        inst.waitForIdleSync(); Thread.sleep(500)
        val bmp = inst.uiAutomation.takeScreenshot()!!
        val sum = IntArray(3)
        for (dx in -2..2) for (dy in -2..2) { val c = bmp.getPixel(cx + dx, cy + dy); sum[0] += (c shr 16) and 255; sum[1] += (c shr 8) and 255; sum[2] += c and 255 }
        return IntArray(3) { sum[it] / 25 }
    }

    /** A stylus stroke sent straight to [view] in its own coordinates. */
    private fun touch(s: ActivityScenario<MainActivity>, view: () -> View, pts: List<FloatArray>) {
        val props = arrayOf(MotionEvent.PointerProperties().apply { id = 0; toolType = MotionEvent.TOOL_TYPE_STYLUS })
        val t0 = SystemClock.uptimeMillis()
        fun ev(action: Int, i: Int) = MotionEvent.obtain(t0, t0 + i * 8L, action, 1, props,
            arrayOf(MotionEvent.PointerCoords().apply { x = pts[i][0]; y = pts[i][1]; pressure = 0.6f; size = 0.01f }), 0, 0, 1f, 1f, 0, 0, InputDevice.SOURCE_STYLUS, 0)
        on(s) { _ ->
            val v = view()
            v.dispatchTouchEvent(ev(MotionEvent.ACTION_DOWN, 0))
            for (i in 1 until pts.size - 1) v.dispatchTouchEvent(ev(MotionEvent.ACTION_MOVE, i))
            v.dispatchTouchEvent(ev(MotionEvent.ACTION_UP, pts.size - 1))
        }
    }

    /** Injects a stylus stroke; with [lift] false returns the pen-up to send later. */
    private fun stylus(s: ActivityScenario<MainActivity>, screen: List<FloatArray>, lift: Boolean = true): () -> Unit {
        val props = arrayOf(MotionEvent.PointerProperties().apply { id = 0; toolType = MotionEvent.TOOL_TYPE_STYLUS })
        val t0 = SystemClock.uptimeMillis()
        fun ev(action: Int, i: Int): MotionEvent {
            val c = MotionEvent.PointerCoords().apply { x = screen[i][0]; y = screen[i][1]; pressure = 0.6f; size = 0.01f }
            return MotionEvent.obtain(t0, t0 + i * 8L, action, 1, props, arrayOf(c), 0, 0, 1f, 1f, 0, 0, InputDevice.SOURCE_STYLUS, 0)
        }
        var target: View? = null
        on(s) { a ->
            target = a.study!!.ipv
            target!!.dispatchTouchEvent(ev(MotionEvent.ACTION_DOWN, 0))
            for (i in 1 until screen.size - 1) target!!.dispatchTouchEvent(ev(MotionEvent.ACTION_MOVE, i))
            if (lift) target!!.dispatchTouchEvent(ev(MotionEvent.ACTION_UP, screen.size - 1))
        }
        return { target!!.dispatchTouchEvent(ev(MotionEvent.ACTION_UP, screen.size - 1)) }
    }
}
