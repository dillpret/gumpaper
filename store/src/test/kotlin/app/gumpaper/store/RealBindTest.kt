package app.gumpaper.store

// Spec: CREATE-05

import app.gumpaper.core.Id
import app.gumpaper.text.BiblePackage
import app.gumpaper.text.layout.BibleBinding
import app.gumpaper.text.layout.FontRef
import app.gumpaper.text.layout.TextMeasurer
import java.io.File
import java.nio.file.Files
import kotlin.test.Test
import kotlin.test.assertEquals

/** The whole real text binds with the defaults and with each layout choice (runs when GUMPAPER_ESV_DIR is set). */
class RealBindTest {
    private object HalfEm : TextMeasurer {
        override fun advance(text: String, font: FontRef, sizeMm: Float) = text.length * sizeMm * 0.5
    }

    @Test fun realTextBindsWithEveryLayoutChoice() {
        val dir = System.getenv("GUMPAPER_ESV_DIR")?.let(::File)?.takeIf { it.isDirectory } ?: return
        val db = JdbcDb(File(Files.createTempDirectory("gp-realbind").toFile(), "b.db").path)
        Schema.migrator.migrate(db) { error("fresh") }
        val s = Store(db)
        val source = BibleImport.import(s, BiblePackage.read { n -> File(dir, n).takeIf { it.exists() }?.readBytes() }, Id.new(), 1)
        val bag = BibleShelf.firstBag(s, Id::new, 1)
        for (b in listOf(BibleBinding(), BibleBinding(chapterPages = true), BibleBinding(verseLayout = BibleBinding.VerseLayout.VERSE_PER_LINE, hyphenate = false, justify = false, paragraphIndent = false, footnoteMarkers = true, xrefLetters = true, redLetters = true, bodyFamily = "atkinson-hyperlegible"))) {
            val draft = BibleShelf.newDraft(s, bag.id, source, b, 2, Id::new)
            val book = runCatching { BibleShelf.bindDraft(s, draft.id, HalfEm, 3, Id::new) }.getOrElse { throw AssertionError("binding failed with $b", it) }
            assertEquals(if (b.chapterPages) 1189 else 66, BibleShelf.scrolls(s, book).size)
        }
    }
}
