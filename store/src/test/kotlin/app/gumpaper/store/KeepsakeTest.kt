package app.gumpaper.store

// Spec: TOOL-06, TOOL-07, TAG-01, TAG-02, TAG-03, TAG-04, TAG-05, TAG-09, TAG-11, TAG-13, TAG-14, TAG-15, TAG-16, SAFE-13, SAFE-14, AC-12, AC-13, AC-14, AC-15, AC-16, AC-20

import app.gumpaper.core.Id
import app.gumpaper.core.MmPoint
import app.gumpaper.core.MmRect
import app.gumpaper.core.MmSize
import app.gumpaper.core.StrokeCodec
import app.gumpaper.core.StrokePoints
import app.gumpaper.core.bag.BagContents
import app.gumpaper.core.bag.BagInk
import app.gumpaper.core.bag.LabelInk
import app.gumpaper.core.edit.Edit
import app.gumpaper.core.edit.EditCodec
import app.gumpaper.core.edit.History
import app.gumpaper.core.edit.Op
import app.gumpaper.core.model.Annotation
import app.gumpaper.core.model.BrushStyle
import app.gumpaper.core.model.ContainerKind
import app.gumpaper.core.model.InkPortion
import app.gumpaper.core.model.Mark
import app.gumpaper.core.model.ObjectLook
import app.gumpaper.core.model.Place
import app.gumpaper.core.model.PlacedObject
import app.gumpaper.core.model.ScriptureClip
import app.gumpaper.core.model.Surface
import app.gumpaper.core.model.SurfaceKind
import app.gumpaper.core.model.ToolType
import app.gumpaper.text.BiblePackage
import app.gumpaper.text.decor.Decor
import app.gumpaper.text.layout.BibleBinding
import app.gumpaper.text.layout.FontRef
import app.gumpaper.text.layout.NotebookBinding
import app.gumpaper.text.layout.TextMeasurer
import java.io.File
import java.nio.file.Files
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

class KeepsakeTest {
    private class Sched : Scheduler {
        val queue = ArrayList<() -> Unit>()
        override fun schedule(delayMs: Long, task: () -> Unit) { queue += task }
        fun runAll() { while (queue.isNotEmpty()) queue.removeAt(0)() }
    }

    private object HalfEm : TextMeasurer {
        override fun advance(text: String, font: FontRef, sizeMm: Float) = text.length * sizeMm * 0.5
    }

    /** A bag with a two-book Bible and a paged notebook, edited through live documents. */
    private inner class World {
        val path = File(Files.createTempDirectory("gp-keep").toFile(), "k.db").path
        val store = Store(JdbcDb(path).also { Schema.migrator.migrate(it) { error("fresh") } })
        val bag = BibleShelf.firstBag(store, Id::new, 1).id
        val sched = Sched()
        val saves = SaveQueue(store, sched)
        init { StarterBag.seedIfEmpty(store, bag, Id::new, 1) }
        fun loadWorkshop() = Workshop.load(store, bag, saves, { store.internStyle(it, Id.new()) })
        val workshop = loadWorkshop()
        val bible = BibleShelf.bind(store, bag, BibleImport.import(store, BiblePackage.read { files[it]?.toByteArray() }, Id.new(), 1), BibleBinding(), HalfEm, 2, Id::new)
        val scrolls = BibleShelf.scrolls(store, bible)
        val notebook = NotebookShelf.newDraft(store, bag, NotebookBinding(), 1, Id::new)
        val page = NotebookShelf.bind(store, notebook.id, 1, Id::new)
        val bibleDoc = Document(store, saves, History(bible.id, 100), clock = { 1 })
        val bookDoc = Document(store, saves, History(notebook.id, 100), clock = { 1 })
        val pen get() = tool(ToolType.PEN)
        fun tool(t: ToolType) = workshop.contents.items.first { it.stationery.tool == t && it.stationery.keepsake == null }.stationery
        fun keep(id: Id) = workshop.makeKeepsake(id, Place(workshop.contents.item(id)!!.place.divider, 30.0, 20.0), 0xFFE8D9B5.toInt()).also { sched.runAll() }!!

        fun ink(on: Id, x: Double, y: Double, keepsake: Id?, w: Double = 20.0, note: Id? = null, style: Id = pen.style!!): Op.AddMark {
            val pts = StrokePoints(floatArrayOf(0f, w.toFloat()), floatArrayOf(0f, 0.4f), null, null)
            val m = Mark(Id.new(), Id.new(), style, annotation = note, keepsake = keepsake)
            return Op.AddMark(m, listOf(InkPortion(Id.new(), m.id, on, MmPoint(x, y), MmRect(x, y, x + w, y + 0.4), StrokeCodec.encode(pts))))
        }
        fun inBible(vararg ops: Op) { bibleDoc.perform(Edit(Id.new(), bible.id, ops.toList())); sched.runAll() }
        fun inNotebook(vararg ops: Op) { bookDoc.perform(Edit(Id.new(), notebook.id, ops.toList())); sched.runAll() }
        fun results(k: Id) = KeepsakeUses.results(store, bag, k)
    }

