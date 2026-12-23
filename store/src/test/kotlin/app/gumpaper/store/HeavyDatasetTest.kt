package app.gumpaper.store

// Spec: PERF-11

import app.gumpaper.core.Id
import app.gumpaper.core.MmRect
import app.gumpaper.text.BiblePackage
import app.gumpaper.text.layout.BibleBinding
import app.gumpaper.text.layout.FontRef
import app.gumpaper.text.layout.NotebookBinding
import app.gumpaper.text.layout.TextMeasurer
import java.io.File
import java.nio.file.Files
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

class HeavyDatasetTest {
    private object HalfEm : TextMeasurer {
        override fun advance(text: String, font: FontRef, sizeMm: Float) = text.length * sizeMm * 0.5
    }

    /** A small Bible: two books of 20 chapters of 25 verses each. */
    private fun files(): Map<String, String> {
        fun verses(c: Int) = (1..25).joinToString(",") { v -> """{"k":"v","v":$v,"plain":"word $c $v again and again","runs":[{"t":"word $c $v again and again"}]}""" }
        fun book(id: String, name: String) = """{"schema":"gumpaper-bible-text/1","id":"$id","name":"$name","chapters":[${(1..20).joinToString(",") { c -> """{"n":$c,"items":[${verses(c)}]}""" }}]}"""
        return mapOf(
            "manifest.json" to """{"schema":"gumpaper-bible-manifest/1","id":"tst","name":"Test","abbrev":"T","edition":"x","books":[{"id":"GEN","name":"Genesis"},{"id":"EXO","name":"Exodus"}]}""",
            "GEN.json" to book("GEN", "Genesis"), "EXO.json" to book("EXO", "Exodus"),
        )
    }

    @Test fun populatesHalfTheVersesAndTheNotesDeterministically() {
        fun build(): Pair<Store, HeavyDataset.Report> {
            val db = JdbcDb(File(Files.createTempDirectory("gp-heavy").toFile(), "h.db").path)
            Schema.migrator.migrate(db) { error("fresh") }
            val s = Store(db)
            val f = files()
            val source = BibleImport.import(s, BiblePackage.read { f[it]?.toByteArray() }, Id.new(), 1)
            val bag = BibleShelf.firstBag(s, Id::new, 1)
            val bible = BibleShelf.bind(s, bag.id, source, BibleBinding(), HalfEm, 2, Id::new)
            return s to HeavyDataset.populate(s, bible, HeavyDataset.Spec(notes = 200, longNotes = 2, screenMm = 40.0), now = 1_000_000_000_000)
        }
        val (s, r) = build()
        val share = r.markedVerses.toDouble() / r.verses
        assertTrue(share in 0.42..0.58, "about half the verse lines are marked: $share")
        assertEquals(200, r.notes)
        assertEquals(r.notes.toLong(), s.db.queryOne("SELECT COUNT(*) FROM annotation") { it.long(0) })
        assertEquals(r.portions.toLong(), s.db.queryOne("SELECT COUNT(*) FROM ink_portion") { it.long(0) })
        // Long notes run ten screens deep.
        val deepest = s.db.queryOne("SELECT MAX(origin_y) FROM ink_portion p JOIN surface f ON f.seq = p.surface_seq WHERE f.kind = 'margin-section'") { it.double(0) }!!
        assertTrue(deepest > 40.0 * 9, "deepest section writing at $deepest mm")
        // The spatial index finds the marks: a query over a scroll's first page returns ink.
        val scroll = s.db.queryOne("SELECT id FROM surface WHERE kind = 'scroll' LIMIT 1") { Id.fromBytes(it.bytes(0)) }!!
        assertTrue(s.inkIn(scroll, MmRect(0.0, 0.0, 300.0, 200.0)).isNotEmpty())
        // Same seed, same data.
        assertEquals(r, build().second)
    }

    /** PERF-06: a long canvas full of handwriting, found by the spatial index far down. */
    @Test fun fillsALongCanvas() {
        val db = JdbcDb(File(Files.createTempDirectory("gp-canvas").toFile(), "c.db").path)
        Schema.migrator.migrate(db) { error("fresh") }
        val s = Store(db)
        val bag = BibleShelf.firstBag(s, Id::new, 1)
        val b = NotebookBinding(paged = false, widthMm = null, heightMm = null)
        val draft = NotebookShelf.newDraft(s, bag.id, b, 1, Id::new)
        val canvas = NotebookShelf.bind(s, draft.id, 2, Id::new)
        val n = HeavyDataset.populateCanvas(s, canvas, lengthMm = 1000.0)
        assertTrue(n > 1000, "strokes $n")
        assertEquals(n.toLong(), s.db.queryOne("SELECT COUNT(*) FROM ink_portion") { it.long(0) })
        assertTrue(s.inkIn(canvas.id, MmRect(0.0, 900.0, 200.0, 1000.0)).isNotEmpty())
        assertTrue(s.inkIn(canvas.id, MmRect(0.0, 1100.0, 200.0, 1300.0)).isEmpty())
    }
}
