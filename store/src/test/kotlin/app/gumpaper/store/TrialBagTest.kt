package app.gumpaper.store

// Spec: CREATE-04

import app.gumpaper.core.Id
import app.gumpaper.core.MmRect
import app.gumpaper.core.model.BookKind
import app.gumpaper.text.BiblePackage
import app.gumpaper.text.layout.BibleBinding
import app.gumpaper.text.layout.FontRef
import app.gumpaper.text.layout.SampleNotes
import app.gumpaper.text.layout.TextMeasurer
import java.io.File
import java.nio.file.Files
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

class TrialBagTest {
    private object HalfEm : TextMeasurer {
        override fun advance(text: String, font: FontRef, sizeMm: Float) = text.length * sizeMm * 0.5
    }

    private fun words(n: Int) = (1..n).joinToString(" ") { if (it == 5) "shepherd" else "word$it" }
    private fun book(id: String, name: String, chapters: IntRange) = """{"schema":"gumpaper-bible-text/1","id":"$id","name":"$name","chapters":[""" +
        chapters.joinToString(",") { c -> """{"n":$c,"items":[""" + (1..14).joinToString(",") { v -> """{"k":"v","v":$v,"plain":"${words(24)}","runs":[{"t":"${words(24)}"}]}""" } + "]}" } + "]}"
    private val files = mapOf(
        "manifest.json" to """{"schema":"gumpaper-bible-manifest/1","id":"tst","name":"Test","abbrev":"T","edition":"x","books":[{"id":"GEN","name":"Genesis"},{"id":"PSA","name":"Psalms"},{"id":"MAT","name":"Matthew"}]}""",
        "GEN.json" to book("GEN", "Genesis", 1..3), "PSA.json" to book("PSA", "Psalms", 1..150), "MAT.json" to book("MAT", "Matthew", 1..6),
    )

    private fun store(): Store {
        val db = JdbcDb(File(Files.createTempDirectory("gp-trial").toFile(), "b.db").path)
        db.exec("PRAGMA foreign_keys = ON")
        Schema.migrator.migrate(db) { error("fresh") }
        return Store(db)
    }

    private class Real(val store: Store, val bag: Id, val source: Id)
    private fun real(): Real {
        val s = store()
        val source = BibleImport.import(s, BiblePackage.read { files[it]?.toByteArray() }, Id.new(), 1)
        val bag = BibleShelf.firstBag(s, Id::new, 1).id
        StarterBag.seedIfEmpty(s, bag, Id::new, 1)
        s.setMeta(Settings.LAST_BIBLE, "the owner's own"); s.setMeta(Settings.ERASER_DP, "12")
        return Real(s, bag, source)
    }

    private fun everything(s: Store) = s.db.query("SELECT name FROM sqlite_master WHERE type = 'table' ORDER BY name") { it.string(0) }
        .associateWith { t -> s.db.query("SELECT count(*) FROM $t") { it.long(0) }.single() }

    @Test fun theBagAndTheTextAreCopiedAndNothingElse() {
        val r = real(); val to = store()
        BibleShelf.newDraft(r.store, r.bag, r.source, BibleBinding(), 2, Id::new)
        val before = everything(r.store)
        TrialBag.copy(r.store, to, r.bag, r.source)
        assertEquals(before, everything(r.store), "copying changes nothing")
        fun tools(s: Store) = s.stationery(r.bag).map { t -> t to t.style?.let(s::look) }
        assertEquals(tools(r.store), tools(to), "every tool, looking as it did")
        assertEquals(r.store.quickSlots(r.bag), to.quickSlots(r.bag)); assertEquals(r.store.swatches(r.bag), to.swatches(r.bag))
        assertEquals(r.store.containers(r.bag).map { it.id }, to.containers(r.bag).map { it.id })
        assertEquals((1..150).toList(), BibleImport.chapterNumbers(to, r.source, "PSA"), "all of the text, for cross references")
        assertEquals(BibleImport.chapterItems(r.store, r.source, "PSA", 150), BibleImport.chapterItems(to, r.source, "PSA", 150))
        assertTrue(to.books(r.bag).isEmpty(), "none of the owner's books")
        assertNull(to.meta(Settings.LAST_BIBLE)); assertEquals("12", to.meta(Settings.ERASER_DP))
        assertEquals(false, StarterBag.seedIfEmpty(to, r.bag, Id::new, 3), "the bag is not filled a second time")
        assertEquals(r.store.stationery(r.bag).size, to.stationery(r.bag).size)
    }

    private fun sample(b: BibleBinding): Pair<Store, app.gumpaper.core.model.Book> {
        val r = real(); val to = store()
        TrialBag.copy(r.store, to, r.bag, r.source)
        return to to TrialBag.bindSample(to, r.bag, r.source, b, HalfEm, 5, Id::new)
    }

    @Test fun chapterPagesAreBoundAsPagesAndAScrollAsAScroll() {
        val (pages, a) = sample(BibleBinding(chapterPages = true))
        assertEquals(listOf("PSA/23", "PSA/24", "MAT/5"), BibleShelf.scrolls(pages, a).map { it.key })
        val (scroll, b) = sample(BibleBinding())
        assertEquals(listOf("PSA", "MAT"), BibleShelf.scrolls(scroll, b).map { it.key })
        assertEquals(listOf(23, 24), BibleShelf.layout(scroll, BibleShelf.scrolls(scroll, b)[0].surface)!!.chapters.map { it.chapter })
        assertEquals(BookKind.BIBLE, b.kind); assertEquals(b.id, BibleShelf.defaultBible(scroll, b.bag)?.id)
    }

    @Test fun theSampleNotesAreRealNotes() {
        val (s, bible) = sample(BibleBinding(chapterPages = true))
        val scrolls = BibleShelf.scrolls(s, bible)
        val picks = SampleNotes.pick(scrolls.map { BibleShelf.layout(s, it.surface)!! to it.bookId })
        assertEquals(listOf(SampleNotes.Kind.WORD, SampleNotes.Kind.BLOCK, SampleNotes.Kind.LINE), picks.map { it.kind })
        assertEquals(listOf(2, 1, 0), scrolls.map { s.annotations(it.surface.id).size }, "two on the first chapter's page, one on the next")
        for (n in s.annotations(scrolls[0].surface.id)) {
            val onPage = s.marksOf(n.id).filter { m -> s.portionsIn(scrolls[0].surface.id, MmRect(-1e4, -1e4, 1e4, 1e4)).any { it.mark == m } }
            assertEquals(1, onPage.size); assertNotNull(s.annotationOf(n.section))
            assertTrue(s.portionsIn(n.section, MmRect(-1e4, -1e4, 1e4, 1e4)).isNotEmpty(), "with writing in the margin")
        }
    }

    @Test fun aTextWithoutThosePassagesShowsItsFirstChapters() {
        val s = store()
        val few = files + ("manifest.json" to """{"schema":"gumpaper-bible-manifest/1","id":"tst","name":"Test","abbrev":"T","edition":"x","books":[{"id":"GEN","name":"Genesis"}]}""")
        val source = BibleImport.import(s, BiblePackage.read { few[it]?.toByteArray() }, Id.new(), 1)
        assertEquals(listOf("GEN" to listOf(1, 2)), SamplePassages.of(s, source).map { p -> p.book to p.chapters.map { it.number } })
    }
}
