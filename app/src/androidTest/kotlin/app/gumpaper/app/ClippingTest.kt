package app.gumpaper.app

// Spec: CLIP-01, CLIP-02, CLIP-04, CLIP-05, CLIP-06, CLIP-07, CLIP-08, CLIP-10, CLIP-12, CLIP-14, LABEL-04, OBJECT-09, XREF-03, AC-08, AC-09, OBJECT-32, AC-62

import android.graphics.Bitmap
import android.graphics.Picture
import android.os.SystemClock
import android.view.InputDevice
import android.view.MotionEvent
import android.view.View
import android.view.ViewGroup
import android.widget.TextView
import androidx.test.core.app.ActivityScenario
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import app.gumpaper.app.create.BibleSetup
import app.gumpaper.app.export.Exporter
import app.gumpaper.app.graph.AppGraph
import app.gumpaper.app.notebook.NotebookSheets
import app.gumpaper.core.Id
import app.gumpaper.core.MmRect
import app.gumpaper.core.MmSize
import app.gumpaper.core.edit.Edit
import app.gumpaper.core.edit.Op
import app.gumpaper.core.export.ExportPlan
import app.gumpaper.core.model.CutEdge
import app.gumpaper.core.model.ScriptureClip
import app.gumpaper.core.model.Side
import app.gumpaper.core.model.Surface
import app.gumpaper.core.model.SurfaceKind
import app.gumpaper.store.BibleShelf
import app.gumpaper.store.NotebookShelf
import app.gumpaper.store.Settings
import app.gumpaper.store.printedClip
import app.gumpaper.text.layout.FrozenLayout
import app.gumpaper.text.layout.NotebookBinding
import java.io.File
import java.io.FileOutputStream
import kotlin.math.abs
import kotlin.math.sin
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith

/**
 * Scripture clippings in a notebook end to end (WU-23): the picker over the page, laying a
 * passage down, the backlink in the Bible that leads back to it (and Back), holding to lift and
 * move it, narrowing it, finishing it with Done, writing on it and taping it from its menu.
 */
@RunWith(AndroidJUnit4::class)
class ClippingTest {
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

    private fun clickText(s: ActivityScenario<MainActivity>, text: String) = on(s) { a ->
        val v = find(a.study!!.picker.view) { it is TextView && it.text.toString() == text && it.hasOnClickListeners() } ?: throw AssertionError("no '$text' in the picker")
        v.performClick()
    }

    /** A finger slid across the picker from verse [from] to verse [to]. */
    private fun sweep(s: ActivityScenario<MainActivity>, from: String, to: String) = on(s) { a ->
        val card = a.study!!.picker.view!!
        fun at(text: String): Pair<Float, Float> {
            val v = find(card) { it is TextView && it.text.toString() == text && it.contentDescription?.startsWith("Verse") == true }!!
            val p = IntArray(2); v.getLocationInWindow(p); val o = IntArray(2); card.getLocationInWindow(o)
            return (p[0] - o[0] + v.width / 2f) to (p[1] - o[1] + v.height / 2f)
        }
        val (x0, y0) = at(from); val (x1, y1) = at(to)
        t0 = SystemClock.uptimeMillis()
        for (i in 0..10) card.dispatchTouchEvent(ev(if (i == 0) MotionEvent.ACTION_DOWN else MotionEvent.ACTION_MOVE, x0 + (x1 - x0) * i / 10, y0 + (y1 - y0) * i / 10, t0 + i * 16L))
        card.dispatchTouchEvent(ev(MotionEvent.ACTION_UP, x1, y1, t0 + 176))
    }

    private fun clickDesc(s: ActivityScenario<MainActivity>, root: (MainActivity) -> View?, desc: String) = on(s) { a ->
        val v = find(root(a)) { it.contentDescription?.toString() == desc } ?: throw AssertionError("no '$desc'")
        v.performClick()
    }

