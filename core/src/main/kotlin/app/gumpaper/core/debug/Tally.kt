package app.gumpaper.core.debug

import kotlin.math.log2
import kotlin.math.pow

/**
 * How long many things took, without keeping each: how many, all together, the longest, and a count
 * for each step of size, a fifth larger than the one before, from which the middle one is read.
 */
class Tally {
    var count = 0L; private set
    var totalMs = 0.0; private set
    var maxMs = 0.0; private set
    private val steps = IntArray(STEPS)

    fun add(ms: Double) {
        count++; totalMs += ms; if (ms > maxMs) maxMs = ms
        steps[if (ms <= LEAST) 0 else (log2(ms / LEAST) * PER_DOUBLING).toInt().coerceIn(0, STEPS - 1)]++
    }

    /** The time that [share] of them stayed within, to about a tenth. */
    fun within(share: Double): Double {
        if (count == 0L) return 0.0
        val upTo = share * count; var seen = 0L
        for (i in 0 until STEPS) {
            seen += steps[i]
            if (seen >= upTo) return minOf(maxMs, LEAST * 2.0.pow((i + 0.5) / PER_DOUBLING))
        }
        return maxMs
    }

    private companion object {
        const val LEAST = 0.001
        const val PER_DOUBLING = 4
        const val STEPS = 100
    }
}
