package app.gumpaper.app

// Spec: CLIP-01, CLIP-11, XREF-07, BIBLE-08, BIBLE-09, BIBLE-10, AC-22, AC-24, AC-35

import android.graphics.Bitmap
import android.graphics.RectF
import android.os.SystemClock
import android.view.View
import android.view.ViewGroup
import android.widget.TextView
import androidx.test.core.app.ActivityScenario
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import app.gumpaper.app.create.BibleSetup
import app.gumpaper.app.graph.AppGraph
import app.gumpaper.app.study.StudyScreen
import app.gumpaper.core.Id
import app.gumpaper.core.model.Book
import app.gumpaper.core.model.ScriptureClip
import app.gumpaper.store.BibleShelf
import app.gumpaper.store.NotebookShelf
import app.gumpaper.store.Settings
import app.gumpaper.text.layout.NotebookBinding
import java.io.File
import java.io.FileOutputStream
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith

/**
 * Two Bibles in one bag: a passage comes from the default one unless the other is chosen, keeps the
 * copy it was cut from, and keeps its words while that copy is in the wastebasket and after it is
 * thrown away.
 */
@RunWith(AndroidJUnit4::class)
class SeveralBiblesTest {
    private val inst = InstrumentationRegistry.getInstrumentation()

    private fun <T> on(s: ActivityScenario<MainActivity>, f: (MainActivity) -> T): T {
        var r: Result<T>? = null
        s.onActivity { a -> r = runCatching { f(a) } }
        return r!!.getOrThrow()
    }

    private fun waitFor(what: String, cond: () -> Boolean) {
        val end = SystemClock.uptimeMillis() + 20_000
        while (SystemClock.uptimeMillis() < end) { if (cond()) return; Thread.sleep(50) }
        throw AssertionError("timed out waiting for $what")
    }

    private fun shot(name: String) {
        inst.waitForIdleSync(); Thread.sleep(700)
        val bmp: Bitmap = inst.uiAutomation.takeScreenshot() ?: return
        val dir = File(inst.targetContext.getExternalFilesDir(null), "screenshots").apply { mkdirs() }
        FileOutputStream(File(dir, "$name.png")).use { bmp.compress(Bitmap.CompressFormat.PNG, 90, it) }
    }

    private fun all(root: View?, out: MutableList<View> = ArrayList()): List<View> {
        if (root == null) return out
        out += root
        if (root is ViewGroup) for (i in 0 until root.childCount) all(root.getChildAt(i), out)
        return out
    }

    private fun tap(s: ActivityScenario<MainActivity>, words: String) = on(s) { a ->
        (all(a.study!!.picker.view).firstOrNull { it is TextView && it.text.toString() == words && it.hasOnClickListeners() } ?: throw AssertionError("no '$words' in the picker")).performClick()
    }

    /** Places Psalm 2:1-2 in the open notebook, from the Bible [chosen] names in the picker, or the one it starts on. */
    private fun place(s: ActivityScenario<MainActivity>, chosen: String?): ScriptureClip {
        val had = on(s) { a -> a.study!!.notebook!!.view.clips.values.flatten().map { it.id } }
        on(s) { a -> a.study!!.inHand.openClipPicker() }
        if (chosen != null) on(s) { a ->
            val pills = all(a.study!!.picker.view).filter { it.contentDescription?.startsWith("From ") == true }
            (pills.firstOrNull { it.contentDescription == chosen } ?: throw AssertionError("no '$chosen' among ${pills.map { it.contentDescription }}")).performClick()
        }
        shot("39c-two-bibles-picker")
        for (t in listOf("Psalms", "2", "1", "2")) tap(s, t)
        fun new() = on(s) { a -> a.study!!.notebook!!.view.clips.values.flatten().filter { it.id !in had } }
        waitFor("the passage on the page") { new().size == 1 }
        return new().single()
    }

    private fun words(study: StudyScreen, c: ScriptureClip) = study.page.clipPainter!!.art.layout(c)!!.runs.joinToString(" ") { it.text }

