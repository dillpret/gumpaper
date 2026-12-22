package app.gumpaper.store

// Spec: TOOL-05, BAG-02, BAG-17

import app.gumpaper.core.Id
import app.gumpaper.core.bag.BagInk
import app.gumpaper.core.bag.LabelInk
import app.gumpaper.core.edit.Edit
import app.gumpaper.core.edit.EditCodec
import app.gumpaper.core.edit.Op
import app.gumpaper.core.model.Bag
import java.io.File
import java.nio.file.Files
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNull
import kotlin.test.assertTrue

class LabelTest {
    private val dir: File = Files.createTempDirectory("gp-label").toFile()
    private val t = 1_765_000_000_000L

    private class ManualScheduler : Scheduler {
        val queue = ArrayList<() -> Unit>()
        override fun schedule(delayMs: Long, task: () -> Unit) { queue += task }
        fun runAll() { while (queue.isNotEmpty()) queue.removeAt(0)() }
    }

    private fun word(x0: Float) = LabelInk.Stroke(0xFF1F2A44.toInt(), 0.6f, floatArrayOf(x0, 5f, x0 + 4f, 15f, x0 + 8f, 5f))

    /** LETTER-01, BAG-03: lettering and how a book stands are kept beside its ink, one undo step each. */
    @Test fun letteringAndStandingAreUndoableAndSaved() {
        val path = File(dir, "letters.db").path
        val db = JdbcDb(path)
        Schema.migrator.migrate(db) { error("fresh") }
        val store = Store(db)
        val bag = Bag(Id.new(), t).also(store::insertBag)
        StarterBag.seedIfEmpty(store, bag.id, Id::new, t)
        val sched = ManualScheduler(); val saves = SaveQueue(store, sched)
        val w = Workshop.load(store, bag.id, saves) { store.internStyle(it, Id.new()) }
        val book = Id.new(); val spine = BagInk.spineOf(book)
        w.setLabel(book, LabelInk.EMPTY.plus(word(4f)))
        w.setLetters(book, byteArrayOf(1, 2)); w.setLetters(spine, byteArrayOf(3)); w.standSpineOut(book, true)
        assertTrue(w.contents.spineOut(book)); assertEquals(1, w.contents.label(book).strokes.size, "its ink is its own")
        w.undo(); assertTrue(!w.contents.spineOut(book)); assertEquals(3, w.contents.lettersOn(spine)!![0])
        w.undo(); assertNull(w.contents.lettersOn(spine)); w.redo(); w.redo()
        sched.runAll()
        val again = Workshop.load(Store(JdbcDb(path)), bag.id, saves) { error("read only") }.contents
        assertTrue(again.spineOut(book)); assertEquals(listOf<Byte>(1, 2), again.lettersOn(book)!!.toList()); assertEquals(1, again.lettersOn(spine)!!.size)
        assertEquals(7, (BagInk.ofBook(book) + BagInk.ofDivider(book)).toSet().size, "every key its own")
    }

    @Test fun labelsAreDrawnUndoableSavedAndGoWithTheirOwner() {
        val path = File(dir, "l.db").path
        val db = JdbcDb(path)
        Schema.migrator.migrate(db) { error("fresh") }
        val store = Store(db)
        val bag = Bag(Id.new(), t).also(store::insertBag)
        StarterBag.seedIfEmpty(store, bag.id, Id::new, t)
        val sched = ManualScheduler()
        val saves = SaveQueue(store, sched)
        val w = Workshop.load(store, bag.id, saves) { store.internStyle(it, Id.new()) }
        val divider = w.contents.liveDividers[2].id
        val pen = w.contents.itemsOn(divider).first().stationery.id

        w.setLabel(divider, LabelInk.EMPTY.plus(word(4f)).plus(word(20f)))
        w.setLabel(pen, LabelInk.EMPTY.plus(word(4f)))
        w.setLabel(bag.id, LabelInk.EMPTY.plus(word(30f)))
        assertEquals(2, w.contents.label(divider).strokes.size)
        // Erasing one word leaves the other; wiping everything removes the label.
        w.setLabel(divider, w.contents.label(divider).erase(22f, 10f, 1f))
        assertEquals(1, w.contents.label(divider).strokes.size)
        w.undo()
        assertEquals(2, w.contents.label(divider).strokes.size, "undo brings the erased word back")
        w.setLabel(pen, LabelInk.EMPTY)
        assertNull(w.contents.labelBytes(pen))
        w.undo()

        sched.runAll()
        val again = Workshop.load(Store(JdbcDb(path)), bag.id, saves) { error("read only") }
        assertEquals(2, again.contents.label(divider).strokes.size)
        assertEquals(1, again.contents.label(pen).strokes.size)
        assertEquals(1, again.contents.label(bag.id).strokes.size, "the flap label identifies the bag")
        val xy = again.contents.label(divider).strokes[1].xy
        assertEquals(24f, xy[2], 0.01f)

        // Throwing the tool away throws its label away too.
        w.trash(pen); w.dispose(pen)
        sched.runAll()
        assertNull(Store(JdbcDb(path)).labels(bag.id)[pen])
    }

    @Test fun labelOpsRoundTripTheUndoLog() {
        val ink = LabelInk.EMPTY.plus(word(1f)).encode()
        val e = Edit(Id.new(), Id.new(), listOf(Op.SetLabel(Id.new(), Id.new(), null, ink)))
        val back = EditCodec.decode(EditCodec.encode(e)).ops.single() as Op.SetLabel
        assertNull(back.from)
        assertTrue(ink.contentEquals(back.to!!))
        assertTrue(ink.contentEquals((back.inverse() as Op.SetLabel).from!!))
    }
}
