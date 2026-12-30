package app.gumpaper.store

// Spec: BIBLE-08, BIBLE-09, BIBLE-10, NAV-08, SAFE-09, SAFE-10, SAFE-12, MARGIN-14

import app.gumpaper.core.Id
import app.gumpaper.core.MmPoint
import app.gumpaper.core.MmRect
import app.gumpaper.core.bag.BagInk
import app.gumpaper.core.bag.Kept
import app.gumpaper.core.bag.KeptOn
import app.gumpaper.core.edit.Edit
import app.gumpaper.core.edit.Op
import app.gumpaper.core.model.Annotation
import app.gumpaper.core.model.Book
import app.gumpaper.core.model.BrushStyle
import app.gumpaper.core.model.InkPortion
import app.gumpaper.core.model.Mark
import app.gumpaper.core.model.Surface
import app.gumpaper.core.model.SurfaceKind
import app.gumpaper.core.model.ToolType
import app.gumpaper.text.BiblePackage
import app.gumpaper.text.layout.BibleBinding
import app.gumpaper.text.layout.FontRef
import app.gumpaper.text.layout.TextMeasurer
import java.io.File
import java.nio.file.Files
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNull
import kotlin.test.assertTrue

class BibleDeleteTest {
    private val manifest = """{"schema":"gumpaper-bible-manifest/1","id":"tst","name":"Test","abbrev":"T","edition":"x","books":[{"id":"GEN","name":"Genesis"}]}"""
    private val gen = """{"schema":"gumpaper-bible-text/1","id":"GEN","name":"Genesis","chapters":[{"n":1,"items":[{"k":"v","v":1,"plain":"a","runs":[{"t":"a"}]}]}]}"""

    private object HalfEm : TextMeasurer {
        override fun advance(text: String, font: FontRef, sizeMm: Float) = text.length * sizeMm * 0.5
    }

    private fun store(): Store {
        val db = JdbcDb(File(Files.createTempDirectory("gp-bibledel").toFile(), "b.db").path)
        Schema.migrator.migrate(db) { error("fresh") }
        return Store(db)
    }

    private fun count(s: Store, sql: String, vararg args: Any?) = s.db.queryOne(sql, *args) { it.long(0) }!!

    /** A note with one mark on [book]'s first scroll, plus a loose mark, and one history row. */
    private fun annotate(s: Store, book: Book, style: Id) {
        val scroll = BibleShelf.scrolls(s, book).first().surface
        val section = Surface(Id.new(), book.id, SurfaceKind.MARGIN_SECTION, parent = scroll.id, orderKey = "", size = null, createdAt = 1, modifiedAt = 1)
        val note = Annotation(Id.new(), book.id, scroll.id, section.id, null, 0xFFFFD000.toInt(), 1)
        fun portion(mark: Id, x: Double) = InkPortion(Id.new(), mark, scroll.id, MmPoint(x, 10.0), MmRect(x, 9.0, x + 5, 11.0), byteArrayOf(1, 0, 0))
        val noted = Mark(Id.new(), Id.new(), style, annotation = note.id)
        val loose = Mark(Id.new(), Id.new(), style)
        Edits.apply(s, Edit(Id.new(), book.id, listOf(Op.AddAnnotation(note, section), Op.AddMark(noted, listOf(portion(noted.id, 10.0))), Op.AddMark(loose, listOf(portion(loose.id, 30.0))))))
        s.db.exec("INSERT INTO history(workspace_id, seq, done, data, created_at) VALUES (?, 1, 1, ?, 1)", book.id.toBytes(), byteArrayOf(0))
    }

