package app.gumpaper.ink

/**
 * Switches for the scroll-speed work of 2026-12-20 (owner: heavy Psalm 119 still chunky), so
 * HeavyScrollTest can time the same scroll with and without them in one run. Always on in the app.
 */
object PerfFlags {
    @Volatile var tuned = true
    /** Experiment: tiles copied to hardware bitmaps on the tile thread (false: drawn from software bitmaps). */
    @Volatile var hardwareTiles = true
    /** Experiment: tile levels added to the page's level (-1: half the tile pixels each way). */
    @Volatile var levelBias = 0
    /** Experiment: tiles fade in over their stand-ins. */
    @Volatile var fade = true
}