    @Test fun cutPlaceFollowMoveTapeAndWrite() {
        val graph = AppGraph.get(inst.targetContext)
        if (BibleSetup.firstBible(graph) == null) graph.onSaveThread { BibleSetup.importAndBind(graph, SamplePackage.files) { _, _ -> } }
        graph.onSaveThread { s -> s.db.exec("DELETE FROM meta WHERE key LIKE 'study.notebook.%'") }
        val bible = BibleSetup.firstBible(graph)!!
        val book = graph.onSaveThread { store ->
            val d = NotebookShelf.newDraft(store, bible.bag, NotebookBinding(), System.currentTimeMillis(), Id::new)
            NotebookShelf.bind(store, d.id, System.currentTimeMillis(), Id::new); d
        }
        ActivityScenario.launch(MainActivity::class.java).use { s ->
            waitFor("study screen") { on(s) { it.study != null } }
            on(s) { a -> a.study!!.openNotebook(book) }
            waitFor("notebook tiles") { on(s) { a -> a.study!!.notebook!!.view.let { it.tiles.busy == 0 && it.pxPerMm > 0f } } }

            // CLIP-02: the picker opens over the page; books, then chapters, then a range of
            // verses chosen like days in a date range picker (owner 2026-12-21).
            on(s) { a -> a.study!!.inHand.openClipPicker() }
            waitFor("picker") { on(s) { a -> a.study!!.picker.view != null } }
            shot("30-clip-picker-books")
            // CLIP-12: the second verse finishes it. The passage lies down by itself under the writing.
            stroke(s, (0..30).map { i -> on(s) { a -> a.study!!.notebook!!.view.pageScreen(0, 20.0 + i * 2, 30.0) }.let { (x, y) -> floatArrayOf(x, y + 10f * sin(i / 3f)) } })
            fun writing() = on(s) { a -> a.study!!.notebook!!.let { n -> n.doc.inkIn(n.view.pages[0].id, MmRect(-1e5, -1e5, 1e5, 1e5)).map { it.portion.bounds } } }
            waitFor("a line of notes") { writing().isNotEmpty() }
            clickText(s, "Psalms"); clickText(s, "2")
            clickText(s, "1")
            shot("31-clip-picker-verses")
            clickText(s, "2")
            waitFor("laid by itself") { on(s) { a -> a.study!!.picker.view == null && a.study!!.notebook!!.view.clips.values.flatten().size == 1 } }
            assertTrue("nothing left in the hand", on(s) { a -> a.study!!.inHand.pendingReference == null })
            shot("31a-clip-landed")
            on(s) { a -> a.study!!.notebook!!.view.clips.values.flatten().single() }.let { c ->
                assertEquals(listOf(2, 1, 2, 2), listOf(c.fromChapter, c.fromVerse, c.toChapter, c.toVerse))
                assertTrue("under the writing", c.yMm > writing().maxOf { it.maxY })
                assertTrue("in line with it", abs(c.xMm - writing().minOf { it.minX }) < 0.5)
            }
            on(s) { a -> a.study!!.undo() }
            waitFor("one undo takes it back") { on(s) { a -> a.study!!.notebook!!.view.clips.values.flatten().isEmpty() } }
            assertTrue("the writing stays", writing().isNotEmpty())

            // CLIP-06: a finger slid from the first verse to the last picks the range in one go.
            on(s) { a -> a.study!!.inHand.openClipPicker() }
            clickText(s, "Psalms"); clickText(s, "2")
            inst.waitForIdleSync()
            sweep(s, "1", "3")
            waitFor("swept passage laid") { on(s) { a -> a.study!!.notebook!!.view.clips.values.flatten().size == 1 } }
            assertEquals(1 to 3, on(s) { a -> a.study!!.notebook!!.view.clips.values.flatten().single() }.let { it.fromVerse to it.toVerse })
            on(s) { a -> a.study!!.undo() }
            waitFor("undone again") { on(s) { a -> a.study!!.notebook!!.view.clips.values.flatten().isEmpty() } }

            // XREF-05: a passage picked from the cross references is held, and a tap lays it down.
            on(s) { a -> a.study!!.inHand.holdPassage("PSA", 2, 1, 2, 2) }
            waitFor("held clipping") { on(s) { a -> a.study!!.inHand.pendingReference != null } }
            // XREF-03: its verses change in the same picker, opened on its range.
            clickDesc(s, { it.study!!.inHand.pendingView }, "Change verses")
            waitFor("range picker") { on(s) { a -> a.study!!.picker.view != null } }
            shot("31b-clip-change-verses")
            clickText(s, "1"); clickText(s, "3")
            waitFor("range changed") { on(s) { a -> a.study!!.picker.view == null } }
            shot("32-clip-held")

            // CLIP-01: a tap on the page lays it down, one undo step.
            val (w, h) = on(s) { a -> a.window.decorView.width.toFloat() to a.window.decorView.height.toFloat() }
            press(s, w * 0.5f, h * 0.4f, 40)
            waitFor("clipping on the page") { on(s) { a -> a.study!!.notebook!!.view.clips.values.flatten().size == 1 } }
            assertTrue(on(s) { a -> a.study!!.inHand.pendingReference == null })
            waitFor("clipping drawn") { on(s) { a -> a.study!!.notebook!!.view.clipPainter!!.behind.not() } }
            shot("33-clip-laid")
            val clip = on(s) { a -> a.study!!.notebook!!.view.clips.values.flatten().single() }
            assertEquals(bible.id, clip.sourceBook)
            assertEquals("PSA", clip.bookCode)
            assertEquals(2 to 3, clip.toChapter to clip.toVerse)
            // Pulled to a size it has no picture for, the one it has shows meanwhile: drawing the
            // next inside each frame of a drag halved the tablet's speed (log of 2026-12-31).
            fun drawnAt(size: Float): Boolean = on(s) { a ->
                val v = a.study!!.notebook!!.view; val p = v.clipPainter!!
                val into = Picture(); p.beginFrame()
                p.draw(into.beginRecording(v.width, v.height), clip, 0f, 0f, v.pxPerMm * size, -1); into.endRecording()
                p.behind.not()
            }
            waitFor("its picture") { drawnAt(1f) }
            assertFalse("drawn while the frame waits", drawnAt(0.7f))
            waitFor("its picture at the new size") { drawnAt(0.7f) }
            on(s) { a -> a.study!!.undo() }
            waitFor("undone") { on(s) { a -> a.study!!.notebook!!.view.clips.values.flatten().isEmpty() } }
            on(s) { a -> a.study!!.redo() }
            waitFor("redone") { on(s) { a -> a.study!!.notebook!!.view.clips.values.flatten().size == 1 } }

            // OBJECT-09: held, a loose clipping follows the finger and is laid down where let go.
            fun centre(): FloatArray = on(s) { a ->
                val v = a.study!!.notebook!!.view
                val c = v.clips.values.flatten().single()
                val p = c.placement.toView(c.widthMm / 2, c.heightMm / 2)
                val (x, y) = v.pageScreen(v.indexOf(c.parent), p.x, p.y); floatArrayOf(x, y)
            }
            fun current() = on(s) { a -> a.study!!.notebook!!.view.clips.values.flatten().single() }
            val c0 = centre()
            press(s, c0[0], c0[1], 750, dx = 0f, dy = 120f)
            waitFor("moved") { on(s) { a -> a.study!!.notebook!!.view.clips.values.flatten().single().yMm > clip.yMm + 5 } }
            shot("34-clip-moved")

            // CLIP-04: held and let go without moving, its menu opens and its grip shows; the grip
            // still works once the menu has gone (a touch outside the menu closes it first).
            val c1 = centre()
            press(s, c1[0], c1[1], 750)
            waitFor("clip menu") { on(s) { a -> a.study!!.things.clipMenuView != null } }
            shot("35-clip-menu")
            val grip = on(s) { a -> a.study!!.notebook!!.input.clipGestures.gripAt() }
            assertNotNull("the grip shows", grip)
            val wide = current().widthMm
            press(s, grip!!.first, grip.second, 40, dx = -160f, dy = 0f)
            waitFor("narrower") { current().widthMm < wide - 4 }
            waitFor("rewrapped clipping drawn") { on(s) { a -> a.study!!.notebook!!.view.clipPainter!!.behind.not() } }
            shot("35b-clip-narrowed")

            // CLIP-14, AC-09: until it is finished the pen leaves nothing on it; after Done it
            // takes ink like any slip of paper, taped or not, and the ink is its own.
            val id = clip.id
            fun ink() = on(s) { a -> a.study!!.notebook!!.doc.inkIn(id, MmRect(-1e5, -1e5, 1e5, 1e5)).size }
            fun writeOnIt() { val c = centre(); stroke(s, (0..30).map { i -> floatArrayOf(c[0] - 120f + i * 8f, c[1] + 10f * sin(i / 3f)) }) }
            on(s) { a -> a.study!!.things.clipMenuView?.let { a.study!!.back() } ?: Unit }
            writeOnIt(); Thread.sleep(400)
            assertEquals("no ink on an unfinished clipping", 0, ink())
            assertTrue(current().unfinished)
            shot("35c-clip-done-asks")
            clickDesc(s, { it.study!!.things.looseBar }, "Done")
            waitFor("finished") { !current().unfinished }
            // ENG-01: its lines are kept, and are what is drawn from now on, whatever would be set today.
            val done = current(); graph.saves.flush()
            val kept = FrozenLayout.decode(graph.reader.printedClip(done.printed!!)!!.layout)
            val drawn = graph.clipArt().layout(done, done.widthMm / 2)!!
            assertEquals(done.widthMm, drawn.widthMm, 0.01)
            assertEquals(kept.lines.size, drawn.lines.size)
            val finished = current()
            writeOnIt()
            waitFor("ink on the clipping") { ink() > 0 }
            shot("36-clip-written")

            // Tape pins it in place.
            val c3 = centre()
            press(s, c3[0], c3[1], 750)
            waitFor("clip menu again") { on(s) { a -> a.study!!.things.clipMenuView != null } }
            clickDesc(s, { it.study!!.things.clipMenuView }, "Tape it down")
            waitFor("taped") { current().taped }
            assertEquals("its words never wrap again", finished.surface.size, current().surface.size)
            shot("37-clip-taped")

            // OBJECT-32, AC-62: only its left side torn. Every word is still there, and the PDF shows the same as the page.
            fun sheets() = on(s) { a -> NotebookSheets.pages(a.study!!.notebook!!, 1..1) }
            fun dark(): Int { val b = Exporter.picture(graph.meshes, sheets().single(), 6.0); val px = IntArray(b.width * b.height); b.getPixels(px, 0, b.width, 0, 0, b.width, b.height); return px.count { (it shr 16 and 255) + (it shr 8 and 255) + (it and 255) < 300 && it ushr 24 > 200 } }
            val words = dark(); assertTrue("words to see", words > 200)
            val c4 = centre(); press(s, c4[0], c4[1], 750)
            waitFor("clip menu for its edge") { on(s) { a -> a.study!!.things.clipMenuView != null } }
            clickDesc(s, { it.study!!.things.clipMenuView }, "Shape and frame")
            waitFor("look card") { on(s) { a -> a.study!!.things.lookCard != null } }
            on(s) { a -> a.study!!.things.lookCard!!.change { it.edged(Side.LEFT, CutEdge.TORN) } }
            shot("37b-clip-torn-left-card")
            clickDesc(s, { it.study!!.things.lookCard }, "Done")
            waitFor("torn on the left") { current().look.cutSides?.left == CutEdge.TORN }
            assertEquals("the other sides are straight", CutEdge.STRAIGHT, current().look.cutSides!!.right)
            assertEquals("no word is cut", words.toDouble(), dark().toDouble(), words * 0.02)
            shot("37c-clip-torn-left")
            val pdf = Exporter.write(inst.targetContext, graph.meshes, sheets(), ExportPlan.Format.PDF, listOf("clip", "torn"), "page 1").single()
            val same = ExportChecks.comparePdf(pdf, sheets(), graph.meshes, File(inst.targetContext.getExternalFilesDir(null), "screenshots"), "37d-clip-torn-left")
            assertTrue("the PDF looks like the page: ${same.meanDiff}", same.meanDiff.single() < 8.0)

            // CLIP-08: its backlink in the Bible leads to it, and Back returns to the Bible.
            on(s) { a -> a.study!!.back() }
            assertTrue(on(s) { a -> a.study!!.notebook == null })
            waitFor("saved") { graph.reader.clipsFrom(bible.id).any { it.id == id } }
            on(s) { a -> a.study!!.jumpTo(a.study!!.reading.scrollIndex("PSA"), 2) }
            on(s) { a -> a.study!!.links.refreshBacklinks() }
            waitFor("backlink") { on(s) { a -> a.study!!.page.backlinks.any { it.clip == id } } }
            shot("38-backlink-in-bible")
            assertTrue("a backlink is no note", on(s) { a -> a.study!!.doc.annotations(a.study!!.page.surface!!).none { it.id == id } })
            on(s) { a -> a.study!!.links.goToClip(id) }
            waitFor("notebook from backlink") { on(s) { a -> a.study!!.notebook?.book?.id == book.id } }
            shot("39-backlink-followed")
            on(s) { a -> a.study!!.back() }
            assertTrue(on(s) { a -> a.study!!.notebook == null })
        }
        // A delayed remember (1.5 s after the last move) may still be posted from the closed screen.
        Thread.sleep(1800)
        graph.onSaveThread { s ->
            // Later checks expect the Bible to open where a fresh start does (Genesis 1). The
            // position the closing screen remembered may still be queued, so write it out first.
            graph.saves.flush()
            s.db.exec("DELETE FROM meta WHERE key LIKE 'study.position.%'")
            s.setMeta("study.notebook.${bible.id}", "")
            s.disposeBook(book.id)
        }
        assertNotNull(BibleSetup.firstBible(graph))
    }

