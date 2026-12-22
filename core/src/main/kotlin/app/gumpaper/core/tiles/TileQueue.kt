package app.gumpaper.core.tiles

/**
 * Which tile renders next (owner 2026-12-20: on the heavy Bible, tiles and writing popped in).
 *
 * Every frame a view says which tiles it wants and how urgently: a lower rank renders sooner.
 * A worker that frees up takes the most urgent want, so a cheap coarse stand-in under the screen
 * always beats sharp tiles, and the screen beats prefetching. A want the view has not repeated
 * for [staleNs] is dropped (the view scrolled or zoomed past it), so nothing queues behind tiles
 * nobody looks at any more.
 *
 * Not thread-safe: the main thread owns it.
 */
class TileQueue<K : Any>(private val staleNs: Long = STALE_NS) {
    private class Want(var rank: Double, var frame: Long, var at: Long)

    private val wants = HashMap<K, Want>()

    val size get() = wants.size

    operator fun contains(key: K) = key in wants

    /**
     * Wants [key] at [rank] in [frame]. Within one frame the most urgent rank wins; a later frame
     * replaces the rank (the tile may have moved from the screen's centre to the prefetch band).
     */
    fun want(key: K, rank: Double, frame: Long, nowNs: Long) {
        val w = wants[key]
        if (w == null) { wants[key] = Want(rank, frame, nowNs); return }
        w.rank = if (w.frame == frame) minOf(w.rank, rank) else rank
        w.frame = frame; w.at = nowNs
    }

    /** Removes and returns the most urgent want ranked under [below] that is not stale, or null. */
    fun next(nowNs: Long, below: Double = Double.MAX_VALUE): K? {
        var best: K? = null; var bestRank = below
        val it = wants.entries.iterator()
        while (it.hasNext()) {
            val (k, w) = it.next()
            if (nowNs - w.at > staleNs) { it.remove(); continue }
            if (w.rank < bestRank) { best = k; bestRank = w.rank }
        }
        if (best != null) wants.remove(best)
        return best
    }

    /** Drops stale wants; returns how many are left. */
    fun prune(nowNs: Long): Int { wants.values.removeAll { nowNs - it.at > staleNs }; return wants.size }

    fun remove(key: K) { wants.remove(key) }

    fun clear() = wants.clear()

    companion object {
        const val STALE_NS = 250_000_000L
    }
}
