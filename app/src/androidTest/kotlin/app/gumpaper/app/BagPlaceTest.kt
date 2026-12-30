package app.gumpaper.app

import android.os.SystemClock
import android.view.InputDevice
import android.view.MotionEvent
import android.view.View
import androidx.test.core.app.ActivityScenario
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import app.gumpaper.app.bag.BagFace
import app.gumpaper.app.bag.BookArt
import app.gumpaper.app.bag.WorkshopView
import app.gumpaper.app.create.BibleSetup
import app.gumpaper.app.graph.AppGraph
import app.gumpaper.app.study.StudyScreen
import app.gumpaper.core.Id
import app.gumpaper.core.bag.BagContents
import app.gumpaper.core.model.ContainerKind
import app.gumpaper.core.model.ToolType
import app.gumpaper.text.decor.Decor
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith

/**
 * What the owner found on 2026-12-30: the bag stays open where it was, tools come up out of a pocket,
 * the eraser has its size while decorating, and things on a cover are drawn a little to its middle.
 */
@RunWith(AndroidJUnit4::class)
class BagPlaceTest {
    private val inst = InstrumentationRegistry.getInstrumentation()

    private inner class Shop(val s: ActivityScenario<MainActivity>) {
        fun <T> study(f: StudyScreen.() -> T): T { var r: Result<T>? = null; s.onActivity { a -> r = runCatching { a.study!!.f() } }; return r!!.getOrThrow() }
        fun <T> w(f: WorkshopView.() -> T): T = study { bag.openWorkshop().f() }
        fun waitFor(what: String, cond: () -> Boolean) {
            val end = SystemClock.uptimeMillis() + 20_000
            while (SystemClock.uptimeMillis() < end) { if (cond()) return; Thread.sleep(50) }
            throw AssertionError("timed out waiting for $what")
        }
        fun tool(t: ToolType): BagContents.Item = w { workshop.contents.items.first { it.stationery.tool == t && it.stationery.trashedAt == null && it.stationery.keepsake == null } }

        /** A finger on [v] at [x], [y] of its own pixels. */
        fun finger(action: Int, x: Float, y: Float, v: StudyScreen.() -> View) = study {
            val now = SystemClock.uptimeMillis(); if (action == MotionEvent.ACTION_DOWN) downAt = now
            MotionEvent.obtain(downAt, now, action, x, y, 0).let { it.source = InputDevice.SOURCE_TOUCHSCREEN; v().dispatchTouchEvent(it); it.recycle() }
        }
        /** A finger's tap on the open bag, in face millimetres. */
        fun tap(x: Float, y: Float) {
            val at = w { onTable(x, y) }
            for (a in listOf(MotionEvent.ACTION_DOWN, MotionEvent.ACTION_UP)) finger(a, at[0], at[1]) { bag.workshop!!.tableView }
            Thread.sleep(500)
        }
    }
    private var downAt = 0L

    private fun opened(test: Shop.() -> Unit) {
        val graph = AppGraph.get(inst.targetContext)
        if (BibleSetup.firstBible(graph) == null) graph.onSaveThread { BibleSetup.importAndBind(graph, SamplePackage.files) { _, _ -> } }
        ActivityScenario.launch(MainActivity::class.java).use { s ->
            val shop = Shop(s)
            var up = false
            shop.waitFor("study screen") { s.onActivity { a -> up = (a.study?.width ?: 0) > 0 }; up }
            shop.waitFor("the worktable") { shop.w { width > 0 && tableView.width > 0 } }
            try { shop.test() } finally { shop.w { closeDecorBoard(); setDecorating(false) }; shop.study { bag.closeWorkshop() } }
        }
    }

    @Test fun theBagStaysOpenWhereItWas() = opened {
        val tapes = w { workshop.contents.liveDividers.first { it.icon == "tape" }.id }
        val ring = w { workshop.contents.containersOn(tapes).first { it.container.kind == ContainerKind.TAPE_RING }.container.id }
        fun there(what: String, divider: Id?, holder: Id?) { assertEquals("$what: its divider", tapes, divider); assertEquals("$what: what lay open", ring, holder) }
        w { showDivider(tapes); openContainer = ring }
        study { bag.backToBag() }; Thread.sleep(500)
        study { bag.openBagView!!.let { there("back in the bag", it.divider, it.openContainer) } }
        w { there("Edit bag", divider, openContainer) }
        w { setDecorating(true); there("Decorate", divider, openContainer) }
        w { decorateDivider(workshop.contents.divider(tapes)!!) }; Thread.sleep(400)
        assertNotNull(w { decorBoard })
        w { decorBoard!!.atHand.open().let { there("the bag up close", it.divider, it.openContainer) } }; Thread.sleep(400)
        w { closeDecorBoard() }; Thread.sleep(300)
        w { there("put back", divider, openContainer) }

        // Deleted meanwhile, nothing is open and the bag opens all the same.
        w { setDecorating(false); openContainer = null }
        val gone = w { makeContainer(ContainerKind.POCKET)!! }
        w { openContainer = gone }; study { bag.backToBag() }; Thread.sleep(400)
        w { workshop.trashContainer(gone); assertEquals(tapes, divider) }
        study { bag.closeWorkshop() }; Thread.sleep(200)
        assertNull(w { openContainer })
    }

