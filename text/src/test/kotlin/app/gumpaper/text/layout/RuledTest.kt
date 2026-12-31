package app.gumpaper.text.layout

// Spec: CREATE-13

import app.gumpaper.core.MmRect
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNull

class RuledTest {
    private val a5 = NotebookBinding(ruling = "grid", rulingSpacingMm = 5.0)
    private fun rows(b: NotebookBinding, from: Double = 0.0, to: Double = 1000.0) = Ruled(b).rows(from, to).toList()

    @Test fun withoutBlankSidesThePageIsRuledFromEdgeToEdge() {
        assertEquals(MmRect(0.0, 0.0, 148.0, 210.0), Ruled(a5).area)
        assertEquals(43, rows(a5).size)
        assertEquals(7.0, rows(NotebookBinding()).first(), "the first line is one spacing down")
        assertEquals(listOf(14.0, 21.0), rows(NotebookBinding(), 13.0, 22.0), "a piece of a page has the page's own lines")
    }

    @Test fun squaresCloseBesideBlankSides() {
        val r = Ruled(a5.copy(blankLeftMm = 10.0))
        assertEquals(MmRect(10.0, 10.0, 135.0, 200.0), r.area)
        assertEquals(listOf(10.0, 15.0), r.across(r.area, 0.0, 16.0).toList())
        val own = Ruled(a5.copy(blankEven = false, blankLeftMm = 30.0, blankRightMm = 0.0, blankTopMm = 20.0))
        assertEquals(MmRect(30.0, 20.0, 148.0, 210.0), own.area)
    }

    @Test fun anEndlessSideHasNoBlankStrip() {
        val r = Ruled(NotebookBinding(heightMm = null, blankLeftMm = 10.0, footRule = true, headRule = true))
        assertEquals(10.0, r.rows(0.0, 11.0).first()); assertEquals(100_005.0, r.rows(100_000.0, 100_006.0).single(), 1e-6)
        assertNull(r.footY); assertEquals(15.0, r.headY)
        assertEquals(1, Ruled(a5.copy(widthMm = null, twoColumns = true)).columns.size)
    }

    @Test fun twoColumnsAreAlike() {
        val r = Ruled(a5.copy(blankLeftMm = 10.0, twoColumns = true))
        val (left, right) = r.columns
        assertEquals(left.width, right.width, 1e-9); assertEquals(r.middle!! - left.maxX, right.minX - r.middle!!, 1e-9)
        assertEquals(1, Ruled(a5.copy(widthMm = 50.0, blankLeftMm = 20.0, twoColumns = true)).columns.size, "too narrow for two")
    }

    @Test fun theLineBetweenColumnsKeepsClearOfThePageNumber() {
        assertEquals(0.0..200.0, Ruled(a5.copy(twoColumns = true)).parting)
        assertEquals(0.0..210.0, Ruled(a5.copy(twoColumns = true, pageNumbers = false)).parting)
        assertEquals(15.0..195.0, Ruled(a5.copy(twoColumns = true, headRule = true, footRule = true)).parting)
        assertNull(Ruled(a5).parting)
    }

    @Test fun everyOtherRowOfSlantedDotsIsShifted() {
        val r = Ruled(a5.copy(ruling = "slanted"))
        val rows = r.rows(0.0, 20.0).toList()
        assertEquals(listOf(false, true, false, true), rows.take(4).map(r::shifted))
        assertEquals(2.5, r.across(r.area, 0.0, 9.0, shifted = true).first())
    }

    @Test fun theChoicesAreKept() {
        val b = a5.copy(marginLineMm = 30.0, blankEven = false, blankLeftMm = 1.0, blankRightMm = 2.0, blankTopMm = 3.0, blankFootMm = 4.0, headRule = true, footRule = true, twoColumns = true)
        assertEquals(b, NotebookBindingJson.decode(NotebookBindingJson.encode(b)))
    }
}
