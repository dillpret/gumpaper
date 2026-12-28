package app.gumpaper.store

// Spec: TOOL-05, BAG-17, SAFE-08

import app.gumpaper.core.Id
import app.gumpaper.core.MmSize
import app.gumpaper.core.bag.BagStroke
import app.gumpaper.core.bag.InkOn
import app.gumpaper.core.bag.LabelInk
import app.gumpaper.core.edit.Edit
import app.gumpaper.core.edit.EditCodec
import app.gumpaper.core.edit.Op
import app.gumpaper.core.model.Bag
import app.gumpaper.core.model.ObjectLook
import app.gumpaper.core.model.SurfaceKind
import app.gumpaper.text.decor.Decor
import app.gumpaper.text.decor.DecorBin
import app.gumpaper.core.bag.Laid
import java.io.File
import java.nio.file.Files
import java.util.zip.GZIPInputStream
import kotlin.math.abs
import kotlin.test.Test
import kotlin.test.assertContentEquals
import kotlin.test.assertEquals
import kotlin.test.assertSame
import kotlin.test.assertTrue

/** Ink on the bag is kept stroke by stroke, like a page's: a line costs what that line is, however much lies beside it. */
class BagInkTest {
    private val dir: File = Files.createTempDirectory("gp-bag-ink").toFile()
    private class ManualScheduler : Scheduler {
        val queue = ArrayList<() -> Unit>()
        override fun schedule(delayMs: Long, task: () -> Unit) { queue += task }
        fun runAll() { while (queue.isNotEmpty()) queue.removeAt(0)() }
    }
    private val sched = ManualScheduler()
    private val store = Store(JdbcDb(File(dir, "b.db").path).also { Schema.migrator.migrate(it) { error("fresh") } })
    private val bag = Bag(Id.new(), 1).also(store::insertBag).id
    private val w = StarterBag.seedIfEmpty(store, bag, Id::new, 1).let { open() }
    private fun open() = Workshop.load(store, bag, SaveQueue(store, sched)) { store.internStyle(it, Id.new()) }

    private fun line(n: Int, points: Int = 80) = LabelInk.Stroke(0xFF1F2A44.toInt(), 0.6f, FloatArray(points * 2) { i -> n * 0.7f + (i * 7 % 13) * 0.31f }, Id.new(),
        FloatArray(points) { it / points.toFloat() }, IntArray(points) { it * 8 })
    private fun ids(ink: LabelInk) = ink.strokes.map { it.id }

    private fun assertAlike(was: LabelInk.Stroke, now: LabelInk.Stroke) {
        assertEquals(listOf(was.id, was.argb, was.widthMm, was.style, was.keepsake, was.points), listOf(now.id, now.argb, now.widthMm, now.style, now.keepsake, now.points))
        for (i in was.xy.indices) assertTrue(abs(was.xy[i] - now.xy[i]) < 0.0051f, "within half a hundredth of a millimetre")
        was.pressure?.forEachIndexed { i, p -> assertEquals(p, now.pressure!![i], 0.001f) }
        assertContentEquals(was.timeMs, now.timeMs)
    }

    @Test fun aLineIsKeptAsAPagesInkIs() {
        val s = line(3); val back = BagStroke.of(s, 1).stroke
        assertAlike(s, back)
        assertContentEquals(back.xy, BagStroke.of(back, 1).stroke.xy, "kept again it doesn't move")
        val dot = BagStroke.of(LabelInk.Stroke(-1, 0.5f, floatArrayOf(4f, 5f)), 1).stroke
        assertContentEquals(floatArrayOf(4f, 5f), dot.xy)
    }

    /** 200 lines on one label used to leave 29 MB of undo history. */
    @Test fun writingALotOnOnePlaceKeepsEachLineOnce() {
        repeat(200) { w.setLabel(bag, w.contents.label(bag).plus(line(it % 60))) }; sched.runAll()
        val history = store.db.queryOne("SELECT SUM(LENGTH(data)) FROM history WHERE workspace_id = ?", bag.toBytes()) { it.long(0) }!!
        assertTrue(history < 400_000, "$history bytes of undo history")
        assertEquals(200L, store.db.queryOne("SELECT COUNT(*) FROM bag_stroke WHERE wearer_id = ?", bag.toBytes()) { it.long(0) })
        assertEquals(ids(w.contents.label(bag)), ids(open().contents.label(bag)), "in the order they were written")
    }

    @Test fun undoPutsARubbedOutLineBackWhereItWas() {
        val all = List(3) { line(it) }
        w.setLabel(bag, LabelInk(all, LabelInk.Space.OBJECT)); val was = w.contents.label(bag)
        assertSame(was, w.contents.label(bag), "the same until it changes")
        w.setLabel(bag, LabelInk(listOf(was.strokes[0], was.strokes[2]), LabelInk.Space.OBJECT))
        assertSame(was.strokes[2], w.contents.label(bag).strokes[1], "a line left alone isn't made again")
        w.undo(); assertEquals(all.map { it.id }, ids(w.contents.label(bag)))
        sched.runAll(); assertEquals(all.map { it.id }, ids(open().contents.label(bag)))
        // Rubbed out altogether the label is blank, which isn't the same as none.
        w.setLabel(bag, LabelInk.BLANK); assertTrue(!w.contents.label(bag).isEmpty && !w.contents.label(bag).hasInk)
        w.setLabel(bag, LabelInk.EMPTY); assertTrue(w.contents.label(bag).isEmpty)
        val steps = w.history.canUndo; w.setLabel(bag, LabelInk.EMPTY); assertEquals(steps, w.history.canUndo)
        w.undo(); w.undo(); assertEquals(all.map { it.id }, ids(w.contents.label(bag)))
    }

