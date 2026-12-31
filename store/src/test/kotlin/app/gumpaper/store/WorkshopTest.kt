package app.gumpaper.store

// Spec: SAFE-09, SAFE-10, SAFE-11, SAFE-12, SAFE-13, TOOL-01, BAG-11, TOOL-03, BAG-03, BAG-04, BAG-06, BAG-16, BAG-18, UX-14, SCRAP-01, SCRAP-02, IMPORT-04

import app.gumpaper.core.Id
import app.gumpaper.core.MmSize
import app.gumpaper.core.bag.BagContents
import app.gumpaper.core.edit.Edit
import app.gumpaper.core.edit.EditCodec
import app.gumpaper.core.edit.Op
import app.gumpaper.core.model.Bag
import app.gumpaper.core.model.BrushStyle
import app.gumpaper.core.model.ContainerKind
import app.gumpaper.core.model.Divider
import app.gumpaper.core.model.EraserKind
import app.gumpaper.core.model.EraserStyle
import app.gumpaper.core.model.Mark
import app.gumpaper.core.model.ObjectLook
import app.gumpaper.core.model.Picture
import app.gumpaper.core.model.Place
import app.gumpaper.core.model.RulerMaterial
import app.gumpaper.core.model.RulerStyle
import app.gumpaper.core.model.SHEET_TOOLS
import app.gumpaper.core.model.Sheet
import app.gumpaper.core.model.Stationery
import app.gumpaper.core.model.StickerCuts
import app.gumpaper.core.model.ToolType
import java.io.File
import java.nio.file.Files
import kotlin.math.abs
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertNotEquals
import kotlin.test.assertNull
import kotlin.test.assertTrue

class WorkshopTest {
    private val dir: File = Files.createTempDirectory("gp-bag").toFile()
    private val t = 1_765_000_000_000L

    private class ManualScheduler : Scheduler {
        val queue = ArrayList<() -> Unit>()
        override fun schedule(delayMs: Long, task: () -> Unit) { queue += task }
        fun runAll() { while (queue.isNotEmpty()) queue.removeAt(0)() }
    }

    private class Setup(val path: String, val writer: Store, val sched: ManualScheduler, val saves: SaveQueue, val bag: Id)

    private fun setup(): Setup {
        val path = File(dir, "b-${System.nanoTime()}.db").path
        val db = JdbcDb(path)
        Schema.migrator.migrate(db) { error("fresh") }
        val writer = Store(db)
        val bag = Bag(Id.new(), t).also(writer::insertBag)
        assertTrue(StarterBag.seedIfEmpty(writer, bag.id, Id::new, t))
        val sched = ManualScheduler()
        return Setup(path, writer, sched, SaveQueue(writer, sched), bag.id)
    }

    private fun Setup.workshop() = Workshop.load(writer, bag, saves) { writer.internStyle(it, Id.new()) }

    private fun Setup.reload(): Workshop { sched.runAll(); return Store(JdbcDb(path)).let { r -> Workshop.load(r, bag, saves) { error("read only") } } }

    @Test fun starterBagHasPhaseOneToolsAndOneEraser() {
        val s = setup()
        val w = s.workshop()
        assertEquals(5, w.contents.liveDividers.size)
        val tools = w.contents.items.groupingBy { it.stationery.tool }.eachCount()
        assertEquals(7, tools[ToolType.PEN]); assertEquals(2, tools[ToolType.PENCIL])
        assertEquals(3, tools[ToolType.HIGHLIGHTER]); assertEquals(3, tools[ToolType.WAX]); assertEquals(1, tools[ToolType.ERASER])
        assertEquals(StarterBag.SWATCHES.size, w.contents.swatches.size)
        assertEquals(15, w.contents.inkTools().size)
        val roll = w.contents.containers.single { it.container.kind == ContainerKind.PEN_ROLL }
        assertEquals(3, w.contents.itemsIn(roll.container.id).size, "the starter pen roll holds three pens")
        assertTrue(!StarterBag.seedIfEmpty(s.writer, s.bag, Id::new, t), "seeding twice does nothing")
        val slots = w.contents.quickSlots.map { it.stationery.tool }
        assertEquals(listOf(ToolType.PEN, ToolType.PEN, ToolType.PENCIL, ToolType.HIGHLIGHTER, ToolType.WAX, ToolType.ERASER), slots)
    }

    private fun BagContents.rulers() = (trashed().filterIsInstance<BagContents.Trashed.Tool>().map { it.item } + items).filter { it.stationery.tool == ToolType.RULER }

