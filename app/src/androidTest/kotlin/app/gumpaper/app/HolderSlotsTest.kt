package app.gumpaper.app

// Spec: BAG-06, BAG-08, BAG-21, NAV-11, AC-53

import android.graphics.Bitmap
import android.os.SystemClock
import android.view.InputDevice
import android.view.MotionEvent
import android.view.View
import androidx.test.core.app.ActivityScenario
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import app.gumpaper.app.bag.CoverFlap
import app.gumpaper.app.bag.WorkshopView
import app.gumpaper.app.create.BibleSetup
import app.gumpaper.app.graph.AppGraph
import app.gumpaper.app.study.StudyScreen
import app.gumpaper.app.ui.SpokenParts
import app.gumpaper.core.Id
import app.gumpaper.core.bag.BagContents
import app.gumpaper.core.model.ContainerKind
import app.gumpaper.core.model.ToolType
import java.io.File
import java.io.FileOutputStream
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith

/** Pouches, rolls, sticker books, tape rings and type cases in the quick slots (WU-41, BAG-21): put there, opened and picked from. */
@RunWith(AndroidJUnit4::class)
class HolderSlotsTest {
    private val inst = InstrumentationRegistry.getInstrumentation()

    private inner class Shop(val s: ActivityScenario<MainActivity>) {
        fun <T> study(f: StudyScreen.() -> T): T { var r: Result<T>? = null; s.onActivity { a -> r = runCatching { a.study!!.f() } }; return r!!.getOrThrow() }
        fun <T> w(f: WorkshopView.() -> T): T = study { bag.openWorkshop().f() }
        val contents: BagContents get() = study { bag.workshopContents() }
        fun waitFor(what: String, cond: () -> Boolean) {
            val end = SystemClock.uptimeMillis() + 20_000
            while (SystemClock.uptimeMillis() < end) { if (cond()) return; Thread.sleep(50) }
            throw AssertionError("timed out waiting for $what")
        }
        fun first(k: ContainerKind) = study { bag.workshopContents().containers.first { it.container.kind == k } }

        fun tap(x: Float, y: Float, v: StudyScreen.() -> View) = study {
            val now = SystemClock.uptimeMillis()
            for (a in listOf(MotionEvent.ACTION_DOWN, MotionEvent.ACTION_UP)) MotionEvent.obtain(now, now, a, x, y, 0).let { it.source = InputDevice.SOURCE_TOUCHSCREEN; v().dispatchTouchEvent(it); it.recycle() }
        }
        /** Presses the part a screen reader calls [key], as a finger would. */
        fun press(spoken: StudyScreen.() -> SpokenParts, key: Any) { study { spoken().run { press(list().first { it.key == key }) } }; Thread.sleep(500) }
        fun slot(id: Id) = press({ satchel.spoken }, id)
        val open get() = study { bag.slotHolder.view }
        fun shot(name: String) {
            inst.waitForIdleSync(); Thread.sleep(600)
            val bmp: Bitmap = inst.uiAutomation.takeScreenshot() ?: return
            val dir = File(inst.targetContext.getExternalFilesDir(null), "screenshots").apply { mkdirs() }
            FileOutputStream(File(dir, "$name.png")).use { bmp.compress(Bitmap.CompressFormat.PNG, 90, it) }
        }
    }

    private fun opened(test: Shop.() -> Unit) {
        val graph = AppGraph.get(inst.targetContext)
        if (BibleSetup.firstBible(graph) == null) graph.onSaveThread { BibleSetup.importAndBind(graph, SamplePackage.files) { _, _ -> } }
        ActivityScenario.launch(MainActivity::class.java).use { s ->
            val shop = Shop(s)
            var up = false
            shop.waitFor("study screen") { s.onActivity { a -> up = (a.study?.width ?: 0) > 0 }; up }
            // The bag is put back as it was, for the other tests.
            var steps = 0; val count = { steps++; Unit }
            shop.w { workshop.addListener(count) }
            try { shop.test() } finally {
                shop.study { bag.slotHolder.close(); bag.closeBag(); hand.selectPen() }
                shop.w { workshop.removeListener(count); repeat(steps) { workshop.undo() } }
                shop.study { bag.closeWorkshop() }
            }
        }
    }

    private val kinds = listOf(ContainerKind.STICKER_BOOK, ContainerKind.PEN_ROLL, ContainerKind.TAPE_RING, ContainerKind.TYPE_CASE)

    /** Leaves the eraser, one tool and one of every kind of holder in the quick slots, the last a pouch of highlighters. */
    private fun Shop.fill(): Id = w {
        val c = workshop.contents
        c.quickSlots.filter { it != c.eraser }.drop(1).forEach { workshop.toggleQuickSlot(it.id) }
        for (k in kinds) assertTrue("$k", workshop.toggleQuickSlot(c.containers.first { it.container.kind == k }.id))
        val pouch = makeContainer(ContainerKind.POUCH)!!
        c.inkTools().filter { it.stationery.tool == ToolType.HIGHLIGHTER && it.stationery.keepsake == null && !c.inQuickSlot(it.id) }.take(3).forEach { workshop.putIn(it.id, pouch) }
        assertTrue(workshop.toggleQuickSlot(pouch)); openContainer = null
        pouch
    }

