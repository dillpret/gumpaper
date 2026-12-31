package app.gumpaper.store

// Spec: CREATE-01, CREATE-02, MARGIN-01, MARGIN-15, ENG-02, BIBLE-05, TEXT-04, BIBLE-02, BIBLE-03, CREATE-03, CREATE-05, CREATE-06, CREATE-07

import app.gumpaper.core.Id
import app.gumpaper.text.BiblePackage
import app.gumpaper.text.layout.BibleBinding
import app.gumpaper.text.layout.BibleBindingJson
import app.gumpaper.text.layout.FontRef
import app.gumpaper.text.layout.NotebookBinding
import app.gumpaper.text.layout.NotebookBindingJson
import app.gumpaper.text.layout.TextMeasurer
import java.io.File
import java.nio.file.Files
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNull
import kotlin.test.assertTrue

class BibleImportTest {
    private val manifest = """{"schema":"gumpaper-bible-manifest/1","id":"tst","name":"Test","abbrev":"T","edition":"x","books":[{"id":"GEN","name":"Genesis"},{"id":"EXO","name":"Exodus"}]}"""
    private fun book(id: String, name: String) =
        """{"schema":"gumpaper-bible-text/1","id":"$id","name":"$name","chapters":[{"n":1,"items":[{"k":"v","v":1,"plain":"a","runs":[{"t":"a","red":1}]}]},{"n":2,"items":[{"k":"v","v":1,"plain":"b","runs":[{"t":"b"}]}]}]}"""
    private val files = mapOf("manifest.json" to manifest, "GEN.json" to book("GEN", "Genesis"), "EXO.json" to book("EXO", "Exodus"))

    private fun store(): Store {
        val db = JdbcDb(File(Files.createTempDirectory("gp-bible").toFile(), "b.db").path)
        Schema.migrator.migrate(db) { error("fresh") }
        return Store(db)
    }

    @Test fun importsOnceInCanonicalOrder() {
        val s = store()
        val pkg = BiblePackage.read { files[it]?.toByteArray() }
        val id = BibleImport.import(s, pkg, Id.new(), 5)
        assertEquals(id, BibleImport.import(s, pkg, Id.new(), 6), "re-import is a no-op")
        assertEquals(listOf("GEN" to "Genesis", "EXO" to "Exodus"), BibleImport.books(s, id))
        assertTrue("\"red\":1" in BibleImport.chapterItems(s, id, "GEN", 1)!!)
        assertNull(BibleImport.chapterItems(s, id, "GEN", 3))
        assertEquals(listOf(1, 2), BibleImport.chapterNumbers(s, id, "GEN"))
        assertEquals(emptyList(), BibleImport.chapterNumbers(s, id, "REV"))
    }

    @Test fun realPackageImports() {
        val dir = System.getenv("GUMPAPER_ESV_DIR")?.let(::File)?.takeIf { it.isDirectory } ?: return
        val s = store()
        val pkg = BiblePackage.read { name -> File(dir, name).takeIf { it.exists() }?.readBytes() }
        val started = System.nanoTime()
        val id = BibleImport.import(s, pkg, Id.new(), 1)
        println("ESV import: ${(System.nanoTime() - started) / 1_000_000} ms")
        assertEquals(66, BibleImport.books(s, id).size)
        assertEquals(1189L, s.db.queryOne("SELECT COUNT(*) FROM text_division WHERE source_id = ? AND body IS NOT NULL", id.toBytes()) { it.long(0) })
        assertEquals((1..150).toList(), BibleImport.chapterNumbers(s, id, "PSA"))
        assertEquals(listOf(1), BibleImport.chapterNumbers(s, id, "JUD"))
        val ps23 = BibleImport.chapterItems(s, id, "PSA", 23)!!
        assertTrue("\"kind\":\"superscription\"" in ps23 && "\"sc\":1" in ps23)
    }

    private object HalfEm : TextMeasurer {
        override fun advance(text: String, font: FontRef, sizeMm: Float) = text.length * sizeMm * 0.5
    }

