package app.gumpaper.app

// Spec: BAG-14, BAG-16, BAG-17, BAG-19, OBJECT-08, TAG-05, TOOL-02, TOOL-15, AC-52, SAFE-03

import android.graphics.Bitmap
import android.os.SystemClock
import android.view.InputDevice
import android.view.MotionEvent
import android.view.View
import android.view.ViewGroup
import android.widget.EditText
import androidx.test.core.app.ActivityScenario
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import app.gumpaper.app.bag.DecorBoard
import app.gumpaper.app.bag.SatchelView
import app.gumpaper.app.bag.StickerDesk
import app.gumpaper.app.bag.WorkshopView
import app.gumpaper.app.create.BibleSetup
import app.gumpaper.app.graph.AppGraph
import app.gumpaper.core.Id
import app.gumpaper.core.bag.BagContents
import app.gumpaper.core.bag.BagInk
import app.gumpaper.core.model.Inside
import app.gumpaper.core.model.StickerStart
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
 * Decorating the bag feels like writing in a notebook (owner, 2026-12-23): the satchel with its
 * eraser and the whole bag is there up close and on the sticker desk, clipping pockets, pockets and
 * pouches can be written on, and tape is pulled straight across the open bag.
 */
@RunWith(AndroidJUnit4::class)
class BagNotebookTest {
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

    /** The pen drawn through [at] (view pixels of what [v] gives), or tapped with one point. */
    private fun pen(s: ActivityScenario<MainActivity>, v: (MainActivity) -> View, at: List<Pair<Float, Float>>, tool: Int = MotionEvent.TOOL_TYPE_STYLUS) {
        val t0 = SystemClock.uptimeMillis()
        val all = if (at.size == 1) at + at else at
        all.forEachIndexed { i, (x, y) ->
            on(s) { a ->
                val p = arrayOf(MotionEvent.PointerProperties().apply { id = 0; toolType = tool })
                val c = arrayOf(MotionEvent.PointerCoords().apply { this.x = x; this.y = y; pressure = 0.6f; size = 0.01f })
                val action = when (i) { 0 -> MotionEvent.ACTION_DOWN; all.lastIndex -> MotionEvent.ACTION_UP; else -> MotionEvent.ACTION_MOVE }
                MotionEvent.obtain(t0, SystemClock.uptimeMillis(), action, 1, p, c, 0, 0, 1f, 1f, 0, 0, InputDevice.SOURCE_STYLUS, 0).let { e -> v(a).dispatchTouchEvent(e); e.recycle() }
            }
            Thread.sleep(8)
        }
        Thread.sleep(150)
    }
    private fun line(from: Pair<Float, Float>, to: Pair<Float, Float>, n: Int = 14) = (0..n).map { i -> from.first + (to.first - from.first) * i / n to from.second + (to.second - from.second) * i / n }

    /** A finger's tap on [id]'s loop on [satchel], within the view it hangs over. */
    private fun SatchelView.tapTool(id: Id) {
        val x = toolCentreX(id)!!; val t = SystemClock.uptimeMillis()
        for (action in listOf(MotionEvent.ACTION_DOWN, MotionEvent.ACTION_UP)) MotionEvent.obtain(t, t + 20, action, x, flapBottom - 4 * k, 0).let { dispatchTouchEvent(it); it.recycle() }
    }

