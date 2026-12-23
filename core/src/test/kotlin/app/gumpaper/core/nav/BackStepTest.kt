package app.gumpaper.core.nav

// Spec: NAV-08, NAV-09, AC-33

import java.io.IOException
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertIs

class BackStepTest {
    private fun loc(i: Int) = NavLocation("B$i", i * 10.0, 3.5f, 1.0)

    @Test fun deletedDestinationsAreSkippedAndRestoringDoesNotBringThemBack() {
        val h = NavHistory()
        h.push(loc(1)); h.push(loc(2)); h.push(loc(3))
        var deleted = setOf("B3")
        // AC-33: delete a book that is in history and Back past it.
        h.removeIf { it.book in deleted }
        val step = h.back({ it.book !in deleted }) {}
        assertEquals("B2", assertIs<BackStep.Went>(step).to.book)
        // Restoring the book does not restore its entries.
        deleted = emptySet()
        assertEquals("B1", assertIs<BackStep.Went>(h.back({ true }) {}).to.book)
        assertIs<BackStep.Empty>(h.back({ true }) {})
    }

    @Test fun aLoadFailureIsReportedAndTheEntryKeptForRetry() {
        val h = NavHistory()
        h.push(loc(1)); h.push(loc(2))
        val failed = assertIs<BackStep.Failed>(h.back({ true }) { if (it.book == "B2") throw IOException("disk I/O error") })
        assertEquals("B2", failed.to.book)
        assertEquals("disk I/O error", failed.error.message)
        assertEquals(2, h.size)
        // The retry succeeds once the fault is gone.
        assertEquals("B2", assertIs<BackStep.Went>(h.back({ true }) {}).to.book)
    }

    @Test fun skippedEntriesBeforeAFailureStayGone() {
        val h = NavHistory()
        h.push(loc(1)); h.push(loc(2)); h.push(loc(3))
        val step = h.back({ it.book != "B3" }) { throw IllegalStateException("corrupt layout") }
        assertEquals("B2", assertIs<BackStep.Failed>(step).to.book)
        assertEquals(listOf("B1", "B2"), h.all().map { it.book })
    }
}
