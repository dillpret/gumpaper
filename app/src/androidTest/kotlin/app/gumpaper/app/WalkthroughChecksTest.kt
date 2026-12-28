package app.gumpaper.app

// Spec: BIBLE-03, NAV-01, MARGIN-08, AC-39, AC-01, CTRL-03, MARGIN-01, MARGIN-02, MARGIN-05, MARGIN-12, MARGIN-13, ANNO-07, ANNO-14, ANNO-17, AC-03, LABEL-01, BIBLE-04, AC-31, AC-25, AC-17, AC-18, BAG-09, BAG-10, UX-09

import android.content.pm.PackageManager
import android.os.SystemClock
import android.view.InputDevice
import android.view.MotionEvent
import android.view.View
import android.view.ViewGroup
import android.widget.TextView
import androidx.lifecycle.Lifecycle
import androidx.test.core.app.ActivityScenario
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import app.gumpaper.app.bag.BagFace
import app.gumpaper.app.bible.MarginView
import app.gumpaper.app.create.BibleSetup
import app.gumpaper.app.graph.AppGraph
import app.gumpaper.app.study.StudyScreen
import app.gumpaper.app.ui.Ui
import app.gumpaper.core.MmRect
import app.gumpaper.core.model.ToolType
import app.gumpaper.core.nav.BackPriority
import app.gumpaper.core.notes.NoteFocus
import kotlin.math.abs
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith

/**
 * Runs after the main walk-through (class order is alphabetical), which expects a fresh Bible.
 * Behaviour checks for requirements the main walk-through builds on but never asserts: input
 * roles, the margin's place and panning, note focus while moving around, Back with focus, and
 * the study bag being for picking only. No screenshots; the main test covers the look.
 */
@RunWith(AndroidJUnit4::class)
class WalkthroughChecksTest {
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

    /** Sends one gesture to the study's input view: each frame lists the pointers' positions. */
    private fun gesture(s: ActivityScenario<MainActivity>, frames: List<List<FloatArray>>, stylus: Boolean) {
        val tool = if (stylus) MotionEvent.TOOL_TYPE_STYLUS else MotionEvent.TOOL_TYPE_FINGER
        val source = if (stylus) InputDevice.SOURCE_STYLUS else InputDevice.SOURCE_TOUCHSCREEN
        val n = frames.maxOf { it.size }
        val props = Array(n) { i -> MotionEvent.PointerProperties().apply { id = i; toolType = tool } }
        val t0 = SystemClock.uptimeMillis()
        fun ev(action: Int, frame: Int, count: Int): MotionEvent {
            val coords = Array(count) { i -> MotionEvent.PointerCoords().apply {
                x = frames[frame][i][0]; y = frames[frame][i][1]; pressure = 0.6f; size = 0.01f; touchMajor = 12f; touchMinor = 12f } }
            return MotionEvent.obtain(t0, t0 + frame * 12L, action, count, props.copyOfRange(0, count), coords, 0, 0, 1f, 1f, 0, 0, source, 0)
        }
        on(s) { a ->
            val v = a.study!!.ipv
            v.dispatchTouchEvent(ev(MotionEvent.ACTION_DOWN, 0, 1))
            if (n == 2) v.dispatchTouchEvent(ev(MotionEvent.ACTION_POINTER_DOWN or (1 shl MotionEvent.ACTION_POINTER_INDEX_SHIFT), 0, 2))
            for (f in 1 until frames.size - 1) v.dispatchTouchEvent(ev(MotionEvent.ACTION_MOVE, f, n))
            if (n == 2) v.dispatchTouchEvent(ev(MotionEvent.ACTION_POINTER_UP or (1 shl MotionEvent.ACTION_POINTER_INDEX_SHIFT), frames.size - 1, 2))
            v.dispatchTouchEvent(ev(MotionEvent.ACTION_UP, frames.size - 1, 1))
        }
    }

