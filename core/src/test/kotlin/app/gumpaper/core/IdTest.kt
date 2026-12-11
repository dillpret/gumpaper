package app.gumpaper.core

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

class IdTest {
    @Test fun roundTripsThroughBytesAndText() {
        repeat(100) {
            val id = Id.new()
            assertEquals(id, Id.fromBytes(id.toBytes()))
            assertEquals(id, Id.parse(id.toString()))
        }
    }

    @Test fun sortsByCreationTime() {
        val a = Id.new(1_000)
        val b = Id.new(2_000)
        assertTrue(a < b)
        assertEquals(1_000, a.millis)
    }

    @Test fun isVersionSeven() {
        val id = Id.new()
        assertEquals(7L, (id.hi ushr 12) and 0xF)
        assertEquals(2L, id.lo ushr 62)
    }
}
