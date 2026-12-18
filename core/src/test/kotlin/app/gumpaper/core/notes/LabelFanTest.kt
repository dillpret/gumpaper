package app.gumpaper.core.notes

// Spec: LABEL-03

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

class LabelFanTest {
    private val ys = listOf(10.0, 10.5, 11.0, 40.0)

    @Test fun overlappingLabelsFanApartAndLoneOnesStay() {
        val o = LabelFan.offsets(ys, heightMm = 4.0, widthMm = 7.0)
        assertEquals(0.0, o[0]); assertEquals(0.0, o[3])
        assertTrue(o[1] > 0 && o[2] > o[1])
        assertTrue(o[1] < 7.0, "fanned flags still overlap a little")
        assertEquals(3, LabelFan.stackSize(ys, 10.5, 4.0))
    }

    @Test fun aTappedStackSpreadsFurtherSoEachFlagShowsWhole() {
        val fanned = LabelFan.offsets(ys, 4.0, 7.0)
        val spread = LabelFan.offsets(ys, 4.0, 7.0, spreadY = 10.0)
        assertTrue(spread[2] > fanned[2])
        assertTrue(spread[1] >= 7.0, "no overlap once spread")
        assertEquals(fanned[3], spread[3], "other stacks are untouched")
    }
}
