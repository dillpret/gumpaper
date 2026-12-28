package app.gumpaper.app

// Spec: SCOPE-12, WU-34, CTRL-01, UX-12

import android.os.SystemClock
import android.view.View
import android.view.ViewGroup
import android.widget.TextView
import androidx.test.core.app.ActivityScenario
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import app.gumpaper.app.create.BibleSetup
import app.gumpaper.app.graph.AppGraph
import app.gumpaper.app.guide.GuidePages
import app.gumpaper.app.guide.GuidePictures
import app.gumpaper.app.guide.GuideView
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith

/** The help guide opens from its question mark, shows every page, and closes back to the same place. */
@RunWith(AndroidJUnit4::class)
class HelpGuideTest {
    private val inst = InstrumentationRegistry.getInstrumentation()

    @Before fun aBible() {
        val graph = AppGraph.get(inst.targetContext)
        if (BibleSetup.firstBible(graph) == null) graph.onSaveThread { BibleSetup.importAndBind(graph, SamplePackage.files) { _, _ -> } }
    }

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

    private fun find(root: View?, test: (View) -> Boolean): View? {
        if (root == null || root.visibility != View.VISIBLE) return null
        if (test(root)) return root
        return (root as? ViewGroup)?.let { g -> (0 until g.childCount).firstNotNullOfOrNull { find(g.getChildAt(it), test) } }
    }

    private fun tap(root: View?, name: String) = find(root) { it.hasOnClickListeners() && (it.contentDescription?.toString() == name || (it as? TextView)?.text?.toString() == name) }.let { assertNotNull("'$name' is there", it); it!!.performClick() }

    private fun says(root: View?, text: String) = find(root) { (it as? TextView)?.text?.toString() == text } != null

    @Test fun opensFromStudyAndGoesBackToTheSamePlace() {
        ActivityScenario.launch(MainActivity::class.java).use { s ->
            waitFor("the study screen") { on(s) { a -> a.study != null && a.study!!.width > 0 && a.study!!.page.pxPerMm > 0f } }
            GuideView.lastPage = null
            val before = on(s) { a -> a.study!!.page.let { Triple(it.ox, it.oy, it.pxPerMm) } }
            on(s) { a -> tap(a.study, "Help guide") }
            val guide = on(s) { a -> a.study!!.guide!! }
            assertEquals("it starts with the top of the screen", "top", guide.page)
            for (p in GuidePages.all) {
                on(s) { tap(guide, p.tab) }
                inst.waitForIdleSync()
                assertEquals(p.key, on(s) { guide.page })
                assertTrue("${p.key} has its title", on(s) { says(guide, p.title) })
                for (panel in p.panels) for (pt in panel.points) assertTrue("${p.key} explains ${pt.name}", on(s) { says(guide, pt.name) && says(guide, pt.text) })
                for (panel in p.panels) if (p.steps) assertTrue("${p.key} says: ${panel.caption}", on(s) { says(guide, panel.caption) })
                for (w in p.words) assertTrue("${w.word} is explained", on(s) { says(guide, w.word) && says(guide, w.meaning) })
            }
            on(s) { tap(guide, "Close") }
            assertNull("Close puts it away", on(s) { a -> a.study!!.guide })
            // Opened again it is where he left off reading, and Android's Back closes only the guide.
            on(s) { a -> tap(a.study, "Help guide") }
            assertEquals("words", on(s) { a -> a.study!!.guide!!.page })
            on(s) { a -> a.study!!.back() }
            assertNull("Back puts it away", on(s) { a -> a.study!!.guide })
            assertEquals("the page has not moved", before, on(s) { a -> a.study!!.page.let { Triple(it.ox, it.oy, it.pxPerMm) } })
            GuideView.lastPage = null
        }
    }

    @Test fun opensFromTheBagWorkshopAndGoesBackThere() {
        ActivityScenario.launch(MainActivity::class.java).use { s ->
            waitFor("the study screen") { on(s) { a -> a.study != null && a.study!!.width > 0 } }
            val workshop = on(s) { a -> a.study!!.bag.openWorkshop(); a.study!!.bag.workshop!! }
            inst.waitForIdleSync()
            for (close in listOf<(MainActivity) -> Unit>({ tap(it.study!!.guide, "Close") }, { it.study!!.back(); Unit })) {
                on(s) { tap(workshop, "Help guide") }
                assertEquals("it opens at the workshop's own page", "workshop", on(s) { a -> a.study!!.guide!!.page })
                on(s) { a -> close(a) }
                assertNull(on(s) { a -> a.study!!.guide })
                assertSame("the same workshop is still open", workshop, on(s) { a -> a.study!!.bag.workshop })
            }
            on(s) { a -> a.study!!.bag.closeWorkshop() }
        }
    }

    /** The pictures are part of the app, and each has a place for every number and ring drawn on it. */
    @Test fun everyPictureIsThereInLightAndDark() {
        for (dark in listOf(false, true)) {
            val pictures = GuidePictures(inst.targetContext, dark)
            for ((name, marks) in GuidePages.pictures) {
                val info = pictures.info(name)
                assertNotNull("$name (dark $dark) has been taken: run ./gradlew :app:refreshGuidePictures", info)
                assertTrue("$name (dark $dark) knows where $marks are, not only ${info!!.marks.keys}", info.marks.keys.containsAll(marks))
                val b = pictures.load(name)
                assertNotNull("$name (dark $dark) opens", b)
                assertEquals("$name is as wide as its list says", info.width, b!!.width); assertEquals(info.height, b.height)
            }
        }
    }
}
