package app.gumpaper.app

// Spec: CTRL-01, ANNO-08, MARGIN-10, MARGIN-13, MARGIN-14, OBJECT-09, OBJECT-16, AC-65, AC-66, AC-67

import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.net.Uri
import android.os.SystemClock
import android.view.InputDevice
import android.view.MotionEvent
import android.view.View
import android.view.ViewGroup
import androidx.test.core.app.ActivityScenario
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import app.gumpaper.app.bible.Divider
import app.gumpaper.app.create.BibleSetup
import app.gumpaper.app.graph.AppGraph
import app.gumpaper.app.study.StudyScreen
import app.gumpaper.app.ui.Shade
import app.gumpaper.app.ui.Ui
import app.gumpaper.core.Id
import app.gumpaper.core.MmRect
import app.gumpaper.core.edit.Edit
import app.gumpaper.core.edit.Op
import app.gumpaper.core.model.InkPortion
import app.gumpaper.core.model.PlacedObject
import app.gumpaper.core.notes.NoteFocus
import app.gumpaper.text.layout.BibleBinding
import java.io.File
import java.io.FileOutputStream
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith

/** Notes in the magic margin: an emptied one goes, pictures find their way in, and the divider leaves the controls alone. */
@RunWith(AndroidJUnit4::class)
class MarginNotesTest {
    private val inst = InstrumentationRegistry.getInstrumentation()
    private val everywhere = MmRect(-1e5, -1e5, 1e5, 1e5)
    private lateinit var s: ActivityScenario<MainActivity>

    private fun <T> st(f: StudyScreen.() -> T): T { var r: T? = null; s.onActivity { r = it.study!!.f() }; @Suppress("UNCHECKED_CAST") return r as T }
    private fun waitFor(what: String, f: () -> Boolean) { val end = SystemClock.uptimeMillis() + 30_000; while (!f()) { check(SystemClock.uptimeMillis() < end) { "timed out waiting for $what" }; Thread.sleep(50) } }

    private fun launch(f: () -> Unit) {
        val graph = AppGraph.get(inst.targetContext)
        if (BibleSetup.firstBible(graph) == null) graph.onSaveThread { BibleSetup.importAndBind(graph, SamplePackage.files) { _, _ -> } }
        graph.onSaveThread { s -> s.db.exec("DELETE FROM meta WHERE key LIKE 'study.notebook.%'") }
        ActivityScenario.launch(MainActivity::class.java).use { a ->
            s = a
            waitFor("study screen") { var up = false; a.onActivity { up = it.study != null && it.study!!.width > 0 }; up }
            st { jumpTo(0, 1); marginPanel.setSplit(0.55, collapsed = false); hand.selectPen() }
            waitFor("page drawn") { st { page.tiles.busy == 0 && page.pxPerMm > 0f && margin.pxPerMm > 0f } }
            val before = st { table.history.depth }
            try { f() } finally { st { while (table.history.depth > before && undo()) Unit; marginNotes.refreshMargin() }; Thread.sleep(300) }
        }
        graph.onSaveThread { s -> graph.saves.flush(); s.db.exec("DELETE FROM meta WHERE key LIKE 'study.position.%' OR key LIKE 'study.split.%'") }
    }

    private fun find(v: View, named: String): View? =
        if (v.contentDescription == named) v else (v as? ViewGroup)?.let { g -> (0 until g.childCount).firstNotNullOfOrNull { find(g.getChildAt(it), named) } }

    private fun shot(name: String) {
        inst.waitForIdleSync(); Thread.sleep(700)
        val bmp: Bitmap = inst.uiAutomation.takeScreenshot() ?: return
        val dir = File(inst.targetContext.getExternalFilesDir(null), "screenshots").apply { mkdirs() }
        FileOutputStream(File(dir, "$name.png")).use { bmp.compress(Bitmap.CompressFormat.PNG, 90, it) }
    }

    private fun touch(pts: List<FloatArray>, stylus: Boolean, stepMs: Long) {
        val t0 = SystemClock.uptimeMillis()
        pts.forEachIndexed { i, p ->
            val action = when (i) { 0 -> MotionEvent.ACTION_DOWN; pts.lastIndex -> MotionEvent.ACTION_UP; else -> MotionEvent.ACTION_MOVE }
            val props = arrayOf(MotionEvent.PointerProperties().apply { id = 0; toolType = if (stylus) MotionEvent.TOOL_TYPE_STYLUS else MotionEvent.TOOL_TYPE_FINGER })
            val at = arrayOf(MotionEvent.PointerCoords().apply { x = p[0]; y = p[1]; pressure = 0.5f; size = 0.01f; touchMajor = 12f; touchMinor = 12f })
            st { MotionEvent.obtain(t0, t0 + i * 8L, action, 1, props, at, 0, 0, 1f, 1f, 0, 0, if (stylus) InputDevice.SOURCE_STYLUS else InputDevice.SOURCE_TOUCHSCREEN, 0).let { ipv.dispatchTouchEvent(it); it.recycle() } }
            if (stepMs > 0) Thread.sleep(stepMs)
        }
    }
    private fun line(x: Float, y: Float, len: Float = 150f) = touch((0..30).map { floatArrayOf(x + len * it / 30, y) }, stylus = true, stepMs = 0)
    /** Drags a finger, well after the pen (CTRL-04). */
    private fun drag(from: FloatArray, to: FloatArray) { Thread.sleep(1200); touch((0..24).map { k -> floatArrayOf(from[0] + (to[0] - from[0]) * k / 24, from[1] + (to[1] - from[1]) * k / 24) }, stylus = false, stepMs = 12) }