    /** TOOL-01, BAG-18: one plain wooden ruler beside the highlighters; a bag that had several keeps the first. */
    @Test fun starterBagHasOneWoodenRuler() {
        val s = setup()
        StarterBag.seedRulerOnce(s.writer, s.bag, Id::new, t)
        val c = s.reload().contents; val one = c.rulers().single()
        assertEquals(RulerStyle(), s.writer.look(one.stationery.style!!))
        assertEquals("highlighter", c.divider(one.place.divider)!!.icon)

        // As a preview build left it: three, the first in the wastebasket, the last in a quick slot.
        val more = List(2) { i -> Stationery(Id.new(), s.bag, ToolType.RULER, s.writer.internStyle(RulerStyle(RulerMaterial.BRASS), Id.new()), createdAt = t + 5 + i) }
        more.forEach { s.writer.insertStationery(it, one.place) }
        s.writer.db.exec("UPDATE stationery SET trashed_at = 5 WHERE id = ?", one.stationery.id.toBytes())
        s.writer.setQuickSlots(s.bag, s.writer.quickSlots(s.bag) + more[1].id)
        s.writer.db.exec("DELETE FROM meta WHERE key LIKE 'bag.ruler.%'")
        StarterBag.seedRulerOnce(s.writer, s.bag, Id::new, t)
        val after = s.reload().contents
        assertEquals(listOf(more[0].id), after.rulers().map { it.stationery.id })
        assertTrue(more[1].id !in after.quickSlotIds)
    }

    /** TOOL-01: the ruler and the eraser are never made, copied or thrown away; only their looks change. */
    @Test fun thereIsAlwaysOneRulerAndOneEraser() {
        val s = setup(); val w = s.workshop()
        val ruler = w.contents.ruler!!; val eraser = w.contents.eraser!!; val at = ruler.place
        for (i in listOf(ruler, eraser)) {
            assertFailsWith<IllegalArgumentException> { w.create(i.stationery.tool, null, at) }
            assertNull(w.duplicate(i.stationery.id)); w.trash(i.stationery.id)
        }
        assertTrue(w.contents.trashed().isEmpty())
        val looks = listOf(ruler to RulerStyle(RulerMaterial.BRASS), eraser to EraserStyle(EraserKind.BLOCK))
        for ((i, look) in looks) w.setStyle(i.stationery.id, look)
        s.reload().contents.let { c -> assertEquals(looks.map { it.second }, listOf(c.ruler, c.eraser).map { s.writer.look(it!!.stationery.style!!) }) }
        w.undo(); assertNull(w.contents.eraser!!.stationery.style, "a look is undoable")

        // What it lies in goes to the wastebasket without it, and an undo puts it back in.
        val pouch = w.addContainer(ContainerKind.POUCH, "canvas", 0xFF35524A.toInt(), Place(at.divider, 40.0, 60.0))
        assertTrue(w.putIn(ruler.stationery.id, pouch)); w.trashContainer(pouch)
        assertEquals(at.divider to null, w.contents.ruler!!.place.let { it.divider to it.container }); assertTrue(w.contents.ruler in w.contents.items)
        w.undo(); assertEquals(pouch, w.contents.ruler!!.place.container)
        w.trashDivider(at.divider); assertTrue(w.contents.ruler in w.contents.items)
        w.dispose(at.divider); assertTrue(s.reload().contents.let { it.ruler in it.items })

        // Even with every divider gone, the next one has it.
        w.contents.liveDividers.map { it.id }.forEach(w::trashDivider); w.emptyWastebasket()
        val d = w.addDivider(0xFF35524A.toInt(), "pen")
        assertEquals(d, s.reload().contents.let { c -> c.items.single { it.stationery.tool == ToolType.RULER }.place.divider })
    }

    @Test fun everyStarterBagHasTheSamePensInItsLoops() {
        // All tools once shared one creation time, so random ids decided which pens came first.
        val pens = StarterBag.SECTIONS.flatMap { it.tools }.filter { it.tool == ToolType.PEN }.take(2).map { it.style }
        repeat(8) {
            val s = setup()
            assertEquals(pens, s.workshop().contents.quickSlots.take(2).map { q -> s.writer.style(q.stationery.style!!) })
        }
    }

    @Test fun nightStarterBagStartsWithLightInks() {
        // Owner (2026-12-19): the dark preset gives starter pens that read on dark paper.
        val path = File(dir, "n-${System.nanoTime()}.db").path
        val db = JdbcDb(path)
        Schema.migrator.migrate(db) { error("fresh") }
        val writer = Store(db)
        val bag = Bag(Id.new(), t).also(writer::insertBag)
        assertTrue(StarterBag.seedIfEmpty(writer, bag.id, Id::new, t, night = true))
        val styles = writer.stationery(bag.id).mapNotNull { st -> st.style?.let { writer.style(it) } }
        val pens = styles.filter { it.tool == ToolType.PEN || it.tool == ToolType.PENCIL }
        assertEquals(9, pens.size)
        for (p in pens) {
            val c = p.argb
            val luma = 0.299 * ((c shr 16) and 255) + 0.587 * ((c shr 8) and 255) + 0.114 * (c and 255)
            assertTrue(luma > 140, "pen ${Integer.toHexString(c)} reads on dark paper")
        }
        assertEquals(3, styles.count { it.tool == ToolType.HIGHLIGHTER }, "tints are unchanged")
    }

