package app.gumpaper.app

// Spec: BAG-02, BAG-03, BAG-04, BAG-16, BAG-20

import android.graphics.Bitmap
import android.os.SystemClock
import androidx.test.core.app.ActivityScenario
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import app.gumpaper.app.bag.BagFace
import app.gumpaper.app.create.BibleSetup
import app.gumpaper.app.graph.AppGraph
import app.gumpaper.core.Id
import app.gumpaper.core.model.ContainerKind
import app.gumpaper.core.model.Place
import app.gumpaper.core.model.SurfaceKind
import app.gumpaper.store.NotebookShelf
import app.gumpaper.text.layout.NotebookBinding
import java.io.File
import java.io.FileOutputStream
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith

/**
 * Bibles and notebooks are moved and turned like anything else in the bag, and lie under what is
 * opened over them (owner, tablet check of 2026-12-23).
 */
@RunWith(AndroidJUnit4::class)
class BooksInBagTest {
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

    @Test fun booksMoveTurnAndChangeDividers() = opened { s ->
        val nb = notebook(s)
        val w = on(s) { a -> a.study!!.bag.openWorkshop() }
        val c = on(s) { _ -> w.workshop.contents }
        val home = on(s) { _ -> c.notebookDivider!! }
        fun book() = w.booksOn(w.divider).first { it.id == nb.id }
        try {
            on(s) { _ -> w.showDivider(home) }; Thread.sleep(300)
            val from = on(s) { _ -> book().place }
            on(s) { _ -> w.dragOnTable(floatArrayOf(from.xMm.toFloat(), 80f), floatArrayOf(from.xMm.toFloat() + 60f, 88f)) }; Thread.sleep(300)
            val moved = on(s) { _ -> book().place }
            assertEquals(from.xMm + 60, moved.xMm, 3.0); assertEquals(from.yMm + 8, moved.yMm, 3.0)

            // A second finger turns it, and it is still picked up and written on where it is drawn.
            on(s) { _ -> w.dragOnTable(floatArrayOf(moved.xMm.toFloat(), 80f), floatArrayOf(moved.xMm.toFloat(), 80f - 6f), turnDeg = 30f) }; Thread.sleep(300)
            assertEquals(30f, on(s) { _ -> book().place.rotDeg }, 1f)
            shot("130-turned-book")
            val box = on(s) { _ -> book().box }
            assertTrue("inside the divider: $box", box.left >= -0.1f && box.top >= -0.1f && box.right <= BagFace.FACE_W + 0.1f && box.bottom <= BagFace.FACE_H + 0.1f)
            on(s) { _ -> w.setDecorating(true) }
            val before = on(s) { _ -> c.label(nb.id).strokes.size }
            on(s) { _ -> w.penOnTable((0..20).map { floatArrayOf(box.centerX() - 10f + it, box.centerY()) }) }; Thread.sleep(300)
            assertEquals("on its cover", before + 1, on(s) { _ -> c.label(nb.id).strokes.size })
            val ink = on(s) { _ -> c.label(nb.id).strokes.last().xy }
            assertTrue("along the cover's own slant", ink[ink.size - 1] < ink[1])
            on(s) { _ -> w.setDecorating(false) }
            assertTrue("taken along by undo", on(s) { _ -> w.workshop.undo() })

            // Onto another divider's tab, it goes there.
            val other = on(s) { _ -> c.liveDividers.first { it.id != home && it.icon != "book" } }
            val tab = floatArrayOf((BagFace.FACE_W - BagFace.TAB_W).toFloat() * other.tabX + BagFace.TAB_W.toFloat() / 2, -5f)
            on(s) { _ -> w.dragOnTable(floatArrayOf(box.centerX(), box.centerY()), tab) }; Thread.sleep(300)
            assertFalse(on(s) { _ -> w.booksOn(home).any { it.id == nb.id } })
            on(s) { _ -> w.showDivider(other.id) }; Thread.sleep(200)
            assertEquals("as it was turned", 30f, on(s) { _ -> book().place.rotDeg }, 1f)
            shot("131-on-another-divider")
            on(s) { _ -> w.workshop.undo() }; Thread.sleep(200)
            assertTrue("one step back", on(s) { _ -> w.booksOn(home).any { it.id == nb.id } })
        } finally {
            on(s) { a -> w.setDecorating(false); a.study!!.bag.closeWorkshop(); a.study!!.desk.trashNotebook(nb) }
            // Disposed, not just trashed: other tests count the books in the wastebasket.
            AppGraph.get(inst.targetContext).onSaveThread { it.disposeBook(nb.id) }
        }
    }

    @Test fun whatIsOpenedLiesOverTheBooks() = opened { s ->
        val w = on(s) { a -> a.study!!.bag.openWorkshop() }
        val c = on(s) { _ -> w.workshop.contents }
        val on = on(s) { _ -> c.bibleDivider!! }
        val book = on(s) { _ -> w.showDivider(on); w.booksOn(on).first() }
        val holder = on(s) { _ -> c.containers.first { it.container.kind == ContainerKind.STICKER_BOOK } }
        val home = holder.place
        try {
            // The sticker book, shut, clear of the Bible; open, its pages run over it.
            on(s) { _ -> w.workshop.move(holder.container.id, Place(on, 60.0, 30.0)) }
            on(s) { _ -> w.workshop.placeBook(book.id, Place(on, 180.0, 30.0), listOf(book.id to book.place)) }; Thread.sleep(200)
            shot("132-sticker-book-shut")
            on(s) { _ -> w.openContainer = holder.container.id }; Thread.sleep(500)
            shot("133-sticker-book-over-bible")
            // A press on the pages over the Bible takes a sticker or shuts the book; it never gives the Bible.
            val said = on(s) { _ -> w.spoken.list() }
            val sticker = said.last { p -> c.item((p.key as? Id) ?: return@last false)?.place?.container == holder.container.id }
            val bible = on(s) { _ -> w.booksOn(on).first { it.id == book.id }.place }
            on(s) { _ -> w.dragOnTable(floatArrayOf(180f, 60f), floatArrayOf(180f, 100f)) }; Thread.sleep(300)
            assertEquals("the Bible under the pages stays", bible, on(s) { _ -> w.booksOn(on).first { it.id == book.id }.place })
            on(s) { a -> w.openContainer = null; a.study!!.bag.closeWorkshop() }
            // The same in the open bag in study.
            on(s) { a -> a.study!!.bag.run { openBagView ?: openBag(animate = false) }.run { divider = on; openContainer = holder.container.id; invalidate() } }
            waitFor("the bag") { on(s) { a -> a.study!!.bag.openBagView!!.spoken.list().any { it.key == sticker.key } } }
            shot("134-over-bible-in-study")
            on(s) { a -> a.study!!.bag.openBagView!!.spoken.run { press(list().first { it.key == sticker.key }) } }; Thread.sleep(300)
            assertEquals("the sticker is in hand over the page, not the Bible open", SurfaceKind.STICKER, on(s) { a -> a.study!!.pictures.placingLayer()?.pending?.surface?.kind })
            on(s) { a -> a.study!!.back() }
        } finally {
            on(s) { a ->
                a.study!!.bag.closeBag()
                val o = a.study!!.bag.openWorkshop().workshop
                o.contents.container(holder.container.id)?.let { h -> if (h.place != home) o.move(h.container.id, home) }
                o.placeBook(book.id, book.place, emptyList()); a.study!!.bag.closeWorkshop()
            }
        }
    }
}