    @Test fun aPassageKeepsTheBibleItCameFrom() {
        val graph = AppGraph.get(inst.targetContext)
        if (BibleSetup.firstBible(graph) == null) graph.onSaveThread { BibleSetup.importAndBind(graph, SamplePackage.files) { _, _ -> } }
        val first = BibleSetup.firstBible(graph)!!
        val now = System.currentTimeMillis()
        val second: Book = graph.onSaveThread { BibleSetup.importAndBind(graph, SamplePackage.files) { _, _ -> } }
        val book = graph.onSaveThread { st ->
            // The second is the one open, the first the default.
            st.setMeta(Settings.LAST_BIBLE, second.id.toString()); BibleShelf.setDefaultBible(st, first.bag, first.id)
            NotebookShelf.newDraft(st, first.bag, NotebookBinding(), now, Id::new).also { NotebookShelf.bind(st, it.id, now, Id::new) }
        }
        val number = BibleShelf.bibles(graph.reader, first.bag).indexOfFirst { it.id == second.id } + 1
        try {
            ActivityScenario.launch(MainActivity::class.java).use { s ->
                waitFor("the second Bible") { on(s) { a -> a.study?.let { it.bible.id == second.id && it.page.pxPerMm > 0f } == true } }
                on(s) { a -> a.study!!.openNotebook(book) }
                waitFor("the notebook") { on(s) { a -> a.study!!.notebook?.view?.let { it.pxPerMm > 0f && it.tiles.busy == 0 } == true } }

                // AC-22: the default Bible, though the other is open. AC-24: the other when it is chosen.
                val fromDefault = place(s, null)
                assertEquals("the default Bible", first.id, fromDefault.sourceBook)
                val label = on(s) { a ->
                    a.study!!.inHand.openClipPicker()
                    all(a.study!!.picker.view).mapNotNull { it.contentDescription?.toString() }.filter { it.startsWith("From ") }
                }
                assertEquals(BibleShelf.bibles(graph.reader, first.bag).size, label.size)
                val chosen = place(s, label[number - 1])
                assertEquals("the chosen Bible", second.id, chosen.sourceBook)
                val said = on(s) { a -> words(a.study!!, chosen) }
                assertTrue(said.isNotBlank())
                waitFor("saved") { graph.reader.clipById(chosen.id) != null && graph.reader.clipById(fromDefault.id) != null }
                assertEquals(second.id, graph.reader.clipById(chosen.id)!!.sourceBook)

                // AC-35: from the first Bible, the second goes to the wastebasket.
                graph.onSaveThread { it.setMeta(Settings.LAST_BIBLE, first.id.toString()) }
                on(s) { a -> a.openStudy(first) }
                waitFor("the first Bible") { on(s) { a -> a.study!!.let { it.bible.id == first.id && it.page.pxPerMm > 0f } } }
                assertEquals("the delete warning counts it", 1, BibleShelf.clippingsElsewhere(graph.reader, second.id))
                assertTrue(graph.onSaveThread { BibleShelf.trash(it, second, null, now) })
                on(s) { a -> a.study!!.openNotebook(book) }
                waitFor("the notebook again") { on(s) { a -> a.study!!.notebook?.view?.let { it.pxPerMm > 0f && it.clips.values.flatten().size == 2 } == true } }
                fun link() = on(s) { a -> a.study!!.links.xrefBible(chosen) }
                assertEquals("it keeps its words", said, on(s) { a -> words(a.study!!, chosen) })
                on(s) { a -> a.study!!.links.showPassage(chosen) }
                assertTrue("its link leads nowhere for now", on(s) { a -> a.study!!.let { it.bible.id == first.id && it.notebook != null } })
                assertEquals(first.id, link().first)
                assertTrue("the slip says so: ${link().second}", link().second!!.startsWith("From your default Bible"))
                on(s) { a -> a.study!!.xrefs.openXref(first.id, "PSA", 2, 1, RectF(400f, 400f, 440f, 440f), 420f, lightsPage = false, notice = link().second) }
                shot("39d-trashed-bible-reference")
                on(s) { a -> a.study!!.back() }

                // Put back, its link works again.
                graph.onSaveThread { BibleShelf.restore(it, second.id) }
                assertEquals(second.id to null, link())

                // Thrown away for good, the clipping stays as text with its reference.
                graph.onSaveThread { st -> BibleShelf.trash(st, second, null, now); BibleShelf.dispose(st, st.books(first.bag).single { it.id == second.id }) }
                assertTrue(graph.reader.books(first.bag).none { it.id == second.id })
                on(s) { a -> a.openStudy(first); a.study!!.openNotebook(book) }
                waitFor("the notebook once more") { on(s) { a -> a.study!!.notebook?.view?.let { it.pxPerMm > 0f && it.tiles.busy == 0 && it.clips.values.flatten().size == 2 } == true } }
                val left = on(s) { a -> a.study!!.notebook!!.view.clips.values.flatten().single { it.id == chosen.id } }
                assertEquals("it still says the same", said, on(s) { a -> words(a.study!!, left) })
                assertEquals(first.id, link().first)
                shot("39e-thrown-away-bible")
            }
        } finally {
            Thread.sleep(1800)
            graph.onSaveThread { st ->
                graph.saves.flush()
                st.db.exec("DELETE FROM meta WHERE key LIKE 'study.position.%' OR key LIKE 'study.notebook.%' OR key LIKE 'bible.ghost.%' OR key LIKE 'bible.default.%'")
                st.setMeta(Settings.LAST_BIBLE, first.id.toString())
                st.disposeBook(book.id)
                if (st.books(first.bag).any { it.id == second.id }) st.disposeBook(second.id)
            }
        }
        assertNotNull(BibleSetup.firstBible(graph)); assertNull(graph.reader.books(first.bag).firstOrNull { it.id == second.id })
    }
}
