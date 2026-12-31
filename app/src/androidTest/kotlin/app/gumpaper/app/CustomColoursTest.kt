package app.gumpaper.app

// Spec: UX-14, CREATE-08

import android.os.SystemClock
import android.view.MotionEvent
import android.view.View
import android.view.ViewGroup
import android.widget.TextView
import androidx.test.core.app.ActivityScenario
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import app.gumpaper.app.create.BibleSetup
import app.gumpaper.app.graph.AppGraph
import app.gumpaper.app.ui.ColourPicker
import app.gumpaper.core.model.Legible
import app.gumpaper.core.model.ToolType
import app.gumpaper.store.BibleShelf
import app.gumpaper.store.NotebookShelf
import app.gumpaper.store.StarterBag
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import java.io.File

/** Every place that offers colours can mix one of its own (UX-14), says when it can't be read, and lets one go again. */
@RunWith(AndroidJUnit4::class)
class CustomColoursTest {
    private val inst = InstrumentationRegistry.getInstrumentation()
    private val graph get() = AppGraph.get(inst.targetContext)
    private fun <T> on(s: ActivityScenario<MainActivity>, f: (MainActivity) -> T): T { var r: T? = null; s.onActivity { r = f(it) }; @Suppress("UNCHECKED_CAST") return r as T }
    private fun waitFor(what: String, timeoutMs: Long = 40_000, cond: () -> Boolean) {
        val end = SystemClock.uptimeMillis() + timeoutMs
        while (SystemClock.uptimeMillis() < end) { if (cond()) return; Thread.sleep(50) }
        throw AssertionError("timed out waiting for $what")
    }

    private fun shot(name: String) {
        inst.waitForIdleSync(); Thread.sleep(400)
        val b = inst.uiAutomation.takeScreenshot() ?: return
        val dir = File(inst.targetContext.getExternalFilesDir(null), "screenshots").apply { mkdirs() }
        File(dir, "$name.png").outputStream().use { b.compress(android.graphics.Bitmap.CompressFormat.PNG, 100, it) }
    }

    /** The tests after this one find no unbound book, and only the colours the bag started with. */
    @After fun asItWas() {
        graph.onSaveThread { s ->
            graph.saves.flush()
            s.bags().forEach { bag -> (BibleShelf.drafts(s, bag.id) + NotebookShelf.drafts(s, bag.id)).forEach { s.disposeBook(it.id) } }
        }
        val bag = BibleSetup.firstBible(graph)!!.bag
        inst.runOnMainSync { graph.workshop(bag).run { (contents.swatches - StarterBag.SWATCHES.toSet()).forEach(::removeSwatch) } }
    }

    private fun open(): ActivityScenario<MainActivity> {
        if (BibleSetup.firstBible(graph) == null) graph.onSaveThread { BibleSetup.importAndBind(graph, SamplePackage.files) { _, _ -> } }
        graph.onSaveThread { it.db.exec("DELETE FROM meta WHERE key LIKE 'study.notebook.%'") }
        return ActivityScenario.launch(MainActivity::class.java).also { s -> waitFor("study screen") { on(s) { it.study != null } } }
    }

    private fun find(v: View, ok: (View) -> Boolean): View? = if (ok(v)) v
        else (v as? ViewGroup)?.let { g -> (0 until g.childCount).firstNotNullOfOrNull { find(g.getChildAt(it), ok) } }
    private fun picker(root: View, name: String) = checkNotNull(find(root) { it is ColourPicker && it.grid.contentDescription == name }) { "no colours for $name" } as ColourPicker
    private fun press(root: View, words: String) = checkNotNull(find(root) { (it as? TextView)?.text?.toString() == words }) { "no $words" }.performClick()

    /** Mixes [argb] as the mixer does: by way of [through], then settled on. */
    private fun mix(p: ColourPicker, argb: Int, vararg through: Int) {
        p.mix.performClick(); assertNotNull("the mixer opens", p.mixer)
        val mixer = p.mixer as app.gumpaper.app.ui.ColourMixer
        through.forEach(mixer::show)
        mixer.show(argb)
        find(mixer) { it.contentDescription?.startsWith("Use this colour") == true }!!.performClick()
    }

    private fun touch(v: View, action: Int, x: Float, y: Float, from: Long) =
        MotionEvent.obtain(from, SystemClock.uptimeMillis(), action, x, y, 0).let { v.dispatchTouchEvent(it); it.recycle() }

    private fun tap(p: ColourPicker, argb: Int) = p.grid.middle(p.offered().indexOf(argb)).let { (x, y) ->
        val from = SystemClock.uptimeMillis(); touch(p.grid, MotionEvent.ACTION_DOWN, x, y, from); touch(p.grid, MotionEvent.ACTION_UP, x, y, from)
    }