    @Test fun pouchesHoldItemsOneLevelDeepAndTrashAsOne() {
        val s = setup()
        val w = s.workshop()
        val pens = w.contents.liveDividers[2].id
        val notebook = w.contents.liveDividers[1].id
        val starterRoll = w.contents.containers.single { it.container.kind == ContainerKind.PEN_ROLL }.container.id
        w.trashContainer(starterRoll)
        val roll = w.addContainer(ContainerKind.PEN_ROLL, "leather", 0xFF8B5A2B.toInt(), Place(pens, 20.0, 100.0))
        val pouch = w.addContainer(ContainerKind.POUCH, "canvas", 0xFF6A8CAF.toInt(), Place(pens, 120.0, 100.0))
        val pen = w.contents.inkTools().first { it.stationery.tool == ToolType.PEN }.stationery.id
        val pen2 = w.contents.inkTools().filter { it.stationery.tool == ToolType.PEN }[1].stationery.id
        w.putIn(pen, roll); w.putIn(pen2, roll)
        assertEquals(listOf(pen, pen2), w.contents.itemsIn(roll).map { it.stationery.id })
        assertTrue(w.contents.itemsOn(pens).none { it.stationery.id == pen }, "loose items leave out the contents")
        assertEquals(12, w.contents.inkTools().size, "tools in a roll are still tools")
        // A container never goes inside another.
        w.move(pouch, Place(pens, 0.0, 0.0, 0f, roll))
        assertNull(w.contents.container(pouch)!!.place.container)
        // Moving the roll to another divider takes its pens along, as one step.
        w.move(roll, Place(notebook, 30.0, 40.0))
        assertTrue(w.contents.itemsIn(roll).all { it.place.divider == notebook })
        w.undo()
        assertTrue(w.contents.itemsIn(roll).all { it.place.divider == pens })
        assertEquals(2, s.reload().contents.itemsIn(roll).size)
        // Trashing the roll hides its pens; the eraser can't go in a trashed container.
        w.trashContainer(roll)
        assertEquals(10, w.contents.inkTools().size)
        assertEquals(10, s.reload().contents.inkTools().size)
        w.undo()
        assertEquals(12, s.reload().contents.inkTools().size)
        // The eraser lives in its own quick slot: it never goes into a container or moves.
        val eraser = w.contents.eraser!!
        w.putIn(eraser.stationery.id, pouch)
        w.move(eraser.stationery.id, Place(notebook, 5.0, 5.0))
        assertEquals(eraser.place, w.contents.eraser!!.place)
        assertTrue(w.contents.itemsOn(pens).none { it.stationery.tool == ToolType.ERASER })
        w.trashContainer(pouch)
        assertTrue(w.contents.container(pouch)!!.container.trashedAt != null)
        // The edits survive the codec.
        val ops = Edits.loadHistory(s.reload().let { s.writer }, s.bag, 200)
        assertTrue(ops.canUndo)
    }

    @Test fun theStarterBagHasPadsAndAFilledStickerBook() {
        val s = setup(); val w = s.workshop()
        val book = w.contents.containers.single { it.container.kind == ContainerKind.STICKER_BOOK }.container.id
        assertEquals(StarterBag.STICKERS.size, w.contents.itemsIn(book).size)
        assertEquals(StarterBag.STICKERS, w.contents.itemsIn(book).map { s.writer.look(it.stationery.style!!) })
        val loose = w.contents.items.filter { it.place.container == null }.map { it.stationery.tool }
        assertEquals(1, loose.count { it == ToolType.STICKY_NOTE }); assertEquals(1, loose.count { it == ToolType.SCRAP })
        // A bag from before Phase 3 is given them once; one emptied on purpose stays empty.
        for (i in w.contents.items.filter { it.stationery.tool in SHEET_TOOLS }) w.trash(i.stationery.id)
        s.sched.runAll()
        assertTrue(!StarterBag.seedIfEmpty(s.writer, s.bag, Id::new, t)); StarterBag.seedPaperOnce(s.writer, s.bag, Id::new, t)
        assertEquals(0, s.reload().contents.itemsIn(book).size)
    }