    /** BIBLE-03: in a whole-book binding the pills beside the reference step by chapter and never leave the book. */
    @Test fun chapterPillsStayInTheBook() {
        val graph = AppGraph.get(inst.targetContext)
        if (BibleSetup.firstBible(graph) == null) graph.onSaveThread { BibleSetup.importAndBind(graph, SamplePackage.files) { _, _ -> } }
        ActivityScenario.launch(MainActivity::class.java).use { s ->
            waitFor("study screen") { on(s) { it.study != null && it.study!!.page.width > 0 } }
            on(s) { a -> if (a.study!!.notebook != null) a.study!!.closeNotebook() }
            // Earlier tests may have left a Bible bound by chapter open: this is about whole books.
            fun byChapter() = on(s) { a -> a.study!!.reading.scrollIndex("${a.study!!.bible.id}:PSA/1") >= 0 }
            val opened = on(s) { a -> a.study!!.bible.id }
            if (byChapter()) {
                on(s) { a -> val st = a.study!!; st.onOpenBible!!.invoke(st.covers.bibles().first { !it.open }.book) }
                waitFor("the other Bible") { on(s) { a -> a.study != null && a.study!!.bible.id != opened && a.study!!.page.width > 0 } }
            }
            assertTrue("a whole-book binding", !byChapter())
            val psalms = on(s) { a -> a.study!!.reading.scrollIndex("PSA") }
            on(s) { a -> a.study!!.jumpTo(psalms, 1) }
            Thread.sleep(500)
            fun names(pill: (StudyScreen) -> View) = (1..6).map {
                on(s) { a -> pill(a.study!!).performClick(); a.study!!.topRow.referenceText }
            }
            val zoom = on(s) { a -> a.study!!.page.pxPerMm }
            // Zoomed far out the last chapters all fit on screen at once; zoomed in one line fills a lot of it.
            for (by in listOf(1f, 0.3f, 3f)) {
                on(s) { a -> val p = a.study!!.page; p.zoomBy(zoom * by / p.pxPerMm, p.width / 2f, p.height / 3f); a.study!!.jumpTo(psalms, 1) }
                assertTrue("faded at the first chapter", on(s) { a -> a.study!!.topRow.prev.alpha < 0.5f && a.study!!.topRow.next.alpha == 1f })
                assertEquals("forward at zoom $by", listOf(2, 3, 4, 5, 6, 6).map { "Psalms $it" }, names { it.topRow.next })
                assertTrue("faded at the last chapter", on(s) { a -> a.study!!.topRow.next.alpha < 0.5f && a.study!!.topRow.prev.alpha == 1f })
                assertEquals("back at zoom $by", listOf(5, 4, 3, 2, 1, 1).map { "Psalms $it" }, names { it.topRow.prev })
                assertEquals(psalms, on(s) { a -> a.study!!.reading.bookIndex })
            }
            // The chapter's first line lands clear of the controls along the top.
            on(s) { a -> val p = a.study!!.page; p.zoomBy(zoom / p.pxPerMm, p.width / 2f, p.height / 3f); a.study!!.jumpTo(psalms, 2) }
            on(s) { a -> val p = a.study!!.page; assertTrue((p.layout!!.chapterTop(2)!! - p.oy) * p.pxPerMm >= p.chromeTopPx) }
            // One step is one place in the history: Back returns to the chapter left.
            on(s) { a -> a.study!!.topRow.next.performClick(); assertTrue(a.study!!.journey.goBack()); assertEquals("Psalms 2", a.study!!.topRow.referenceText) }
            on(s) { a -> val st = a.study!!; if (st.bible.id != opened) st.onOpenBible!!.invoke(st.covers.bibles().first { it.book.id == opened }.book) }
        }
    }

