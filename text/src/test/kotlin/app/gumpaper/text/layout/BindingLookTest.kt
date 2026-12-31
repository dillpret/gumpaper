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

/** MARGIN-15, CREATE-08: the magic margin's paper can follow the page's (Dillon, 2026-12-30). */
class MarginLikePageTest {
    @Test fun followsWhateverThePageBecomes() {
        val own = BibleBinding(paperTexture = "linen")
        assertEquals(own, own.matched(), "a margin with its own paper keeps it")
        val same = own.copy(marginLikePage = true).matched()
        assertEquals(same.paperArgb, same.marginPaperArgb); assertEquals("linen", same.marginTexture)
        val night = same.withLook(true)
        assertEquals(night.paperArgb, night.marginPaperArgb, "also when the look changes")
        assertEquals(own.layoutOnly(), same.layoutOnly(), "the layout never changes")
    }

    @Test fun isSavedWithTheBinding() {
        val b = BibleBinding(marginTexture = "laid", marginLikePage = true)
        assertEquals(b, BibleBindingJson.decode(BibleBindingJson.encode(b)))
        assertFalse(BibleBindingJson.decode("{}").marginLikePage)
    }
}