    @Test fun theStarterBagHasARingOfTapeThatHoldsOnlyTape() {
        val s = setup(); val w = s.workshop()
        val ring = w.contents.containers.single { it.container.kind == ContainerKind.TAPE_RING }
        assertEquals("tape", w.contents.divider(ring.place.divider)!!.icon)
        val rolls = w.contents.itemsIn(ring.container.id)
        assertEquals(StarterBag.TAPES, rolls.map { s.writer.look(it.stationery.style!!) })
        assertTrue(rolls.all { it.stationery.tool == ToolType.TAPE })
        assertEquals(StarterBag.TAPES.size, rolls.map { it.stationery.style }.distinct().size, "no two rolls alike")
        // Tape goes on rings only, and nothing else does.
        val pen = w.contents.items.first { it.stationery.tool == ToolType.PEN && it.place.container == null }.stationery.id
        val pad = w.contents.items.first { it.stationery.tool == ToolType.STICKY_NOTE }.stationery.id
        val roll = w.contents.containers.single { it.container.kind == ContainerKind.PEN_ROLL }.container.id
        val book = w.contents.containers.single { it.container.kind == ContainerKind.STICKER_BOOK }.container.id
        assertTrue(!w.putIn(pen, ring.container.id)); assertTrue(!w.putIn(pad, ring.container.id))
        assertTrue(!w.putIn(rolls[0].stationery.id, roll)); assertTrue(!w.putIn(rolls[0].stationery.id, book))
        // A roll can be a quick slot like any tool.
        val slots = w.contents.quickSlotIds
        if (slots.size < 8) { assertTrue(w.toggleQuickSlot(rolls[0].stationery.id)); assertTrue(rolls[0].stationery.id in s.reload().contents.quickSlotIds) }
        // Seeded once: a ring emptied on purpose stays empty.
        for (r in rolls) w.trash(r.stationery.id)
        s.sched.runAll()
        StarterBag.seedTapeOnce(s.writer, s.bag, Id::new, t)
        val again = s.reload()
        assertEquals(1, again.contents.containers.count { it.container.kind == ContainerKind.TAPE_RING })
        assertEquals(0, again.contents.itemsIn(ring.container.id).size)
    }

    @Test fun stickersGoInStickerBooksAndPensDoNot() {
        val s = setup(); val w = s.workshop()
        val book = w.contents.containers.single { it.container.kind == ContainerKind.STICKER_BOOK }.container.id
        val roll = w.contents.containers.single { it.container.kind == ContainerKind.PEN_ROLL }.container.id
        val pen = w.contents.items.first { it.stationery.tool == ToolType.PEN && it.place.container == null }.stationery.id
        val pad = w.contents.items.first { it.stationery.tool == ToolType.STICKY_NOTE }.stationery.id
        assertTrue(!w.putIn(pen, book)); assertTrue(!w.putIn(pad, book)); assertTrue(!w.putIn(w.contents.itemsIn(book)[0].stationery.id, roll))
        // A new sticker is stuck in at the end, and one undo takes it out again.
        val heart = StickerCuts.sheet(StickerCuts.HEART, -1)
        val spot = Place(w.contents.liveDividers[0].id, 30.0, 30.0)
        val id = w.keepSticker(heart, spot)
        assertEquals(id, w.contents.itemsIn(book).last().stationery.id)
        assertEquals(heart, s.reload().contents.itemsIn(book).last().stationery.style?.let { s.writer.look(it) })
        w.undo(); assertEquals(StarterBag.STICKERS.size, w.contents.itemsIn(book).size)
        w.trashContainer(book)
        assertNull(w.contents.item(w.keepSticker(heart, spot))!!.place.container, "with no book it lies loose")
    }

    @Test fun aStickersPictureIsKeptWhileAnythingCanBringItBack() {
        val s = setup(); val w = s.workshop()
        fun pic(hash: String) = Picture(s.bag, hash, "image/png", 100, 80, 1000, t).also { s.writer.insertPicture(it) }
        fun unused() = s.sched.runAll().let { s.writer.unusedPictures(s.bag).map { it.hash } }
        pic("aa"); pic("bb")
        val of = { hash: String -> Sheet(ObjectLook(picture = hash), MmSize(40.0, 32.0)) }
        val id = w.keepSticker(of("aa"), Place(w.contents.liveDividers[0].id, 30.0, 30.0))
        assertEquals(listOf("bb"), unused())
        // Its look changes to the other picture: undo can still bring the first back.
        w.setStyle(id, of("bb")); assertEquals(emptyList(), unused())
        w.undo(); assertEquals(of("aa"), s.writer.look(s.reload().contents.item(id)!!.stationery.style!!)); w.redo()
        w.trash(id); assertEquals(emptyList(), unused())
        // Thrown away for good, with the bag's undo history, nothing holds them.
        w.dispose(id); assertEquals(setOf("aa", "bb"), unused().toSet())
    }

