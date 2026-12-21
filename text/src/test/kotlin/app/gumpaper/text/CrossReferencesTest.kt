package app.gumpaper.text

import app.gumpaper.core.xref.Verse
import app.gumpaper.core.xref.XrefIndex
import java.io.File
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

class CrossReferencesTest {
    private fun verse(v: Int, text: String) = """{"k":"v","v":$v,"plain":"$text","runs":[{"t":"$text"}]}"""
    private val chapters = mapOf(
        ("GEN" to 1) to "[" + (1..31).joinToString(",") { verse(it, "Gen one $it.") } + "]",
        ("GEN" to 2) to "[" + (1..25).joinToString(",") { verse(it, "Gen two $it.") } + "]",
        ("MAT" to 17) to "[" + ((1..20) + (22..27)).joinToString(",") { verse(it, "Matt $it.") } + "]",
        ("MAT" to 18) to "[" + (1..35).joinToString(",") { verse(it, "Matt eighteen $it.") } + "]",
    )
    private val index = XrefIndex.fromOpenBible("""
        From Verse	To Verse	Votes	# 2026-12-14
        Matt.18.1	Gen.1.31-Gen.2.3	10
        Matt.18.1	Matt.17.21	9
        Matt.18.1	Gen.2.4	8
        Matt.18.1	Matt.17.20-Matt.17.22	7
        Matt.18.1	Gen.2.24-Exod.1.1	6
    """.trimIndent().lineSequence())
    private val refs = CrossReferences(index, mapOf("GEN" to "Genesis", "MAT" to "Matthew")) { b, c -> chapters[b to c] }
    private val from = Verse.of("MAT", 18, 1)!!

    @Test fun `XREF-03 rows show the full reference and a short preview, long ranges as +N verses`() {
        val rows = refs.rows(from)
        assertEquals(listOf("Genesis 1:31\u20132:3", "Matthew 17:21", "Genesis 2:4", "Matthew 17:20-22", "Genesis 2:24-25"), rows.map { it.label })
        assertEquals("31 Gen one 31. 1 Gen two 1.", rows[0].preview)
        assertEquals(2, rows[0].moreVerses)
        assertEquals("Gen two 4.", rows[2].preview)
        assertEquals(Verse.of("GEN", 2, 3), rows[0].last)
    }

    @Test fun `XREF-08 a verse the ESV leaves out is listed as omitted and has no text`() {
        val rows = refs.rows(from)
        assertTrue(rows[1].omitted)
        assertFalse(rows[1].missing, "the chapter is there; only the verse is left out")
        assertFalse(refs.exists(Verse.of("MAT", 17, 21)!!))
        // A range around the gap is clippable: it holds the verses that exist.
        assertFalse(rows[3].omitted)
        assertEquals("20 Matt 20. 22 Matt 22.", rows[3].preview)
    }

    @Test fun `XREF-09 a book the Bible lacks is reported missing, not guessed`() {
        val r = refs.row(XrefIndex.Target(Verse.of("REV", 22, 2)!!, null))
        assertTrue(r.omitted && r.missing)
        assertEquals("Revelation 22:2", r.label, "named even though this Bible lacks the book")
    }

    @Test fun `CLIP-06 a range running into the next book stops at the end of its own`() {
        val r = refs.rows(from)[4]
        assertEquals(Verse.of("GEN", 2, 25), r.last)
    }

    @Test fun `XREF-02 access to more rows pages through the same order`() {
        assertEquals(listOf("Genesis 2:4", "Matthew 17:20-22"), refs.rows(from, from = 2, limit = 2).map { it.label })
        assertEquals(5, refs.count(from))
    }

    /** The bundled snapshot itself (XREF-09): it decodes, and the best-known references are where OpenBible ranks them. */
    @Test fun `the bundled snapshot decodes and ranks Genesis 1-1 like OpenBible`() {
        val f = listOf(File("../app/src/main/assets/xref/openbible.gpxr"), File("app/src/main/assets/xref/openbible.gpxr")).first { it.exists() }
        val idx = XrefIndex.decode(f.readBytes())
        assertEquals(CrossReferences.BUNDLED_SNAPSHOT, idx.snapshot, "About names the bundled snapshot")
        assertEquals(343_628, idx.referenceCount)
        val gen = idx.from(Verse.of("GEN", 1, 1)!!)
        assertEquals(listOf("JHN 1:1", "HEB 11:3", "ISA 45:18"), gen.take(3).map { it.start.toString() })
        assertEquals(Verse.of("JHN", 1, 3), gen[0].end)
        assertTrue(idx.count(Verse.of("JHN", 3, 16)!!) > 20)
    }

    /** With the real ESV package (GUMPAPER_ESV_DIR), Matthew 17:21 is labelled, never clipped. */
    @Test fun `real package - omitted verses are labelled`() {
        val dir = System.getenv("GUMPAPER_ESV_DIR")?.let(::File)?.takeIf { it.isDirectory } ?: return
        val pkg = BiblePackage.read { name -> File(dir, name).takeIf { it.exists() }?.readBytes() }
        val f = listOf(File("../app/src/main/assets/xref/openbible.gpxr"), File("app/src/main/assets/xref/openbible.gpxr")).first { it.exists() }
        val books = pkg.books.associateBy { it.id }
        val real = CrossReferences(XrefIndex.decode(f.readBytes()), pkg.books.associate { it.id to it.name }) { b, c -> books[b]?.chapters?.getOrNull(c - 1)?.itemsJson }
        val r = real.row(XrefIndex.Target(Verse.of("MAT", 17, 21)!!, null))
        assertTrue(r.omitted)
        val heb = real.rows(Verse.of("GEN", 1, 1)!!).first()
        assertEquals("John 1:1-3", heb.label)
        assertTrue(heb.preview.isNotBlank())
        // Every one of John 3:16's references resolves to text or an explicit omission.
        val started = System.nanoTime()
        val rows = real.rows(Verse.of("JHN", 3, 16)!!)
        println("John 3:16: ${rows.size} rows in ${(System.nanoTime() - started) / 1_000_000} ms")
        assertTrue(rows.all { it.omitted || it.preview.isNotBlank() })
    }
}
