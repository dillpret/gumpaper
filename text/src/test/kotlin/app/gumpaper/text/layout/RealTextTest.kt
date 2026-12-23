package app.gumpaper.text.layout

// Spec: TEXT-03, TEXT-05, ENG-01

import app.gumpaper.text.BiblePackage
import app.gumpaper.text.ScriptureItem
import java.io.File
import kotlin.test.assertEquals
import kotlin.test.assertTrue
import org.junit.Test

/**
 * Runs only where the real package is available (GUMPAPER_ESV_DIR): typesets every book of the
 * Bible and checks that every verse's words, read back from the layout, are its exact text.
 * Also writes preview PNGs of a few pages to build/preview for looking at.
 */
class RealTextTest {
    @Test fun wholeBibleTypesetsAndReadsBack() {
        val dir = System.getenv("GUMPAPER_ESV_DIR")?.let(::File)?.takeIf { it.isDirectory } ?: return
        val pkg = BiblePackage.read { name -> File(dir, name).takeIf { it.exists() }?.readBytes() }
        val binding = BibleBinding()
        var words = 0
        var bytes = 0L
        val started = System.nanoTime()
        for (book in pkg.books) {
            val chapters = book.chapters.map { BibleTypesetter.Chapter(it.number, ScriptureItem.parseChapter(it.itemsJson)) }
            val layout = BibleTypesetter(binding, FixedMeasurer).typeset(chapters)
            bytes += layout.encode().size
            words += layout.runs.size
            for (r in layout.runs) if (r.charLength > 0) assertTrue(r.x + r.width <= binding.marginLeftMm + binding.columnWidthMm + 0.01, "${book.id} ${r.chapter}:${r.verse} '${r.text}' overflows")
            val byVerse = layout.runs.filter { it.charLength > 0 }.groupBy { it.chapter to it.verse }
            for (ch in chapters) for (item in ch.items.filterIsInstance<ScriptureItem.Verse>()) {
                if (item.part > 1) continue
                val plain = ch.items.filterIsInstance<ScriptureItem.Verse>().filter { it.verse == item.verse }.joinToString(" ") { it.plain }
                val got = CharArray(plain.length) { ' ' }
                for (r in byVerse[ch.number to item.verse].orEmpty()) r.text.take(r.charLength).forEachIndexed { i, c ->
                    assertTrue(r.charStart + i < got.size, "${book.id} ${ch.number}:${item.verse} run '${r.text}' at ${r.charStart} beyond '$plain'")
                    got[r.charStart + i] = c
                }
                assertEquals(plain.uppercase(), String(got).uppercase(), "${book.id} ${ch.number}:${item.verse}")
            }
        }
        val ms = (System.nanoTime() - started) / 1_000_000
        println("typeset ${pkg.books.size} books, $words runs, ${bytes / 1024} KiB stored, $ms ms")
    }

    @Test fun previewPages() {
        val dir = System.getenv("GUMPAPER_ESV_DIR")?.let(::File)?.takeIf { it.isDirectory } ?: return
        val pkg = BiblePackage.read { name -> File(dir, name).takeIf { it.exists() }?.readBytes() }
        fun book(id: String, b: BibleBinding = BibleBinding()): FrozenLayout {
            val bk = pkg.books.first { it.id == id }
            val started = System.nanoTime()
            val l = BibleTypesetter(b, AwtMeasurer).typeset(bk.chapters.map { BibleTypesetter.Chapter(it.number, ScriptureItem.parseChapter(it.itemsJson)) })
            println("$id with real fonts: ${(System.nanoTime() - started) / 1_000_000} ms, ${l.encode().size / 1024} KiB")
            return l
        }
        val out = File(repoRoot, "build/preview")
        val gen = book("GEN"); renderPng(gen, 0.0, 180.0, File(out, "gen-1.png"))
        val psa = book("PSA"); psa.chapterTop(119)!!.let { renderPng(psa, it - 5, 180.0, File(out, "psa-119.png")) }
        psa.chapterTop(3)!!.let { renderPng(psa, it - 5, 120.0, File(out, "psa-3.png")) }
        val mat = book("MAT", BibleBinding(redLetters = true)); mat.chapterTop(5)!!.let { renderPng(mat, it - 5, 180.0, File(out, "mat-5-red.png")) }
        val mat2 = book("MAT", BibleBinding(verseLayout = BibleBinding.VerseLayout.VERSE_PER_LINE, verseNumbers = BibleBinding.VerseNumbers.MARGIN, justify = false, dropChapterNumeral = false, bodyFamily = "literata", headingFamily = "literata", bodySizeMm = 3.2f))
        mat2.chapterTop(5)!!.let { renderPng(mat2, it - 5, 120.0, File(out, "mat-5-verse-lines.png")) }
    }
}