    /** SAFE-09 to SAFE-13: the wastebasket keeps things until restored or thrown away. */
    @Test fun wastebasketRestoresAndThrowsAway() {
        val s = setup()
        val w = s.workshop()
        val pens = w.contents.liveDividers[2]
        val tints = w.contents.liveDividers[3]
        val pen = w.contents.inkTools().first { it.stationery.tool == ToolType.PEN && it.place.container == null }.stationery.id
        val wax = w.contents.inkTools().first { it.stationery.tool == ToolType.WAX }.stationery.id
        w.trash(pen); Thread.sleep(3)
        w.trashDivider(tints.id); Thread.sleep(3)
        val roll = w.contents.containers.single { it.container.kind == ContainerKind.PEN_ROLL }.container.id
        w.trashContainer(roll)
        assertEquals(listOf(roll, tints.id, pen), w.contents.trashed().map { it.id }, "newest first, contents go with their divider or container")
        assertEquals(6, (w.contents.trashed()[1] as BagContents.Trashed.Panel).items.size)
        // Restoring a tool goes back where it was.
        w.restore(pen)
        assertEquals(pens.id, w.contents.item(pen)!!.place.divider)
        w.undo(); assertTrue(w.contents.item(pen)!!.stationery.trashedAt != null, "restoring is undoable")
        w.redo()
        // SAFE-11: a tool restored after its divider is gone lands on the first divider.
        w.dispose(tints.id)
        assertNull(w.contents.item(wax))
        assertTrue(!w.history.canUndo, "throwing away clears the bag's undo")
        assertTrue(w.contents.liveDividers.none { it.id == tints.id })
        val r = s.reload()
        assertNull(r.contents.item(wax)); assertNull(r.contents.divider(tints.id))
        assertTrue(!r.history.canUndo)
        // Throwing away the pen divider keeps the eraser.
        w.trashDivider(pens.id); w.dispose(pens.id)
        assertTrue(w.contents.eraser != null)
        assertTrue(s.reload().contents.eraser != null)
        // Empty the rest.
        w.emptyWastebasket()
        assertTrue(w.contents.trashed().isEmpty())
        assertTrue(s.reload().contents.trashed().isEmpty())
        assertEquals(listOf(ToolType.ERASER), s.reload().contents.quickSlots.map { it.stationery.tool }.distinct().takeLast(1))
    }

    @Test fun quickSlotsToggleUpToEightAndUndo() {
        val s = setup()
        val w = s.workshop()
        val extra = w.contents.inkTools().filter { it.stationery.id !in w.contents.quickSlotIds }.map { it.stationery.id }
        assertTrue(w.toggleQuickSlot(extra[0])); assertTrue(w.toggleQuickSlot(extra[1]))
        assertEquals(8, w.contents.quickSlots.size)
        assertTrue(!w.toggleQuickSlot(extra[2]), "only eight")
        assertEquals(8, s.reload().contents.quickSlots.size)
        w.trash(extra[0])
        assertEquals(7, w.contents.quickSlots.size, "a trashed tool leaves its slot")
        w.undo(); w.undo()
        assertEquals(7, s.reload().contents.quickSlots.size)
        // A bag emptied on purpose is not refilled.
        assertTrue(!w.toggleQuickSlot(w.contents.eraser!!.stationery.id), "the eraser's slot is fixed")
        while (true) { val id = w.contents.quickSlots.firstOrNull { it.stationery.tool != ToolType.ERASER } ?: break; w.toggleQuickSlot(id.stationery.id) }
        s.sched.runAll(); StarterBag.seedQuickSlotsOnce(s.writer, s.bag)
        assertEquals(listOf(ToolType.ERASER), s.reload().contents.quickSlots.map { it.stationery.tool }, "only the eraser's own slot")
    }

    /** Owner (2026-12-20): quick slots are physical places on the cover flap; drag in, out and along. */
    @Test fun quickSlotsArePhysicalPlacesOnTheFlap() {
        val s = setup()
        val w = s.workshop()
        val c = w.contents
        val pens = c.liveDividers[2].id
        val slotted = c.quickSlots.first { it.stationery.tool == ToolType.PEN }
        assertTrue(c.itemsOn(slotted.place.divider).none { it.stationery.id == slotted.stationery.id }, "a slotted tool is not also on its divider")
        assertTrue(c.inkTools().any { it.stationery.id == slotted.stationery.id }, "but it is still a tool to write with")
        // Drag it out onto a face: it leaves the flap and lies there, as one undo step.
        assertTrue(w.takeOutOfQuickSlot(slotted.stationery.id, Place(pens, 60.0, 30.0)))
        assertTrue(!c.inQuickSlot(slotted.stationery.id))
        assertEquals(Place(pens, 60.0, 30.0), c.item(slotted.stationery.id)!!.place)
        assertTrue(c.itemsOn(pens).any { it.stationery.id == slotted.stationery.id })
        w.undo()
        assertTrue(c.inQuickSlot(slotted.stationery.id)); assertEquals(slotted.place, c.item(slotted.stationery.id)!!.place)
        // The eraser can move along the flap but never leave it.
        val eraser = c.eraser!!.stationery.id
        assertTrue(!w.takeOutOfQuickSlot(eraser, Place(pens, 10.0, 10.0)))
        assertTrue(w.putInQuickSlot(eraser, 0))
        assertEquals(eraser, c.quickSlots.first().stationery.id)
        assertEquals(eraser, s.reload().contents.quickSlots.first().stationery.id, "its place on the flap is saved")
        // Drop a loose tool between two slots: it goes in there.
        val loose = c.inkTools().first { !c.inQuickSlot(it.stationery.id) }.stationery.id
        assertTrue(w.putInQuickSlot(loose, 2))
        assertEquals(loose, c.quickSlots[2].stationery.id)
        assertEquals(7, c.quickSlots.size)
        // Full flap: a newcomer swaps with the one it lands on, which goes to the newcomer's old spot.
        val another = c.inkTools().first { !c.inQuickSlot(it.stationery.id) }
        assertTrue(w.putInQuickSlot(another.stationery.id, 6))
        assertEquals(8, c.quickSlots.size)
        val third = c.inkTools().first { !c.inQuickSlot(it.stationery.id) }
        val bumped = c.quickSlots[3].stationery.id
        assertTrue(w.putInQuickSlot(third.stationery.id, 3))
        assertEquals(third.stationery.id, c.quickSlots[3].stationery.id)
        assertEquals(third.place, c.item(bumped)!!.place, "the bumped tool takes the newcomer's old place")
        assertTrue(!w.putInQuickSlot(c.inkTools().first { !c.inQuickSlot(it.stationery.id) }.stationery.id, 0), "the eraser is never bumped")
        assertEquals(8, s.reload().contents.quickSlots.size)
    }