    @Test fun inputRolesMarginFocusBackAndPickingOnlyBag() {
        val graph = AppGraph.get(inst.targetContext)
        if (BibleSetup.firstBible(graph) == null) graph.onSaveThread { BibleSetup.importAndBind(graph, SamplePackage.files) { _, _ -> } }
        ActivityScenario.launch(MainActivity::class.java).use { s ->
            waitFor("study screen") { on(s) { it.study != null } }
            if (on(s) { a -> a.study!!.table.leftHanded }) {
                on(s) { a -> Ui.setLeftHanded(a, false); a.recreate() }
                waitFor("right-handed study") { on(s) { a -> a.study?.table?.leftHanded == false && a.study!!.width > 0 } }
            }
            on(s) { a -> a.study!!.jumpTo(0, 1) }
            val study = on(s) { a -> a.study!! }
            val page = study.page
            val doc = study.doc

            // AC-01: GumPaper asks for no network at all, so everything works offline and without an account.
            val perms = inst.targetContext.packageManager.getPackageInfo(inst.targetContext.packageName, PackageManager.GET_PERMISSIONS).requestedPermissions ?: emptyArray()
            assertTrue("no INTERNET permission: ${perms.toList()}", "android.permission.INTERNET" !in perms)

            // CTRL-03: the stylus writes at once; one finger pans; two fingers zoom; fingers never ink.
            fun screen(xMm: Double, yMm: Double) = floatArrayOf(((xMm - page.ox) * page.pxPerMm).toFloat(), ((yMm - page.oy) * page.pxPerMm).toFloat())
            val ink0 = on(s) { _ -> doc.inkIn(page.surface!!, MmRect(-1e4, -1e4, 1e4, 1e5)).size }
            val y0 = on(s) { _ -> page.oy + page.height / page.pxPerMm * 0.5 }
            gesture(s, on(s) { _ -> (0 until 20).map { listOf(screen(40.0 + it * 2.0, y0)) } }, stylus = true)
            // No long-press wait: the stroke is ink within a moment of lifting the pen.
            waitFor("ink right after the pen lifts", 1_000) { on(s) { _ -> doc.inkIn(page.surface!!, MmRect(-1e4, -1e4, 1e4, 1e5)).size } == ink0 + 1 }
            Thread.sleep(500) // past the palm window after the pen lifts (CTRL-04)
            val oyBefore = on(s) { _ -> page.oy }
            gesture(s, (0 until 12).map { listOf(floatArrayOf(page.width * 0.4f, page.height * 0.6f - it * 25f)) }, stylus = false)
            assertTrue("one finger pans", on(s) { _ -> page.oy } > oyBefore + 1.0)
            val zoomBefore = on(s) { _ -> page.pxPerMm }
            gesture(s, (0 until 12).map { listOf(floatArrayOf(page.width * 0.45f - it * 12f, page.height * 0.5f), floatArrayOf(page.width * 0.55f + it * 12f, page.height * 0.5f)) }, stylus = false)
            assertTrue("two fingers zoom", on(s) { _ -> page.pxPerMm } > zoomBefore * 1.05f)
            assertEquals("fingers never ink", ink0 + 1, on(s) { _ -> doc.inkIn(page.surface!!, MmRect(-1e4, -1e4, 1e4, 1e5)).size })
            on(s) { _ -> doc.undo() }
            on(s) { a -> a.study!!.jumpTo(0, 1) }
            Thread.sleep(300)

            // A note to work with.
            val notesBefore = on(s) { _ -> doc.annotations(page.surface!!).count { it.trashedAt == null } }
            on(s) { _ -> study.hand.selectInk(2); study.notes.newNotePressed() }
            fun underline(frac: Double, x0: Double = 40.0) = on(s) { _ -> val y = page.oy + page.height / page.pxPerMm * frac; (0 until 20).map { listOf(screen(x0 + it * 2.0, y)) } }
            gesture(s, underline(0.5), stylus = true)
            waitFor("note created") { on(s) { _ -> study.notes.focused != null } }
            val note = on(s) { _ -> study.notes.focused!! }
            waitFor("margin shows it") { on(s) { _ -> !study.marginPanel.collapsed && study.margin.sections.any { it.note.id == note } } }
            assertEquals(notesBefore + 1, on(s) { _ -> doc.annotations(page.surface!!).count { it.trashedAt == null } })

            // MARGIN-01: the note's section belongs to this Bible's own binding, not a separate notebook.
            val section = on(s) { _ -> study.margin.sections.first { it.note.id == note }.note.section }
            assertTrue(on(s) { _ -> graph.reader.surfaces(study.bible.id).any { it.id == section } })
            // MARGIN-02: the margin is its own panel on the writing-hand side (right, right-handed).
            assertTrue(on(s) { _ -> study.margin.left >= page.right })
            // LABEL-01: the note's label sits beside its first line.
            val labelY = on(s) { _ -> page.labels.first { it.note == note }.yMm }
            val firstTop = on(s) { _ -> study.margin.sections.first { it.note.id == note }.fragments[0].top }
            assertTrue("label at ${labelY}mm, passage from ${firstTop}mm", labelY >= firstTop - 6.0 && labelY <= firstTop + 12.0)
            // ANNO-14: focus is visible (the raised label) and separate from visibility.
            assertEquals(note, on(s) { _ -> page.focusedNote })

            // ANNO-07, AC-03: panning the Bible and the margin never ends the note; later marks join it.
            Thread.sleep(500)
            gesture(s, (0 until 8).map { listOf(floatArrayOf(page.width * 0.4f, page.height * 0.5f - it * 10f)) }, stylus = false)
            on(s) { _ -> study.margin.panBy(0f, -40f) }
            assertEquals(note, on(s) { _ -> study.notes.focused })
            gesture(s, underline(0.42), stylus = true)
            waitFor("second mark joins") { on(s) { _ -> doc.marksOf(note).size >= 2 } }
            assertEquals(note, on(s) { _ -> study.notes.focused })

            // MARGIN-08, AC-39: marking far lower in the same note adds a second fragment; the
            // section's writing clears the clipping and the section is at least as tall.
            val narrowW = on(s) { _ -> study.margin.sections.first { it.note.id == note }.clipWidth }
            on(s) { _ -> page.jumpTo(page.oy + 90.0) }
            Thread.sleep(500)
            gesture(s, underline(0.5, x0 = 25.0), stylus = true)
            waitFor("two fragments") { on(s) { _ -> study.margin.sections.firstOrNull { it.note.id == note }?.fragments?.size ?: 0 } >= 2 }
            on(s) { _ ->
                val sec = study.margin.sections.first { it.note.id == note }
                assertTrue("the clipping never shrinks", sec.clipWidth >= narrowW - 1e-6)
                // MARGIN-06: writing starts below the clipping (default) or right of it (settings).
                if (sec.stacked) assertTrue("writing starts below the clipping", sec.originY >= sec.clipTop + MarginView.clipHeight(sec.fragments))
                else assertTrue("writing clears the clipping", sec.originX > sec.clipLeft + sec.clipWidth)
                assertTrue("the section holds its clipping", sec.placed.height + 1e-6 >= MarginView.clipHeight(sec.fragments))
            }
            on(s) { _ -> page.jumpTo(page.oy - 90.0) }
            Thread.sleep(300)

            // MARGIN-05: the margin pans sideways as a whole; the Bible doesn't move.
            val bibleOx = on(s) { _ -> page.ox }
            val panned = on(s) { _ -> val m = study.margin; val before = m.ox; m.panBy(-120f, 0f)
                if (m.ox > before) "" else "ox $before -> ${m.ox}, k=${m.pxPerMm}, w=${m.width}, collapsed=${study.marginPanel.collapsed}" }
            assertEquals("the margin pans sideways", "", panned)
            assertEquals(bibleOx, on(s) { _ -> page.ox }, 1e-6)
            on(s) { _ -> study.margin.panBy(120f, 0f) }

            // ANNO-14 again: clearing focus keeps the note shown, only not raised.
            val shown = on(s) { _ -> page.labels.size to study.margin.sections.size }
            on(s) { _ -> study.notes.clear(NoteFocus.Reason.BACK) }
            assertTrue(on(s) { _ -> page.focusedNote == null })
            assertEquals(shown, on(s) { _ -> page.labels.size to study.margin.sections.size })

            // MARGIN-12: tapping the clipping glides the Bible to the passage.
            on(s) { _ -> page.jumpTo(page.oy + 40.0) }
            val oyAway = on(s) { _ -> page.oy }
            on(s) { _ -> study.margin.onSectionTapped!!.invoke(study.margin.sections.first { it.note.id == note }, 0) }
            Thread.sleep(600)
            assertTrue("the Bible moved to the passage", abs(on(s) { _ -> page.oy } - oyAway) > 1.0)
            on(s) { _ -> study.notes.clear(NoteFocus.Reason.BACK) }

            // BIBLE-04, MARGIN-13: changing book is instant and shows that book's sections; coming back shows ours.
            val genesis = on(s) { _ -> page.surface!! }
            on(s) { a -> a.study!!.jumpTo(2, 1) }
            assertTrue("the new book shows at once", on(s) { _ -> page.surface != genesis })
            assertTrue(on(s) { _ -> study.margin.sections.none { it.note.id == note } })
            // AC-31: focus and write in the new book; Back clears focus first, then follows history.
            Thread.sleep(400)
            on(s) { _ -> study.hand.selectInk(2); study.notes.newNotePressed() }
            // Under the first verse's first words, wherever the camera landed.
            val firstVerse = on(s) { _ -> val r = page.layout!!.runs.first { it.verse >= 1 }; page.jumpTo(r.baseline - 30.0); r }
            Thread.sleep(300)
            gesture(s, on(s) { _ -> (0 until 20).map { listOf(screen(firstVerse.x + it * 1.5, firstVerse.baseline + 0.8)) } }, stylus = true)
            waitFor("note in the new book") { on(s) { _ -> study.notes.focused != null } }
            val other = on(s) { _ -> page.surface!! }
            assertEquals(BackPriority.Action.CLEAR_FOCUS, on(s) { _ -> study.back() })
            assertTrue(on(s) { _ -> study.notes.focused == null && page.surface == other })
            assertEquals(BackPriority.Action.GO_BACK, on(s) { _ -> study.back() })
            waitFor("back in Genesis") { on(s) { _ -> page.surface == genesis } }
            waitFor("its sections again") { on(s) { _ -> study.margin.sections.any { it.note.id == note } } }
            // ANNO-17: the Back return shows the place without focusing any note.
            assertTrue("Back return is read-first", on(s) { _ -> study.notes.focused == null })

            // AC-25: focus a note, leave the app and come back: positions stay, the note is inactive.
            on(s) { _ -> study.notes.focus(note) }
            val pos = on(s) { _ -> page.oy to page.pxPerMm }
            s.moveToState(Lifecycle.State.CREATED)
            s.moveToState(Lifecycle.State.RESUMED)
            waitFor("study back") { on(s) { a -> a.study != null } }
            val st2 = on(s) { a -> a.study!! }
            assertTrue("the note is inactive after returning", on(s) { _ -> st2.notes.focused == null })
            assertEquals(pos.first, on(s) { _ -> st2.page.oy }, 0.5)
            assertEquals(pos.second.toDouble(), on(s) { _ -> st2.page.pxPerMm }.toDouble(), 1e-3)

            // AC-17, AC-18, BAG-10: opening the bag, handling its items and picking tools changes nothing in it.
            val bag = graph.workshop(st2.bible.bag)
            fun snapshot() = on(s) { _ -> bag.contents.items.map { "${it.stationery.id}@${it.place}" }.sorted() + bag.contents.quickSlotIds.map { it.toString() } }
            val before = snapshot()
            val depth = on(s) { _ -> bag.history.depth }
            repeat(4) { round ->
                on(s) { _ -> st2.bag.openBag() }
                assertEquals("UX-09: every control in the open bag is big enough", emptyList<String>(), on(s) { a -> smallTargets(a.window.decorView) })
                on(s) { _ ->
                    val v = st2.bag.openBagView!!; val t = SystemClock.uptimeMillis()
                    // A finger drag across the face, as if trying to move something.
                    val path = (0 until 10).map { floatArrayOf(v.width * 0.35f + it * 20f, v.height * 0.5f + it * 8f) }
                    MotionEvent.obtain(t, t, MotionEvent.ACTION_DOWN, path[0][0], path[0][1], 0).also { v.dispatchTouchEvent(it); it.recycle() }
                    for (p in path.drop(1)) MotionEvent.obtain(t, t + 16, MotionEvent.ACTION_MOVE, p[0], p[1], 0).also { v.dispatchTouchEvent(it); it.recycle() }
                    MotionEvent.obtain(t, t + 200, MotionEvent.ACTION_UP, path.last()[0], path.last()[1], 0).also { v.dispatchTouchEvent(it); it.recycle() }
                }
                on(s) { _ -> st2.bag.openBagView?.let { _ -> st2.hand.pickFromBag(bag.contents.quickSlots[round % bag.contents.quickSlots.size]) } ?: Unit }
                on(s) { _ -> st2.bag.closeBag() }
                gesture(s, on(s) { _ -> (0 until 15).map { listOf(floatArrayOf(((60.0 + it * 2.0 - st2.page.ox) * st2.page.pxPerMm).toFloat(), st2.page.height * (0.3f + round * 0.05f))) } }, stylus = true)
            }
            assertEquals("the bag is exactly as it was", before, snapshot())
            assertEquals("no workshop history from study", depth, on(s) { _ -> bag.history.depth })

            // BAG-09: editing and arranging in the workshop keeps the bag open.
            val w = on(s) { _ -> st2.bag.openWorkshop() }
            val item = on(s) { _ -> bag.contents.itemsOn(w.divider!!).first() }
            on(s) { _ -> bag.move(item.stationery.id, item.place.copy(xMm = item.place.xMm + 6.0)) }
            on(s) { _ -> bag.restyleDivider(w.divider!!, tabX = 0.3f) }
            assertTrue("still in the workshop", on(s) { _ -> st2.bag.workshop === w && w.isAttachedToWindow })
            assertEquals("UX-09: every workshop control is big enough", emptyList<String>(), on(s) { a -> smallTargets(a.window.decorView) })
            // BAG-03 (owner, 2026-12-18): a tab slides by holding and dragging it, in one undo step.
            val tw = (BagFace.FACE_W - BagFace.TAB_W).toFloat()
            val tabMid = floatArrayOf(tw * 0.3f + BagFace.TAB_W.toFloat() / 2, -BagFace.TAB_H.toFloat() / 2)
            on(s) { _ -> w.dragOnTable(tabMid, floatArrayOf(tabMid[0] + tw * 0.25f, tabMid[1])) }
            val slid = on(s) { _ -> bag.contents.divider(w.divider!!)!!.tabX }
            assertTrue("tab slid right by dragging (tabX=$slid)", slid > 0.45f)
            // BAG-03: dragging a tool up onto another divider's tab moves it to that divider.
            val otherTab = on(s) { _ -> bag.contents.liveDividers.firstOrNull { it.id != w.divider && it.icon != "book" && abs(it.tabX - slid) * tw > BagFace.TAB_W } }
            if (otherTab != null) {
                val tool = on(s) { _ -> bag.contents.itemsOn(w.divider!!).first { it.stationery.tool != ToolType.ERASER } }
                val otherMid = floatArrayOf(tw * otherTab.tabX + BagFace.TAB_W.toFloat() / 2, -BagFace.TAB_H.toFloat() / 2)
                on(s) { _ -> w.dragOnTable(floatArrayOf(tool.place.xMm.toFloat(), tool.place.yMm.toFloat() + 12f), otherMid) }
                assertEquals("tool moved to the other divider", otherTab.id, on(s) { _ -> bag.contents.item(tool.stationery.id)!!.place.divider })
                on(s) { _ -> bag.undo() }
            }
            on(s) { _ -> bag.undo(); bag.undo(); bag.undo(); st2.bag.closeWorkshop() }
        }
    }
}
