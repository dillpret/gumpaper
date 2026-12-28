package app.gumpaper.app

// Spec: ACC-01, BAG-03, BAG-04, BAG-18, UX-10, UX-11, XREF-05

import android.content.res.Configuration
import android.graphics.Bitmap
import android.os.SystemClock
import android.view.View
import android.view.ViewGroup
import android.view.accessibility.AccessibilityNodeInfo
import android.widget.TextView
import androidx.test.core.app.ActivityScenario
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import app.gumpaper.app.create.BibleSetup
import app.gumpaper.app.graph.AppGraph
import app.gumpaper.app.settings.SettingsCard
import app.gumpaper.app.ui.Ui
import app.gumpaper.core.Id
import app.gumpaper.store.NotebookShelf
import app.gumpaper.text.layout.NotebookBinding
import java.io.File
import java.io.FileOutputStream
import kotlin.math.abs
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith

/**
 * What a first-time user tripped over (the critique of 2026-12-22): books that seemed to vanish
 * from the bag, a new divider's tab on top of another, the settings' last button squeezed away by
 * large text, clock and battery the colour of the paper, and a bag and page that screen readers
 * found nothing on.
 */
@RunWith(AndroidJUnit4::class)
class EverydaySlipsTest {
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
        inst.waitForIdleSync(); Thread.sleep(500)
        val bmp: Bitmap = inst.uiAutomation.takeScreenshot() ?: return
        val dir = File(inst.targetContext.getExternalFilesDir(null), "screenshots").apply { mkdirs() }
        FileOutputStream(File(dir, "$name.png")).use { bmp.compress(Bitmap.CompressFormat.PNG, 90, it) }
    }

    private fun opened(test: (ActivityScenario<MainActivity>) -> Unit) {
        val graph = AppGraph.get(inst.targetContext)
        if (BibleSetup.firstBible(graph) == null) graph.onSaveThread { BibleSetup.importAndBind(graph, SamplePackage.files) { _, _ -> } }
        ActivityScenario.launch(MainActivity::class.java).use { s ->
            waitFor("study screen") { on(s) { it.study != null && it.study!!.width > 0 && it.study!!.page.pxPerMm > 0f } }
            on(s) { it.study!!.closeNotebook(); it.study!!.jumpTo(0, 1) }
            inst.waitForIdleSync()
            test(s)
        }
    }

    private fun notebook(s: ActivityScenario<MainActivity>) = on(s) { a -> a.study!!.bible.bag }.let { bag ->
        AppGraph.get(inst.targetContext).onSaveThread { st ->
            val now = System.currentTimeMillis()
            NotebookShelf.newDraft(st, bag, NotebookBinding(), now, Id::new).also { NotebookShelf.bind(st, it.id, now, Id::new) }
        }
    }

    @Test fun booksStayInSightAndEachOnItsOwnDivider() = opened { s ->
        val nb = notebook(s)
        val w = on(s) { a -> a.study!!.bag.openWorkshop() }
        val c = on(s) { a -> a.study!!.bag.workshopContents() }
        on(s) { w.showDivider(c.bibleDivider!!) }
        val bibles = on(s) { w.booksOn(w.divider).map { it.id } }
        assertTrue(bibles.isNotEmpty())
        assertFalse("BAG-18: a notebook doesn't stand with the Bibles", nb.id in bibles)
        assertTrue("BAG-18: it stands on the notebook divider", on(s) { w.booksOn(c.notebookDivider).any { it.id == nb.id } })

        // "+" and Undo come back to the Bibles, still standing there.
        val tabs = on(s) { a -> a.study!!.bag.workshopContents().liveDividers.associate { it.id to it.tabX } }
        on(s) { w.addDivider() }
        inst.waitForIdleSync()
        val x = on(s) { a -> a.study!!.bag.workshopContents().divider(w.divider!!)!!.tabX }
        assertTrue("the new tab at $x is on none of ${tabs.values}", tabs.values.all { abs(it - x) > 0.12f } || tabs.size > 6)
        shot("21-new-divider")
        on(s) { a -> AppGraph.get(a).workshop(a.study!!.bible.bag).undo() }
        inst.waitForIdleSync()
        assertEquals("back on the divider it was added from", c.bibleDivider, on(s) { w.divider })
        assertEquals(bibles, on(s) { w.booksOn(w.divider).map { it.id } })
        on(s) { a -> a.study!!.bag.closeWorkshop() }
    }

    @Test fun aHeldPassageNeverGoesUnsaid() = opened { s ->
        val nb = notebook(s)
        fun hold() = on(s) { a -> val st = a.study!!; st.inHand.startPendingRange(st.bible.id, "GEN", 1, 1, 1, 2, null) }
        hold()
        on(s) { a -> a.study!!.reading.openBook(1, 0.0) }
        assertNotNull("it stays in the hand in another book of the same Bible", on(s) { a -> a.study!!.inHand.pendingView })
        val said = on(s) { a -> a.study!!.inHand.putAwayCount }
        on(s) { a -> a.study!!.openNotebook(nb) }
        assertNull(on(s) { a -> a.study!!.inHand.pendingView })
        assertEquals("putting it away is said", said + 1, on(s) { a -> a.study!!.inHand.putAwayCount })
        on(s) { a -> a.study!!.closeNotebook() }
        assertEquals("nothing in the hand, nothing to say", said + 1, on(s) { a -> a.study!!.inHand.putAwayCount })
    }

    @Test fun everySettingShowsWithTheLargestText() = opened { s ->
        on(s) { a ->
            val big = a.createConfigurationContext(Configuration(a.resources.configuration).apply { fontScale = 2f })
            val card = SettingsCard(big, Ui.ThemeChoice.SYSTEM, false, {}, {}, {})
            val dp = big.resources.displayMetrics.density
            card.measure(View.MeasureSpec.makeMeasureSpec((440 * dp).toInt(), View.MeasureSpec.AT_MOST), View.MeasureSpec.makeMeasureSpec(0, View.MeasureSpec.UNSPECIFIED))
            card.layout(0, 0, card.measuredWidth, card.measuredHeight)
            val pills = ArrayList<TextView>()
            fun walk(v: View) { if (v is TextView && v.hasOnClickListeners()) pills += v; (v as? ViewGroup)?.let { g -> for (i in 0 until g.childCount) walk(g.getChildAt(i)) } }
            walk(card)
            assertTrue(pills.any { it.text == "Dark" })
            for (p in pills) {
                val need = p.paint.measureText(p.text.toString()) + p.paddingLeft + p.paddingRight
                assertTrue("\"${p.text}\" is ${p.width} of $need wide", p.width >= need - 1 || p.lineCount > 1)
                assertTrue("\"${p.text}\" is at least 48 dp", p.width >= 48 * dp - 1 && p.height >= 48 * dp - 1)
                val right = generateSequence(p as View) { v -> (v.parent as? View)?.takeIf { it !== card } }.sumOf { it.left } + p.width
                assertTrue("\"${p.text}\" ends inside the card", right <= card.width)
            }
        }
    }

    @Test fun theClockTakesItsColourFromThePaper() = opened { s ->
        fun icons(what: String, dark: Boolean, set: (MainActivity) -> Unit) {
            on(s) { a -> set(a); a.study!!.invalidate() }
            waitFor("$what: ${if (dark) "dark" else "light"} icons") { on(s) { a -> a.study!!.statusBar.darkIcons == dark } }
        }
        if (on(s) { a -> a.study!!.statusBar.barPx } == 0) return@opened
        val cream = on(s) { a -> a.study!!.page.paperArgb }
        val night = 0xFF20222B.toInt()
        try {
            icons("cream page", true) { it.study!!.marginPanel.close() }
            icons("night page", false) { it.study!!.page.paperArgb = night }
            // A dark margin beside a cream page: the wider one decides, and the other end is washed with it.
            icons("cream page, dark margin", true) { it.study!!.page.paperArgb = cream; it.study!!.margin.paperArgb = night; it.study!!.marginPanel.setSplit(0.35, collapsed = false) }
            waitFor("the wash") { on(s) { a -> a.study!!.statusBar.wash } != null }
            shot("22-status-bar-two-papers")
            icons("the workshop", !Ui.palette.dark) { it.study!!.bag.openWorkshop() }
            on(s) { it.study!!.bag.closeWorkshop() }
        } finally { on(s) { it.study!!.page.paperArgb = cream; it.study!!.margin.paperArgb = cream; it.study!!.marginPanel.close() } }
    }

    @Test fun screenReadersFindTheToolsTheBagAndTheWords() = opened { s ->
        inst.uiAutomation // an accessibility service is on while this is held
        val satchel = on(s) { a -> a.study!!.satchel.spoken.list().map { it.label } }
        assertEquals("Bag", satchel.first())
        assertTrue("$satchel", satchel.any { "pen" in it } && satchel.any { "highlighter" in it } && satchel.any { it.startsWith("Eraser") })

        // A double tap on a tool picks it up.
        val pen = on(s) { a -> a.study!!.satchel.spoken.run { list().filter { "pen, " in it.label && !it.selected && it.tappable }.last().also(::press) } }
        inst.waitForIdleSync()
        assertTrue(on(s) { a -> a.study!!.satchel.spoken.list().single { it.key == pen.key }.selected })

        // The page: each verse with its reference and words, and its cross references on a long press.
        val verse = on(s) { a -> a.study!!.pageWords.onBible.list().first { it.label.startsWith("Genesis 1:2. ") } }
        assertTrue(verse.label.length > "Genesis 1:2. ".length + 10)
        on(s) { verse.hold!!() }
        waitFor("the cross references") { on(s) { a -> a.study!!.xrefs.slip != null } }
        on(s) { a -> a.study!!.back() }

        // The same through Android's own calls, as a screen reader makes them.
        on(s) { a ->
            val page = a.study!!.page; val p = page.accessibilityNodeProvider
            val root = p.createAccessibilityNodeInfo(View.NO_ID)!!
            assertTrue(root.isScrollable && root.childCount > 3)
            val was = page.oy
            assertTrue(p.performAction(View.NO_ID, AccessibilityNodeInfo.ACTION_SCROLL_FORWARD, null))
            assertTrue(page.oy > was)
        }

        // The open bag: its dividers by name, and what lies on each.
        val bag = on(s) { a -> a.study!!.bag.openBag(animate = false) }
        waitFor("the bag drawn") { on(s) { bag.spoken.list().any { it.label == "Bibles divider" } } }
        assertEquals("behind the bag, nothing is offered", View.IMPORTANT_FOR_ACCESSIBILITY_NO_HIDE_DESCENDANTS, on(s) { a -> a.study!!.page.importantForAccessibility })
        on(s) { bag.spoken.run { press(list().first { it.label == "Bibles divider" }) } }
        waitFor("the Bible on it") { on(s) { bag.spoken.list().any { "Bible, open now" in it.label } } }
        val unnamed = on(s) { bag.spoken.list().filter { it.label.isBlank() || it.bounds.width() < 1f } }
        assertTrue(unnamed.isEmpty())
        on(s) { a -> a.study!!.bag.closeBag() }
        waitFor("the page to be offered again") { on(s) { a -> a.study!!.page.importantForAccessibility } == View.IMPORTANT_FOR_ACCESSIBILITY_YES }
    }
}
