package app.gumpaper.text.layout

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

/** CREATE-09: the light or dark starting look at the top of the binding workshop (owner, 2026-12-19). */
class BindingLookTest {
    @Test fun darkLookChangesOnlyColoursAndGoesBack() {
        val start = BibleBinding(columnWidthMm = 100.0, coverArgb = 0xFF7A2E2A.toInt(), marginRuling = "dots", redLetters = true)
        val night = start.withLook(true)
        assertTrue(night.night)
        assertFalse(BibleBinding.dark(night.bodyArgb), "print is light on dark paper")
        assertTrue(BibleBinding.dark(night.marginPaperArgb), "the magic margin goes dark too")
        assertEquals(start.layoutOnly(), night.layoutOnly(), "the layout never changes")
        assertEquals(start.coverArgb, night.coverArgb); assertEquals("dots", night.marginRuling)
        val day = night.withLook(false)
        assertFalse(day.night)
        assertEquals(start, day, "back to light restores the default colours")
    }
}
