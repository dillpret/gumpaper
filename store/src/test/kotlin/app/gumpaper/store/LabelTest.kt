package app.gumpaper.store

// Spec: TOOL-05, BAG-02, BAG-17

import app.gumpaper.core.Id
import app.gumpaper.core.MmSize
import app.gumpaper.core.bag.BagInk
import app.gumpaper.core.bag.Kept
import app.gumpaper.core.bag.KeptOn
import app.gumpaper.core.bag.LabelInk
import app.gumpaper.core.edit.Edit
import app.gumpaper.core.edit.EditCodec
import app.gumpaper.core.edit.Op
import app.gumpaper.core.model.Bag
import app.gumpaper.core.model.ObjectLook
import app.gumpaper.core.model.Picture
import app.gumpaper.core.model.Place
import app.gumpaper.core.model.SurfaceKind
import app.gumpaper.text.decor.Decor
import java.io.File
import java.nio.file.Files
import kotlin.test.Test
import kotlin.test.assertContentEquals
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

    private fun sticker(wearer: Id, picture: String?) = Decor.NONE.plus(Decor.Piece(Decor.item(Id.new(), wearer, SurfaceKind.STICKER, ObjectLook(picture = picture), MmSize(10.0, 10.0), 2.0, 3.0)))

    /** BAG-17, BAG-03: what is laid on a book and how it stands are kept beside its ink, one undo step each. */
    @Test fun thingsLaidOnABookAndStandingAreUndoableAndSaved() {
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
        val onCover = sticker(book, null); val onSpine = sticker(spine, null)
        w.setDecor(book, onCover); w.setDecor(spine, onSpine); w.standSpineOut(book, true)
        assertTrue(w.contents.spineOut(book)); assertEquals(1, w.contents.label(book).strokes.size, "its ink is its own")
        w.undo(); assertTrue(!w.contents.spineOut(book)); assertContentEquals(onSpine.encode(), w.contents.decorOn(spine))
        w.undo(); assertNull(w.contents.decorOn(spine)); w.redo(); w.redo()
        sched.runAll()
        val again = Workshop.load(Store(JdbcDb(path)), bag.id, saves) { error("read only") }.contents
        assertTrue(again.spineOut(book)); assertContentEquals(onCover.encode(), again.decorOn(book)); assertContentEquals(onSpine.encode(), again.decorOn(spine))
        assertEquals(3, (BagInk.ofBook(book) + BagInk.ofDivider(book)).toSet().size, "every part its own")
        // A stroke or the eraser over the cover and a sticker on it is one step.
        w.setDecor(book, Decor.NONE, LabelInk.BLANK); assertNull(w.contents.decorOn(book)); assertTrue(!w.contents.label(book).hasInk)
        w.undo(); assertContentEquals(onCover.encode(), w.contents.decorOn(book)); assertEquals(1, w.contents.label(book).strokes.size)
    }

    /** BAG-02, BAG-04: moving a book is one undo step that leaves the books round it where they were. */
    @Test fun aMovedBookIsKeptWithTheBooksRoundIt() {
        val path = File(dir, "books.db").path
        val store = Store(JdbcDb(path).also { Schema.migrator.migrate(it) { error("fresh") } })
        val bag = Bag(Id.new(), t).also(store::insertBag).id
        StarterBag.seedIfEmpty(store, bag, Id::new, t)
        val sched = ManualScheduler(); val saves = SaveQueue(store, sched)
        val w = Workshop.load(store, bag, saves) { store.internStyle(it, Id.new()) }
        val a = Id.new(); val b = Id.new(); val home = w.contents.bibleDivider!!; val pens = w.contents.liveDividers.last().id
        val stoodB = Place(home, 120.0, 22.0); val round = listOf(a to Place(home, 50.0, 22.0), b to stoodB)
        w.placeBook(a, Place(pens, 90.0, 30.0, 45f), round)
        assertEquals(Place(pens, 90.0, 30.0, 45f), w.contents.bookPlace(a)?.place); assertEquals(stoodB, w.contents.bookPlace(b)?.place)
        w.placeBook(b, Place(pens, 95.0, 30.0), listOf(a to w.contents.bookPlace(a)!!.place, b to stoodB), spineOut = true)
        assertTrue(w.contents.bookPlace(b)!!.order > w.contents.bookPlace(a)!!.order, "the last put down is on top"); assertTrue(w.contents.spineOut(b))
        w.undo(); assertEquals(stoodB, w.contents.bookPlace(b)?.place); assertTrue(!w.contents.spineOut(b))
        w.undo(); assertNull(w.contents.bookPlace(a)); assertNull(w.contents.bookPlace(b)); w.redo()
        sched.runAll()
        assertEquals(45f, Workshop.load(Store(JdbcDb(path)), bag, saves) { error("read only") }.contents.bookPlace(a)?.place?.rotDeg)
    }

    /** IMPORT-04: a picture pasted on the bag is in use while it is there, and while undo can bring it back. */
    @Test fun picturesOnTheBagAreKeptWhileTheyCanBeSeenAgain() {
        val store = Store(JdbcDb(File(dir, "p.db").path).also { Schema.migrator.migrate(it) { error("fresh") } })
        val bag = Bag(Id.new(), t).also(store::insertBag).id
        store.insertPicture(Picture(bag, "cafe", "image/png", 4, 4, 9, t))
        val sched = ManualScheduler(); val saves = SaveQueue(store, sched)
        fun unused(): List<String> { sched.runAll(); return store.unusedPictures(bag).map { it.hash } }
        val w = Workshop.load(store, bag, saves) { store.internStyle(it, Id.new()) }
        assertEquals(listOf("cafe"), unused())
        w.setDecor(bag, sticker(bag, "cafe")); assertEquals(emptyList(), unused())
        w.setDecor(bag, Decor.NONE); assertEquals(emptyList(), unused(), "undo can bring it back")
        // Enough steps push both out of what undo reaches.
        repeat(Workshop.HISTORY_DEPTH / 2) { w.setLabel(bag, LabelInk.EMPTY.plus(word(1f))); w.setLabel(bag, LabelInk.EMPTY) }; assertEquals(listOf("cafe"), unused())
        store.setKept(bag, KeptOn(bag, Kept.LAID), sticker(bag, "cafe").encode()); assertEquals(emptyList(), unused())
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
        assertNull(Store(JdbcDb(path)).kept(bag.id)[KeptOn(pen, Kept.INK)])
    }

    @Test fun labelOpsRoundTripTheUndoLog() {
        val ink = LabelInk.EMPTY.plus(word(1f)).encode()
        val e = Edit(Id.new(), Id.new(), listOf(Op.SetKept(Id.new(), KeptOn(Id.new(), Kept.INK), null, ink)))
        val back = EditCodec.decode(EditCodec.encode(e)).ops.single() as Op.SetKept
        assertNull(back.from)
        assertTrue(ink.contentEquals(back.to!!))
        assertTrue(ink.contentEquals((back.inverse() as Op.SetKept).from!!))
    }
}