    @Test fun paperOfAnyColourWarnsWhenItCantBeRead() = open().use { s ->
        on(s) { it.study!!.onNewBible!!.invoke() }
        waitFor("the sample") { on(s) { it.binding?.preview?.pages?.isNotEmpty() == true } }
        fun <T> b(f: app.gumpaper.app.create.BindingWorkshop.() -> T): T = on(s) { it.binding!!.f() }
        waitFor("every option") { b { runCatching { picker(this, "Chapter numbers") }.isSuccess } }
        val start = b { binding }
        assertEquals("nothing to warn of at first", View.GONE, b { hard.visibility })
        // By way of black, which turns the print light, and back to a middling green: the print is as it was.
        b { mix(picker(this, "Paper colour"), MIDDLING, 0xFF000000.toInt()) }
        assertEquals(MIDDLING, b { binding.paperArgb })
        assertEquals("passing a dark colour changes no print", start.bodyArgb, b { binding.bodyArgb })
        assertEquals(View.VISIBLE, b { hard.visibility })
        shot("180-hard-to-read")
        b { press(hard, "Fix the colours") }
        assertEquals(View.GONE, b { hard.visibility })
        assertTrue(b { Legible.reads(binding.bodyArgb, MIDDLING, Legible.WORDS) })
        assertEquals("the paper is as chosen", MIDDLING, b { binding.paperArgb })
        // Mixed once, offered for everything else.
        assertTrue(b { MIDDLING in picker(this, "Cover colour").offered() && MIDDLING in picker(this, "Text").offered() })
        shot("181-fixed")

        // Held, it can be taken out of the box; the paper keeps it. A colour of the place's own has no such menu.
        val from = SystemClock.uptimeMillis()
        val at = b { picker(this, "Paper colour").run { grid.middle(offered().indexOf(MIDDLING)) } }
        b { touch(picker(this, "Paper colour").grid, MotionEvent.ACTION_DOWN, at.first, at.second, from) }
        waitFor("the menu") { b { picker(this, "Paper colour").grid.menu != null } }
        shot("182-remove-a-colour")
        b { picker(this, "Paper colour").grid.run { touch(this, MotionEvent.ACTION_UP, at.first, at.second, from); press(menu!!.contentView, "Remove this colour") } }
        assertFalse(b { MIDDLING in picker(this, "Paper colour").offered() })
        assertFalse(MIDDLING in on(s) { graph.workshop(it.binding!!.draft.bag).contents.swatches })
        assertEquals(MIDDLING, b { binding.paperArgb })
        on(s) { it.binding!!.back() }
        waitFor("the Bible again") { on(s) { it.study != null } }
    }

    @Test fun rulingIsSoftAndWarnsWhenItIsLost() = open().use { s ->
        on(s) { a -> a.showNotebookBinding(a.study!!.bible) }
        waitFor("the sample") { on(s) { it.notebookBinding!!.preview.pxPerMm > 0f } }
        fun <T> n(f: app.gumpaper.app.create.NotebookWorkshop.() -> T): T = on(s) { it.notebookBinding!!.f() }
        waitFor("every option") { n { runCatching { picker(this, "Ruling colour") }.isSuccess } }
        n { change { it.copy(ruling = "lines") } }
        assertEquals(View.GONE, n { hard.visibility })
        n { mix(picker(this, "Ruling colour"), 0xFFF5F0D8.toInt()) }
        assertEquals("as soft as the others", 0x55, n { binding.rulingArgb ushr 24 })
        assertEquals(View.VISIBLE, n { hard.visibility })
        shot("183-lost-ruling")
        n { press(hard, "Fix the colours") }
        assertEquals(View.GONE, n { hard.visibility })
        assertTrue(n { Legible.reads(binding.rulingArgb, binding.paperArgb, Legible.RULING) })
        n { mix(picker(this, "Ruling colour"), 0xFFF5F0D8.toInt()); change { it.copy(ruling = "blank") } }
        assertEquals("blank paper has no ruling to lose", View.GONE, n { hard.visibility })
        on(s) { it.notebookBinding!!.back() }
        waitFor("the Bible again") { on(s) { it.study != null } }
    }

    @Test fun thingsInTheBagTakeAMixedColour() = open().use { s ->
        fun <T> w(f: app.gumpaper.app.bag.WorkshopView.() -> T): T = on(s) { it.study!!.bag.openWorkshop().f() }
        waitFor("the workshop") { w { width > 0 } }
        // The satchel, one undo step for the colour and none on the way there.
        w { openSatchelPicker() }; shot("184-satchel-colours")
        val was = w { satchelLook().argb }
        w { mix(picker(satchelPicker!!.contentView, "Satchel colour"), MIDDLING, 0xFF000000.toInt()) }
        shot("185-satchel-mixed")
        w { satchelPicker!!.dismiss() }
        assertEquals(MIDDLING, w { satchelLook().argb })
        w { openSatchelPicker(); tap(picker(satchelPicker!!.contentView, "Satchel colour"), was) }
        assertEquals("a tap picks one", was, w { satchelPicker!!.dismiss(); satchelLook().argb })
        // A label's ink.
        w { openLabelPad(workshop.contents.liveDividers[0].id, 0xFF7A4A2A.toInt()) }
        w { press(labelPad!!, "More colours") }; shot("186-label-colours")
        w { mix(picker(labelPad!!.colours!!.contentView, "Label ink colour"), 0xFF11AA99.toInt()) }
        assertEquals(0xFF11AA99.toInt(), w { labelPad!!.inkArgb })
        w { labelPad!!.colours!!.dismiss(); closeLabelPad() }
        assertNull(w { labelPad })
        // A pen's bench offers all of the box, and what was mixed elsewhere is in it.
        val pen = w { workshop.contents.items.first { it.stationery.tool == ToolType.PEN }.stationery.id }
        w { openBench(pen) }
        waitFor("the bench") { w { runCatching { picker(this, "Colour") }.isSuccess } }
        assertTrue(w { picker(this, "Colour").offered().containsAll(StarterBag.SWATCHES + MIDDLING) })
        w { picker(this, "Colour").openMixer(true) }; shot("187-pen-bench")
        w { closeBench() }; on(s) { it.study!!.bag.closeWorkshop() }
    }

    private companion object { const val MIDDLING = 0xFF7F9A80.toInt() }
}