    @Test fun lastBibleStaysAndDeletingTheDefaultHandsItOn() {
        val s = store()
        val source = BibleImport.import(s, BiblePackage.read { mapOf("manifest.json" to manifest, "GEN.json" to gen)[it]?.toByteArray() }, Id.new(), 1)
        val bag = BibleShelf.firstBag(s, Id::new, 1).id
        val a = BibleShelf.bind(s, bag, source, BibleBinding(), HalfEm, 2, Id::new)
        // BIBLE-08: the only Bible can't go.
        assertFalse(BibleShelf.canTrash(s, a))
        assertFalse(BibleShelf.trash(s, a, null, 3))
        assertEquals(listOf(a), BibleShelf.bibles(s, bag))

        val b = BibleShelf.bind(s, bag, source, BibleBinding(), HalfEm, 4, Id::new)
        val c = BibleShelf.bind(s, bag, source, BibleBinding(), HalfEm, 5, Id::new)
        s.setMeta(Settings.LAST_BIBLE, a.id.toString())
        // BIBLE-10: deleting the default asks for the next one; the choice sticks.
        assertTrue(BibleShelf.trash(s, a, c.id, 6))
        assertEquals(c.id, BibleShelf.defaultBible(s, bag)!!.id)
        assertEquals(listOf(b.id, c.id), BibleShelf.bibles(s, bag).map { it.id })
        assertEquals(listOf(a.id), BibleShelf.trashed(s, bag).map { it.id })
        // NAV-08: its history and last-open mark are gone.
        assertEquals("", s.meta(Settings.LAST_BIBLE))
        // A trashed Bible doesn't count (BIBLE-08): with b gone too, c is the last one.
        assertTrue(BibleShelf.trash(s, b, null, 7))
        assertFalse(BibleShelf.canTrash(s, c))
        assertEquals(listOf(b.id, a.id), BibleShelf.trashed(s, bag).map { it.id }, "newest first")
        // Restoring a former default does not make it default again.
        BibleShelf.restore(s, a.id)
        assertEquals(c.id, BibleShelf.defaultBible(s, bag)!!.id)
        assertEquals(listOf(a.id, c.id), BibleShelf.bibles(s, bag).map { it.id })
    }

    @Test fun disposalRemovesTheBibleAsOneUnitAndLeavesOthersAlone() {
        val s = store()
        val source = BibleImport.import(s, BiblePackage.read { mapOf("manifest.json" to manifest, "GEN.json" to gen)[it]?.toByteArray() }, Id.new(), 1)
        val bag = BibleShelf.firstBag(s, Id::new, 1).id
        val keep = BibleShelf.bind(s, bag, source, BibleBinding(), HalfEm, 2, Id::new)
        val gone = BibleShelf.bind(s, bag, source, BibleBinding(), HalfEm, 3, Id::new)
        val style = s.internStyle(BrushStyle(ToolType.PEN, 0xFF203040.toInt(), 0.5f), Id.new())
        annotate(s, keep, style); annotate(s, gone, style)
        // BAG-17: names written on the covers.
        s.setKept(bag, KeptOn(keep.id, Kept.LABEL), byteArrayOf(1))
        for (part in BagInk.ofBook(gone.id)) for (what in listOf(Kept.LABEL, Kept.SPINE_OUT, Kept.PLACE)) s.setKept(bag, KeptOn(part, what), byteArrayOf(3))
        assertEquals(2L, count(s, "SELECT COUNT(*) FROM annotation"))
        assertEquals(4L, count(s, "SELECT COUNT(*) FROM mark"))

        assertTrue(runCatching { BibleShelf.dispose(s, gone) }.isFailure, "only from the wastebasket")
        BibleShelf.trash(s, gone, null, 4)
        // BIBLE-09: in the wastebasket everything is still there, so a restore brings it all back.
        assertEquals(2L, count(s, "SELECT COUNT(*) FROM annotation"))
        val trashed = BibleShelf.trashed(s, bag).single()
        BibleShelf.dispose(s, trashed)
        assertTrue(BibleShelf.trashed(s, bag).isEmpty())
        assertTrue(s.books(bag).none { it.id == gone.id })
        assertTrue(s.surfaces(gone.id).isEmpty())
        assertNull(s.binding(gone.id))
        assertEquals(0L, count(s, "SELECT COUNT(*) FROM history WHERE workspace_id = ?", gone.id.toBytes()), "SAFE-12: its undo history goes too")
        // The other Bible keeps its note, marks, ink and history.
        assertEquals(1L, count(s, "SELECT COUNT(*) FROM annotation"))
        assertEquals(2L, count(s, "SELECT COUNT(*) FROM mark"))
        assertEquals(2L, count(s, "SELECT COUNT(*) FROM ink_portion"))
        assertEquals(count(s, "SELECT COUNT(*) FROM ink_portion"), count(s, "SELECT COUNT(*) FROM ink_portion_box"))
        assertEquals(1L, count(s, "SELECT COUNT(*) FROM history WHERE workspace_id = ?", keep.id.toBytes()))
        assertEquals(listOf(keep), BibleShelf.bibles(s, bag))
        assertEquals(setOf(KeptOn(keep.id, Kept.LABEL)), s.kept(bag).keys, "the cover name goes with its Bible")
    }