    /** AC-53, and a pen out of a pouch. */
    @Test fun aHolderOpensUnderTheFlap() = opened {
        val pouch = fill(); study { bag.closeWorkshop() }; Thread.sleep(400)
        shot("110-slots-holders")
        val book = first(ContainerKind.STICKER_BOOK).id
        for (k in kinds + ContainerKind.POUCH) {
            val h = if (k == ContainerKind.POUCH) pouch else first(k).id
            slot(h); assertEquals(k.name, h, open!!.holder)
            shot("111-open-${k.code}")
        }
        // Tapped again it closes, and so it does on Back and at a tap outside, which leaves no mark.
        slot(pouch); assertNull(open)
        slot(pouch); study { back() }; assertNull("Back closes it", open)
        val undo = study { doc.history.canUndo }
        slot(pouch); study { bag.slotHolder.view!!.let { it.width / 2f to it.height - 4f } }.let { (x, y) -> tap(x, y) { bag.slotHolder.view!! } }
        assertNull("a tap outside closes it", open); assertEquals(undo, study { doc.history.canUndo })

        val pen = contents.itemsIn(pouch).last().id
        slot(pouch); press({ bag.slotHolder.view!!.spoken }, pen)
        assertNull("picking closes it", open); assertEquals("in hand", pen, study { satchel.chosen })
        assertNull("the bag never opened", study { bag.openBagView })
        // With one holder open, another slot is one tap away.
        slot(pouch); val sticker = contents.itemsIn(book).first().id
        slot(book); assertEquals(book, open!!.holder)
        press({ bag.slotHolder.view!!.spoken }, sticker)
        assertNull(open); assertNotNull("the sticker is over the page to be placed", study { pictures.placeBar })
        shot("112-sticker-to-place")
        assertEquals("the pen is still in hand", pen, study { satchel.chosen })
        study { back() }
    }

    /** In the workshop a holder is dragged in and out like a tool, and opens over any divider. */
    @Test fun aHolderIsDraggedInAndOut() = opened {
        w { workshop.contents.run { quickSlots.filter { it != eraser }.drop(2).forEach { workshop.toggleQuickSlot(it.id) } } }
        waitFor("the worktable") { w { width > 0 && tableView.width > 0 } }
        val ring = first(ContainerKind.TAPE_RING); val rolls = contents.itemsIn(ring.id).map { it.id }
        val hinge = WorkshopView.HINGE
        w { showDivider(ring.place.divider) }; Thread.sleep(300)
        fun drag(x0: Float, y0: Float, x1: Float, y1: Float) { w { dragOnTable(floatArrayOf(x0, y0), floatArrayOf(x1, y1)) }; Thread.sleep(400) }
        drag(ring.place.xMm.toFloat() + 12f, ring.place.yMm.toFloat() + 40f, CoverFlap.slotX(1), hinge - 5f)
        assertEquals("in the second slot", ring.id, contents.onFlap[1].id)
        shot("113-workshop-slot")
        // Over another divider it opens under the flap.
        val other = contents.liveDividers.first { it.id != ring.place.divider }.id
        w { showDivider(other) }
        w { onTable(CoverFlap.slotX(1), hinge - 5f) }.let { tap(it[0], it[1]) { bag.workshop!!.tableView } }; Thread.sleep(500)
        assertEquals(ring.id, w { openContainer })
        shot("114-workshop-open")
        w { openContainer = null }; Thread.sleep(400)
        // Dragged down off the flap it lies there with everything in it.
        drag(CoverFlap.slotX(1), hinge - 5f, 120f, 60f)
        assertTrue(!contents.inQuickSlot(ring.id)); assertEquals(other, contents.container(ring.id)!!.place.divider)
        assertEquals(rolls, contents.itemsIn(ring.id).map { it.id }); assertTrue(contents.itemsIn(ring.id).all { it.place.divider == other })
        shot("115-workshop-out")
    }

    /** In the open bag it opens over the divider that shows. */
    @Test fun aHolderOpensInTheBag() = opened {
        fill(); study { bag.closeWorkshop(); bag.openBag(animate = false) }; Thread.sleep(500)
        val case = first(ContainerKind.TYPE_CASE).id
        press({ bag.openBagView!!.spoken }, "slot" to case)
        assertEquals(case, study { bag.openBagView!!.openContainer }); shot("116-bag-open")
        val style = contents.itemsIn(case).first().id
        press({ bag.openBagView!!.spoken }, style)
        assertNull(study { bag.openBagView }); assertEquals(style, study { hand.letterStyle })
    }
}
