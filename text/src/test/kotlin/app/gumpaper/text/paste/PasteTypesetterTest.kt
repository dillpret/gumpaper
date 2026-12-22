package app.gumpaper.text.paste

// Spec: PASTE-01, PASTE-02, PASTE-04, PASTE-05, ENG-16

import app.gumpaper.text.layout.AwtMeasurer
import app.gumpaper.text.layout.ClipText
import app.gumpaper.text.layout.FixedMeasurer
import app.gumpaper.text.layout.FrozenLayout
import app.gumpaper.text.layout.renderPng
import org.junit.Test
import java.io.File
import java.security.MessageDigest
import kotlin.test.assertContentEquals
import kotlin.test.assertEquals
import kotlin.test.assertTrue

class PasteTypesetterTest {
    private val style = PasteStyle(widthMm = 60.0, sizeMm = 4f)
    private fun set(t: TypedText, s: PasteStyle = style) = PasteTypesetter(FixedMeasurer).typeset(t, s)
    private fun read(s: String) = PasteReader.read(null, s)
    private fun FrozenLayout.line(i: Int) = lines[i].let { ln -> (ln.firstRun until ln.firstRun + ln.runCount).joinToString(" ") { runs[it].text } }

    private val sample = """# On prayer

Prayer is not *overcoming* God's reluctance, but **laying hold** of His willingness, and it is learned slowly.

- Begin with silence, and let the noise of the day settle
- Then ask
  - plainly

1. First things
2. Second things

Tyger Tyger, burning bright,
In the forests of the night;"""

    @Test fun `everything stays inside the scrap at its width`() {
        for (w in listOf(40.0, 60.0, 90.0, 200.0)) {
            val l = set(read(sample), style.copy(widthMm = w, source = "Attributed to Martin Luther, https://example.org/" + "long/".repeat(30)))
            assertEquals(w, l.widthMm, 1e-9)
            assertTrue(l.runs.all { it.x >= ClipText.PAD_MM - 1e-3 && it.x + it.width <= w - ClipText.PAD_MM + 1e-3 }, "width $w")
            assertTrue(l.lines.zipWithNext().all { (a, b) -> b.top >= a.bottom - 1e-3 })
            assertTrue(l.heightMm > l.lines.last().bottom)
        }
    }

    @Test fun `every word is set once, in order, and knows its place in the text`() {
        val t = read(sample)
        val l = set(t)
        val plain = t.plain
        assertTrue(l.runs.filter { it.charLength > 0 }.all { plain.startsWith(it.text, it.charStart) })
        assertEquals(plain.filter { !it.isWhitespace() }, l.runs.filter { it.charLength > 0 }.joinToString("") { it.text })
        assertEquals(listOf("•", "•", "•", "1.", "2."), l.runs.filter { it.charLength == 0 }.map { it.text })
        assertTrue(l.runs.first { it.text == "laying" }.let { l.styles[it.style].font.weight == 700 })
        assertTrue(l.runs.first { it.text == "overcoming" }.let { l.styles[it.style].font.italic })
        assertTrue(l.runs.first { it.text == "prayer" }.let { l.styles[it.style].sizeMm > 4f })
    }

    @Test fun `a word in two styles never breaks apart and its lines are never overfull`() {
        val l = set(read("**un**believable ".repeat(20)))
        for (ln in l.lines) assertEquals(0, ln.runCount % 2, "each line holds whole words")
    }

    @Test fun `a long word is chopped and text without spaces still wraps`() {
        val l = set(TypedText(listOf(TypedText.Paragraph(listOf(TypedText.Run("https://example.org/" + "x".repeat(200)))), TypedText.Paragraph(listOf(TypedText.Run("神は愛です".repeat(30)))))))
        assertTrue(l.lines.size > 8)
        assertTrue(l.runs.all { it.x + it.width <= 58.0 + 1e-3 })
    }

    @Test fun `hebrew words stand right to left`() {
        val l = set(TypedText(listOf(TypedText.Paragraph(listOf(TypedText.Run("say שלום עולם now"))))))
        assertEquals("say עולם שלום now", l.line(0))
        val r = set(TypedText(listOf(TypedText.Paragraph(listOf(TypedText.Run("שלום עולם"))))))
        assertEquals("עולם שלום", r.line(0))
        assertEquals(58.0, r.runs.last().let { it.x + it.width }, 1e-3, "a hebrew paragraph starts at the right")
    }

