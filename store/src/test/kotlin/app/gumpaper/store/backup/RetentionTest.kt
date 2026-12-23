package app.gumpaper.store.backup

// Spec: BACKUP-07

import java.time.DayOfWeek
import java.time.LocalDate
import java.time.LocalDateTime
import java.time.ZoneId
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

class RetentionTest {
    private val zone = ZoneId.of("Africa/Johannesburg")
    private fun at(d: LocalDate, h: Int) = d.atTime(h, 0).atZone(zone).toInstant().toEpochMilli()
    private fun day(t: Long): LocalDate = LocalDateTime.ofInstant(java.time.Instant.ofEpochMilli(t), zone).toLocalDate()

    @Test fun afterMonthsOfDailyBackupsSevenDaysAndFourWeeksAreLeft() {
        var kept = emptySet<Long>()
        val first = LocalDate.of(2026, 1, 1)
        for (i in 0L until 120) {
            val today = first.plusDays(i)
            // A manual one in the morning and the daily one at night.
            kept = Retention.keep(kept + at(today, 9), zone); kept = Retention.keep(kept + at(today, 23), zone)
            assertTrue(at(today, 23) in kept)
            if (i >= 60) {
                assertEquals(11, kept.size, "on $today")
                val days = kept.map(::day).sortedDescending()
                assertEquals((0L until 7).map(today::minusDays), days.take(7))
                // The weekly ones settle on each week's last day, and always reach back more than three weeks.
                assertTrue(days.drop(8).all { it.dayOfWeek == DayOfWeek.SUNDAY }, "$days")
                assertTrue(days.last() <= today.minusDays(22), "$days")
            }
        }
    }

    @Test fun timeWithoutBackupsThrowsNothingAway() {
        val old = (1..5).map { at(LocalDate.of(2026, 1, it), 3) }
        assertEquals(old.toSet() + at(LocalDate.of(2026, 9, 1), 3), Retention.keep(old + at(LocalDate.of(2026, 9, 1), 3), zone))
        assertEquals(emptySet(), Retention.keep(emptyList(), zone))
    }

    @Test fun onlyTheNewestOfADayStays() {
        val d = LocalDate.of(2026, 5, 4)
        assertEquals(setOf(at(d, 22)), Retention.keep(listOf(at(d, 6), at(d, 22), at(d, 12)), zone))
    }
}
