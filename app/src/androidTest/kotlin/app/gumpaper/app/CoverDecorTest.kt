package app.gumpaper.app

// Spec: BAG-14, BAG-17, BAG-19, OBJECT-01, OBJECT-07, OBJECT-10, OBJECT-13, OBJECT-14, TAG-14, TAG-15, SAVE-01

import android.graphics.Bitmap
import android.graphics.Canvas
import android.os.SystemClock
import android.view.InputDevice
import android.view.MotionEvent
import androidx.test.core.app.ActivityScenario
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import app.gumpaper.app.bag.BookArt
import app.gumpaper.app.bag.DecorArt
import app.gumpaper.app.bag.DecorBoard
import app.gumpaper.app.bag.WorkshopView
import app.gumpaper.core.Id
import app.gumpaper.core.bag.BagInk
import app.gumpaper.core.bag.LabelInk
import app.gumpaper.core.model.Book
import app.gumpaper.core.model.Sheet
import app.gumpaper.core.model.SurfaceKind
import app.gumpaper.core.model.ToolType
import app.gumpaper.text.decor.Decor
import java.io.File
import java.io.FileOutputStream
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith

/**
 * Stickers, tape and photos on a Bible's cover and spine, the flap and a divider: laid, taped and
 * moved together, written on and rubbed out there, and a Keepsake sticker that marks the book.
 */
@RunWith(AndroidJUnit4::class)
class CoverDecorTest {
    private val inst = InstrumentationRegistry.getInstrumentation()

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

    private fun shot(name: String) {
        inst.waitForIdleSync(); Thread.sleep(600)
        val bmp = inst.uiAutomation.takeScreenshot() ?: return
        val dir = File(inst.targetContext.getExternalFilesDir(null), "screenshots").apply { mkdirs() }
        FileOutputStream(File(dir, "$name.png")).use { bmp.compress(Bitmap.CompressFormat.PNG, 90, it) }
    }

    /** A finger (or the [pen]) dragged on the board between two points of what is decorated, in its millimetres, held first for [holdMs]. */
    private fun drag(s: ActivityScenario<MainActivity>, x0: Double, y0: Double, x1: Double, y1: Double, holdMs: Long = 0, pen: Boolean = false) {
        val t0 = SystemClock.uptimeMillis()
        fun send(action: Int, f: Double) = on(s) { a ->
            val b = a.study!!.bag.workshop!!.decorBoard!!; val (x, y) = b.onScreen(x0 + (x1 - x0) * f, y0 + (y1 - y0) * f)
            val p = arrayOf(MotionEvent.PointerProperties().apply { id = 0; toolType = if (pen) MotionEvent.TOOL_TYPE_STYLUS else MotionEvent.TOOL_TYPE_FINGER })
            val c = arrayOf(MotionEvent.PointerCoords().apply { this.x = x; this.y = y; pressure = 0.5f; size = 0.01f; touchMajor = 12f; touchMinor = 12f })
            MotionEvent.obtain(t0, SystemClock.uptimeMillis(), action, 1, p, c, 0, 0, 1f, 1f, 0, 0, InputDevice.SOURCE_TOUCHSCREEN, 0).let { e -> b.dispatchTouchEvent(e); e.recycle() }
        }
        send(MotionEvent.ACTION_DOWN, 0.0); if (holdMs > 0) Thread.sleep(holdMs)
        for (i in 1..12) { send(MotionEvent.ACTION_MOVE, i / 12.0); Thread.sleep(12) }
        send(MotionEvent.ACTION_UP, 1.0); Thread.sleep(250)
    }

    private fun photo(): Bitmap = Bitmap.createBitmap(600, 400, Bitmap.Config.ARGB_8888).also { Canvas(it).run { drawColor(0xFF4C86C6.toInt()); clipRect(0, 250, 600, 400); drawColor(0xFF5B7F4E.toInt()) } }

