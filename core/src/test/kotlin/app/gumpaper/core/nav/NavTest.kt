package app.gumpaper.core.nav

// Spec: NAV-03, NAV-04, NAV-05, NAV-06, NAV-08, NAV-11

import app.gumpaper.core.nav.BackPriority.Action
import app.gumpaper.core.nav.BackPriority.State
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNull
import kotlin.test.assertTrue

class NavTest {
    private fun loc(i: Int) = NavLocation("B$i", i * 10.0, 3.5f, 1.0)

    @Test fun holdsTenAndEvictsTheOldest() {
        val h = NavHistory()
        repeat(12) { h.push(loc(it)) }
        assertEquals(10, h.size)
        assertEquals("B11", h.pop()!!.book)
        assertEquals("B2", h.all().first().book)
    }

    @Test fun roundTripsAndDropsJunk() {
        val h = NavHistory()
        h.push(loc(1)); h.push(loc(2).copy(link = true))
        val back = NavHistory.decode(h.encode() + ";garbage;,1,2,3;b,NaN,1,0;b,0,Infinity,0")
        assertEquals(h.all(), back.all())
        assertTrue(NavHistory.decode(null).isEmpty)
        assertTrue(NavHistory.decode("").isEmpty)
    }

    @Test fun deletedItemsAreSkipped() {
        val h = NavHistory()
        h.push(loc(1)); h.push(loc(2)); h.push(loc(3))
        h.removeIf { it.book == "B3" }
        assertEquals("B2", h.pop()!!.book)
        h.pop(); assertNull(h.pop())
    }

    @Test fun aJumpAfterBackIsAnOrdinaryEntry() {
        // NAV-05: no Forward. Going Back and jumping again simply pushes.
        val h = NavHistory()
        h.push(loc(1)); h.push(loc(2))
        assertEquals("B2", h.pop()!!.book)
        h.push(loc(3))
        assertEquals(listOf("B1", "B3"), h.all().map { it.book })
        // NAV-06: an entry is a place and view state only, never document content.
        assertEquals(listOf("book", "yMm", "zoom", "xMm", "link"), NavLocation::class.java.declaredFields.map { it.name }.filter { it != "Companion" })
    }

    /** WU-16 acceptance 3: each step of the Back priority list, in order. */
    @Test fun backPriorityCoversEveryState() {
        val all = State(true, true, true, true, true, true, true)
        assertEquals(Action.DISMISS_OVERLAY, BackPriority.decide(all))
        assertEquals(Action.CANCEL_PLACEMENT, BackPriority.decide(all.copy(overlay = false)))
        assertEquals(Action.RESTORE_DRAWING_TOOL, BackPriority.decide(all.copy(overlay = false, placement = false)))
        assertEquals(Action.EXIT_WORKSHOP, BackPriority.decide(State(workshop = true, focused = true, history = true)))
        assertEquals(Action.RETURN_FROM_LINK, BackPriority.decide(State(linkHop = true, focused = true, history = true)))
        assertEquals(Action.CLEAR_FOCUS, BackPriority.decide(State(focused = true, history = true)))
        assertEquals(Action.GO_BACK, BackPriority.decide(State(history = true)))
        assertEquals(Action.NOTHING, BackPriority.decide(State()))
        // A bench over the workshop is an overlay: it closes before the workshop does.
        assertEquals(Action.DISMISS_OVERLAY, BackPriority.decide(State(overlay = true, workshop = true)))
    }
}
