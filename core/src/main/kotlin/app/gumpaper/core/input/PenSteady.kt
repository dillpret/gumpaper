package app.gumpaper.core.input

import kotlin.math.hypot

/** One report of the pen: where it is on the glass in millimetres, how hard it presses, and when. */
class PenSample(val x: Float, val y: Float, val pressure: Float, val timeMs: Long)

/**
 * Takes the jitter out of a line while it is written, and drops jumps the hand did not make
 * (TOOL-10). Positions are millimetres of glass, not of paper, because a stylus trembles the same
 * at every zoom.
 *
 * Jitter: each point is drawn towards the one before it, hard while the pen is slow, where
 * trembling shows, and hardly at all when it is fast (the "One Euro" filter). The line therefore
 * trails the pen by about the same small distance at every speed, [trailMm], and never by more
 * than [LEASH] of those. [leadX] and [leadY] say how far that is now, so what is drawn ahead of
 * the line can reach the nib and no delay is seen.
 *
 * Jumps: a point far from where the pen was heading waits for the next one. If the pen is back on
 * its way the point is dropped; if it went on from there, both are kept. Only such points wait.
 *
 * With an [amount] of 0 every point passes untouched.
 */
class PenSteady(amount: Float) {
    private val on = amount > OFF
    private val trailMm = STRONG_MM * amount

    // The last point taken as the pen's own, before smoothing, and how the pen moves, in mm a ms.
    private var rawX = 0f; private var rawY = 0f; private var rawT = 0L
    private var vx = 0f; private var vy = 0f
    // The line's end.
    private var x = 0f; private var y = 0f
    private val waiting = ArrayList<PenSample>()
    private var impossible = false

    /** From the line's end to where the pen is, without its trembling. */
    var leadX = 0f; private set
    var leadY = 0f; private set

    /** How many points were dropped as jumps in this stroke. */
    var dropped = 0; private set

    fun down(s: PenSample): PenSample {
        rawX = s.x; rawY = s.y; rawT = s.timeMs; x = s.x; y = s.y
        vx = 0f; vy = 0f; leadX = 0f; leadY = 0f
        waiting.clear(); dropped = 0
        return s
    }

    /** Takes the pen's next point and hands [out] those now known to be the line's: none, one, or some that waited. */
    fun move(s: PenSample, out: (PenSample) -> Unit) {
        if (!on) { out(s); return }
        if (waiting.isEmpty()) {
            if (strays(s)) { waiting += s; impossible = tooFast(s) } else out(smooth(s))
            return
        }
        if (!strays(s)) { drop(); out(smooth(s)); return }
        // Still away from the line: a quick but possible movement is believed at its second point,
        // one no hand can make only when it lasts.
        val believed = if (impossible) s.timeMs - waiting[0].timeMs >= PATIENCE_MS else near(s, waiting.last())
        if (believed) release(out)
        else if (!impossible) { dropped += waiting.size; waiting.clear() }
        if (believed) out(smooth(s)) else waiting += s
    }

    /** The pen lifts at [s]: hands [out] what is left of the line, ending where the pen did. */
    fun up(s: PenSample, out: (PenSample) -> Unit) {
        if (!on) { out(s); return }
        val stray = strays(s)
        if (stray && waiting.isNotEmpty() && !impossible && near(s, waiting.last())) { release(out); out(s) }
        else if (stray) { drop(); dropped++; out(PenSample(x + leadX, y + leadY, s.pressure, s.timeMs)) }
        else { drop(); out(s) }
        leadX = 0f; leadY = 0f
    }

    private fun drop() { dropped += waiting.size; waiting.clear() }
    private fun release(out: (PenSample) -> Unit) { waiting.forEach { out(smooth(it)) }; waiting.clear() }

    private fun since(s: PenSample) = (s.timeMs - rawT).coerceIn(1L, LONGEST_MS)

    /** Whether [s] is far from where the pen was heading, more than a turn or a sudden start explains. */
    private fun strays(s: PenSample): Boolean {
        val dt = since(s)
        val off = hypot(s.x - rawX - vx * dt, s.y - rawY - vy * dt)
        return off > JUMP_MM + hypot(vx, vy) * dt * TURN && speedTo(s) > QUICK
    }

    private fun tooFast(s: PenSample) = speedTo(s) > IMPOSSIBLE
    private fun speedTo(s: PenSample) = hypot(s.x - rawX, s.y - rawY) / (s.timeMs - rawT).coerceAtLeast(1L)

    /** Whether the pen could have gone on from [from] to [s]. */
    private fun near(s: PenSample, from: PenSample) =
        hypot(s.x - from.x, s.y - from.y) < hypot(from.x - rawX, from.y - rawY) * 2

    private fun smooth(s: PenSample): PenSample {
        val dt = since(s).toFloat()
        val quick = share(SPEED_TAU_MS, dt)
        vx += quick * ((s.x - rawX) / dt - vx); vy += quick * ((s.y - rawY) / dt - vy)
        rawX = s.x; rawY = s.y; rawT = s.timeMs
        // How long the line lags so that at this speed it trails by trailMm; at rest, REST_TAU_MS.
        val speed = hypot(vx, vy)
        val tau = trailMm / (speed + trailMm / REST_TAU_MS)
        val a = share(tau, dt)
        x += a * (s.x - x); y += a * (s.y - y)
        val far = hypot(s.x - x, s.y - y); val leash = trailMm * LEASH
        if (far > leash) { val k = 1 - leash / far; x += k * (s.x - x); y += k * (s.y - y) }
        // A steady line is left behind by this much, a little less than its lag because points come in steps.
        val behind = dt * (1 - a) / a
        leadX = vx * behind; leadY = vy * behind
        val lead = hypot(leadX, leadY)
        if (lead > leash) { leadX *= leash / lead; leadY *= leash / lead }
        return PenSample(x, y, s.pressure, s.timeMs)
    }

    private fun share(tau: Float, dt: Float) = dt / (tau + dt)

    companion object {
        /** Smoothing below this is none. */
        const val OFF = 0.004f
        /** How far the line trails the pen at the strongest setting, in millimetres of glass. */
        const val STRONG_MM = 0.8f
        /** The most the line may trail, in times its usual distance. */
        const val LEASH = 1.5f
        private const val REST_TAU_MS = 60f
        /** Over how long the pen's speed is averaged, so that trembling is not taken for speed. */
        private const val SPEED_TAU_MS = 12f
        /** A gap in the reports longer than this says nothing more about where the pen was heading. */
        private const val LONGEST_MS = 40L
        /** A jump is at least this far off the pen's way, in millimetres ... */
        private const val JUMP_MM = 2.5f
        /** ... and this much of the way it would have gone. */
        private const val TURN = 1.5f
        /** ... and at least this quick, in mm a ms (metres a second). */
        private const val QUICK = 0.6f
        /** No hand writes this fast, in mm a ms. */
        private const val IMPOSSIBLE = 3f
        /** How long a jump no hand can make must last to be believed. */
        private const val PATIENCE_MS = 40L
    }
}
