package app.gumpaper.core.tiles

import app.gumpaper.core.Id
import app.gumpaper.core.MmRect
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNull
import kotlin.test.assertTrue

// Spec: PERF-03, PERF-04
class TileSchedulingTest {
    private val s = Id.new()

    @Test fun queueServesMostUrgentAndDropsStale() {
        val q = TileQueue<String>(staleNs = 100)
        q.want("prefetch", 3.0, frame = 1, nowNs = 0)
        q.want("screen", 1.0, frame = 1, nowNs = 0)
        q.want("coarse", 0.5, frame = 1, nowNs = 0)
        assertEquals("coarse", q.next(10))
        assertEquals("screen", q.next(10))
        // Not asked again since: dropped, the view moved on.
        assertNull(q.next(500))
        assertEquals(0, q.size)
        q.want("x", 1.0, frame = 2, nowNs = 1000)
        assertEquals(1, q.prune(1050))
        assertEquals(0, q.prune(2000), "a view that stopped asking leaves nothing waiting")
    }

    @Test fun sameFrameKeepsMostUrgentLaterFrameReplaces() {
        val q = TileQueue<String>()
        q.want("a", 3.0, frame = 1, nowNs = 0)
        q.want("a", 1.0, frame = 1, nowNs = 0)
        q.want("b", 2.0, frame = 1, nowNs = 0)
        assertEquals("a", q.next(0))
        q.want("c", 1.0, frame = 1, nowNs = 0)
        q.want("c", 3.0, frame = 2, nowNs = 0) // moved to the prefetch band
        assertEquals("b", q.next(0))
    }

    @Test fun coarseUnderTheScreenComesFirstThenSharpThenBands() {
        val page = MmRect(0.0, 0.0, 150.0, 20_000.0)
        val visible = MmRect(0.0, 1000.0, 150.0, 1110.0)
        val plan = TilePlan.plan(s, visible, page, level = 4, dirY = 1, prefetchSharp = true)
        val tiers = plan.map { it.rank.toInt() }
        assertEquals(tiers.sorted(), tiers, "ordered by urgency")
        val coarse = plan.filter { it.rank < 1 }.map { it.key }
        assertTrue(coarse.isNotEmpty() && coarse.all { it.level == 2 })
        // Every sharp tile on screen has a coarse stand-in queued before it.
        val sharp = plan.filter { it.rank.toInt() == 1 }.map { it.key }
        assertTrue(sharp.all { it.level == 4 && it.rect.intersects(visible) })
        assertTrue(sharp.all { k -> coarse.any { it.rect.intersects(k.rect) } })
        // The coarse band reaches two screens ahead in the direction of travel, one behind.
        val band = plan.filter { it.rank.toInt() == 2 }.map { it.key.rect }
        assertTrue(band.any { it.maxY >= visible.maxY + 2 * visible.height - 1 })
        assertTrue(band.none { it.maxY < visible.minY - 1.2 * visible.height - 128 })
        // Nothing is asked for outside the page.
        assertTrue(plan.all { it.key.rect.intersects(page) })
    }

    @Test fun noPrefetchWithoutRoomAndNoCoarseAtTheBottomLevel() {
        val visible = MmRect(0.0, 0.0, 4000.0, 4000.0)
        val plan = TilePlan.plan(s, visible, visible, TileGrid.MIN_LEVEL, dirY = 0, prefetchSharp = false)
        assertTrue(plan.all { it.rank.toInt() == 1 && it.key.level == TileGrid.MIN_LEVEL })
        assertNull(TilePlan.coarseLevel(TileGrid.MIN_LEVEL))
        assertEquals(TileGrid.MIN_LEVEL, TilePlan.coarseLevel(TileGrid.MIN_LEVEL + 1))
    }

    /** PERF-06: a fling over a long canvas asks for very coarse stand-ins all the way to where it lands. */
    @Test fun aFlingAsksForTheWholePathCoarselyFirst() {
        val canvas = MmRect(-1e9, -1e9, 1e9, 1e9)
        val visible = MmRect(0.0, 1000.0, 190.0, 1200.0)
        val path = MmRect(0.0, 1000.0, 190.0, 3000.0)
        val plan = TilePlan.plan(s, visible, canvas, level = 4, dirY = 1, prefetchSharp = true, path = path)
        val tiers = plan.map { it.rank.toInt() }
        assertEquals(tiers.sorted(), tiers, "ordered by urgency")
        assertTrue(plan.filter { it.rank < 1 }.all { it.key.level == 2 && it.key.rect.intersects(visible) })
        val far = plan.filter { it.rank.toInt() == 1 }.map { it.key }
        assertTrue(far.all { it.level == 0 }, "far stand-ins at level 0")
        assertTrue(far.any { it.rect.maxY >= 3000.0 } && far.size <= 8, "the landing is covered by a handful: ${far.size}")
        assertTrue(plan.filter { it.rank.toInt() == 3 }.any { it.key.level == 2 && it.key.rect.maxY >= 3000.0 })
        // No sharp tiles while far from landing: they would be passed before they render.
        assertTrue(plan.none { it.key.level == 4 })
        // Near the end of the fling the sharp tiles on screen come back, after the stand-ins.
        val near = TilePlan.plan(s, visible, canvas, 4, 1, true, MmRect(0.0, 1000.0, 190.0, 1300.0))
        assertTrue(near.filter { it.rank.toInt() == 2 }.let { sh -> sh.isNotEmpty() && sh.all { it.key.level == 4 && it.key.rect.intersects(visible) } })
        assertTrue(near.none { it.key.level == 4 && !it.key.rect.intersects(visible) })
        // Without a path the plan is as before.
        assertTrue(TilePlan.plan(s, visible, canvas, 4, 1, true).none { it.key.level == 0 })
    }
}
