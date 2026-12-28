package app.gumpaper.core.nav

import app.gumpaper.core.finiteDouble
import app.gumpaper.core.finiteFloat

/**
 * A place to go back to (NAV-06): a location and its view state, never a document snapshot.
 * [link] marks a hop made by an explicit link (backlink, contents entry, collection result).
 */
data class NavLocation(val book: String, val yMm: Double, val zoom: Float, val xMm: Double, val link: Boolean = false)

/**
 * The shared navigation history (NAV-04 to NAV-07): the ten most recent previous locations,
 * newest last, oldest evicted. There is no Forward (NAV-05). Persisted as a short string.
 */
class NavHistory(val max: Int = MAX) {
    private val entries = ArrayDeque<NavLocation>()

    val size get() = entries.size
    val isEmpty get() = entries.isEmpty()
    fun peek(): NavLocation? = entries.lastOrNull()
    fun all(): List<NavLocation> = entries.toList()

    /** Records [from] as the place the user is leaving. */
    fun push(from: NavLocation) {
        entries.addLast(from)
        while (entries.size > max) entries.removeFirst()
    }

    fun pop(): NavLocation? = entries.removeLastOrNull()

    /** NAV-08: entries for deleted items go; Back then reaches the next one that still exists. */
    fun removeIf(gone: (NavLocation) -> Boolean) { entries.removeAll(gone) }

    fun encode(): String = entries.joinToString(";") { "${it.book},${it.yMm},${it.zoom},${it.xMm},${if (it.link) 1 else 0}" }

    companion object {
        const val MAX = 10

        /** Reads [encode]'s output; malformed entries are dropped. */
        fun decode(s: String?, max: Int = MAX): NavHistory = NavHistory(max).also { h ->
            s?.split(';')?.forEach { e ->
                val p = e.split(',')
                if (p.size < 4 || p[0].isEmpty()) return@forEach
                val y = p[1].finiteDouble() ?: return@forEach
                val z = p[2].finiteFloat() ?: return@forEach
                val x = p[3].finiteDouble() ?: return@forEach
                h.push(NavLocation(p[0], y, z, x, p.getOrNull(4) == "1"))
            }
        }
    }
}