    @Test fun writesRubsOutAndTapesTheBagLikeAPage() {
        val graph = AppGraph.get(inst.targetContext)
        if (BibleSetup.firstBible(graph) == null) graph.onSaveThread { BibleSetup.importAndBind(graph, SamplePackage.files) { _, _ -> } }
        graph.onSaveThread { s -> s.db.exec("DELETE FROM meta WHERE key LIKE 'study.notebook.%'") }
        val bible = BibleSetup.firstBible(graph)!!
        ActivityScenario.launch(MainActivity::class.java).use { s ->
            waitFor("study screen") { on(s) { it.study != null } }
            fun <T> w(f: WorkshopView.() -> T): T = on(s) { a -> a.study!!.bag.openWorkshop().f() }
            fun <T> board(f: DecorBoard.() -> T): T = w { decorBoard!!.f() }
            fun strokes(o: Id) = w { workshop.contents.label(o).strokes.size }
            fun things(o: Id) = w { Decor.decode(workshop.contents.decorOn(o), o).pieces }
            fun tool(t: ToolType): BagContents.Item = w { workshop.contents.items.first { it.stationery.tool == t && it.stationery.trashedAt == null && it.stationery.keepsake == null } }
            val eraser = w { workshop.contents.eraser!! }; val pen = tool(ToolType.PEN); val tape = tool(ToolType.TAPE)
            val spine = BagInk.spineOf(bible.id); val spineWas = w { workshop.contents.label(spine) }
            val books = w { workshop.contents.liveDividers.first { it.icon == "book" } }; val divider = w { workshop.contents.liveDividers.first { it.icon != "book" } }
            val face = BagInk.faceOf(divider.id); val faceWas = w { workshop.contents.label(face) }
            val coverWas = w { Decor.decode(workshop.contents.decorOn(bible.id), bible.id) to booksOn(books.id).firstOrNull { it.id == bible.id } }
            var made: Id? = null
            try {
                // Up close, the satchel hangs over what is decorated: its eraser rubs out, its buckle opens the bag.
                w { showDivider(books.id); decorateBook(desk!!.covers().first { it.book.id == bible.id }, spine = true) }; Thread.sleep(500)
                val from = strokes(spine)
                fun at(x: Double, y: Double) = board { onScreen(x, y) }
                pen(s, { it.study!!.bag.workshop!!.decorBoard!! }, line(at(7.0, 40.0), at(7.0, 60.0)))
                assertEquals("a spine is written on up close", from + 1, strokes(spine))
                board { atHand.satchel.tapTool(eraser.stationery.id) }
                assertEquals(eraser.stationery.id, board { writing!!.stationery.id })
                pen(s, { it.study!!.bag.workshop!!.decorBoard!! }, line(at(5.0, 50.0), at(9.0, 50.0)))
                assertEquals("cut in two by the eraser", from + 2, strokes(spine))
                shot("127-satchel-up-close")
                board { atHand.open() }; Thread.sleep(500); shot("128-bag-up-close")
                assertTrue("Back closes the bag first", board { back() }); Thread.sleep(400); assertNull(board { atHand.openBag }); assertNotNull(w { decorBoard })
                board { pick(tape) }
                pen(s, { it.study!!.bag.workshop!!.decorBoard!! }, line(at(1.0, 80.0), at(14.0, 80.0)))
                assertEquals(SurfaceKind.TAPE, things(spine).single().item.surface.kind)
                assertTrue("Back puts the tape away", board { back() }); assertNotNull(board { writing })
                // The pen's line goes over the tape, a heading stencil has nothing to do here.
                pen(s, { it.study!!.bag.workshop!!.decorBoard!! }, line(at(3.0, 80.0), at(12.0, 80.0)))
                assertEquals(1, things(spine).single().ink.strokes.size)
                w { closeDecorBoard() }

                // A clipping pocket takes a label, on the open bag and up close (TAG-05).
                val copy = w { showDivider(divider.id); workshop.duplicate(pen.stationery.id)!! }
                val pocket = w { makeKeepsake(copy)!! }; made = pocket; val home = w { workshop.contents.container(pocket)!!.place.divider }
                w { showDivider(home); setDecorating(true); hold(pen.stationery.id) }; Thread.sleep(300)
                val front = w { front(pocket)!! }
                w { penOnTable((0..12).map { floatArrayOf(front.right - 16f + it, front.bottom - 20f) }) }; Thread.sleep(200)
                assertEquals("written on the pocket", 1, strokes(pocket))
                w { penOnTable(listOf(floatArrayOf(front.right - 10f, front.bottom - 25f), floatArrayOf(front.right - 10f, front.bottom - 25f))) }; Thread.sleep(200)
                assertEquals("and dotted", 2, strokes(pocket))
                w { decorateDivider(workshop.contents.divider(home)!!) }; Thread.sleep(500)
                pen(s, { it.study!!.bag.workshop!!.decorBoard!! }, line(at(front.right - 15.0, front.bottom - 10.0), at(front.right - 5.0, front.bottom - 10.0)))
                assertEquals("up close too", 3, strokes(pocket))
                shot("129-pocket-written-on"); w { closeDecorBoard() }

                // Tape is pulled straight across the open bag, in one step, and stays in hand.
                w { showDivider(divider.id); hold(tape.stationery.id) }; Thread.sleep(300)
                val before = things(face).size
                w { penOnTable((0..20).map { floatArrayOf(60f + it * 4, 146f) }) }; Thread.sleep(200)
                assertEquals(before + 1, things(face).size); val strip = things(face).last().item
                assertEquals(SurfaceKind.TAPE, strip.surface.kind); assertEquals("as long as it was pulled", 80.0, strip.widthMm, 6.0)
                assertEquals(tape.stationery.id, w { heldTool()!!.stationery.id }); assertNull("not taken up close", w { decorBoard })
                shot("130-tape-on-the-bag")
                w { workshop.undo() }; assertEquals(before, things(face).size)
                // A finger's tap on what lies there brings it up close, picked out.
                w { workshop.redo() }; Thread.sleep(200)
                w { penOnTable(listOf(floatArrayOf(100f, 146f), floatArrayOf(100f, 146f)), finger = true) }; Thread.sleep(400)
                assertNotNull(w { decorBoard }); assertEquals(strip.id, board { gestures.host.selected })
                w { closeDecorBoard(); setDecorating(false) }

                // On a book that lies turned, tape follows the cover it is pulled across (BAG-03).
                w { showDivider(books.id); if (booksOn(books.id).first { it.id == bible.id }.cover.spineOut) workshop.placeBook(bible.id, booksOn(books.id).first { it.id == bible.id }.place, emptyList(), spineOut = false) }; Thread.sleep(200)
                w { turnBook(booksOn(books.id).first { it.id == bible.id }, 90f); setDecorating(true); hold(tape.stationery.id) }; Thread.sleep(300)
                val lying = w { booksOn(books.id).first { it.id == bible.id }.box }; val onCover = things(bible.id).size
                w { penOnTable((0..20).map { floatArrayOf(lying.left + 20f + it * 2, lying.top + 12f) }) }; Thread.sleep(200)
                assertEquals(onCover + 1, things(bible.id).size)
                val along = things(bible.id).last().item
                assertEquals("down the cover, as the book lies on its side", 0.0, Math.cos(Math.toRadians(along.rotDeg.toDouble())), 0.05)
                shot("132-tape-on-a-turned-book")
                w { setDecorating(false) }

                // Thrown away for good, a pocket takes its label along.
                w { workshop.trash(copy) }; Thread.sleep(100)
                w { workshop.dispose(workshop.contents.trashed().first { t -> t is BagContents.Trashed.Box && t.holder.container.id == pocket || t is BagContents.Trashed.Tool && t.item.stationery.id == copy }.id) }
                assertTrue(w { workshop.contents.label(pocket).isEmpty }); made = null
            } finally {
                w { closeDecorBoard(); setDecorating(false)
                    for (o in listOf(spine, face)) workshop.setDecor(o, Decor.NONE)
                    workshop.setLabel(spine, spineWas); workshop.setLabel(face, faceWas); workshop.setDecor(bible.id, coverWas.first)
                    coverWas.second?.let { workshop.placeBook(bible.id, it.place, emptyList(), it.cover.spineOut) }; made?.let { workshop.trashContainer(it) } }
                on(s) { a -> a.study!!.bag.closeWorkshop() }
            }
        }
    }

