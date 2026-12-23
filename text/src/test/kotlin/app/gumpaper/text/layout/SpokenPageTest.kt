package app.gumpaper.text.layout

// Spec: ACC-01

import kotlin.test.assertEquals
import kotlin.test.assertTrue
import org.junit.Test

class SpokenPageTest {
    private val binding = BibleBinding(columnWidthMm = 40.0)
    private val l = BibleTypesetter(binding, FixedMeasurer, fontHashes = BundledFonts.identities(binding.bodyFamily, binding.headingFamily))
        .typeset(listOf(Samples.chapter(23, Samples.psalm23), Samples.chapter(24, Samples.prose)))
    private val all = SpokenPage.parts(l, 0.0, l.heightMm)

    @Test fun `every verse is said once, in order, with all its words`() {
        val verses = all.filter { it.isVerse }
        assertEquals(l.verses.map { it.chapter to it.verse }, verses.map { it.chapter to it.verse })
        for (v in verses) {
            // Exactly the printed letters: nothing dropped, joined up or said twice.
            val printed = l.runs.filter { it.chapter == v.chapter && it.verse == v.verse && it.charLength > 0 }
                .joinToString("") { r -> r.text.trim().let { if (it.length > r.charLength) it.take(r.charLength) else it } }
            assertEquals(printed.filter { !it.isWhitespace() }, v.text.filter { !it.isWhitespace() })
            assertTrue("  " !in v.text && v.text == v.text.trim())
            assertTrue(v.boxes.isNotEmpty())
        }
    }

    @Test fun `a word broken at a line end is said whole`() {
        val broken = l.runs.zipWithNext().firstOrNull { (a, b) -> a.charLength > 0 && b.charLength > 0 && a.chapter == b.chapter && a.verse == b.verse && a.charStart + a.charLength == b.charStart && a.text.endsWith("-") && a.text.length > a.charLength }
        checkNotNull(broken) { "the narrow column breaks some word" }
        val (a, b) = broken
        assertTrue(a.text.dropLast(1) + b.text.trim() in SpokenPage.verse(l, a.chapter, a.verse))
    }

    @Test fun `only what is in view is listed`() {
        val v = l.verses[l.verses.size / 2]
        val some = SpokenPage.parts(l, v.top, v.top + 1.0)
        assertTrue(some.size in 1..3)
        assertTrue(some.any { it.chapter == v.chapter && it.verse == v.verse })
    }
}
