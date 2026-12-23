package app.gumpaper.text

// Spec: CREATE-10, XREF-05, XREF-08, XREF-09

import app.gumpaper.core.xref.Verse
import app.gumpaper.core.xref.XrefIndex
import java.io.File
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

class PrintedReferenceTest {
    private fun read(s: String) = PrintedReference.parse(s)

    @Test fun `CREATE-10 every shape a printed list uses is read`() {
        assertEquals(PrintedReference("GEN", 5, 3, 5, 3), read("Genesis 5:3"))
        assertEquals(PrintedReference("1CH", 1, 2, 1, 4), read("1 Chronicles 1:2\u20134"))
        assertEquals(PrintedReference("ISA", 52, 13, 53, 12), read("Isaiah 52:13\u201353:12"))
        assertEquals(PrintedReference("SNG", 8, 11, 8, 12), read("Song of Solomon 8:11-12"))
        assertEquals(PrintedReference("PSA", 96, 1, 96, null), read("Psalm 96"))
        assertEquals(PrintedReference("GEN", 5, 1, 6, null), read("Genesis 5\u20136"))
        assertEquals(PrintedReference("EZK", 40, 1, 42, 1), read("Ezekiel 40\u201342:1"))
    }

    @Test fun `a lone number after a one-chapter book is a verse`() {
        assertEquals(PrintedReference("JUD", 1, 5, 1, 5), read("Jude 5"))
        assertEquals(PrintedReference("3JN", 1, 3, 1, 4), read("3 John 3\u20134"))
        assertEquals(PrintedReference("PHM", 1, 8, 1, 8), read("Philemon 1:8"))
        assertEquals(PrintedReference("OBA", 1, 1, 1, null), read("Obadiah"))
    }

    @Test fun `what isn't a reference is not guessed at`() {
        for (s in listOf("", "See above", "Genesis", "Hezekiah 3:4", "Genesis 5:9\u20133", "Genesis 6\u20135", "Genesis 0:1", "Genesis 5:999", "Genesis 99999999999:1"))
            assertNull(read(s), s)
        assertEquals("GEN", PrintedReference.parse("1. Mose 2:4", mapOf("GEN" to "1. Mose"))?.bookId, "the Bible's own names are known")
    }

    private fun verse(v: Int) = """{"k":"v","v":$v,"plain":"Verse $v.","runs":[{"t":"Verse $v."}]}"""
    private val refs = CrossReferences(XrefIndex.fromOpenBible(emptySequence()), mapOf("PSA" to "Psalms", "MAT" to "Matthew")) { b, c ->
        when {
            b == "PSA" && c == 1 -> (1..6).joinToString(",", "[", "]") { verse(it) }
            b == "MAT" && c == 17 -> ((1..20) + (22..27)).joinToString(",", "[", "]") { verse(it) }
            else -> null
        }
    }

    @Test fun `CREATE-10 a printed reference makes a row named as it is printed`() {
        val r = refs.printed("Psalm 1:3")!!
        assertEquals("Psalm 1:3", r.label); assertEquals("Verse 3.", r.preview)
        val whole = refs.printed("Psalm 1")!!
        assertEquals("Psalm 1", whole.label)
        assertEquals(Verse.of("PSA", 1, 1)!! to Verse.of("PSA", 1, 6)!!, whole.first to whole.last)
        assertEquals(4, whole.moreVerses)
        assertTrue(refs.printed("Matthew 17:21")!!.let { it.omitted && !it.missing })
        assertTrue(refs.printed("Revelation 22")!!.missing)
        assertNull(refs.printed("See above"))
    }

    /** With the real ESV package (GUMPAPER_ESV_DIR), every printed reference opens or says why it can't. */
    @Test fun `real package - every printed reference is read`() {
        val dir = System.getenv("GUMPAPER_ESV_DIR")?.let(::File)?.takeIf { it.isDirectory } ?: return
        val pkg = BiblePackage.read { name -> File(dir, name).takeIf { it.exists() }?.readBytes() }
        val books = pkg.books.associateBy { it.id }
        val real = CrossReferences(XrefIndex.fromOpenBible(emptySequence()), pkg.books.associate { it.id to it.name }) { b, c -> books[b]?.chapters?.getOrNull(c - 1)?.itemsJson }
        val printed = pkg.books.flatMap { b -> b.chapters.flatMap { c -> ScriptureItem.parseChapter(c.itemsJson).filterIsInstance<ScriptureItem.Verse>().flatMap { v -> v.xrefs.flatMap { it.refs } } } }.toSet()
        val closed = printed.filter { assertNotNull(real.printed(it), it).omitted }
        println("${printed.size} different printed references, ${closed.size} with no text: ${closed.take(20)}")
        assertTrue(printed.size > 10_000 && closed.size < 50, "$closed")
    }
}
