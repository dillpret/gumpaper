package app.gumpaper.core.export

// Spec: EXPORT-01, EXPORT-02, EXPORT-03

import app.gumpaper.core.MmRect
import app.gumpaper.core.model.PictureSizes
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class ExportPlanTest {
    @Test fun fileNamesHaveNoSpacesAndASortableLocalTime() {
        val n = ExportPlan.fileName(listOf("Prayer Journal", ExportPlan.rangeWords(3..5, 12)), 2026, 12, 21, 2, 30, ExportPlan.Format.PDF)
        assertEquals("gumpaper-prayer-journal-pages-3-5-2026-12-21-0230.pdf", n)
        assertTrue(' ' !in n)
        assertEquals("gumpaper-2026-01-02-0304.png", ExportPlan.fileName(listOf("  ", "!!"), 2026, 1, 2, 3, 4, ExportPlan.Format.PNG))
    }

    @Test fun slugsKeepLettersOfAnyScriptAndTrimHyphens() {
        assertEquals("psalm-23-notes", ExportPlan.slug("Psalm 23 — notes!"))
        assertEquals("dagboek-vir-gebed", ExportPlan.slug("Dagboek vir gebed"))
        assertEquals("ψαλμοί", ExportPlan.slug("Ψαλμοί"))
        assertTrue(ExportPlan.slug("x".repeat(80)).length <= 40)
    }

    @Test fun rangeWordsNameOnePageARangeOrAll() {
        assertEquals("page 4", ExportPlan.rangeWords(4..4, 9))
        assertEquals("pages 2-6", ExportPlan.rangeWords(2..6, 9))
        assertEquals("all pages", ExportPlan.rangeWords(1..9, 9))
        assertEquals("page 1", ExportPlan.rangeWords(1..1, 1))
    }

    @Test fun rangesAreClampedAndOrdered() {
        assertEquals(2..5, ExportPlan.clampRange(5, 2, 9))
        assertEquals(1..9, ExportPlan.clampRange(-3, 40, 9))
        assertTrue(ExportPlan.clampRange(1, 2, 0).isEmpty())
    }

    @Test fun pngDensityIsPrintQualityButBounded() {
        // An A5 page draws at 300 dpi.
        assertEquals(ExportPlan.PX_PER_MM, ExportPlan.pngPxPerMm(148.0, 210.0), 1e-9)
        // A huge canvas is scaled down to stay under the pixel budget and side limit.
        val k = ExportPlan.pngPxPerMm(4000.0, 3000.0)
        val (w, h) = ExportPlan.pngSize(MmRect(0.0, 0.0, 4000.0, 3000.0), k)
        assertTrue(w.toDouble() * h <= ExportPlan.MAX_PNG_PIXELS * 1.01)
        assertTrue(w <= ExportPlan.MAX_PNG_SIDE && h <= ExportPlan.MAX_PNG_SIDE)
    }

    @Test fun photosInAPdfShareTheMemoryItMayTake() {
        // EXPORT-03: a few photos keep everything stored; hundreds share what a tablet can hold.
        assertEquals(12_200_000L, ExportPlan.photoPixels(1)); assertEquals(12_200_000L, ExportPlan.photoPixels(6))
        assertEquals(750_000L, ExportPlan.photoPixels(100)); assertEquals(100_000L, ExportPlan.photoPixels(5000))
        val sizes = PictureSizes
        // A 12 MP photo 110 mm wide: 600 dpi keeps all of it, 150 dpi an eighth, a full PDF less than it asks for.
        assertEquals(1, sizes.halving(4000, 3000, 110 * 600 / 25.4, 12_200_000)); assertEquals(4, sizes.halving(4000, 3000, 110 * 150 / 25.4, 12_200_000))
        assertEquals(4, sizes.halving(4000, 3000, 110 * 600 / 25.4, 750_000))
    }

    @Test fun endlessCanvasExportsItsWritingPadded() {
        assertEquals(listOf(MmRect(10.0, 20.0, 90.0, 100.0)), ExportPlan.canvasSheets(MmRect(20.0, 30.0, 80.0, 90.0), null, null))
        // Its paper has a top and a left edge: no sheet reaches past them.
        assertEquals(listOf(MmRect(0.0, 0.0, 90.0, 100.0)), ExportPlan.canvasSheets(MmRect(4.0, 6.0, 80.0, 90.0), null, null))
    }

    @Test fun fixedSidesKeepTheirSizeAndEmptyEndlessIsOneSheet() {
        assertEquals(listOf(MmRect(0.0, 20.0, 200.0, 100.0)), ExportPlan.canvasSheets(MmRect(10.0, 30.0, 50.0, 90.0), 200.0, null))
        assertEquals(listOf(MmRect(0.0, 0.0, 148.0, 210.0)), ExportPlan.canvasSheets(MmRect.EMPTY, null, null))
    }

    @Test fun veryTallCanvasesSplitIntoSheetsPdfCanHold() {
        val sheets = ExportPlan.canvasSheets(MmRect(0.0, 0.0, 100.0, 12_000.0), 210.0, null)
        assertEquals(3, sheets.size)
        assertTrue(sheets.all { it.height <= ExportPlan.MAX_SHEET_MM })
        assertEquals(0.0, sheets.first().minY, 0.0)
        assertEquals(12_010.0, sheets.last().maxY, 0.0)
    }

    @Test fun chaptersCutIntoPagesBetweenLines() {
        // Lines 5 mm tall from y = 10; a chapter from 10 to 110 on pages at most 32 mm tall.
        val tops = DoubleArray(20) { 10.0 + it * 5 }; val bottoms = DoubleArray(20) { 15.0 + it * 5 }
        val b = ExportPlan.bands(tops, bottoms, 10.0, 110.0, 32.0)
        assertEquals(10.0 to 40.0, b.first())
        assertTrue(b.all { it.second - it.first <= 32.0 })
        assertEquals(110.0, b.last().second, 0.0)
        // Every cut is at a line's top.
        assertTrue(b.drop(1).all { (t, _) -> t in tops.toList() })
        // A line taller than a page is never split.
        val big = ExportPlan.bands(doubleArrayOf(0.0, 10.0), doubleArrayOf(10.0, 60.0), 0.0, 60.0, 20.0)
        assertEquals(listOf(0.0 to 10.0, 10.0 to 60.0), big)
    }

    @Test fun notesStackBesideTheirPassages() {
        val (tops, h) = ExportPlan.stackBeside(listOf(5.0, 8.0, 50.0), listOf(10.0, 10.0, 4.0), 2.0)
        assertEquals(listOf(5.0, 17.0, 50.0), tops)
        assertEquals(54.0, h, 1e-9)
        assertEquals(0.0, ExportPlan.stackBeside(emptyList(), emptyList(), 2.0).second, 0.0)
    }
}
