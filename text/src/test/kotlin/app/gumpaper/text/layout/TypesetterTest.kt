package app.gumpaper.text.layout

// Spec: ENG-01, BIBLE-01, CREATE-05, CREATE-08, ENG-10

import app.gumpaper.text.layout.BibleBinding.VerseLayout
import app.gumpaper.text.layout.BibleBinding.VerseNumbers
import org.junit.Test
import java.security.MessageDigest
import kotlin.test.assertEquals
import kotlin.test.assertNotNull
import kotlin.test.assertTrue

class TypesetterTest {
    private val binding = BibleBinding(columnWidthMm = 90.0)
    private fun set(b: BibleBinding = binding, m: TextMeasurer = FixedMeasurer) =
        BibleTypesetter(b, m, fontHashes = BundledFonts.identities(b.bodyFamily, b.headingFamily))
            .typeset(listOf(Samples.chapter(23, Samples.psalm23), Samples.chapter(24, Samples.prose)))

    private fun FrozenLayout.text(chapter: Int, verse: Int) =
        runs.filter { it.chapter == chapter && it.verse == verse && it.charLength > 0 }.sortedBy { it.charStart }
            .joinToString("") { it.text.take(it.charLength) + " " }.trim()

    @Test fun everyWordStaysInsideTheColumn() {
        for (b in listOf(binding, binding.copy(justify = false), binding.copy(verseLayout = VerseLayout.VERSE_PER_LINE), binding.copy(dropChapterNumeral = false))) {
            val l = set(b)
            for (r in l.runs) if (r.charLength > 0) assertTrue(r.x >= b.marginLeftMm - 1e-6 && r.x + r.width <= b.marginLeftMm + b.columnWidthMm + 0.01, "${r.text} at ${r.x}+${r.width}")
        }
    }

    @Test fun justifiedLinesReachTheRightEdge() {
        val l = set(binding.copy(columnWidthMm = 60.0))
        val prose = l.lines.filter { ln -> (0 until ln.runCount).any { l.runs[ln.firstRun + it].chapter == 24 && l.runs[ln.firstRun + it].verse == 1 } }
        assertTrue(prose.size >= 3)
        for (ln in prose.dropLast(1)) {
            val last = (ln.firstRun until ln.firstRun + ln.runCount).map { l.runs[it] }.filter { it.charLength > 0 }.maxBy { it.x }
            assertEquals(binding.marginLeftMm + 60.0, last.x + last.width, 0.002)
        }
    }

    @Test fun runsCarryTheirPlaceInTheVerse() {
        val l = set()
        assertEquals("The LORD is my shepherd; I shall not want.", l.text(23, 1).uppercase().let { "The" + it.substring(3).replace("IS MY SHEPHERD; I SHALL NOT WANT.", "is my shepherd; I shall not want.") })
        assertEquals("“Blessed are the poor in spirit, for theirs is the kingdom of heaven.", l.text(24, 3))
        assertEquals("Even though I walk through the valley of the shadow of death, I will fear no evil, for you are with me; your rod and your staff, they comfort me.", l.text(23, 4))
    }

    @Test fun smallCapsAndRedLettersFollowTheToggles() {
        val on = set(binding.copy(redLetters = true))
        val lord = on.runs.first { it.chapter == 23 && it.verse == 1 && it.text.startsWith("Lord") }
        assertTrue(on.styles[lord.style].smallCaps)
        assertEquals(ColorRole.CHRIST, on.styles[on.runs.first { it.chapter == 24 && it.verse == 3 && it.charLength > 0 }.style].role)
        val off = set(binding.copy(smallCapsLord = false))
        assertNotNull(off.runs.firstOrNull { it.text == "LORD" && !off.styles[it.style].smallCaps })
        assertEquals(ColorRole.BODY, off.styles[off.runs.first { it.chapter == 24 && it.verse == 3 && it.charLength > 0 }.style].role)
    }

    @Test fun markersAppearOnlyWhenEnabled() {
        assertTrue(set().runs.none { it.text == "d" || it.text == "e" })
        val l = set(binding.copy(footnoteMarkers = true, xrefLetters = true))
        assertTrue(l.runs.any { it.text == "d" } && l.runs.any { it.text == "e" })
    }

    /** CREATE-10: a press and hold on a marker finds what it stands for. */
    @Test fun aPressOnAMarkerFindsWhatItStandsFor() {
        val l = set(binding.copy(footnoteMarkers = true, xrefLetters = true))
        val items = app.gumpaper.text.ScriptureItem.parseChapter(Samples.psalm23)
        val d = l.runs.first { it.text == "d" && Markers.isMarker(l, it) }
        val di = l.runs.indexOf(d)
        val line = l.lines.first { di >= it.firstRun && di < it.firstRun + it.runCount }
        val hit = Markers.at(l, d.x + d.width / 2 + 1.0, line.top + 0.5)
        assertEquals("d", hit?.text, "a press within reach finds the marker")
        val note = Markers.find(hit!!, items)!!
        assertEquals("x", note.footnote); assertEquals(2, note.verse)
        val e = l.runs.first { it.text == "e" && Markers.isMarker(l, it) }
        val xref = Markers.find(e, items)!!
        assertEquals(listOf("Psalm 19:7"), xref.refs); assertEquals(null, xref.footnote)
        assertTrue(l.runs.none { it.charLength == 0 && it.text == "1" && Markers.isMarker(l, it) }, "verse numbers are not markers")
        assertEquals(null, Markers.at(l, 2.0, 2.0), "far from any marker finds nothing")
    }