    @Test fun bindsABibleOfOneScrollPerBook() {
        val s = store()
        val source = BibleImport.import(s, BiblePackage.read { files[it]?.toByteArray() }, Id.new(), 5)
        val bag = BibleShelf.firstBag(s, Id::new, 5)
        assertEquals(bag, BibleShelf.firstBag(s, Id::new, 6))
        val steps = ArrayList<Int>()
        val book = BibleShelf.bind(s, bag.id, source, BibleBinding(redLetters = true), HalfEm, 7, Id::new) { d, _ -> steps += d }
        assertEquals(listOf(1, 2), steps)
        assertEquals(listOf(book), BibleShelf.bibles(s, bag.id))
        val scrolls = BibleShelf.scrolls(s, book)
        assertEquals(listOf("GEN" to "Genesis", "EXO" to "Exodus"), scrolls.map { it.bookId to it.name })
        val layout = BibleShelf.layout(s, scrolls[0].surface)!!
        assertEquals(listOf(1, 2), layout.chapters.map { it.chapter })
        assertEquals(layout.heightMm, scrolls[0].surface.size!!.height)
        assertTrue(BibleShelf.binding(s, book.id)!!.redLetters)
    }

    /** BIBLE-03: bound by chapter, every chapter is its own page, in canonical order. */
    @Test fun bindsOnePagePerChapterWhenChosen() {
        val s = store()
        val source = BibleImport.import(s, BiblePackage.read { files[it]?.toByteArray() }, Id.new(), 5)
        val bag = BibleShelf.firstBag(s, Id::new, 5)
        val book = BibleShelf.bind(s, bag.id, source, BibleBinding(chapterPages = true), HalfEm, 7, Id::new)
        val scrolls = BibleShelf.scrolls(s, book)
        assertEquals(listOf("GEN/1", "GEN/2", "EXO/1", "EXO/2"), scrolls.map { it.key })
        assertEquals(listOf("Genesis", "Genesis", "Exodus", "Exodus"), scrolls.map { it.name })
        scrolls.forEach { sc -> assertEquals(listOf(sc.chapter), BibleShelf.layout(s, sc.surface)!!.chapters.map { it.chapter }) }
        assertTrue(BibleShelf.binding(s, book.id)!!.chapterPages)
        // A whole-book binding keeps book keys.
        val whole = BibleShelf.bind(s, bag.id, source, BibleBinding(), HalfEm, 8, Id::new)
        assertEquals(listOf("GEN", "EXO"), BibleShelf.scrolls(s, whole).map { it.key })
    }

    /** CREATE-03, CREATE-05, CREATE-06, BIBLE-10: drafts save and resume, Bind freezes, one default. */
    @Test fun draftsSaveResumeAndBind() {
        val s = store()
        val source = BibleImport.import(s, BiblePackage.read { files[it]?.toByteArray() }, Id.new(), 5)
        val bag = BibleShelf.firstBag(s, Id::new, 5)
        val first = BibleShelf.bind(s, bag.id, source, BibleBinding(), HalfEm, 7, Id::new)
        assertEquals(first, BibleShelf.defaultBible(s, bag.id))
        // A second Bible starts as a draft with the first one's settings and no content.
        val draft = BibleShelf.newDraft(s, bag.id, source, BibleShelf.binding(s, first.id)!!.copy(paperArgb = 0xFFEFE6D2.toInt()), 8, Id::new)
        assertEquals(listOf(draft), BibleShelf.drafts(s, bag.id))
        assertEquals(listOf(first), BibleShelf.bibles(s, bag.id), "a draft is not a Bible yet")
        assertTrue(s.surfaces(draft.id).isEmpty())
        BibleShelf.saveDraft(s, draft.id, BibleShelf.binding(s, draft.id)!!.copy(bodySizeMm = 4.2f, redLetters = true))
        val resumed = BibleShelf.binding(s, draft.id)!!
        assertEquals(4.2f, resumed.bodySizeMm); assertEquals(0xFFEFE6D2.toInt(), resumed.paperArgb)
        BibleShelf.bindDraft(s, draft.id, HalfEm, 9, Id::new)
        assertEquals(listOf(first, draft), BibleShelf.bibles(s, bag.id))
        assertTrue(BibleShelf.drafts(s, bag.id).isEmpty())
        assertEquals(2, BibleShelf.scrolls(s, draft).size)
        assertTrue(runCatching { BibleShelf.saveDraft(s, draft.id, resumed) }.isFailure, "bound layout is frozen")
        // CREATE-07: the cover can still change after binding; the layout and paper cannot.
        val boundAt = s.binding(draft.id)!!.second
        BibleShelf.restyleCover(s, draft.id, coverArgb = 0xFF2D4A3E.toInt(), coverMaterial = "linen")
        val restyled = BibleShelf.binding(s, draft.id)!!
        assertEquals(0xFF2D4A3E.toInt(), restyled.coverArgb); assertEquals("linen", restyled.coverMaterial)
        assertEquals(resumed.copy(coverArgb = restyled.coverArgb, coverMaterial = "linen"), restyled)
        assertEquals(boundAt, s.binding(draft.id)!!.second, "still bound")
        assertEquals(first, BibleShelf.defaultBible(s, bag.id), "binding another Bible keeps the default")
        BibleShelf.setDefaultBible(s, bag.id, draft.id)
        assertEquals(draft.id, BibleShelf.defaultBible(s, bag.id)!!.id)
    }

