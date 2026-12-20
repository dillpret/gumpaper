package app.gumpaper.ink

/**
 * Switches for the scroll-speed work of 2026-12-20 (owner: heavy Psalm 119 still chunky), so
 * HeavyScrollTest can time the same scroll with and without them in one run. Always on in the app.
 */
object PerfFlags {
    @Volatile var tuned = true
}