    @Test fun toolsComeUpOutOfAPocket() = opened {
        val pens = w { workshop.contents.liveDividers.first { it.icon == "pen" }.id }
        w { showDivider(pens) }
        val pocket = w { makeContainer(ContainerKind.POCKET)!! }
        val copies = tool(ToolType.PEN).stationery.id.let { p -> List(3) { w { workshop.duplicate(p)!! } } }
        try {
            w { openContainer = null; copies.forEach { workshop.putIn(it, pocket) } }; Thread.sleep(500)
            val shut = w { front(pocket)!! }
            tap(shut.centerX(), shut.centerY())
            assertEquals("raised at a tap", pocket, w { openContainer })
            // Each lies apart, and is found by its tip over the pocket's panel.
            val found = w { copies.map { id ->
                val face = BagFace(art); val h = workshop.contents.container(pocket)!!
                val (x, y) = face.slotOf(workshop.contents, h, id, pocket)!!
                face.itemInOpen(workshop.contents, pens, pocket, x, maxOf(y + 90f, shut.top + 6f))?.stationery?.id
            } }
            assertEquals(copies, found)
            tap(shut.right - 2f, shut.bottom - 2f)
            assertNull("and down again", w { openContainer })
        } finally { w { workshop.trashContainer(pocket); copies.forEach { workshop.trash(it) } } }
    }

    @Test fun theEraserHasItsSizeWhileDecorating() = opened {
        w { setDecorating(true) }
        val eraser = w { workshop.contents.eraser!! }; val pen = w { workshop.contents.quickSlots.first { it.stationery.tool == ToolType.PEN } }
        w { takeUp(pen); takeUp(eraser) }
        assertNull("only taken in hand", w { eraserSizes })
        w { takeUp(eraser) }; Thread.sleep(200)
        assertTrue("its sizes at the second tap", w { eraserSizes!!.isShowing })
        w { eraserSizes!!.dismiss() }
    }

    @Test fun thingsAreDrawnToTheMiddleOfACover() = opened {
        val sticker = tool(ToolType.STICKER); val book = w { desk!!.covers().first() }; val id = book.book.id
        val was = w { Decor.decode(workshop.contents.decorOn(id), id) }
        val middle = (6.5 + BookArt.W - 1.5) / 2
        fun last() = w { Decor.decode(workshop.contents.decorOn(id), id).pieces.last().item }
        try {
            w { workshop.setDecor(id, Decor.NONE); decorateBook(book, spine = false) }; Thread.sleep(600)
            w { decorBoard!!.pick(sticker) }; Thread.sleep(300)
            val laid = last()
            /** Held, then carried to [x] from the left edge and [y] down. */
            fun carry(x: Double, y: Double) {
                val from = last().centre.let { c -> w { decorBoard!!.onScreen(c.x, c.y) } }; val to = w { decorBoard!!.onScreen(x, y) }
                finger(MotionEvent.ACTION_DOWN, from.first, from.second) { bag.workshop!!.decorBoard!! }; Thread.sleep(900)
                for (i in 1..20) { finger(MotionEvent.ACTION_MOVE, from.first + (to.first - from.first) * i / 20, from.second + (to.second - from.second) * i / 20) { bag.workshop!!.decorBoard!! }; Thread.sleep(16) }
                finger(MotionEvent.ACTION_UP, to.first, to.second) { bag.workshop!!.decorBoard!! }; Thread.sleep(300)
            }
            carry(middle + 12, 30.0)
            assertEquals("free away from the middle", middle + 12, last().centre.x, 2.0)
            assertEquals(laid.id, last().id)
            carry(middle + 0.6, 40.0)
            assertEquals("drawn to the middle", middle, last().centre.x, 0.01)
            assertEquals("only across", 40.0, last().centre.y, 2.0)
        } finally { w { closeDecorBoard(); workshop.setDecor(id, was) } }
    }
}