    private fun newNote(yShare: Float): Id {
        val had = st { notes.newNotePressed(); margin.sections.map { it.note.id } }
        line(st { page.left + page.width * 0.4f }, st { page.height * yShare })
        waitFor("a new note") { st { notes.focused.let { f -> f != null && f !in had && margin.sections.any { it.note.id == f } } } }
        Thread.sleep(700)
        return st { notes.focused!! }
    }
    private fun live(note: Id) = st { doc.annotations(page.surface!!).any { it.id == note && it.trashedAt == null } }

    /** Rubs out every stroke of [note] on the Bible, and in its section too when [writing]. */
    private fun rubOut(note: Id, writing: Boolean) = st {
        val n = doc.annotations(page.surface!!).first { it.id == note }; val marks = doc.marksOf(note).toSet()
        val gone: List<InkPortion> = doc.inkIn(page.surface!!, everywhere).map { it.portion }.filter { it.mark in marks } +
            if (writing) doc.inkIn(n.section, everywhere).map { it.portion } else emptyList()
        assertTrue(gone.isNotEmpty()); doc.perform(Edit(Id.new(), bible.id, listOf(Op.ReplacePortions(gone, emptyList()))))
    }

    // Spec: MARGIN-13, PERF-05
    @Test fun theBibleDoesNotWaitForAnotherBooksNotes() = launch {
        val first = newNote(0.3f); newNote(0.6f)
        val fits = { st { !margin.awaited && margin.sections.any { it.note.id == first } && page.labels.any { it.note == first } } }
        waitFor("its label", fits)
        // Another book: these notes go at once, and what is read for it is read elsewhere.
        st { jumpTo(1, 2); assertTrue("read while the Bible waits", margin.awaited); assertTrue(margin.sections.isEmpty() && page.labels.isEmpty()) }
        waitFor("the other book's margin") { st { !margin.awaited } }
        assertTrue(st { margin.sections.none { it.note.id == first } })
        // Back, and away again before it has come: neither book's place is lost, and the last one wins.
        st { jumpTo(0, 1); jumpTo(1, 1); jumpTo(0, 1) }
        waitFor("the notes back", fits)
    }

    @Test fun anEmptiedNoteGoesOnceItIsLeft() = launch {
        val note = newNote(0.4f)
        st { val sec = margin.sections.first { it.note.id == note }; floatArrayOf(margin.left + 60f, margin.screenY(sec.originY + 6.0)) }.let { line(it[0], it[1]) }
        waitFor("writing") { st { margin.sections.first { it.note.id == note }.ink.isNotEmpty() } }
        // Its marks gone, its writing keeps it, in hand or not (ANNO-08).
        rubOut(note, writing = false); st { notes.clear(NoteFocus.Reason.BACK) }; Thread.sleep(800); assertTrue(live(note))
        st { undo() }; st { notes.focus(note) }
        // All of it gone: it stays while it is the one being written in, and then goes.
        rubOut(note, writing = true); Thread.sleep(800); assertTrue("still in hand", live(note))
        st { notes.clear(NoteFocus.Reason.BACK) }
        waitFor("the empty note to go") { !live(note) && st { margin.sections.none { it.note.id == note } && page.labels.none { it.note == note } } }
        assertTrue("nothing to put back from the wastebasket", st { desk.trashedNotes().none { it.id == note } })
        // Undo brings it back, still empty, and it is left there for the next step to fill.
        st { undo() }; waitFor("the note back") { live(note) }; Thread.sleep(800); assertTrue(live(note)); assertTrue(st { table.history.canRedo })
        st { undo() }; waitFor("its ink back") { st { margin.sections.first { it.note.id == note }.ink.isNotEmpty() } }
        assertEquals(1, st { doc.noteBounds(page.surface!!)[note]!!.size })
        st { redo(); redo() }; waitFor("gone again") { !live(note) }
        // One that is not in hand goes as soon as its last mark does.
        val other = newNote(0.6f); st { notes.clear(NoteFocus.Reason.BACK) }; rubOut(other, writing = true)
        waitFor("the other to go") { !live(other) }
    }

