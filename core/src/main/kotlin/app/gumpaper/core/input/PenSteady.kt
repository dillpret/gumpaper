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
 * Lifting: as a pen leaves the glass its pressure collapses, and some tablets then report it a
 * millimetre or so away, which leaves a hook at the end of a letter. So a small slip off the way
 * waits one report too, and is dropped if the pen turns out to be letting go.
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
    private var kind = Jump.POSSIBLE
    private var pressure = 0f

    /** Why a point waits. A [SLIP] is small, and believed at the next report unless the pen is letting go. */
    private enum class Jump { SLIP, POSSIBLE, IMPOSSIBLE }

    /** From the line's end to where the pen is, without its trembling. */
    var leadX = 0f; private set
    var leadY = 0f; private set

    /** How many points were dropped as jumps in this stroke. */
    var dropped = 0; private set

    fun down(s: PenSample): PenSample {
        rawX = s.x; rawY = s.y; rawT = s.timeMs; x = s.x; y = s.y
        vx = 0f; vy = 0f; leadX = 0f; leadY = 0f
        waiting.clear(); dropped = 0; pressure = s.pressure
        return s
    }

    /** Takes the pen's next point and hands [out] those now known to be the line's: none, one, or some that waited. */
    fun move(s: PenSample, out: (PenSample) -> Unit) {
        if (!on) { out(s); return }
        val jump = jump(s)
        if (waiting.isEmpty()) {
            if (jump != null) { waiting += s; kind = jump } else out(smooth(s))
            return
        }
        if (jump == null) { if (onTheWay(s)) release(out) else drop(); out(smooth(s)); return }
        if (believed(s)) { release(out); out(smooth(s)); return }
        if (kind == Jump.POSSIBLE) drop()
        // A slip that turns out to be the start of something bigger waits as that.
        if (kind == Jump.SLIP && !lettingGo(s)) { drop(); kind = jump }
        waiting += s
    }

    /**
     * Whether the pen, still away from the line at [s], really went there: a slip or a quick but
     * possible movement is believed at its second point, one no hand can make only when it lasts.
     */
    private fun believed(s: PenSample) = when (kind) {
        Jump.SLIP -> !(lettingGo(s) && waiting.size == 1) && (jump(s) == Jump.SLIP || near(s, waiting.last()))
        Jump.POSSIBLE -> near(s, waiting.last())
        Jump.IMPOSSIBLE -> s.timeMs - waiting[0].timeMs >= PATIENCE_MS
    }

    /** The pen lifts at [s]: hands [out] what is left of the line, ending where the pen did. */
    fun up(s: PenSample, out: (PenSample) -> Unit) {
        if (!on) { out(s); return }
        val stray = jump(s) != null
        if (stray && waiting.isNotEmpty() && kind != Jump.IMPOSSIBLE && !lettingGo(s) && near(s, waiting.last())) { release(out); out(s) }
        else if (stray || waiting.isNotEmpty() && lettingGo(s)) { drop(); dropped++; out(PenSample(x + leadX, y + leadY, s.pressure, s.timeMs)) }
        else { drop(); out(s) }
        leadX = 0f; leadY = 0f
    }

    /** Whether the slip that waits turns out to lie between the line and [s], as in a sudden start. */
    private fun onTheWay(s: PenSample) = kind == Jump.SLIP && waiting[0].let { hypot(it.x - rawX, it.y - rawY) + hypot(s.x - it.x, s.y - it.y) < hypot(s.x - rawX, s.y - rawY) * DETOUR }

    private fun drop() { dropped += waiting.size; waiting.clear() }
    private fun release(out: (PenSample) -> Unit) { waiting.forEach { out(smooth(it)) }; waiting.clear() }

    private fun since(s: PenSample) = (s.timeMs - rawT).coerceIn(1L, LONGEST_MS)

    /** Whether the pen presses so much less at [s] than before that it is leaving the glass. */
    private fun lettingGo(s: PenSample) = s.pressure < pressure * LETTING_GO

    /** What kind of jump [s] is from where the pen was heading, or null if it is on its way, or a turn or a sudden start. */
    private fun jump(s: PenSample): Jump? {
        val dt = since(s); val way = hypot(vx, vy) * dt
        val off = hypot(s.x - rawX - vx * dt, s.y - rawY - vy * dt)
        return when {
            off > JUMP_MM + way * TURN && speedTo(s) > QUICK -> if (speedTo(s) > IMPOSSIBLE) Jump.IMPOSSIBLE else Jump.POSSIBLE
            off > (if (lettingGo(s)) LIFT_MM else SLIP_MM) + way * SLIP_TURN && speedTo(s) > SLIP_QUICK -> Jump.SLIP
            else -> null
        }
    }

    private fun speedTo(s: PenSample) = hypot(s.x - rawX, s.y - rawY) / (s.timeMs - rawT).coerceAtLeast(1L)

    /** Whether the pen could have gone on from [from] to [s]. */
    private fun near(s: PenSample, from: PenSample) =
        hypot(s.x - from.x, s.y - from.y) < hypot(from.x - rawX, from.y - rawY) * 2

    private fun smooth(s: PenSample): PenSample {
        val dt = since(s).toFloat()
        val quick = share(SPEED_TAU_MS, dt)
        vx += quick * ((s.x - rawX) / dt - vx); vy += quick * ((s.y - rawY) / dt - vy)
        rawX = s.x; rawY = s.y; rawT = s.timeMs; pressure = s.pressure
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
        /** A slip is at least this far off the way, in millimetres, and this much of the way it would have gone ... */
        private const val SLIP_MM = 0.4f
        private const val SLIP_TURN = 0.75f
        /** ... and at least this quick, so that a pen that reports slowly isn't always suspected, in mm a ms. */
        private const val SLIP_QUICK = 0.05f
        /** A slip is on the way when going by it is at most this much longer. */
        private const val DETOUR = 1.1f
        /** A pen that is letting go is suspected sooner, in millimetres off the way. */
        private const val LIFT_MM = 0.2f
        /** Pressing less than this share of what it did a report ago, the pen is letting go. */
        private const val LETTING_GO = 0.65f
        /** No hand writes this fast, in mm a ms. */
        private const val IMPOSSIBLE = 3f
        /** How long a jump no hand can make must last to be believed. */
        private const val PATIENCE_MS = 40L
    }
}