    private fun typingBox(v: View): EditText? {
        if (v is EditText) return v
        if (v is ViewGroup) for (i in 0 until v.childCount) typingBox(v.getChildAt(i))?.let { return it }
        return null
    }

    @Test fun drawsAStickerWithTheWholeBagAtHand() {
        val graph = AppGraph.get(inst.targetContext)
        if (BibleSetup.firstBible(graph) == null) graph.onSaveThread { BibleSetup.importAndBind(graph, SamplePackage.files) { _, _ -> } }
        graph.onSaveThread { s -> s.db.exec("DELETE FROM meta WHERE key LIKE 'study.notebook.%'") }
        ActivityScenario.launch(MainActivity::class.java).use { s ->
            waitFor("study screen") { on(s) { it.study != null } }
            fun <T> w(f: WorkshopView.() -> T): T = on(s) { a -> a.study!!.bag.openWorkshop().f() }
            w { drawSticker() }; Thread.sleep(500)
            fun <T> desk(f: StickerDesk.() -> T): T = w { stickerDesk!!.f() }
            val sheet = { a: MainActivity -> a.study!!.bag.workshop!!.stickerDesk!!.board as View }
            fun draw(from: Pair<Double, Double>, to: Pair<Double, Double>) = desk { board.onScreen(from.first, from.second) to board.onScreen(to.first, to.second) }.let { (p, q) -> pen(s, sheet, line(p, q)) }
            fun lines() = desk { card.label(card.id).strokes.size }
            fun stuck() = desk { Decor.decode(card.laid(card.id), card.id).pieces }
            val here = w { workshop.contents.items.filter { it.stationery.trashedAt == null && it.stationery.keepsake == null } }; val was = here.map { it.stationery.id }.toSet()
            var made: Id? = null
            try {
                desk { board.pick(here.first { it.stationery.tool == ToolType.PEN }) }
                draw(15.0 to 30.0, 45.0 to 30.0); assertEquals(1, lines())
                w { stickerDesk!!.board.atHand.satchel.tapTool(workshop.contents.eraser!!.stationery.id) }
                draw(30.0 to 25.0, 30.0 to 35.0); assertEquals("cut in two by the eraser", 2, lines())
                shot("131-sticker-desk-eraser")
                desk { card.undo() }; assertEquals("one undo", 1, lines())
                desk { board.atHand.open() }; Thread.sleep(500)
                assertTrue(w { back() }); assertNotNull("Back only closed the bag", w { stickerDesk })
                desk { board.pick(here.first { it.stationery.tool == ToolType.HIGHLIGHTER }) }
                draw(15.0 to 40.0, 45.0 to 40.0); assertEquals(2, lines())

                // TOOL-15: from a shape, with tape and typed words, all of it part of the sticker.
                desk { card.plan(card.plan.copy(start = StickerStart.LABEL, borderArgb = BORDER), done = true); board.pick(here.first { it.stationery.tool == ToolType.TAPE }) }
                draw(6.0 to 22.0, 20.0 to 22.0); assertEquals(SurfaceKind.TAPE, stuck().single().item.surface.kind)
                desk { board.begin() }; Thread.sleep(300)
                desk { typingBox(board.editor!!)!!.setText("Grace"); board.finishTyping() }
                assertEquals("tape and words", 2, stuck().size)
                Thread.sleep(500); shot("132-sticker-desk-label")
                desk { make() }; waitFor("the sticker") { w { padBench != null } }
                val item = w { workshop.contents.items.single { it.stationery.tool == ToolType.STICKER && it.stationery.id !in was } }; made = item.stationery.id
                val look = w { padBench!!.made.look }
                assertEquals(BORDER, look.borderArgb); assertEquals(Inside.BORDER, look.inside); assertNotNull(look.cut)
                shot("133-sticker-made")
            } finally { made?.let { id -> w { workshop.trash(id) } } }
            w { closeBench() }; on(s) { a -> a.study!!.bag.closeWorkshop() }
        }
    }

    private companion object { const val BORDER = 0xFFF2D04A.toInt() }
}
