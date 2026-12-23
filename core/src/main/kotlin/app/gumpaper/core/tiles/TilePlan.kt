package app.gumpaper.core.tiles

import app.gumpaper.core.Id
import app.gumpaper.core.MmRect
import kotlin.math.abs
import kotlin.math.hypot
import kotlin.math.max
import kotlin.math.min

/**
 * The tiles one frame of a surface asks for, most urgent first (owner 2026-12-20: scrolling the
 * heavy Bible showed bare paper, then tiles and writing popped in; the prototype showed a blurry
 * page that sharpened). Four tiers, each ordered from the screen's centre outwards:
 *
 * 0. Coarse tiles [COARSE_STEPS] levels down under the screen. A coarse tile covers sixteen
 *    sharp ones and renders about as fast as one, so the screen is never bare for long.
 * 1. The sharp tiles on screen.
 * 2. Coarse tiles a screen above and below, and [AHEAD_SCREENS] screens in the direction the
 *    page is moving, so a scroll or fling always lands on at least a blurry page.
 * 3. Sharp tiles half a screen above and below and a screen ahead (only while the cache has room;
 *    prefetching must never evict what is on screen).
 *
 * During a fling, [plan] is also given the fling's whole path (screen to landing screen): a
 * very coarse stand-in ([FLOOR_LEVEL], a handful of tiles) along all of it comes right
 * after tier 0, and the coarse tiles of the path join tier 2, so a long fling over dense ink
 * (PERF-06: a 3 m canvas showed bare paper in a third of fling frames) lands on a blurry page.
 * Sharp tiles wait until the screen is within two screens of where the fling stops.
 *
 * Stand-ins at [FLOOR_LEVEL] are also drawn ahead of time, while nothing else is wanted, for the
 * paper around the screen ([around]): a hard fling over photos or dense ink outran everything it
 * asked for once it had begun, so it has to find its blurry page already there.
 *
 * Plain Kotlin so it is unit-tested on the JVM; every tiled surface (Bible pages, margin
 * sections, later notebooks) uses the same plan.
 */
object TilePlan {
    const val COARSE_STEPS = 2
    const val AHEAD_SCREENS = 2.0
    /** One pixel per millimetre: a whole page or half a metre of canvas is one small tile. */
    const val FLOOR_LEVEL = 0
    /** Wants from this rank on are prefetching: stand-ins drawn ahead of time go before them. */
    const val PREFETCH_RANK = 3.0

    class Want(val key: TileKey, val rank: Double)

    /** The level of the coarse stand-ins for [level], or null when there is none coarser. */
    fun coarseLevel(level: Int): Int? = max(TileGrid.MIN_LEVEL, level - COARSE_STEPS).takeIf { it < level }

    /**
     * Wants for [surface] with [visible] on screen (surface mm, already clipped to [bounds], the
     * surface's extent), drawn at [level]. [dirY] is the sign of the last vertical move (+1: the
     * view moves down the page). [prefetchSharp] allows tier 3. [path], while flinging, is the
     * area the screen sweeps until it stops (surface mm). [covered]: every sharp tile on screen is
     * there already, if out of date (after an edit, an undo or while erasing). Nobody would see the
     * stand-ins under them, so the sharp tiles come first and the change shows sooner.
     */
    fun plan(surface: Id, visible: MmRect, bounds: MmRect, level: Int, dirY: Int, prefetchSharp: Boolean, path: MmRect? = null, covered: Boolean = false): List<Want> {
        if (visible.isEmpty) return emptyList()
        val cx = (visible.minX + visible.maxX) / 2; val cy = (visible.minY + visible.maxY) / 2
        val reach = max(1.0, hypot(visible.width, visible.height) * (AHEAD_SCREENS + 2))
        val out = ArrayList<Want>()
        val seen = HashSet<TileKey>()
        fun add(tier: Int, keys: List<TileKey>) {
            for (k in keys) if (seen.add(k)) {
                val r = k.rect
                val d = hypot((r.minX + r.maxX) / 2 - cx, (r.minY + r.maxY) / 2 - cy) / reach
                out += Want(k, tier + min(0.999, d))
            }
        }
        val h = visible.height
        fun band(above: Double, below: Double) =
            clip(MmRect(visible.minX, visible.minY - above * h, visible.maxX, visible.maxY + below * h), bounds)
        val coarse = coarseLevel(level)
        val swept = path?.let { clip(it, bounds) }?.takeIf { !it.isEmpty }
        val far = FLOOR_LEVEL.takeIf { swept != null && it < (coarse ?: level) }
        // While flinging every tier moves one step later, after the far stand-ins of the path.
        val f = if (far != null) 1 else 0
        if (coarse != null && !covered) add(0, TileGrid.covering(surface, visible, coarse))
        if (far != null) add(1, TileGrid.covering(surface, swept!!, far))
        // Far from landing, a sharp tile is passed long before it renders (and on the emulator its
        // upload alone took ~140 ms): ask for sharp tiles only once the fling is nearly done.
        val racing = swept != null && (swept.height > 2 * visible.height || swept.width > 2 * visible.width)
        if (!racing) add(1 + f, TileGrid.covering(surface, visible, level))
        if (coarse != null) {
            val up = if (dirY < 0) AHEAD_SCREENS else 1.0; val down = if (dirY > 0) AHEAD_SCREENS else 1.0
            add(2 + f, TileGrid.covering(surface, band(up, down), coarse))
            if (swept != null) add(2 + f, TileGrid.covering(surface, swept, coarse))
        }
        if (prefetchSharp && swept == null) {
            val up = if (dirY < 0) 1.0 else 0.5; val down = if (dirY > 0) 1.0 else 0.5
            add(3, TileGrid.covering(surface, band(up, down), level))
        }
        return out.sortedBy { it.rank }
    }

    /** The [FLOOR_LEVEL] tiles of a long paper from [reachMm] above [visible] to as far below it, nearest first. */
    fun around(surface: Id, visible: MmRect, bounds: MmRect, reachMm: Double): List<TileKey> {
        val band = clip(MmRect(visible.minX, visible.minY - reachMm, visible.maxX, visible.maxY + reachMm), bounds)
        if (band.isEmpty) return emptyList()
        val cy = (visible.minY + visible.maxY) / 2
        return TileGrid.covering(surface, band, FLOOR_LEVEL).sortedBy { abs((it.rect.minY + it.rect.maxY) / 2 - cy) }
    }

    private fun clip(r: MmRect, b: MmRect) = MmRect(max(r.minX, b.minX), max(r.minY, b.minY), min(r.maxX, b.maxX), min(r.maxY, b.maxY))
}