    /** SAFE-09, MARGIN-14: a deleted note waits in the wastebasket, comes back linked, or goes for good. */
    @Test fun deletedNotesRestoreWithTheirLinksOrGoForGood() {
        val s = store()
        val source = BibleImport.import(s, BiblePackage.read { mapOf("manifest.json" to manifest, "GEN.json" to gen)[it]?.toByteArray() }, Id.new(), 1)
        val bag = BibleShelf.firstBag(s, Id::new, 1).id
        val bible = BibleShelf.bind(s, bag, source, BibleBinding(), HalfEm, 2, Id::new)
        val style = s.internStyle(BrushStyle(ToolType.PEN, 0xFF203040.toInt(), 0.5f), Id.new())
        annotate(s, bible, style)
        val note = s.annotations(BibleShelf.scrolls(s, bible).first().surface.id).single()
        val marks = s.marksOf(note.id)
        // Writing in the note's own section.
        val inSection = Mark(Id.new(), Id.new(), style).also(s::insertMark)
        s.insertPortion(InkPortion(Id.new(), inSection.id, note.section, MmPoint(2.0, 2.0), MmRect(2.0, 1.0, 6.0, 3.0), byteArrayOf(1, 0, 0)))

        // Delete as study does: trash the note, unlink its marks, remember the links.
        Edits.apply(s, Edit(Id.new(), bible.id, listOf(Op.TrashAnnotation(note.id, null, 50)) + marks.map { Op.SetMarkAnnotation(it, note.id, null) }))
        BibleShelf.saveNoteLinks(s, note.id, marks)
        val trashed = BibleShelf.trashedNotes(s, bag).single()
        assertEquals(note.id, trashed.id); assertEquals("Genesis", trashed.bookName); assertEquals(50L, trashed.at)
        assertEquals(marks, BibleShelf.noteLinks(s, note.id))

        // Restore links the marks again.
        Edits.apply(s, Edit(Id.new(), bible.id, listOf(Op.TrashAnnotation(note.id, 50, null)) + BibleShelf.noteLinks(s, note.id).map { Op.SetMarkAnnotation(it, null, note.id) }))
        assertTrue(BibleShelf.trashedNotes(s, bag).isEmpty())
        assertEquals(marks, s.marksOf(note.id))

        // A note with nothing left in it has nothing to put back, so it isn't listed (MARGIN-14).
        val section = Surface(Id.new(), bible.id, SurfaceKind.MARGIN_SECTION, parent = note.scroll, orderKey = "", size = null, createdAt = 40, modifiedAt = 40)
        val blank = Annotation(Id.new(), bible.id, note.scroll, section.id, null, 0xFFFFD000.toInt(), 40)
        s.insertAnnotation(blank, section)
        Edits.apply(s, Edit(Id.new(), bible.id, listOf(Op.TrashAnnotation(blank.id, null, 55))))
        assertTrue(BibleShelf.trashedNotes(s, bag).isEmpty())
        s.disposeNote(blank.id)

        // Delete again, then throw away: the section and its writing go, the Bible marks stay plain.
        Edits.apply(s, Edit(Id.new(), bible.id, listOf(Op.TrashAnnotation(note.id, null, 60)) + marks.map { Op.SetMarkAnnotation(it, note.id, null) }))
        // SAFE-10: the wastebasket shows what it holds; throwing away frees it.
        val held = s.wastebasketBytes(bag)
        assertTrue(held >= 3 + 64, "the section's writing is counted: $held")
        s.disposeNote(note.id)
        assertEquals(0L, s.wastebasketBytes(bag))
        assertTrue(BibleShelf.trashedNotes(s, bag).isEmpty())
        assertEquals(0L, count(s, "SELECT COUNT(*) FROM annotation"))
        assertEquals(0L, count(s, "SELECT COUNT(*) FROM surface WHERE id = ?", note.section.toBytes()))
        assertNull(s.mark(inSection.id), "writing in the section is gone")
        assertEquals(2L, count(s, "SELECT COUNT(*) FROM mark"), "the Bible's marks stay")
        assertEquals(0L, count(s, "SELECT COUNT(*) FROM mark WHERE annotation_id IS NOT NULL"))
        assertEquals(0L, count(s, "SELECT COUNT(*) FROM history WHERE workspace_id = ?", bible.id.toBytes()))
    }
}
