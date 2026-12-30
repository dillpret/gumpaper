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
 * Jumps: a point further off the pen's way than a hand can swerve waits. If the pen is back on its
 * way the point is dropped, and if it goes on from there for [PATIENCE_MS] all of it is kept. Only
 * such points wait. If the pen lifts meanwhile the line ends where it was heading. That is how
 * tablets fail as the pen lets go: the last report or two lie a millimetre off, which leaves a hook
 * on a letter, or the pen seems to dash off in a straight line for a few reports.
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
    private var pressure = 0f
    /** When the pen last reported, and how many points the line has. */
    private var lastT = 0L; private var points = 0

    /** From the line's end to where the pen is, without its trembling. */
    var leadX = 0f; private set
    var leadY = 0f; private set

    /** How many points were dropped as jumps in this stroke. */
    var dropped = 0; private set

    fun down(s: PenSample): PenSample {
        rawX = s.x; rawY = s.y; rawT = s.timeMs; x = s.x; y = s.y
        vx = 0f; vy = 0f; leadX = 0f; leadY = 0f
        waiting.clear(); dropped = 0; pressure = s.pressure; lastT = s.timeMs; points = 1
        return s
    }

    /** Takes the pen's next point and hands [out] those now known to be the line's: none, one, or some that waited. */
    fun move(s: PenSample, out: (PenSample) -> Unit) {
        if (!on) { out(s); return }
        val stray = strays(s)
        lastT = s.timeMs
        when {
            stray && (waiting.isEmpty() || !lasts(s)) -> { waiting += s; return }
            stray || wentOn(s) -> release(out)
            else -> drop()
        }
        out(smooth(s))
    }

    /** Whether the pen has been off its way for so long by [s] that it must be there. A line that only just began has no way yet. */
    private fun lasts(s: PenSample): Boolean {
        val fast = hypot(waiting[0].x - rawX, waiting[0].y - rawY) / (waiting[0].timeMs - rawT).coerceAtLeast(1L) > IMPOSSIBLE
        val patience = if (fast) LONG_PATIENCE_MS else if (points <= YOUNG && !lettingGo(s)) 0L else PATIENCE_MS
        return s.timeMs - waiting[0].timeMs >= patience
    }

    /** Whether the pen, no longer astray at [s], got there by way of the points that wait, as in a sudden start or turn. */
    private fun wentOn(s: PenSample): Boolean {
        val last = waiting.lastOrNull() ?: return false
        val fromLast = hypot(s.x - last.x, s.y - last.y); val fromLine = hypot(s.x - rawX, s.y - rawY)
        return fromLast < fromLine || hypot(last.x - rawX, last.y - rawY) + fromLast < fromLine * DETOUR
    }

    /** The pen lifts at [s]: hands [out] what is left of the line, ending where the pen did. */
    fun up(s: PenSample, out: (PenSample) -> Unit) {
        if (!on) { out(s); return }
        if (strays(s) || wentOn(s)) { drop(); dropped++; out(PenSample(x + leadX, y + leadY, s.pressure, s.timeMs)) } else { drop(); out(s) }
        leadX = 0f; leadY = 0f
    }

    private fun drop() { dropped += waiting.size; waiting.clear() }
    private fun release(out: (PenSample) -> Unit) { waiting.forEach { out(smooth(it)) }; waiting.clear() }

    private fun since(s: PenSample) = (s.timeMs - rawT).coerceIn(1L, LONGEST_MS)

    /** Whether the pen presses so much less at [s] than before that it is leaving the glass. */
    private fun lettingGo(s: PenSample) = s.pressure < pressure * LETTING_GO

    /** Whether [s] is further from where the pen was heading than a turn or a sudden start explains. */
    private fun strays(s: PenSample): Boolean {
        val dt = since(s); val gap = (s.timeMs - lastT).coerceIn(1L, LONGEST_MS)
        val off = hypot(s.x - rawX - vx * dt, s.y - rawY - vy * dt)
        val swerve = if (lettingGo(s)) LIFT_MM else maxOf(SLIP_MM, SWERVE * gap * gap)
        return off > swerve + hypot(vx, vy) * dt * TURN
    }

    private fun smooth(s: PenSample): PenSample {
        val dt = since(s).toFloat()
        val quick = share(SPEED_TAU_MS, dt)
        vx += quick * ((s.x - rawX) / dt - vx); vy += quick * ((s.y - rawY) / dt - vy)
        rawX = s.x; rawY = s.y; rawT = s.timeMs; pressure = s.pressure; points++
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
        private const val SLIP_MM = 0.4f
        /** ... or, for a pen that reports less often, what a hand can swerve in that time, in mm for each ms squared ... */
        private const val SWERVE = 0.025f
        /** ... and this much of the way it would have gone. */
        private const val TURN = 0.75f
        /** A pen that is letting go is suspected sooner, in millimetres off the way. */
        private const val LIFT_MM = 0.2f
        /** Pressing less than this share of what it did a report ago, the pen is letting go. */
        private const val LETTING_GO = 0.65f
        /** How long the pen must stay off its way to be believed: longer than the dashes a tablet makes up as the pen lifts. */
        private const val PATIENCE_MS = 24L
        /** No hand writes this fast, in mm a ms, so a jump like that must last longer. */
        private const val IMPOSSIBLE = 3f
        private const val LONG_PATIENCE_MS = 40L
        /** With this many points or fewer a line has no way to stray from yet. */
        private const val YOUNG = 3
        /** Points are on the way when going by them is at most this much longer. */
        private const val DETOUR = 1.1f
    }
}
