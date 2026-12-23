package app.gumpaper.store.backup

import java.time.Instant
import java.time.ZoneId
import java.time.temporal.IsoFields

/**
 * Which restore points stay (BACKUP-07): the newest of each of the last 7 days that have one, then
 * the newest of each of the 4 weeks before those. Days without a backup don't count, so not using
 * the tablet for a month never empties the shelf.
 */
object Retention {
    const val DAYS = 7
    const val WEEKS = 4

    /** The times to keep out of [times] (Unix milliseconds). */
    fun keep(times: Collection<Long>, zone: ZoneId): Set<Long> {
        fun day(t: Long) = Instant.ofEpochMilli(t).atZone(zone).toLocalDate()
        val newest = times.distinct().sortedDescending()
        val daily = newest.distinctBy(::day).take(DAYS)
        val from = daily.lastOrNull()?.let(::day) ?: return emptySet()
        val weekly = newest.filter { day(it) < from }
            .distinctBy { day(it).let { d -> d.get(IsoFields.WEEK_BASED_YEAR) to d.get(IsoFields.WEEK_OF_WEEK_BASED_YEAR) } }.take(WEEKS)
        return (daily + weekly).toSet()
    }
}