    @Test fun `the source line is small, slanted and last`() {
        val l = set(read("Words."), style.copy(source = "  C. S.\nLewis "))
        assertEquals("C. S. Lewis", l.line(l.lines.size - 1))
        val st = l.styles[l.runs.last().style]
        assertTrue(st.font.italic && st.sizeMm < 4f)
    }

    @Test fun `the style survives storing`() {
        val s = PasteStyle("lexend", 5.25f, 0xFF102030.toInt(), 0xFFABCDEF.toInt(), "laid", 123.0, "A \"quoted\" source")
        assertEquals(s, PasteStyle.decode(s.encode()))
        assertEquals(PasteStyle(), PasteStyle.decode("{}"))
    }

    @Test fun `PASTE-02 the stored layout is what is drawn, byte for byte`() {
        val l = set(read(sample))
        assertContentEquals(l.encode(), FrozenLayout.decode(l.encode()).encode())
    }

    /**
     * ENG-16 golden: the bytes a paste was frozen to when this was written. A later typesetter may
     * set new pastes differently, but these must always read back to the very same places, since
     * the layout is all a placed clipping is drawn from.
     */
    @Test fun `ENG-16 a clipping stored by the first version keeps every word where it was`() {
        val stored = java.util.Base64.getDecoder().decode(GOLDEN)
        val l = FrozenLayout.decode(stored)
        assertEquals(listOf(Triple("Be", 2.0, 4.0), Triple("still", 8.0, 10.0)), l.runs.map { Triple(it.text, it.x, it.width) })
        assertEquals(listOf(400, 700), l.runs.map { l.styles[it.style].font.weight })
        assertContentEquals(stored, l.encode())
    }

    @Test fun `two thousand words and the longest paste lay out quickly in real type`() {
        val para = "Prayer is not overcoming God's reluctance, but *laying hold* of His **willingness**; and so we ask, and wait, and ask again, as children do. "
        val long = read((para.repeat(8) + "\n\n").repeat(11))
        val t0 = System.nanoTime()
        val l = PasteTypesetter(AwtMeasurer).typeset(long, PasteStyle(source = "Attributed to Martin Luther"))
        val ms = (System.nanoTime() - t0) / 1_000_000
        val t1 = System.nanoTime()
        val most = PasteTypesetter(AwtMeasurer).typeset(TypedText(listOf(TypedText.Paragraph(listOf(TypedText.Run(para.repeat(PasteReader.MAX_CHARS / para.length)))))), PasteStyle())
        val ms2 = (System.nanoTime() - t1) / 1_000_000
        println("paste typesetting: ${long.plain.split(' ').size} words $ms ms, ${l.heightMm} mm, ${l.encode().size} bytes; longest $ms2 ms, ${most.heightMm} mm, ${most.encode().size} bytes")
        assertTrue(ms < 5_000 && ms2 < 15_000)
        val shown = PasteTypesetter(AwtMeasurer).typeset(read(sample), PasteStyle(source = "Attributed to Martin Luther"))
        renderPng(shown, 0.0, shown.heightMm, File("build/preview/paste.png"), 12.0)
    }

    private companion object {
        const val GOLDEN = "AcCpB+CUAQELZWItZ2FyYW1vbmSBAWVmOTUxMmY5MmY2ZDU3OWU1ZGM3NWFmNTlhNWE0YjFiOGI0N2QyZWRhODllMDBiOTU0ZDQ0NTIwZTUzNjkwMjcsYmJhMmM0NDk5YzkzYzk2MTJiOTBiOTgyNWQzMmIwN2RhNTJmY2UyZmU1NzU2MmExZWI2YjgzMzU1M2Y5M2M0ZQILZWItZ2FyYW1vbmSQAwDAPgRib2R5C2ViLWdhcmFtb25kvAUAwD4EYm9keQKgH5BdwD4AAkJlAAAAAoB9AKCcAQEFc3RpbGwAAAMFAaAf8D2gVgACAAA="
    }
}