    private val files: Map<String, String> = run {
        fun verses(c: Int) = (1..25).joinToString(",") { v -> """{"k":"v","v":$v,"plain":"word $c $v again and again","runs":[{"t":"word $c $v again and again"}]}""" }
        fun book(id: String, name: String) = """{"schema":"gumpaper-bible-text/1","id":"$id","name":"$name","chapters":[${(1..6).joinToString(",") { c -> """{"n":$c,"items":[${verses(c)}]}""" }}]}"""
        mapOf(
            "manifest.json" to """{"schema":"gumpaper-bible-manifest/1","id":"tst","name":"Test","abbrev":"T","edition":"x","books":[{"id":"GEN","name":"Genesis"},{"id":"EXO","name":"Exodus"}]}""",
            "GEN.json" to book("GEN", "Genesis"), "EXO.json" to book("EXO", "Exodus"),
        )
    }

    @Test fun `making a Keepsake locks it in its own pocket for good`() = World().run {
        workshop.addSwatch(0xFF123456.toInt())
        val id = pen.id
        val k = keep(id)
        assertEquals(k, workshop.contents.item(id)!!.stationery.keepsake)
        assertEquals(ContainerKind.KEEPSAKE, workshop.pocketOf(id)!!.container.kind)
        assertEquals(k, workshop.contents.item(id)!!.place.container)
        // Permanent: nothing can undo past it, and its look can't change.
        assertTrue(!workshop.undo())
        assertFailsWith<IllegalArgumentException> { workshop.setStyle(id, BrushStyle(ToolType.PEN, 0, 1f)) }
        assertNull(workshop.makeKeepsake(id, Place(workshop.contents.liveDividers[0].id, 0.0, 0.0), 0), "only once")
        for (t in listOf(ToolType.ERASER, ToolType.SCRAP)) workshop.contents.items.firstOrNull { it.stationery.tool == t }?.let { assertNull(workshop.makeKeepsake(it.stationery.id, it.place, 0), "$t") }
        val again = loadWorkshop()
        assertEquals(k, again.contents.item(id)!!.stationery.keepsake)
        assertEquals(id, again.contents.keepsake(k)!!.stationery.id)
    }

    @Test fun `a sticker, a roll of tape and a pad of notes can be Keepsakes too`() = World().run {
        for (t in listOf(ToolType.STICKER, ToolType.TAPE, ToolType.STICKY_NOTE)) { val id = tool(t).id; val k = keep(id); assertEquals(k, workshop.contents.item(id)!!.place.container) }
    }

