package app.gumpaper.core.cache

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

class CacheBudgetTest {
    @Test fun boundedByBytesNotCount() {
        val budget = CacheBudget(1000)
        val tiles = ByteCache<Int, ByteArray>(budget, { it.size.toLong() })
        repeat(5) { tiles.put(it, ByteArray(300)) }
        assertTrue(budget.usedBytes <= 1000)
        assertEquals(3, tiles.size)
        assertNull(tiles[0]); assertNull(tiles[1]); assertNotNull(tiles[4])
    }

    @Test fun evictsLeastRecentlyUsedAcrossCaches() {
        val budget = CacheBudget(1000)
        val evicted = ArrayList<String>()
        val tiles = ByteCache<String, ByteArray>(budget, { it.size.toLong() }, { k, _ -> evicted += k })
        val meshes = ByteCache<String, ByteArray>(budget, { it.size.toLong() }, { k, _ -> evicted += k })
        tiles.put("t1", ByteArray(400))
        meshes.put("m1", ByteArray(400))
        tiles["t1"] // t1 is now more recent than m1
        meshes.put("m2", ByteArray(400))
        assertEquals(listOf("m1"), evicted, "the idle entry goes first, whichever cache holds it")
    }

    @Test fun peekingIsNotAUse() {
        // Owner 2026-12-20: tiles on screen flickered while writing because bookkeeping looks at
        // every tile made them all recent, so tiles on screen were evicted in turn.
        val budget = CacheBudget(1000)
        val evicted = ArrayList<String>()
        val c = ByteCache<String, ByteArray>(budget, { it.size.toLong() }, { k, _ -> evicted += k })
        c.put("old", ByteArray(400))
        c.put("shown", ByteArray(400))
        c["shown"]
        assertNotNull(c.peek("old"))
        c.put("new", ByteArray(400))
        assertEquals(listOf("old"), evicted)
    }

    @Test fun trimUnderMemoryPressure() {
        val budget = CacheBudget(1000)
        val c = ByteCache<Int, ByteArray>(budget, { it.size.toLong() })
        repeat(4) { c.put(it, ByteArray(250)) }
        budget.trimTo(0.5)
        assertTrue(budget.usedBytes <= 500)
        budget.trimTo(0.0)
        assertEquals(0L, budget.usedBytes)
    }

    @Test fun replacingAndRemovingKeepAccountsRight() {
        val budget = CacheBudget(10_000)
        val c = ByteCache<String, ByteArray>(budget, { it.size.toLong() })
        c.put("a", ByteArray(100)); c.put("a", ByteArray(50)); c.put("b:1", ByteArray(10)); c.put("b:2", ByteArray(10))
        assertEquals(70L, budget.usedBytes)
        c.removeIf { it.startsWith("b:") }
        assertEquals(50L, budget.usedBytes)
        c.remove("a")
        assertEquals(0L, budget.usedBytes)
    }
}