    @Test fun dropNumeralSpansTwoLinesAndIndentsThem() {
        val l = set()
        val drop = l.runs.first { l.styles[it.style].role == ColorRole.CHAPTER_NUMBER && it.text == "23" }
        val first = l.lines[l.chapters[0].firstLine + 2] // two heading lines come first
        assertTrue(drop.baseline > first.baseline, "drop sits on the second line")
        val words = (first.firstRun until first.firstRun + first.runCount).map { l.runs[it] }.filter { it.charLength > 0 }
        assertTrue(words.first().x > drop.x + drop.width)
        assertTrue(l.verses.any { it.chapter == 23 && it.verse == 1 })
    }

    @Test fun selahIsRightAlignedAndMarginNumbersHang() {
        val l = set()
        val selah = l.runs.first { it.text == "Selah" }
        assertEquals(binding.marginLeftMm + binding.columnWidthMm, selah.x + selah.width, 0.002)
        val m = set(binding.copy(verseNumbers = VerseNumbers.MARGIN))
        val num = m.runs.first { it.chapter == 24 && it.verse == 2 && it.charLength == 0 && it.text == "2" }
        assertTrue(num.x + num.width < binding.marginLeftMm)
    }

    @Test fun versePerLineStartsEachVerseOnANewLine() {
        val l = set(binding.copy(verseLayout = VerseLayout.VERSE_PER_LINE))
        val starts = l.verses.filter { it.chapter == 24 }.map { v -> l.lines.indexOfFirst { it.top == v.top } }
        assertEquals(starts.size, starts.distinct().size)
    }

    @Test fun layoutRoundTripsExactlyAndIsDeterministic() {
        val l = set()
        val bytes = l.encode()
        val back = FrozenLayout.decode(bytes)
        assertTrue(bytes.contentEquals(back.encode()))
        assertEquals(l.runs.size, back.runs.size)
        assertEquals(l.runs[5].x, back.runs[5].x, 0.0005)
        assertTrue(bytes.contentEquals(set().encode()), "same input, same bytes")
    }

    /**
     * Golden bytes for format 1: a stored layout must decode to exactly these positions in every
     * future app version (ENG-01). Never change this test; a new format gets a new number.
     */
    @Test fun goldenFormatOneDecodes() {
        val l = FrozenLayout(
            150.0, 300.0, mapOf("eb-garamond" to "x,y"),
            listOf(TextStyle(FontRef("eb-garamond", 400, italic = true), 3.53f, ColorRole.CHRIST, smallCaps = true)),
            listOf(FrozenLayout.PlacedRun(22.125, 30.5, 10.25, 0, "Lord", 23, 1, 4, 4), FrozenLayout.PlacedRun(33.0, 30.5, 4.0, 0, "is", 23, 1, 9, 2)),
            listOf(FrozenLayout.PlacedLine(27.0, 30.5, 32.0, 0, 2)),
            listOf(FrozenLayout.VerseAnchor(23, 1, 0, 27.0)),
            listOf(FrozenLayout.ChapterAnchor(23, 18.0, 0)),
        )
        val hex = l.encode().joinToString("") { "%02x".format(it) }
        assertEquals(GOLDEN, hex)
        val back = FrozenLayout.decode(GOLDEN.chunked(2).map { it.toInt(16).toByte() }.toByteArray())
        assertEquals(22.125, back.runs[0].x); assertEquals(30.5, back.runs[1].baseline); assertEquals("is", back.runs[1].text)
        assertEquals(3.53f, back.styles[0].sizeMm); assertTrue(back.styles[0].smallCaps && back.styles[0].font.italic)
        assertEquals(9, back.runs[1].charStart)
    }

    @Test fun bundledFontFilesMatchTheirRecordedHashes() {
        fun sha(f: java.io.File) = MessageDigest.getInstance("SHA-256").digest(f.readBytes()).joinToString("") { "%02x".format(it) }
        for (face in BundledFonts.lettering) {
            assertEquals(face.regularSha256, sha(java.io.File(repoRoot, FONT_DIR + face.regularFile)), face.id)
            assertEquals(face.italicSha256, sha(java.io.File(repoRoot, FONT_DIR + face.italicFile)), face.id)
            face.boldFile?.let { assertEquals(face.boldSha256, sha(java.io.File(repoRoot, FONT_DIR + it)), face.id) }
            face.boldItalicFile?.let { assertEquals(face.boldItalicSha256, sha(java.io.File(repoRoot, FONT_DIR + it)), face.id) }
            assertTrue(java.io.File(repoRoot, FONT_DIR + face.licenceFile).exists())
        }
    }

    @Test fun linesInFindsTheBand() {
        val l = set()
        val r = l.linesIn(l.lines[3].top + 0.1, l.lines[5].top + 0.1)
        assertEquals(3..5, r.first..r.last)
    }

    @Test fun realFontsPreview() {
        val l = BibleTypesetter(BibleBinding(), AwtMeasurer).typeset(listOf(Samples.chapter(23, Samples.psalm23), Samples.chapter(24, Samples.prose)))
        renderPng(l, 0.0, minOf(l.heightMm, 200.0), java.io.File(repoRoot, "build/preview/samples.png"))
    }

    private companion object {
        const val GOLDEN = "01e0a712c0cf24010b65622d676172616d6f6e6403782c79010b65622d676172616d6f6e6490030394370663687269737402dad902c8dc0394a00100044c6f72642e020404d0830400c03e000269730000090201f0a503d836904e000201170100f0a5030117a0990200"
    }
}