    @Test fun `a Keepsake and its pocket stay together`() = World().run {
        val id = workshop.contents.inkTools().first { it.stationery.tool == ToolType.PEN && !workshop.contents.inQuickSlot(it.stationery.id) }.stationery.id
        val k = keep(id)
        val other = workshop.contents.liveDividers[1].id
        workshop.move(id, Place(other, 60.0, 30.0))
        assertEquals(Place(other, 60.0, 30.0), workshop.contents.container(k)!!.place, "dragging the tool takes the pocket")
        assertEquals(k, workshop.contents.item(id)!!.place.container); assertEquals(other, workshop.contents.item(id)!!.place.divider)
        // Nothing else goes in, and it goes in nothing else.
        val pencil = tool(ToolType.PENCIL).id
        assertTrue(!workshop.putIn(pencil, k))
        val roll = workshop.contents.containers.first { it.container.kind == ContainerKind.PEN_ROLL }.container.id
        assertTrue(!workshop.putIn(id, roll))
        workshop.takeOut(id, Place(other, 100.0, 40.0))
        assertEquals(k, workshop.contents.item(id)!!.place.container); assertEquals(100.0, workshop.contents.container(k)!!.place.xMm)
        // Into a quick slot and home again, wherever it is let go.
        assertTrue(workshop.putInQuickSlot(id, 0)); assertTrue(workshop.contents.inQuickSlot(id))
        workshop.move(k, Place(workshop.contents.liveDividers[0].id, 10.0, 10.0))
        assertEquals(workshop.contents.liveDividers[0].id, workshop.contents.item(id)!!.place.divider, "its home moves while it is out")
        assertTrue(workshop.takeOutOfQuickSlot(id, Place(other, 1.0, 1.0)))
        assertEquals(listOf(id), workshop.contents.itemsIn(k).map { it.stationery.id })
    }

    @Test fun `swapping with a full row of quick slots never empties or fills a pocket`() = World().run {
        val pens = workshop.contents.inkTools().map { it.stationery.id }
        val k1 = keep(pens[0]); val k2 = keep(pens[1])
        workshop.contents.quickSlotIds.filter { workshop.contents.item(it)!!.stationery.tool != ToolType.ERASER }.forEach { workshop.toggleQuickSlot(it) }
        for (p in listOf(pens[0]) + pens.drop(2).take(6)) assertTrue(workshop.toggleQuickSlot(p))
        assertEquals(8, workshop.contents.quickSlots.size)
        // A Keepsake for a Keepsake, then an ordinary pen for a Keepsake, then a Keepsake for an ordinary pen.
        fun at(id: Id) = workshop.contents.quickSlots.indexOfFirst { it.stationery.id == id }
        assertTrue(workshop.putInQuickSlot(pens[1], at(pens[0])))
        assertEquals(listOf(pens[0]), workshop.contents.itemsIn(k1).map { it.stationery.id })
        val loose = pens[8]
        assertTrue(workshop.putInQuickSlot(loose, at(pens[1])))
        assertEquals(listOf(pens[1]), workshop.contents.itemsIn(k2).map { it.stationery.id })
        assertTrue(workshop.putInQuickSlot(pens[1], at(loose)))
        assertNull(workshop.contents.item(loose)!!.place.container); assertEquals(k2, workshop.contents.item(pens[1])!!.place.container)
    }

    @Test fun `a duplicate is ordinary with no uses and the original is unchanged`() = World().run { // AC-16
        val hi = tool(ToolType.HIGHLIGHTER)
        val k = keep(hi.id)
        inBible(ink(scrolls[0].surface.id, 20.0, 40.0, k))
        val copy = workshop.contents.item(workshop.duplicate(hi.id)!!)!!
        assertNull(copy.stationery.keepsake); assertNull(copy.place.container); assertEquals(hi.style, copy.stationery.style)
        workshop.setStyle(copy.stationery.id, BrushStyle(ToolType.HIGHLIGHTER, 0xFF00FF00.toInt(), 3f))
        assertEquals(k, workshop.contents.item(hi.id)!!.stationery.keepsake); assertEquals(hi.style, workshop.contents.item(hi.id)!!.stationery.style)
        assertEquals(1, results(k).size)
    }

