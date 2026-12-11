package app.gumpaper.core

import app.gumpaper.core.tiles.TileGrid
import app.gumpaper.core.tiles.TileKey
import kotlin.test.Test
import kotlin.test.assertEquals

class TileGridTest {
    private val s = Id.new()

    @Test fun levelsDoubleDensity() {
        assertEquals(512.0, TileGrid.mmSize(0))
        assertEquals(16.0, TileGrid.mmSize(5))
        assertEquals(4, TileGrid.levelFor(11.3), "the tablet at 1:1 uses 16 px/mm tiles, never blurrier")
        assertEquals(3, TileGrid.levelFor(8.0))
        assertEquals(TileGrid.MIN_LEVEL, TileGrid.levelFor(0.001))
    }

    @Test fun coveringIncludesEdgesAndNegativeSpace() {
        val keys = TileGrid.covering(s, MmRect(-1.0, 0.0, 64.0, 10.0), 3) // 64 mm tiles
        assertEquals(listOf(-1, 0, 1), keys.map { it.tx })
        assertEquals(TileKey(s, 2, -1, 0), keys.first().parent())
    }
}