    @Test fun aPictureGoesIntoTheNoteInHandAndOverTheDivider() = launch {
        val file = File(inst.targetContext.cacheDir, "margin-picture.png")
        Bitmap.createBitmap(900, 600, Bitmap.Config.ARGB_8888).let { b -> b.eraseColor(Color.rgb(90, 140, 180)); FileOutputStream(file).use { b.compress(Bitmap.CompressFormat.PNG, 100, it) }; b.recycle() }
        fun laid(note: Id): List<PlacedObject> = st { margin.sections.firstOrNull { it.note.id == note }?.let { margin.layer.on(it.note.section).filterIsInstance<PlacedObject>() } ?: emptyList() }
        fun placeIt() = st { find(this, "Place it")!!.performClick() }
        /** The middle of what is being placed, on the screen. */
        fun middle(): FloatArray = st {
            val m = margin.layer.pending; val o = m ?: page.layer.pending!!
            if (m != null) margin.sectionOf(m)!!.let { floatArrayOf(margin.left + margin.screenX(it.originX + o.centre.x), margin.screenY(it.originY + o.centre.y)) }
            else floatArrayOf(page.left + ((o.centre.x - page.ox) * page.pxPerMm).toFloat(), page.screenY(o.centre.y))
        }
        // The picture button leaves GumPaper for the file picker, which ends the writing in the note.
        val note = newNote(0.4f)
        st { pictures.onPickPicture = { notes.clear(NoteFocus.Reason.BACKGROUND) }; pictures.addPicture() }
        Thread.sleep(400); st { pictures.takePicture(Uri.fromFile(file)) }
        waitFor("held in the note") { st { margin.layer.pending != null } }
        assertNull(st { page.layer.pending }); shot("88-picture-in-the-note")
        placeIt(); waitFor("laid in the note") { laid(note).size == 1 }
        waitFor("room for it") { st { margin.sections.first { it.note.id == note }.let { it.placed.bottom - it.originY } >= laid(note).single().area().maxY } }

        // With no note in hand it starts on the Bible, and a finger takes it over the divider and back.
        st { pictures.takePicture(Uri.fromFile(file)) }
        waitFor("held on the Bible") { st { page.layer.pending != null } }; shot("88a-picture-over-the-bible")
        val clipping = st { val sec = margin.sections.first { it.note.id == note }; floatArrayOf(margin.left + 80f, margin.screenY(sec.clipTop + 2.0)) }
        val home = middle()
        drag(home, clipping); waitFor("over in the margin") { st { margin.layer.pending != null && page.layer.pending == null } }
        assertEquals("under the finger", clipping[0], middle()[0], 40f)
        drag(middle(), home); waitFor("back on the Bible") { st { margin.layer.pending == null && page.layer.pending != null } }
        assertEquals("under the finger", home[0], middle()[0], 40f)
        // Let go on the note's clipping, it is laid clear of it.
        drag(home, clipping); shot("88b-picture-over-the-divider"); placeIt(); waitFor("a second one in the note") { laid(note).size == 2 }
        assertTrue(st { laid(note).all { it.area().minX >= 0.99 && it.area().minY >= 0.99 } })
        // A tap on any part of the note does the same.
        st { pictures.takePicture(Uri.fromFile(file)) }; waitFor("held again") { st { page.layer.pending != null } }
        Thread.sleep(1200); touch(listOf(clipping, clipping), stylus = false, stepMs = 30)
        waitFor("tapped over") { st { margin.layer.pending != null } }
        st { inHand.cancel() }
        repeat(2) { st { undo() } }; waitFor("both taken back") { laid(note).isEmpty() }
    }

    /** The strip and its handle go with the Bible's paper, so neither glares on a dark one nor fades on a light one. */
    @Test fun theDividerTakesThePapersColour() {
        for (paper in listOf(BibleBinding().withLook(true).paperArgb, BibleBinding().paperArgb)) {
            val d = Divider(inst.targetContext).apply { paperArgb = paper; layout(0, 0, 40, 400) }
            val b = Bitmap.createBitmap(40, 400, Bitmap.Config.ARGB_8888); d.draw(Canvas(b))
            val strip = Shade.luma(b.getPixel(3, 20)); val grip = Shade.luma(b.getPixel(14, 200))
            assertEquals("the strip against the paper", Shade.luma(paper), strip, 0.12f)
            assertTrue("the handle shows: $grip on $strip", kotlin.math.abs(grip - strip) > 0.2f)
        }
    }

    @Test fun theDividerLeavesTheControlsWhereTheyAre() = try {
        for (left in listOf(false, true)) { Ui.setLeftHanded(inst.targetContext, left); launch { controlsStay(left) } }
    } finally { Ui.setLeftHanded(inst.targetContext, false) }

    private fun controlsStay(left: Boolean) {
        assertEquals(left, st { table.leftHanded })
        fun at(v: View) = listOf(v.left + v.translationX, v.top + v.translationY, v.width.toFloat())
        fun places() = st { listOf(at(satchel), at(topRow.nav), at(topRow.buttons), listOf(page.chromeTopPx)) }
        st { marginPanel.setSplit(0.5, collapsed = true) }; inst.waitForIdleSync(); val closed = places()
        for (share in listOf(0.2, 0.5, 0.67, 0.85)) for (dragging in listOf(true, false)) {
            st { marginPanel.setSplit(share, collapsed = false, drag = dragging) }; inst.waitForIdleSync()
            assertEquals("margin share $share, dragging $dragging, left hand $left", closed, places())
            if (share == 0.67 && !dragging) shot(if (left) "89a-controls-left-handed" else "89-controls-over-the-margin")
        }
    }
}