    @Test fun `it is deleted, restored and thrown away with its pocket, and its ink stays`() = World().run { // AC-20
        val id = pen.id; val k = keep(id)
        val mark = ink(scrolls[0].surface.id, 20.0, 40.0, k)
        inBible(mark)
        workshop.trash(id); sched.runAll()
        assertNull(workshop.contents.keepsake(k))
        val entry = workshop.contents.trashed().single()
        assertEquals(k, entry.id); assertEquals(listOf(id), (entry as BagContents.Trashed.Box).contents.map { it.stationery.id })
        workshop.restore(k); sched.runAll()
        assertEquals(id, workshop.contents.keepsake(k)!!.stationery.id); assertEquals(1, results(k).size)
        workshop.trashContainer(k); workshop.dispose(k); sched.runAll()
        assertNull(workshop.contents.item(id)); assertNull(workshop.contents.container(k)); assertTrue(workshop.contents.trashed().isEmpty())
        assertEquals(1, store.inkIn(scrolls[0].surface.id, NotebookShelf.EVERYWHERE).size, "SAFE-13")
        // The page's own undo still works on ink that names a Keepsake long gone.
        assertTrue(bibleDoc.undo() && bibleDoc.redo()); sched.runAll()
        assertEquals(SaveStatus.Saved, saves.status); assertEquals(k, store.mark(mark.mark.id)!!.keepsake)
    }

    @Test fun `uses near each other are one result and only its own ink counts`() = World().run { // AC-12
        val k = keep(pen.id); val s = scrolls[0].surface.id
        inBible(ink(s, 20.0, 40.0, null), ink(s, 20.0, 41.0, k), ink(s, 30.0, 48.0, k), ink(s, 20.0, 55.0, k), ink(s, 20.0, 300.0, k))
        val r = results(k)
        assertEquals(listOf(3, 1), r.map { it.uses.size })
        assertEquals("Genesis", r[0].scroll!!.name)
        assertEquals(MmRect(20.0, 41.0, 50.0, 55.4), r[0].box)
    }

    @Test fun `a note's section is a result only for ink made in it`() = World().run { // AC-13
        val k = keep(pen.id); val s = scrolls[0].surface
        val section = Surface(Id.new(), bible.id, SurfaceKind.MARGIN_SECTION, parent = s.id, orderKey = "", size = null, createdAt = 1, modifiedAt = 1)
        val note = Annotation(Id.new(), bible.id, s.id, section.id, "0002.0003.00000000", 0, 1)
        inBible(Op.AddAnnotation(note, section), ink(s.id, 20.0, 200.0, k, note = note.id), ink(section.id, 5.0, 5.0, null, note = note.id))
        assertEquals(listOf(s.id), results(k).map { it.paper!!.id })
        inBible(ink(section.id, 5.0, 15.0, k, note = note.id), ink(s.id, 20.0, 400.0, k))
        val r = results(k)
        assertEquals(listOf(s.id, section.id, s.id), r.map { it.paper!!.id }, "beside its note's place on the page")
        assertEquals(note.id, r[1].note); assertTrue(r[1].noteY > 0)
        inBible(Op.TrashAnnotation(note.id, null, 5))
        assertEquals(listOf(s.id, s.id), results(k).map { it.paper!!.id }, "a deleted note's section goes, its marks on the page stay")
    }

    @Test fun `erasing the last use, undoing and moving what it is on are followed`() = World().run { // AC-14
        val k = keep(pen.id)
        val note = PlacedObject(Surface(Id.new(), notebook.id, SurfaceKind.STICKY_NOTE, parent = page.id, orderKey = "", size = MmSize(50.0, 50.0), createdAt = 5, modifiedAt = 5), ObjectLook(), 20.0, 30.0)
        val mark = ink(note.id, 5.0, 5.0, k)
        inNotebook(Op.AddObject(note), mark)
        assertEquals(MmRect(25.0, 35.0, 45.0, 35.4), results(k).single().box)
        inNotebook(Op.ReplacePortions(mark.portions, emptyList()))
        assertTrue(results(k).isEmpty())
        bookDoc.undo(); sched.runAll()
        assertEquals(1, results(k).size)
        val moved = note.copy(xMm = 100.0, yMm = 120.0)
        inNotebook(Op.SetObject(note, moved))
        assertEquals(MmRect(105.0, 125.0, 125.0, 125.4), results(k).single().box)
        inNotebook(Op.SetObject(moved, moved.copy(trashedAt = 9)))
        assertTrue(results(k).isEmpty(), "gone with the note it is on")
    }