    /** BAG-21: a holder in a quick slot leaves its divider with all that is in it, and comes back whole. */
    @Test fun aHolderFitsAQuickSlot() {
        val s = setup(); val w = s.workshop(); val c = w.contents
        val book = c.containers.single { it.container.kind == ContainerKind.STICKER_BOOK }
        val stickers = c.itemsIn(book.id).map { it.id }
        assertTrue(stickers.isNotEmpty())
        assertTrue(w.putInQuickSlot(book.id, 1))
        for (b in listOf(c, s.reload().contents)) {
            assertEquals(book.id, b.onFlap[1].id); assertTrue(b.inQuickSlot(book.id))
            assertTrue(b.containersOn(book.place.divider).none { it.id == book.id }, "it is not on its divider too")
            assertEquals(stickers, b.itemsIn(book.id).map { it.id }, "its stickers are still in it")
            assertTrue(b.opensOver(b.liveDividers[0].id, book.id), "it opens whatever divider shows")
        }
        // A new sticker still goes into it.
        val made = w.keepSticker(StarterBag.STICKY, book.place, null)
        assertEquals(book.id, c.item(made)!!.place.container); w.undo()
        // Laid on another divider, everything in it goes along, in one step.
        val other = c.liveDividers.first { it.id != book.place.divider }.id
        assertTrue(w.takeOutOfQuickSlot(book.id, Place(other, 30.0, 20.0)))
        assertTrue(!c.inQuickSlot(book.id)); assertEquals(other, c.container(book.id)!!.place.divider)
        assertTrue(c.itemsIn(book.id).all { it.place.divider == other }); assertEquals(stickers.size, c.itemsIn(book.id).size)
        w.undo(); assertEquals(book.id, c.onFlap[1].id); assertEquals(book.place, c.container(book.id)!!.place)
        // From its menu it goes back to where it was.
        assertTrue(w.toggleQuickSlot(book.id)); assertTrue(c.containersOn(book.place.divider).any { it.id == book.id })
        // Pockets, loops and clipping pockets stay on their divider.
        val pocket = w.addContainer(ContainerKind.POCKET, "canvas", 0xFF6E8FA8.toInt(), Place(other, 20.0, 20.0))
        assertTrue(!w.putInQuickSlot(pocket, 0)); assertTrue(!w.toggleQuickSlot(pocket))
    }

    /** BAG-21: on a full flap a holder swaps like a tool; each lies where it can. */
    @Test fun aHolderSwapsOnAFullFlap() {
        val s = setup(); val w = s.workshop(); val c = w.contents
        while (c.flapHasRoom) assertTrue(w.toggleQuickSlot(c.inkTools().first { !c.inQuickSlot(it.id) && it.place.container == null }.id))
        val roll = c.containers.single { it.container.kind == ContainerKind.PEN_ROLL }; val at = c.onFlap.indexOfFirst { it != c.eraser }
        val pen = c.onFlap[at] as BagContents.Item
        assertTrue(!w.toggleQuickSlot(roll.id), "only eight")
        assertTrue(w.putInQuickSlot(roll.id, at))
        assertEquals(roll.id, c.onFlap[at].id); assertEquals(8, c.onFlap.size); assertEquals(7, c.quickSlots.size)
        assertEquals(pen.place, c.item(pen.id)!!.place, "the tool goes back to its own place")
        // A tool takes the holder's slot, and the holder is back on its divider.
        val loose = c.inkTools().first { !c.inQuickSlot(it.id) && it.place.container != roll.id }
        assertTrue(w.putInQuickSlot(loose.id, at))
        assertEquals(roll.place, c.container(roll.id)!!.place); assertTrue(c.containersOn(roll.place.divider).any { it.id == roll.id })
        // Thrown away, a holder leaves its slot, and it is there again once it is put back.
        w.undo(); w.trashContainer(roll.id); assertEquals(7, c.onFlap.size)
        w.restore(roll.id); assertEquals(roll.id, s.reload().contents.onFlap[at].id)
    }

