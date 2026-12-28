package app.gumpaper.app

// Spec: XREF-01, XREF-02, XREF-03, XREF-05, XREF-08, XREF-09, XREF-10, CTRL-03, CTRL-04, AC-23, AC-37

import android.animation.ValueAnimator
import android.graphics.Bitmap
import android.graphics.RectF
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
import app.gumpaper.core.Id
import app.gumpaper.core.MmRect
import app.gumpaper.core.nav.BackPriority
import app.gumpaper.store.BibleShelf
import app.gumpaper.store.NotebookShelf
import app.gumpaper.text.layout.NotebookBinding
import java.io.File
import java.io.FileOutputStream
import kotlin.math.sin
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith

/**
 * Cross references end to end (WU-24): offline, a finger held on a verse lights it and slides a
 * slip out of it with vote-ranked rows; a palm (the pen near the glass) or a plain tap opens
 * nothing; tapping a row reads that passage, one Back away from the press; a row's clip button
 * holds a clipping that a tap lays on the page; undo takes it away.
 */
@RunWith(AndroidJUnit4::class)
class XrefTest {
    private val inst = InstrumentationRegistry.getInstrumentation()

    private fun <T> on(s: ActivityScenario<MainActivity>, f: (MainActivity) -> T): T {
        var r: T? = null
        s.onActivity { r = f(it) }
        @Suppress("UNCHECKED_CAST") return r as T
    }

    private fun waitFor(what: String, timeoutMs: Long = 20_000, cond: () -> Boolean) {
        val end = SystemClock.uptimeMillis() + timeoutMs
        while (SystemClock.uptimeMillis() < end) { if (cond()) return; Thread.sleep(50) }
        throw AssertionError("timed out waiting for $what")
    }