    @Test fun `a sticker, note or tape made with it is a use wherever it lies`() = World().run {
        val k = keep(tool(ToolType.STICKER).id)
        val o = PlacedObject(Surface(Id.new(), notebook.id, SurfaceKind.STICKER, parent = page.id, orderKey = "", size = MmSize(20.0, 20.0), createdAt = 5, modifiedAt = 5), ObjectLook(), 40.0, 50.0, keepsake = k)
        inNotebook(Op.AddObject(o))
        assertEquals(k, store.objectById(o.id)!!.keepsake)
        val r = results(k).single()
        assertEquals(o.id, r.uses.single().id); assertEquals(1, r.page)
        // A copied page is a second place it was used (TAG-04): the copy keeps its category.
        inNotebook(ink(page.id, 40.0, 60.0, k))
        NotebookShelf.duplicate(bookDoc, notebook.id, bookDoc.surfaces(notebook.id, SurfaceKind.PAGE), page.id, 9, Id::new); sched.runAll()
        assertEquals(listOf(1, 2), results(k).map { it.page }); assertEquals(listOf(2, 2), results(k).map { it.uses.size })
    }

    @Test fun `a marked cover is a result and a marked divider is not`() = World().run { // AC-15
        val k = keep(pen.id)
        fun line(keepsake: Id?) = LabelInk.BLANK.plus(LabelInk.Stroke(0, 0.5f, floatArrayOf(5f, 10f, 15f, 12f), keepsake = keepsake))
        workshop.setLabel(notebook.id, line(k)); workshop.setLabel(BagInk.faceOf(workshop.contents.liveDividers[0].id), line(null)); sched.runAll()
        val r = results(k).single()
        assertEquals(notebook.id, r.book.id); assertNull(r.paper)
        assertEquals(1, KeepsakeUses.count(store, bag, k, 3))
        workshop.undo(); workshop.undo(); sched.runAll()
        assertTrue(results(k).isEmpty())
        workshop.setLabel(notebook.id, line(k).plus(line(null).strokes[0])); sched.runAll()
        assertEquals(listOf(k, null), store.wear(bag).label(notebook.id).strokes.map { it.keepsake }, "which stroke it was is kept")
    }

    @Test fun `a Keepsake sticker or tape on a cover marks the whole book`() = World().run { // TAG-14, TAG-15
        val k = keep(tool(ToolType.STICKER).id)
        fun thing(on: Id, kind: SurfaceKind, ink: LabelInk = LabelInk.BLANK, keepsake: Id? = k) = Decor.Piece(Decor.item(Id.new(), on, kind, ObjectLook(), MmSize(10.0, 6.0), 12.0, 30.0, keepsake = keepsake), ink)
        workshop.setDecor(bible.id, Decor.NONE.plus(thing(bible.id, SurfaceKind.STICKER)).plus(thing(bible.id, SurfaceKind.TAPE, keepsake = null))); sched.runAll()
        val r = results(k).single()
        assertEquals(bible.id, r.book.id); assertNull(r.paper); assertEquals(MmRect(12.0, 30.0, 22.0, 36.0), r.box)
        assertEquals(1, KeepsakeUses.count(store, bag, k, 5))
        // Its ink on something else laid there counts too, where that thing lies.
        val ink = LabelInk.BLANK.plus(LabelInk.Stroke(0, 0.5f, floatArrayOf(1f, 1f, 4f, 2f), keepsake = k))
        workshop.setDecor(notebook.id, Decor.NONE.plus(thing(notebook.id, SurfaceKind.PHOTO, ink, keepsake = null))); sched.runAll()
        assertEquals(MmRect(13.0, 31.0, 16.0, 32.0), results(k).last().box); assertEquals(2, KeepsakeUses.count(store, bag, k, 5))
        workshop.undo(); workshop.undo(); sched.runAll()
        assertTrue(results(k).isEmpty()); assertEquals(0, KeepsakeUses.count(store, bag, k, 5))
    }