    /** Links between clippings and passages in other books and other Bibles, each one Back away. */
    // Spec: CLIP-08, NAV-11, ANNO-17, AC-28, AC-29
    @Test fun linksLeadAcrossBooksAndBibles() {
        val graph = AppGraph.get(inst.targetContext)
        if (BibleSetup.firstBible(graph) == null) graph.onSaveThread { BibleSetup.importAndBind(graph, SamplePackage.files) { _, _ -> } }
        graph.onSaveThread { s -> s.db.exec("DELETE FROM meta WHERE key LIKE 'study.notebook.%'") }
        // All of it happens in a Bible of its own, thrown away after, so the first one stays as the other tests expect.
        val other = BibleSetup.firstBible(graph)!!
        val bible = graph.onSaveThread { s -> BibleSetup.importAndBind(graph, SamplePackage.files) { _, _ -> }.also { s.setMeta(Settings.LAST_BIBLE, it.id.toString()) } }
        val laid = ArrayList<ScriptureClip>()
        try {
            ActivityScenario.launch(MainActivity::class.java).use { s ->
                waitFor("study screen") { on(s) { it.study != null && it.study!!.bible.id == bible.id && it.study!!.page.pxPerMm > 0f } }
                on(s) { a -> a.study!!.jumpTo(0, 1) }
                val home = on(s) { a -> a.study!!.page.surface!! }
                val now = System.currentTimeMillis()
                fun clip(source: Id, parent: Id, y: Double) = ScriptureClip(
                    Surface(Id.new(), bible.id, SurfaceKind.SCRIPTURE_CLIPPING, parent = parent, orderKey = "",
                        size = MmSize(50.0, 20.0), createdAt = now, modifiedAt = now, division = "bible:PSA"), source, "PSA", 2, 1, 2, 2, 5.0, y)
                on(s) { a -> a.study!!.hand.selectPen(); a.study!!.notes.newNotePressed() }
                val (x, y) = on(s) { a -> a.study!!.page.let { it.left + it.width * 0.4f to it.height * 0.5f } }
                stroke(s, (0..20).map { i -> floatArrayOf(x + i * 6f, y) })
                waitFor("a note") { on(s) { a -> a.study!!.doc.annotations(home).isNotEmpty() } }
                val note = on(s) { a -> a.study!!.doc.annotations(home).last() }
                laid += clip(bible.id, home, 60.0); laid += clip(bible.id, note.section, 5.0); laid += clip(other.id, home, 90.0)
                on(s) { a -> laid.forEach { a.study!!.doc.perform(Edit(Id.new(), bible.id, listOf(Op.AddClipping(it)))) } }
                waitFor("saved") { laid.all { graph.reader.clipById(it.id) != null } && graph.reader.annotationOf(note.section) != null }

                // From Psalms to a clipping on Genesis's page, then to one in a note there; Back returns each time.
                val psalms = on(s) { a -> a.study!!.let { it.jumpTo(it.reading.scrollIndex("PSA"), 2); it.page.surface!! } }
                for (c in laid.take(2)) {
                    on(s) { a -> a.study!!.links.goToClip(c.id) }
                    assertEquals("the book it lies in", home, on(s) { a -> a.study!!.page.surface })
                    Thread.sleep(900)
                    assertTrue("arriving by a link takes up no note", on(s) { a -> a.study!!.page.focusedNote == null })
                    on(s) { a -> a.study!!.back() }
                    assertEquals("one Back returns", psalms, on(s) { a -> a.study!!.page.surface })
                }

                // A passage cut from another Bible opens in that Bible; Back returns to this one.
                on(s) { a -> a.study!!.jumpTo(0, 1); a.study!!.links.showPassage(laid[2]) }
                waitFor("the other Bible") { on(s) { a -> a.study!!.bible.id == other.id && a.study!!.page.surface != null } }
                waitFor("at the passage") { on(s) { a -> a.study!!.let { it.page.surface == BibleShelf.scrolls(graph.reader, other)[it.reading.scrollIndex("PSA")].surface.id } } }
                shot("39b-passage-in-other-bible")
                on(s) { a -> a.study!!.back() }
                waitFor("back in the first Bible") { on(s) { a -> a.study!!.bible.id == bible.id } }
                waitFor("where it was left") { on(s) { a -> a.study!!.page.surface == home } }
            }
        } finally {
            Thread.sleep(1800)
            graph.onSaveThread { s ->
                graph.saves.flush()
                // Its note opened the margin, which is remembered; the next tests start with it shut.
                s.db.exec("DELETE FROM meta WHERE key LIKE 'study.position.%' OR key LIKE 'study.split.%' OR key LIKE 'study.journey.nav.%'")
                s.setMeta(Settings.LAST_BIBLE, other.id.toString())
                s.disposeBook(bible.id)
            }
        }
    }
}