    /** A line on a sticker is kept beside the sticker, not inside it: nothing else lying there is written again. */
    @Test fun aLineOnAStickerIsAllThatIsKept() {
        fun piece() = Decor.Piece(Decor.item(Id.new(), bag, SurfaceKind.STICKER, ObjectLook(), MmSize(20.0, 20.0), 2.0, 3.0))
        val a = piece(); val b = piece(); w.setDecor(bag, Decor.of(listOf(a, b)))
        val laid = w.contents.decorOn(bag)!!
        val on = Decor.decode(laid, bag); val written = on.replacing(listOf(on.pieces[0].let { it.with(ink = it.ink.plus(line(1))) }))
        w.setDecor(bag, written); sched.runAll()
        val step = EditCodec.decode(store.db.queryOne("SELECT data FROM history WHERE workspace_id = ? ORDER BY seq DESC LIMIT 1", bag.toBytes()) { it.bytes(0) }!!).ops.single() as Op.SetInk
        assertEquals(InkOn(bag, on.pieces[0].id), step.on); assertEquals(1, step.added.size)
        assertTrue(!w.contents.decorOn(bag)!!.sameAs(laid), "what draws it sees the change")
        assertEquals(1, Decor.decode(open().contents.decorOn(bag), bag).pieces[0].ink.strokes.size)
        // Taken off and undone, its ink never moves.
        w.setDecor(bag, Decor.NONE); assertEquals(1, w.takenOff(emptyList()).single().piece.ink.strokes.size)
        w.undo(); w.undo(); assertTrue(w.contents.decorOn(bag)!!.sameAs(laid))
        sched.runAll(); assertEquals(0L, store.db.queryOne("SELECT COUNT(*) FROM bag_stroke WHERE wearer_id = ?", bag.toBytes()) { it.long(0) })
    }

    @Test fun theUndoLogKeepsStrokesWhole() {
        val gone = BagStroke.of(line(1), 7); val plain = BagStroke.of(LabelInk.Stroke(5, 1f, floatArrayOf(1f, 2f), keepsake = Id.new()), 8)
        val op = Op.SetInk(bag, InkOn(Id.new(), Id.new()), listOf(gone), listOf(plain))
        val back = EditCodec.decode(EditCodec.encode(Edit(Id.new(), bag, listOf(op)))).ops.single().inverse() as Op.SetInk
        assertEquals(op.on, back.on)
        for ((was, now) in listOf(gone to back.added.single(), plain to back.removed.single())) {
            assertEquals(listOf(was.order, was.origin), listOf(now.order, now.origin)); assertContentEquals(was.points, now.points); assertAlike(was.stroke, now.stroke)
        }
    }

    /** Version 21: every line on the kept bag, on its parts, on what lies there and on what was taken off, is still there. */
    @Test fun inkKeptWholeBecomesStrokes() {
        val path = File(dir, "old.db").path
        val made = OlderDataTest.kept().last { it.name.startsWith("v18") }
        File(path).writeBytes(GZIPInputStream(made.inputStream()).use { it.readBytes() })
        JdbcDb(path).use { db ->
            db.exec("PRAGMA foreign_keys = ON")
            Migrator(Schema.migrations.filter { it.to <= 20 }).migrate(db) { File(dir, "s20.db").path }
            class Had(val wearer: Id, val thing: Id?, val ink: LabelInk)
            val had = db.query("SELECT wearer_id, kind, data FROM on_bag") { Triple(Id.fromBytes(it.bytes(0)), it.string(1), it.bytes(2)) }.flatMap { (on, kind, data) ->
                when (kind) {
                    "ink" -> listOf(Had(on, null, LabelInk.decode(data)))
                    "laid" -> Decor.decode(Laid(data), on).pieces.map { Had(on, it.id, it.ink) }
                    "taken-off" -> DecorBin.decode(Laid(data), on).things.map { Had(on, it.piece.id, it.piece.ink) }
                    else -> emptyList()
                }
            }
            assertTrue(had.any { it.thing == null && it.ink.hasInk } && had.any { it.thing != null && it.ink.hasInk }, "the file holds enough to show it")
            Schema.migrator.migrate(db) { File(dir, "s21.db").path }
            val s = Store(db); val wear = s.wear(s.bags().single().id)
            for (h in had) {
                val now = wear.strokes(InkOn(h.wearer, h.thing)).map { it.stroke }
                assertEquals(h.ink.strokes.size, now.size)
                for ((a, b) in h.ink.strokes.zip(now)) { assertContentEquals(a.timeMs, b.timeMs); assertEquals(a.style, b.style); for (i in a.xy.indices) assertEquals(a.xy[i], b.xy[i], 0.0101f) }
                if (h.thing == null) assertEquals(h.ink.space, wear.label(h.wearer).space)
            }
            assertEquals(had.sumOf { it.ink.strokes.size }.toLong(), db.queryOne("SELECT COUNT(*) FROM bag_stroke") { it.long(0) })
            assertEquals(0, db.query("PRAGMA foreign_key_check") { 1 }.size)
        }
    }
}