    @Test fun `ink on a scripture clipping belongs to that placed copy`() = World().run {
        val k = keep(pen.id)
        val clip = ScriptureClip(Surface(Id.new(), notebook.id, SurfaceKind.SCRIPTURE_CLIPPING, parent = page.id, orderKey = "", size = MmSize(80.0, 30.0), createdAt = 1, modifiedAt = 1, division = "bible:GEN"),
            bible.id, "GEN", 1, 2, 1, 3, 10.0, 20.0)
        inNotebook(Op.AddClipping(clip), ink(clip.id, 5.0, 5.0, k), ink(page.id, 15.0, 60.0, k))
        val r = results(k)
        assertEquals(listOf(clip.id, null), r.map { it.clip?.id }, "apart from the page's own")
        assertEquals(notebook.id, r[0].book.id); assertEquals(page.id, r[0].paper!!.id); assertEquals(25.0, r[0].box.minY)
    }

    @Test fun `results run through the Bible in order and then the notebooks`() = World().run { // TAG-11
        val k = keep(pen.id)
        inNotebook(ink(page.id, 10.0, 10.0, k))
        inBible(ink(scrolls[1].surface.id, 10.0, 10.0, k), ink(scrolls[0].surface.id, 10.0, 200.0, k), ink(scrolls[0].surface.id, 10.0, 20.0, k))
        val r = results(k)
        assertEquals(listOf("GEN" to 20.0, "GEN" to 200.0, "EXO" to 10.0, null to 10.0), r.map { it.scroll?.bookId to it.box.minY })
        // A deleted book's results wait with it in the wastebasket.
        NotebookShelf.trash(store, notebook.id, 5)
        assertEquals(3, results(k).size)
    }

    @Test fun `edits remember the Keepsake, and older ones still read`() = World().run {
        val k = Id.new()
        val o = PlacedObject(Surface(Id.new(), notebook.id, SurfaceKind.STICKER, parent = page.id, orderKey = "", size = MmSize(20.0, 20.0), createdAt = 5, modifiedAt = 5), ObjectLook(), 40.0, 50.0, keepsake = k)
        fun back(b: ByteArray) = (EditCodec.decode(b).ops.single() as Op.AddObject).item
        assertEquals(o, back(EditCodec.encode(Edit(Id.new(), notebook.id, listOf(Op.AddObject(o))))))
        val five = EditCodec.encode(Edit(Id.new(), notebook.id, listOf(Op.AddObject(o.copy(keepsake = null))))).dropLast(1).toByteArray().also { it[0] = 5 }
        assertEquals(o.copy(keepsake = null), back(five))
        val op = EditCodec.decode(EditCodec.encode(Edit(Id.new(), bag, listOf(Op.SetKeepsake(bag, o.id, null, k))))).ops.single() as Op.SetKeepsake
        assertEquals(listOf(bag, o.id, null, k), listOf(op.bag, op.item, op.from, op.to))
    }

    @Test fun `thousands of uses are found quickly`() = World().run { // PERF-11
        val k = keep(pen.id)
        HeavyDataset.populate(store, bible, HeavyDataset.Spec(markedVerseShare = 1.0, notes = 5, longNotes = 0))
        val n = HeavyDataset.populateKeepsake(store, bible.id, k, 200)
        assertEquals(200, n)
        val r = assertNotNull(results(k))
        assertEquals(200, r.sumOf { it.uses.size }); assertTrue(r.size in 2..200)
    }
}