    /** Owner (2026-12-20): pockets and loops so pens look properly held; a loop holds one. */
    @Test fun pocketsAndLoopsHoldTools() {
        val s = setup()
        val w = s.workshop()
        val c = w.contents
        val pens = c.liveDividers[2].id
        val pocket = w.addContainer(ContainerKind.POCKET, "canvas", 0xFF6E8FA8.toInt(), Place(pens, 20.0, 20.0))
        val loop = w.addContainer(ContainerKind.LOOP, "leather", 0xFF5A3A22.toInt(), Place(pens, 200.0, 20.0))
        val loose = c.inkTools().filter { !c.inQuickSlot(it.stationery.id) && it.place.container == null }.map { it.stationery.id }
        assertTrue(w.putIn(loose[0], pocket)); assertTrue(w.putIn(loose[1], pocket))
        assertEquals(2, c.itemsIn(pocket).size)
        assertTrue(w.putIn(loose[2], loop))
        assertTrue(!w.putIn(loose[3], loop), "a loop holds one tool")
        assertEquals(listOf(loose[2]), c.itemsIn(loop).map { it.stationery.id })
        // From a quick slot straight into the pocket, as one step.
        val slotted = c.quickSlots.first { it.stationery.tool == ToolType.PEN }.stationery.id
        assertTrue(w.putIn(slotted, pocket))
        assertTrue(!c.inQuickSlot(slotted)); assertEquals(3, c.itemsIn(pocket).size)
        w.undo()
        assertTrue(c.inQuickSlot(slotted)); assertEquals(2, c.itemsIn(pocket).size)
        val r = s.reload().contents
        assertEquals(ContainerKind.POCKET, r.container(pocket)!!.container.kind)
        assertEquals(ContainerKind.LOOP, r.container(loop)!!.container.kind)
        assertEquals(1, r.itemsIn(loop).size)
    }

    @Test fun createEditDuplicateMoveAndTrashAreSavedAndUndoable() {
        val s = setup()
        val w = s.workshop()
        val divider = w.contents.liveDividers[2].id
        val pen = w.create(ToolType.PEN, BrushStyle(ToolType.PEN, 0xFF2F6B4F.toInt(), 0.4f), Place(divider, 40.0, 90.0))
        val copy = w.duplicate(pen)!!
        assertEquals(w.contents.item(pen)!!.stationery.style, w.contents.item(copy)!!.stationery.style)
        w.setStyle(copy, BrushStyle(ToolType.PEN, 0xFFC0507A.toInt(), 0.6f))
        assertNotEquals(w.contents.item(pen)!!.stationery.style, w.contents.item(copy)!!.stationery.style)
        w.move(pen, Place(divider, 100.0, 120.0, 15f))
        w.trash(pen)
        assertNull(w.contents.items.firstOrNull { it.stationery.id == pen })

        val r = s.reload()
        assertEquals(Place(divider, 100.0, 120.0, 15f), r.contents.item(pen)!!.place)
        assertTrue(r.contents.item(pen)!!.stationery.trashedAt != null)
        assertEquals(0xFFC0507A.toInt(), s.writer.style(r.contents.item(copy)!!.stationery.style!!)!!.argb)

        // Undo all five steps, then the bag is as seeded.
        repeat(5) { assertTrue(w.undo()) }
        assertTrue(!w.undo())
        val back = s.reload()
        assertNull(back.contents.item(pen)); assertNull(back.contents.item(copy))
        assertTrue(w.redo())
        assertEquals(1, s.reload().contents.items.count { it.stationery.id == pen })
    }

    @Test fun theEraserCannotBeTrashedDuplicatedOrMade() {
        val s = setup()
        val w = s.workshop()
        val eraser = w.contents.eraser!!.stationery.id
        w.trash(eraser); assertNull(w.duplicate(eraser))
        assertEquals(eraser, w.contents.eraser!!.stationery.id)
        assertTrue(runCatching { w.create(ToolType.ERASER, null, w.contents.eraser!!.place) }.isFailure)
        w.trashDivider(w.contents.eraser!!.place.divider)
        assertTrue(w.contents.eraser != null, "the eraser's divider stays")
    }

    @Test fun aNewDividersTabCoversNoOtherAndUndoTakesItAway() {
        val s = setup(); val w = s.workshop()
        val before = w.contents.liveDividers.associate { it.id to it.tabX }
        val id = w.addDivider(0xFF7A3E5F.toInt(), "star")
        val x = w.contents.divider(id)!!.tabX
        assertTrue(before.values.all { abs(it - x) > 0.126f }, "a tab at $x clear of ${before.values}")
        assertEquals(before, w.contents.liveDividers.filter { it.id != id }.associate { it.id to it.tabX }, "no other tab moves (BAG-04)")
        w.undo()
        assertEquals(before.keys, w.contents.liveDividers.map { it.id }.toSet())
    }