    /** Old drafts without the appearance keys read with defaults; every option round-trips. */
    @Test fun bindingOptionsRoundTripAndOldJsonReads() {
        val b = BibleBinding(paperArgb = 0xFF101010.toInt(), coverMaterial = "linen", marginRuling = "dots", christArgb = 0xFFAA0000.toInt())
        assertEquals(b, BibleBindingJson.decode(BibleBindingJson.encode(b)))
        assertEquals(BibleBinding(), BibleBindingJson.decode("""{"columnWidthMm":120.0}"""))
    }

    /** Books once had page edges, plain, gilt or coloured. One bound with them opens as the same book without. */
    @Test fun booksBoundWithPageEdgesStillOpen() {
        val edges = ""","pageEdges":"coloured","edgeArgb":-6411486}"""
        val bible = BibleBinding(coverArgb = 0xFF7A2E2A.toInt(), coverMaterial = "leather")
        assertEquals(bible, BibleBindingJson.decode(BibleBindingJson.encode(bible).dropLast(1) + edges))
        val notebook = NotebookBinding(coverArgb = 0xFF2D3E5A.toInt(), ruling = "grid")
        assertEquals(notebook, NotebookBindingJson.decode(NotebookBindingJson.encode(notebook).dropLast(1) + edges))
    }

    /**
     * CREATE-01, CREATE-02: the first Bible is a draft with every default already chosen, and
     * binding it needs no choice at all. MARGIN-01, MARGIN-15: its magic margin is part of the
     * binding, with its own paper and ruling. ENG-02, BIBLE-05: the bound geometry is in
     * millimetres and fixed by the binding alone, so any screen or orientation shows the same page.
     */
    @Test fun theFirstDraftBindsWithDefaultsAndItsMarginIsPartOfTheBinding() {
        val s = store()
        val source = BibleImport.import(s, BiblePackage.read { files[it]?.toByteArray() }, Id.new(), 5)
        val bag = BibleShelf.firstBag(s, Id::new, 5)
        assertTrue(BibleShelf.drafts(s, bag.id).isEmpty())
        val draft = BibleShelf.newDraft(s, bag.id, source, BibleBinding(), 6, Id::new)
        val defaults = BibleShelf.binding(s, draft.id)!!
        assertTrue(defaults.marginPaperArgb != 0 && defaults.marginRuling.isNotEmpty(), "the margin comes with the binding")
        val bound = BibleShelf.bindDraft(s, draft.id, HalfEm, 7, Id::new)
        assertEquals(listOf(bound.id), BibleShelf.bibles(s, bag.id).map { it.id })
        val layout = BibleShelf.layout(s, BibleShelf.scrolls(s, bound)[0].surface)!!
        assertEquals(defaults.pageWidthMm, layout.widthMm, 1e-6)
        // The same binding typesets to the same millimetres every time (no screen in the input).
        val again = BibleShelf.bind(s, bag.id, source, defaults, HalfEm, 8, Id::new)
        val layout2 = BibleShelf.layout(s, BibleShelf.scrolls(s, again)[0].surface)!!
        assertEquals(layout.widthMm, layout2.widthMm); assertEquals(layout.heightMm, layout2.heightMm)
        assertEquals(layout.runs.map { it.x to it.baseline }, layout2.runs.map { it.x to it.baseline })
        // MARGIN-15: margin paper and ruling are set apart from the Bible paper.
        val own = BibleShelf.bind(s, bag.id, source, defaults.copy(paperArgb = 0xFF20242E.toInt(), marginPaperArgb = 0xFFF4E9D0.toInt(), marginRuling = "grid"), HalfEm, 9, Id::new)
        val b = BibleShelf.binding(s, own.id)!!
        assertEquals(0xFF20242E.toInt(), b.paperArgb); assertEquals(0xFFF4E9D0.toInt(), b.marginPaperArgb); assertEquals("grid", b.marginRuling)
    }
}
