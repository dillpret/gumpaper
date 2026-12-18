package app.gumpaper.core.nav

// Spec: NAV-01

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNull

class BookGroupsTest {
    private val esv = ("GEN EXO LEV NUM DEU JOS JDG RUT 1SA 2SA 1KI 2KI 1CH 2CH EZR NEH EST JOB PSA PRO ECC SNG ISA JER LAM EZK DAN " +
        "HOS JOL AMO OBA JON MIC NAM HAB ZEP HAG ZEC MAL MAT MRK LUK JHN ACT ROM 1CO 2CO GAL EPH PHP COL 1TH 2TH 1TI 2TI TIT PHM " +
        "HEB JAS 1PE 2PE 1JN 2JN 3JN JUD REV").split(' ')

    @Test fun everyEsvBookHasAGenreAndTestament() {
        val (old, new) = BookGroups.testaments(esv) { it }
        assertEquals(39, old.size); assertEquals(27, new.size)
        assertEquals("MAL", old.last()); assertEquals("MAT", new.first())
        for (b in esv) assertEquals(b in new, BookGroups.genre(b)!!.newTestament, b)
        assertEquals(BookGroups.Genre.WISDOM, BookGroups.genre("PSA"))
        assertEquals(BookGroups.Genre.PAUL, BookGroups.genre("phm"))
    }

    @Test fun orderIsKeptAndUnknownBooksFollowTheirNeighbours() {
        val books = listOf("GEN", "TOB", "MAT", "XYZ")
        val (old, new) = BookGroups.testaments(books) { it }
        assertEquals(listOf("GEN", "TOB"), old)
        assertEquals(listOf("MAT", "XYZ"), new)
        assertNull(BookGroups.genre("TOB"))
        assertEquals(old + new, books, "canonical order unchanged")
    }
}