    @Test fun theStencilMovesOnceToMakeRoomForNotebooks() {
        val s = setup()
        fun stencil() = s.writer.stationery(s.bag).first { it.tool == ToolType.HEADING }.id
        val seeded = s.writer.place(stencil())!!
        assertTrue(seeded.xMm > 200, "clear of the notebooks, which stand from the left")
        assertEquals(s.workshop().contents.notebookDivider, seeded.divider)
        // An older bag: the stencil at its old place, never moved by hand.
        s.writer.setPlace(stencil(), seeded.copy(xMm = 24.0))
        s.writer.db.exec("DELETE FROM meta WHERE key = ?", Settings.seeded("notebookroom", s.bag))
        StarterBag.makeRoomForNotebooksOnce(s.writer, s.bag)
        assertEquals(seeded.xMm, s.writer.place(stencil())!!.xMm)
        // Put back by hand, it stays.
        s.writer.setPlace(stencil(), seeded.copy(xMm = 24.0))
        StarterBag.makeRoomForNotebooksOnce(s.writer, s.bag)
        assertEquals(24.0, s.writer.place(stencil())!!.xMm)
    }

    @Test fun trashingADividerTakesItsItemsAsOneStep() {
        val s = setup()
        val w = s.workshop()
        val tints = w.contents.liveDividers[3]
        // Six tints and the ruler live there; the starter highlighter and wax in quick slots are on the flap instead.
        assertEquals(5, w.contents.itemsOn(tints.id).size)
        w.trashDivider(tints.id)
        assertEquals(4, w.contents.liveDividers.size)
        assertEquals(9, w.contents.inkTools().size)
        w.undo()
        assertEquals(15, w.contents.inkTools().size)
    }

    /** TOOL-03: ink keeps the snapshot it was drawn with; editing the tool only changes new ink. */
    @Test fun editingAToolNeverChangesExistingInk() {
        val s = setup()
        val w = s.workshop()
        val pen = w.contents.inkTools().first()
        val before = pen.stationery.style!!
        val beforeStyle = s.writer.style(before)!!
        val mark = Mark(Id.new(), Id.new(), before)
        w.setStyle(pen.stationery.id, beforeStyle.copy(argb = 0xFFC0392B.toInt(), sizeMm = 1.2f))
        s.sched.runAll()
        assertEquals(beforeStyle, s.writer.style(mark.style), "the old snapshot is untouched")
        assertNotEquals(before, w.contents.item(pen.stationery.id)!!.stationery.style)
    }

    @Test fun swatchesAreAddedOnceAndUndoable() {
        val s = setup()
        val w = s.workshop()
        w.addSwatch(0xFF123456.toInt()); w.addSwatch(0xFF123456.toInt())
        assertEquals(StarterBag.SWATCHES.size + 1, w.contents.swatches.size)
        assertEquals(0xFF123456.toInt(), s.reload().contents.swatches.last())
        w.undo()
        assertEquals(StarterBag.SWATCHES.size, s.reload().contents.swatches.size)
    }

    @Test fun aSwatchTakenOutLeavesWhatWearsItAlone() {
        val s = setup()
        val w = s.workshop()
        val mixed = 0xFF123456.toInt()
        val worn = w.contents.items.map { it.stationery.style }
        w.addSwatch(mixed)
        w.removeSwatch(mixed); w.removeSwatch(mixed)
        assertTrue(mixed !in w.contents.swatches)
        assertEquals(StarterBag.SWATCHES.size, s.reload().contents.swatches.size)
        assertEquals(worn, w.contents.items.map { it.stationery.style })
        w.undo()
        assertTrue(mixed in s.reload().contents.swatches, "taking a colour out can be undone")
    }

    @Test fun workshopOpsRoundTripThroughTheCodec() {
        val bag = Id.new(); val d = Divider(Id.new(), bag, "m", 0x11223344, "pen", 0.3f, t)
        val st = Stationery(Id.new(), bag, ToolType.PEN, Id.new(), null, t)
        val p = Place(d.id, 1.5, 2.5, 30f, Id.new())
        val e = Edit(Id.new(), bag, listOf(
            Op.AddStationery(st, p), Op.RemoveStationery(st, p), Op.SetStationeryStyle(st.id, null, Id.new()), Op.TrashStationery(st.id, null, t),
            Op.MoveItem(st.id, p, p.copy(container = null)), Op.AddDivider(d), Op.RemoveDivider(d), Op.SetDivider(d, d.copy(trashedAt = t)),
            Op.AddSwatch(bag, 3, 7), Op.RemoveSwatch(bag, 3, 7), Op.SetQuickSlots(bag, emptyList(), listOf(st.id, d.id)),
        ))
        val back = EditCodec.decode(EditCodec.encode(e))
        assertEquals(EditCodec.encode(e).toList(), EditCodec.encode(back).toList())
        assertEquals(11, back.ops.size)
    }
}
