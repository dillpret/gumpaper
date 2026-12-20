package app.gumpaper.core.xref

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

class XrefIndexTest {
    private val sample = """
        From Verse	To Verse	Votes	#www.openbible.info CC-BY 2026-12-14
        Gen.1.1	Prov.3.19	90
        Gen.1.1	2Pet.3.5	110
        Gen.1.1	Isa.45.18-Isa.45.19	12
        Gen.1.1	Job.38.4-Job.38.7	90
        Gen.1.1	Rom.1.20	-3
        John.3.16	Rom.5.8	300
        Gen.1.2	Ps.33.6	0
        Matt.5.3	Luke.6.20-Luke.6.23	40
        Matt.17.20	Matt.17.21	5
        Xyz.1.1	Gen.1.1	4
    """.trimIndent()

    private fun index(problems: MutableList<String> = ArrayList()) = XrefIndex.fromOpenBible(sample.lineSequence(), problems)

    @Test fun `XREF-02 results come most votes first, ties in file order, negative votes dropped`() {
        val refs = index().from(Verse.of("GEN", 1, 1)!!)
        assertEquals(listOf("2PE 3:5", "PRO 3:19", "JOB 38:4", "ISA 45:18"), refs.map { it.start.toString() })
        assertEquals(Verse.of("JOB", 38, 7), refs[2].end)
        assertEquals(null, refs[1].end)
    }

    @Test fun `XREF-04 only the pressed verse's own references, no reverse lookup`() {
        val idx = index()
        // Romans 5:8 is a target of John 3:16, but has no references of its own here.
        assertTrue(idx.from(Verse.of("ROM", 5, 8)!!).isEmpty())
        assertEquals(1, idx.from(Verse.of("JHN", 3, 16)!!).size)
    }

    @Test fun `XREF-09 the snapshot date and unknown books are reported, never guessed`() {
        val problems = ArrayList<String>()
        val idx = index(problems)
        assertEquals("2026-12-14", idx.snapshot)
        assertEquals(1, problems.size)
        assertTrue(problems[0].contains("Xyz"))
    }

    @Test fun `the bundled form round-trips exactly`() {
        val idx = index()
        val back = XrefIndex.decode(idx.encode())
        assertEquals(idx.snapshot, back.snapshot)
        assertEquals(idx.verseCount, back.verseCount)
        assertEquals(idx.referenceCount, back.referenceCount)
        for (v in listOf(Verse.of("GEN", 1, 1)!!, Verse.of("GEN", 1, 2)!!, Verse.of("MAT", 5, 3)!!, Verse.of("JHN", 3, 16)!!))
            assertEquals(idx.from(v), back.from(v))
    }

    @Test fun `verses pack in canonical order`() {
        val a = Verse.of("MAL", 4, 6)!!; val b = Verse.of("MAT", 1, 1)!!
        assertTrue(a < b)
        assertEquals("MAT", b.bookId); assertEquals(1, b.chapter); assertEquals(1, b.verse)
        assertEquals(66, Books.ids.size); assertEquals(66, Books.osis.size); assertEquals(66, Books.names.size)
    }

    @Test fun `a truncated or foreign file is refused`() {
        val bytes = index().encode()
        kotlin.test.assertFailsWith<IllegalArgumentException> { XrefIndex.decode(bytes.copyOf(bytes.size / 2)) }
        kotlin.test.assertFailsWith<IllegalArgumentException> { XrefIndex.decode("hello".encodeToByteArray()) }
    }
}