    private fun shot(name: String) {
        inst.waitForIdleSync(); Thread.sleep(400)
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

    /** A finger pressed at ([x], [y]) on the ink view for [holdMs], then lifted. */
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

    /** A finger tapped at the middle of [r] on the open slip; how many lines of the page are lit right after. */
    private fun tapSlip(s: ActivityScenario<MainActivity>, r: RectF) = on(s) { a ->
        val slip = a.study!!.xrefs.slip!!
        t0 = SystemClock.uptimeMillis()
        slip.dispatchTouchEvent(ev(MotionEvent.ACTION_DOWN, r.centerX(), r.centerY(), t0))
        slip.dispatchTouchEvent(ev(MotionEvent.ACTION_UP, r.centerX(), r.centerY(), t0 + 60))
        a.study!!.page.lit.size
    }

    private fun find(root: View?, test: (View) -> Boolean): View? {
        if (root == null) return null
        if (test(root)) return root
        if (root is ViewGroup) for (i in 0 until root.childCount) find(root.getChildAt(i), test)?.let { return it }
        return null
    }

    @Test fun holdAVerseSeeReferencesLayAClipping() {
        val graph = AppGraph.get(inst.targetContext)
        if (BibleSetup.firstBible(graph) == null) graph.onSaveThread { BibleSetup.importAndBind(graph, SamplePackage.files) { _, _ -> } }
        ActivityScenario.launch(MainActivity::class.java).use { s ->
            waitFor("study screen") { on(s) { it.study != null && it.study!!.width > 0 } }
            on(s) { a -> a.study!!.jumpTo(0, 1) }
            Thread.sleep(800)
            val study = on(s) { a -> a.study!! }
            val page = study.page
            // Genesis 1:5 in the sample: OpenBible lists Genesis 1:8 for it.
            // A point on one of the verse's words that is on screen in the Bible panel (not under the margin).
            fun verseCentre(ch: Int, v: Int): FloatArray = on(s) { _ ->
                val l = page.layout!!
                val k = page.pxPerMm
                val r = l.runs.indices.map { l.runs[it] }.first { r ->
                    val sx = ((r.x + r.width / 2 - page.ox) * k).toFloat()
                    r.chapter == ch && r.verse == v && r.charLength > 0 && sx > 40f && sx < page.width - 40f
                }
                val ln = l.lines.first { it.top <= r.baseline && it.bottom >= r.baseline }
                floatArrayOf(((r.x + r.width / 2 - page.ox) * k).toFloat() + page.left, (((ln.top + ln.bottom) / 2 - page.oy) * k).toFloat())
            }
            val p = verseCentre(1, 5)

            // XREF-01: a plain tap on scripture opens nothing.
            press(s, p[0], p[1], 80)
            Thread.sleep(300)
            assertNull("a tap opens nothing", on(s) { _ -> study.xrefs.slip })

            // AC-37, CTRL-04: with the pen hovering, a finger resting on a verse is a palm.
            on(s) { a ->
                t0 = SystemClock.uptimeMillis()
                a.study!!.ipv.dispatchGenericMotionEvent(ev(MotionEvent.ACTION_HOVER_ENTER, p[0] + 200f, p[1] + 100f, t0, stylus = true))
            }
            press(s, p[0], p[1], 900)
            Thread.sleep(200)
            assertNull("a palm never opens references", on(s) { _ -> study.xrefs.slip })
            on(s) { a -> a.study!!.ipv.dispatchGenericMotionEvent(ev(MotionEvent.ACTION_HOVER_EXIT, p[0] + 200f, p[1] + 100f, SystemClock.uptimeMillis(), stylus = true)) }
            Thread.sleep(3_200) // past the palm window after the pen leaves

            // XREF-01, XREF-10: held about half a second, the verse lights and a slip slides out of it.
            val focusBefore = on(s) { _ -> study.notes.focused }
            press(s, p[0], p[1], 750)
            waitFor("the slip") { on(s) { _ -> study.xrefs.slip != null && study.xrefs.slip!!.shownRows.isNotEmpty() } }
            assertTrue("the verse is lit", on(s) { _ -> page.lit.isNotEmpty() })
            Thread.sleep(400)
            shot("xref-01-slip")
            val rows = on(s) { _ -> study.xrefs.slip!!.shownRows }
            val bounds = on(s) { _ -> study.xrefs.slip!!.slipBounds }
            val lit = on(s) { _ -> page.litBounds()!!.apply { offset(page.left.toFloat(), 0f) } }
            // XREF-10: never covering the verse itself.
            assertTrue("slip $bounds clear of verse $lit", bounds.top >= lit.bottom - 1f || bounds.bottom <= lit.top + 1f)
            assertEquals("XREF-01: opening never changes focus", focusBefore, on(s) { _ -> study.notes.focused })
            // XREF-09: references to books the sample Bible lacks are reported, never clippable.
            assertTrue(rows.filter { !it.label.startsWith("Genesis") && !it.label.startsWith("Psalm") && !it.label.startsWith("Matthew") }.all { it.omitted })
            // XREF-02: access to more, a page at a time, until Genesis 1:8.
            fun findGen18(): Int {
                repeat(20) {
                    val i = on(s) { _ -> study.xrefs.slip!!.shownRows.indexOfFirst { it.label == "Genesis 1:8" } }
                    if (i >= 0) return i
                    if (!on(s) { _ -> study.xrefs.slip!!.nextPage() }) return -1
                }
                return -1
            }
            val target = findGen18()
            assertTrue("Genesis 1:8 is listed: ${rows.map { it.label }}", target >= 0)

            // XREF-05: tapping a row closes the slip and opens the passage; one Back returns to the press.
            val clipsBefore = on(s) { _ -> page.clips.size }
            val from = on(s) { _ -> page.oy }
            val lines = tapSlip(s, on(s) { _ -> study.xrefs.slip!!.rowBounds(target) })
            if (ValueAnimator.areAnimatorsEnabled()) assertTrue("the passage is lit on arrival", lines > 0)
            assertNull("the slip closes", on(s) { _ -> study.xrefs.slip })
            assertNull("reading holds no clipping", on(s) { _ -> study.inHand.pendingReference })
            val top = on(s) { _ -> page.layout!!.verses.first { it.chapter == 1 && it.verse == 8 }.top }
            on(s) { _ -> ((top - page.oy) * page.pxPerMm).let { assertTrue("verse 8 is in view below the controls: $it", it >= page.chromeTopPx && it < page.height / 2) } }
            shot("xref-01b-opened")
            assertEquals(BackPriority.Action.RETURN_FROM_LINK, on(s) { _ -> study.back() })
            assertEquals("back where the verse was pressed", from, on(s) { _ -> page.oy }, 0.01)

            // XREF-05: the row's clip button, at least 48 dp, holds a clipping; nothing is placed yet.
            press(s, p[0], p[1], 750)
            waitFor("the slip after Back") { on(s) { _ -> study.xrefs.slip?.shownRows?.isNotEmpty() == true } }
            val clipAt = findGen18()
            val button = on(s) { _ -> study.xrefs.slip!!.clipBounds(clipAt) }
            val dp48 = 48 * study.resources.displayMetrics.density
            assertTrue("clip button $button", button.width() >= dp48 && button.height() >= dp48)
            tapSlip(s, button)
            waitFor("the held clipping") { on(s) { _ -> study.inHand.pendingReference == "Genesis 1:8" } }
            waitFor("slip gone") { on(s) { _ -> study.xrefs.slip == null } }
            assertEquals(clipsBefore, on(s) { _ -> page.clips.size })
            shot("xref-02-held")
            // Back cancels: nothing is created.
            on(s) { _ -> study.back() }
            assertNull(on(s) { _ -> study.inHand.pendingReference })
            assertEquals(clipsBefore, on(s) { _ -> page.clips.size })

            // Again, and this time a tap on the page lays it down: one undo step.
            press(s, p[0], p[1], 750)
            waitFor("the slip again") { on(s) { _ -> study.xrefs.slip?.shownRows?.isNotEmpty() == true } }
            val again = findGen18()
            tapSlip(s, on(s) { _ -> study.xrefs.slip!!.clipBounds(again) })
            waitFor("held again") { on(s) { _ -> study.inHand.pendingReference != null } }
            val tap = floatArrayOf(page.left + page.width * 0.3f, page.height * 0.62f)
            press(s, tap[0], tap[1], 60)
            waitFor("clipping placed") { on(s) { _ -> page.clips.size == clipsBefore + 1 } }
            assertNull("held no more", on(s) { _ -> study.inHand.pendingReference })
            val placed = on(s) { _ -> page.clips.last() }
            assertEquals("GEN", placed.bookCode); assertEquals(1 to 8, placed.fromChapter to placed.fromVerse)
            Thread.sleep(600)
            shot("xref-03-placed")
            on(s) { _ -> study.undo() }
            waitFor("undo takes it away") { on(s) { _ -> page.clips.size == clipsBefore } }
            on(s) { _ -> study.redo() }
            waitFor("redo lays it back") { on(s) { _ -> page.clips.size == clipsBefore + 1 } }

            // One clipping system (owner 2026-12-21): on the Bible page a clipping is held and
            // moved, finished, taped from its menu and written on, exactly as in a notebook.
            fun centre(): FloatArray = on(s) { _ ->
                // Near its left edge: a clipping laid in a narrow Bible panel can run on under the margin.
                val c = page.clips.last(); val q = c.placement.toView(12.0, c.heightMm / 2)
                floatArrayOf(page.left + ((q.x - page.ox) * page.pxPerMm).toFloat(), page.top + ((q.y - page.oy) * page.pxPerMm).toFloat())
            }
            val c0 = centre()
            val heldOn = on(s) { _ -> page.lyingAt(c0[0] - page.left, c0[1] - page.top).firstOrNull()?.id }
            Log.i("GumPaperTest", "bible clip press at ${c0[0]},${c0[1]} k=${page.pxPerMm} left=${page.left} top=${page.top} on=${heldOn == placed.id}")
            press(s, c0[0], c0[1], 750, dx = 0f, dy = 160f)
            waitFor("moved on the page") { on(s) { _ -> page.clips.last().yMm > placed.yMm + 2 } }
            waitFor("Done beside it") { on(s) { _ -> study.things.looseBar.visibility == View.VISIBLE } }
            on(s) { _ -> find(study.things.looseBar) { it.contentDescription?.toString() == "Done" }!!.performClick() }
            waitFor("finished") { on(s) { _ -> !page.clips.last().unfinished } }
            val c1 = centre()
            press(s, c1[0], c1[1], 750)
            waitFor("clip menu") { on(s) { _ -> study.things.clipMenuView != null } }
            shot("xref-04-bible-clip-menu")
            on(s) { _ -> find(study.things.clipMenuView) { it.contentDescription?.toString() == "Tape it down" }!!.performClick() }
            waitFor("taped") { on(s) { _ -> page.clips.last().taped } }
            val c2 = centre()
            stroke(s, (0..30).map { i -> floatArrayOf(c2[0] - 40f + i * 5f, c2[1] + 8f * sin(i / 3f)) })
            waitFor("ink on the Bible clipping") { on(s) { _ -> study.doc.inkIn(placed.id, MmRect(-1e5, -1e5, 1e5, 1e5)).isNotEmpty() } }
            Thread.sleep(600)
            shot("xref-05-bible-clip-written")
            for (i in 0 until 5) { on(s) { _ -> study.undo() }; Thread.sleep(200) }
            waitFor("all undone") { on(s) { _ -> page.clips.size == clipsBefore } }
        }
    }

    /** XREF-05, NAV-11: from a clipping on a notebook page, a reference opens in the Bible and one Back returns to the page. */
    @Test fun aReferenceReadFromANotebookIsOneBackAway() {
        val graph = AppGraph.get(inst.targetContext)
        if (BibleSetup.firstBible(graph) == null) graph.onSaveThread { BibleSetup.importAndBind(graph, SamplePackage.files) { _, _ -> } }
        graph.onSaveThread { s -> s.db.exec("DELETE FROM meta WHERE key LIKE 'study.notebook.%'") }
        val bible = BibleSetup.firstBible(graph)!!
        val book = graph.onSaveThread { store ->
            val d = NotebookShelf.newDraft(store, bible.bag, NotebookBinding(), System.currentTimeMillis(), Id::new)
            NotebookShelf.bind(store, d.id, System.currentTimeMillis(), Id::new); d
        }
        ActivityScenario.launch(MainActivity::class.java).use { s ->
            waitFor("study screen") { on(s) { it.study != null && it.study!!.width > 0 } }
            // The Bible under the notebook is in another book, so opening the reference has to turn to Genesis.
            on(s) { a -> a.study!!.let { it.jumpTo(it.reading.scrollIndex("PSA"), 2); it.openNotebook(book) } }
            waitFor("notebook tiles") { on(s) { a -> a.study!!.notebook!!.view.let { it.tiles.busy == 0 && it.pxPerMm > 0f } } }
            val study = on(s) { a -> a.study!! }
            on(s) { _ -> study.inHand.holdPassage("GEN", 1, 5, 1, 5) }
            val (w, h) = on(s) { a -> a.window.decorView.width.toFloat() to a.window.decorView.height.toFloat() }
            press(s, w * 0.5f, h * 0.4f, 40)
            waitFor("clipping on the page") { on(s) { _ -> study.notebook!!.view.clips.values.flatten().size == 1 } }
            waitFor("clipping drawn") { on(s) { _ -> !study.notebook!!.view.clipPainter!!.behind } }
            val c = on(s) { _ ->
                val v = study.notebook!!.view
                val clip = v.clips.values.flatten().single()
                val q = clip.placement.toView(clip.widthMm / 3, clip.heightMm / 2)
                val (x, y) = v.pageScreen(v.indexOf(clip.parent), q.x, q.y); floatArrayOf(x, y)
            }
            press(s, c[0], c[1], 750)
            waitFor("clip menu") { on(s) { _ -> study.things.clipMenuView != null } }
            on(s) { _ -> find(study.things.clipMenuView) { it.contentDescription?.toString() == "Cross references" }!!.performClick() }
            waitFor("the slip") { on(s) { _ -> study.xrefs.slip?.shownRows?.isNotEmpty() == true } }
            var i = -1
            for (page in 0 until 20) {
                i = on(s) { _ -> study.xrefs.slip!!.shownRows.indexOfFirst { it.label == "Genesis 1:8" } }
                if (i >= 0 || !on(s) { _ -> study.xrefs.slip!!.nextPage() }) break
            }
            assertTrue("Genesis 1:8 is listed", i >= 0)
            val place = on(s) { _ -> study.notebook!!.view.let { it.ox to it.oy } }
            shot("xref-06-slip-on-notebook")
            tapSlip(s, on(s) { _ -> study.xrefs.slip!!.rowBounds(i) })
            assertNull("the Bible is in front", on(s) { _ -> study.notebook })
            assertEquals("turned to Genesis", BibleShelf.scrolls(graph.reader, bible)[on(s) { _ -> study.reading.scrollIndex("GEN") }].surface.id, on(s) { _ -> study.page.surface })
            shot("xref-07-opened-from-notebook")
            on(s) { _ -> study.back() }
            assertEquals("one Back returns to the notebook", book.id, on(s) { _ -> study.notebook?.book?.id })
            val now = on(s) { _ -> study.notebook!!.view.let { it.ox to it.oy } }
            assertEquals(place.first, now.first, 0.5); assertEquals(place.second, now.second, 0.5)
        }
        // A delayed remember may still be posted from the closed screen; later tests expect a fresh start.
        Thread.sleep(1800)
        graph.onSaveThread { s ->
            graph.saves.flush()
            s.db.exec("DELETE FROM meta WHERE key LIKE 'study.position.%' OR key LIKE 'study.journey.nav.%'")
            s.setMeta("study.notebook.${bible.id}", "")
            s.disposeBook(book.id)
        }
    }
}
