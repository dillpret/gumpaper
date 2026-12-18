package app.gumpaper.text

// Spec: ENG-13

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertTrue

class LocatorTest {
    @Test fun divisionPathsRoundTrip() {
        val p = DivisionPath.bible("PSA", 23, 4)
        assertEquals("bible:PSA/23/4", p.encode())
        assertEquals(p, DivisionPath.decode(p.encode()))
        assertEquals(DivisionPath(DivisionScheme.PDF_PAGE, listOf("12")), DivisionPath.decode("pdf-page:12"))
    }

    @Test fun containment() {
        assertTrue(DivisionPath.bible("PSA", 23, 4).isWithin(DivisionPath.bible("PSA", 23)))
        assertTrue(!DivisionPath.bible("PSA", 24, 1).isWithin(DivisionPath.bible("PSA", 23)))
    }

    @Test fun depthIsChecked() {
        assertFailsWith<IllegalArgumentException> { DivisionPath(DivisionScheme.PDF_PAGE, listOf("1", "2")) }
    }
}
