package app.gumpaper.app

// Spec: UX-16, UX-17, SAFE-17, BAG-11, EXPORT-04

import android.app.AlertDialog
import android.view.View
import android.view.ViewGroup
import android.widget.TextView
import androidx.test.core.app.ActivityScenario
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import app.gumpaper.app.create.BibleSetup
import app.gumpaper.app.graph.AppGraph
import app.gumpaper.app.settings.WipeData
import app.gumpaper.core.model.ToolType
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith

/** The words on small controls: how screens are left, the settings card, the wastebasket, the eraser slider and sharing a chapter. */
@RunWith(AndroidJUnit4::class)
class ScreenWordsTest {
    private val inst = InstrumentationRegistry.getInstrumentation()

    private fun <T> on(s: ActivityScenario<MainActivity>, f: (MainActivity) -> T): T {
        var r: Result<T>? = null
        s.onActivity { a -> r = runCatching { f(a) } }
        return r!!.getOrThrow()
    }

    /** Every word shown under [v], top to bottom. */
    private fun words(v: View?): List<String> = when {
        v == null || v.visibility != View.VISIBLE -> emptyList()
        v is TextView -> listOf(v.text.toString()).filter { it.isNotBlank() }
        v is ViewGroup -> (0 until v.childCount).flatMap { words(v.getChildAt(it)) }
        else -> emptyList()
    }

    private fun button(v: View?, word: String): View? = when {
        v is TextView && v.text.toString() == word && v.hasOnClickListeners() -> v
        v is ViewGroup -> (0 until v.childCount).firstNotNullOfOrNull { button(v.getChildAt(it), word) }
        else -> null
    }

    @Test fun smallControlsSayWhatTheyDo() {
        val graph = AppGraph.get(inst.targetContext)
        if (BibleSetup.firstBible(graph) == null) graph.onSaveThread { BibleSetup.importAndBind(graph, SamplePackage.files) { _, _ -> } }
        ActivityScenario.launch(MainActivity::class.java).use { s ->
            inst.waitForIdleSync(); Thread.sleep(1500)
            // BAG-11: the slider has its name in words.
            on(s) { a -> a.study!!.hand.offerEraserSizes(); assertTrue(words(a.study!!.hand.eraserPopup!!.contentView).contains("Eraser size")); a.study!!.hand.eraserPopup!!.dismiss() }
            // EXPORT-04: margin notes come along unless turned off; UX-16: Close leaves.
            on(s) { a ->
                val st = a.study!!; st.sharing.openBibleExport(); val card = st.sharing.exportCard!!
                button(card, "✓ With margin notes")!!.performClick()
                assertNotNull("one tap turns them off", button(card, "With margin notes"))
                button(card, "Close")!!.performClick(); assertNull(st.sharing.exportCard)
            }
            val made = on(s) { a ->
                val w = a.study!!.bag.openWorkshop()
                // UX-17: crash logs and testing are the last thing on the card, under one heading.
                w.openSettings()
                val said = words(w.settings!!.contentView); w.settings!!.dismiss()
                assertTrue(said.contains("Light or dark controls"))
                assertEquals(listOf("Open crash logs", "Make a test copy with heavy data", "Wipe all data"), said.takeLast(3))
                // Wiping asks first. (Going through with it would end this test's own process.)
                WipeData.confirm(a).let { ask ->
                    assertEquals("Wipe everything", ask.getButton(AlertDialog.BUTTON_POSITIVE).text.toString())
                    ask.getButton(AlertDialog.BUTTON_NEGATIVE).performClick()
                }
                assertEquals(1, said.count { it == "Crash logs and testing" })
                // UX-16: Cancel beside Done drops what was written.
                val before = w.workshop.contents.label(w.workshop.bag)
                val pad = w.openLabelPad(w.workshop.bag, 0xFF7A4A2A.toInt()); pad.write(4f, 4f, 20f, 8f)
                assertTrue(words(pad).contains("Done"))
                button(pad, "Cancel")!!.performClick()
                assertNull(w.labelPad); assertEquals(before, w.workshop.contents.label(w.workshop.bag))
                val pen = w.workshop.contents.items.first { it.stationery.tool == ToolType.PENCIL }.stationery.id
                w.workshop.trash(pen); pen
            }
            inst.waitForIdleSync()
            // SAFE-17, UX-16: every choice in the wastebasket is a word.
            on(s) { a ->
                val basket = a.study!!.bag.workshop!!.openWastebasket()
                val said = words(basket)
                for (word in listOf("Empty wastebasket", "Close", "Put back", "Throw away")) assertTrue(word, said.contains(word))
                button(basket, "Close")!!.performClick()
                a.study!!.bag.workshop!!.workshop.restore(made)
                button(a.study!!.bag.workshop!!, "Done")!!.performClick()
                assertNull(a.study!!.bag.workshop)
            }
        }
    }
}
