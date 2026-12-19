package app.gumpaper.core.notes

// Spec: MARGIN-06, MARGIN-09, MARGIN-11, MARGIN-16, AC-07

import app.gumpaper.core.Id
import kotlin.test.Test
import kotlin.test.assertEquals

class MarginLayoutTest {
    private fun input(key: String?, created: Long, clip: Double = 10.0, content: Double = 0.0, id: Id = Id.new()) =
        MarginLayout.Input(id, key, created, clip, content)

    @Test fun sectionsFollowTheTextAndStackWithTheirBuffer() {
        val late = input("0001.0009.00000000", 1)
        val early = input("0001.0002.00000000", 2)
        val placed = MarginLayout.place(listOf(late, early))
        assertEquals(listOf(early.note, late.note), placed.map { it.note })
        assertEquals(MarginLayout.TOP_GAP_MM, placed[0].top)
        assertEquals(MarginLayout.HEADER_MM + 10.0 + MarginLayout.BUFFER_MM, placed[0].height)
        assertEquals(placed[0].bottom, placed[1].top)
    }

    @Test fun tiesGoToTheOlderNoteAndWritingGrowsTheSection() {
        val a = input("k", 5); val b = input("k", 3, content = 50.0)
        val placed = MarginLayout.place(listOf(a, b))
        assertEquals(listOf(b.note, a.note), placed.map { it.note })
        assertEquals(MarginLayout.HEADER_MM + 50.0 + MarginLayout.BUFFER_MM, placed[0].height)
    }

    @Test fun growthAboveTheViewKeepsTheViewStill() {
        val a = Id.new(); val b = Id.new()
        val old = MarginLayout.place(listOf(input("1", 1, id = a), input("2", 2, id = b)))
        val new = MarginLayout.place(listOf(input("1", 1, content = 80.0, id = a), input("2", 2, id = b)))
        val scroll = old[1].top + 5
        assertEquals(new[1].top + 5, MarginLayout.compensate(old, new, scroll, b), 1e-9)
    }

    @Test fun withTheClippingAboveTheWritingAddsBelowIt() {
        val id = Id.new()
        val empty = MarginLayout.place(listOf(MarginLayout.Input(id, "k", 1, 12.0, 0.0, stacked = true))).single()
        assertEquals(MarginLayout.HEADER_MM + 12.0 + MarginLayout.STACK_GAP_MM + MarginLayout.BUFFER_MM, empty.height)
        // Writing only 5 mm deep still sits under the clipping, so it grows the section even though the clipping is taller.
        val written = MarginLayout.place(listOf(MarginLayout.Input(id, "k", 1, 12.0, 5.0, stacked = true))).single()
        assertEquals(empty.height + 5.0, written.height, 1e-9)
    }
}