    @Test fun decoratesABookItsSpineTheFlapAndADivider() {
        val graph = AppGraph.get(inst.targetContext)
        if (BibleSetup.firstBible(graph) == null) graph.onSaveThread { BibleSetup.importAndBind(graph, SamplePackage.files) { _, _ -> } }
        graph.onSaveThread { s -> s.db.exec("DELETE FROM meta WHERE key LIKE 'study.notebook.%'") }
        val bible: Book = BibleSetup.firstBible(graph)!!
        ActivityScenario.launch(MainActivity::class.java).use { s ->
            waitFor("study screen") { on(s) { it.study != null } }
            fun <T> w(f: WorkshopView.() -> T): T = on(s) { a -> a.study!!.bag.openWorkshop().f() }
            fun <T> board(f: DecorBoard.() -> T): T = w { decorBoard!!.f() }
            fun things(on: Id) = w { DecorArt.decor(on, workshop.contents.decorOn(on)).pieces }
            fun items(t: ToolType) = w { workshop.contents.items.filter { it.stationery.tool == t && it.stationery.trashedAt == null && it.stationery.keepsake == null } }
            val tape = items(ToolType.TAPE)[0]; val sticker = items(ToolType.STICKER)[0]
            val flap = bible.bag; val spine = BagInk.spineOf(bible.id); val divider = w { workshop.contents.liveDividers.first { it.icon != "book" } }; val face = BagInk.faceOf(divider.id)
            val inkBefore = w { workshop.contents.label(bible.id) }; val nameBefore = w { workshop.contents.label(flap) }
            w { showDivider(workshop.contents.liveDividers.first { it.icon == "book" }.id) }; Thread.sleep(400)
            // A Keepsake made from a sticker that fits on the photo, to mark the book with (TAG-14).
            val tool = w { workshop.duplicate(workshop.contents.items.first { i -> i.stationery.tool == ToolType.STICKER && i.stationery.keepsake == null && (graph.reader.look(i.stationery.style!!) as Sheet).size.let { it.width > 2 * it.height } }.stationery.id)!! }
            val keepsake = w { makeKeepsake(tool)!! }
            val marked = w { workshop.contents.item(tool)!! }
            try {
                val picture = graph.pictures.keepBitmap(bible.bag, photo(), System.currentTimeMillis())
                w { decorateBook(desk!!.covers().first { it.book.id == bible.id }, spine = false) }; Thread.sleep(600)
                board { lay(picture) }; Thread.sleep(200)
                board { lay(marked, 21.0, 55.0) }; Thread.sleep(200)
                assertEquals(listOf(SurfaceKind.PHOTO, SurfaceKind.STICKER), things(bible.id).map { it.item.surface.kind })
                assertEquals("the sticker counts for its Keepsake", keepsake, things(bible.id)[1].item.keepsake)
                shot("120-cover")

                // A photo takes along what is stuck on it, in one step (OBJECT-13).
                fun places() = things(bible.id).associate { it.id to it.item.centre.y }
                val p = things(bible.id)[0].item; val from = places(); val corner = p.area().let { it.minX + 1.5 to it.maxY - 1.5 }
                drag(s, corner.first, corner.second, corner.first, corner.second + 20, holdMs = 700)
                for ((id, y) in places()) assertEquals("came along", from.getValue(id) + 20, y, 1.5)
                w { workshop.undo() }; assertEquals("one step", from, places())
                // Taped to the cover it stays put (OBJECT-12).
                board { lay(tape) }
                drag(s, 9.0, p.area().minY - 1, 33.0, p.area().minY - 1, pen = true); board { back() }
                assertEquals(SurfaceKind.TAPE, things(bible.id).last().item.surface.kind)
                drag(s, corner.first, corner.second, corner.first, corner.second + 20, holdMs = 700)
                assertEquals("held down", from, places().filterKeys { it in from })
                shot("121-cover-taped")
                w { closeDecorBoard() }

                // Ink goes on what is on top, and the eraser reaches it there (OBJECT-01, OBJECT-07).
                w { showDivider(workshop.contents.liveDividers.first { it.icon == "book" }.id); setDecorating(true); hold(workshop.contents.items.first { it.stationery.tool == ToolType.PEN }.stationery.id) }; Thread.sleep(300)
                fun line(y: Double, eraser: Boolean) = w {
                    val at = BookArt.spots(desk!!.covers() + desk!!.notebooks(), raise = false)[desk!!.covers().indexOfFirst { it.book.id == bible.id }]
                    penOnTable((0..24).map { floatArrayOf(at.left + 8f + it, at.top + y.toFloat()) }, eraser = eraser)
                }
                val low = things(bible.id).first { it.id == p.id }.item.area().maxY - 1.5
                line(low, eraser = false); Thread.sleep(300)
                assertEquals("on the photo", 1, things(bible.id).first { it.id == p.id }.ink.strokes.size)
                shot("122-ink-on-cover")
                line(low, eraser = true); Thread.sleep(300)
                assertEquals("rubbed out", 0, things(bible.id).first { it.id == p.id }.ink.strokes.size)
                w { setDecorating(false) }

                // The spine, the flap and a divider take them too, but never count for a Keepsake (TAG-15).
                w { decorateBook(desk!!.covers().first { it.book.id == bible.id }, spine = true) }; Thread.sleep(500)
                board { lay(marked) }; shot("123-spine"); w { closeDecorBoard() }
                val b = things(spine).single().item; assertTrue("fits the spine", b.widthMm * b.scale <= BookArt.SPINE_W); assertNull(b.keepsake)
                w { showDivider(divider.id); decorateDivider(divider) }; Thread.sleep(500)
                board { lay(picture); lay(sticker) }; shot("124-divider"); w { closeDecorBoard() }
                assertEquals(2, things(face).size)
                val name = LabelInk(listOf(LabelInk.Stroke(0xFFF6EEDC.toInt(), 1.1f, floatArrayOf(6f, 5f, 30f, 12f, 54f, 5f))))
                w { workshop.setLabel(flap, name); decorateFlap() }; Thread.sleep(500); board { lay(sticker) }
                assertEquals(1, things(flap).size)

                // Up close the flap is written on, and so is what lies there (BAG-17, OBJECT-01).
                fun label() = w { workshop.contents.label(flap) }
                fun onSticker() = things(flap).single().ink.strokes.size
                val area = things(flap).single().item.area(); val mid = (area.minY + area.maxY) / 2; val pen = items(ToolType.PEN)[0]
                board { write(pen) }
                drag(s, area.minX + 3, mid, area.maxX - 3, mid, pen = true)
                assertEquals("on the sticker", 1, onSticker())
                assertEquals("the name is left as it was", LabelInk.Space.STRIP, label().space)
                drag(s, 5.0, 20.0, 20.0, 20.0, pen = true)
                assertEquals("on the flap, beside the name", 2, label().strokes.size); assertEquals(1, onSticker())
                shot("125-flap")
                board { write(w { workshop.contents.eraser!! }) }
                drag(s, area.minX + 1, mid, area.maxX - 1, mid, pen = true)
                assertEquals("rubbed out", 0, onSticker()); assertEquals(2, label().strokes.size)
                w { workshop.undo() }; assertEquals("one step", 1, onSticker())
                w { closeDecorBoard() }
                // With ink straight on the flap, more is written there too: the label strip would start over.
                w { writeOnFlap() }; Thread.sleep(300)
                assertNull(w { labelPad }); assertNotNull(board { writing })
                w { closeDecorBoard() }; assertEquals(2, label().strokes.size)

                // Saved, and the picture stays while a cover shows it.
                val saved = graph.onSaveThread { graph.saves.flush(); it.labels(bible.bag) }
                for (o in listOf(bible.id, spine, face, flap)) assertEquals(things(o).map { it.id }, Decor.decode(saved[BagInk.decorOf(o)], o).pieces.map { it.id })
                assertNotNull(graph.pictures.size(bible.bag, picture.hash))

                // The whole cover is one clipping in the Keepsake's collection.
                on(s) { a -> a.study!!.bag.closeWorkshop(); a.study!!.collections.openCollection(keepsake) }
                waitFor("collection") { on(s) { a -> a.study!!.collections.collection.let { it?.loaded == true && it.grid.settled } } }
                assertEquals(listOf(bible.id), on(s) { a -> a.study!!.collections.collection!!.grid.results.map { it.book.id } })
                shot("126-cover-in-collection"); on(s) { a -> a.study!!.collections.closeCollection() }
            } finally {
                // Bare again for the tests that follow.
                w { closeDecorBoard(); setDecorating(false)
                    for (o in listOf(bible.id, spine, face, flap)) workshop.setDecor(o, Decor.NONE)
                    workshop.disposeTakenOff(workshop.takenOff(listOf(bible.id)))
                    workshop.setLabel(bible.id, inkBefore); workshop.setLabel(flap, nameBefore); workshop.trash(tool) }
                on(s) { a -> a.study!!.bag.closeWorkshop() }
            }
        }
    }
}
