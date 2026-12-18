package app.gumpaper.core.input

/**
 * Which finger contacts count (CTRL-04, AC-37). A finger tap, pan or long-press counts only when
 * no stylus is hovering or was recently active and the contact is finger-sized; anything else is
 * a resting palm and is ignored for the whole gesture. Thresholds are starting values for the
 * on-device tuning (GATE-04).
 */
object PalmRule {
    /** A finger down this soon after the pen was last seen (touching or hovering) is a palm. */
    const val RECENT_PEN_MS = 300L
    /** A contact wider than this is a palm or the side of a hand, not a fingertip. */
    const val MAX_FINGER_MM = 16.0

    fun isPalm(nowMs: Long, lastPenMs: Long, penHovering: Boolean, contactMm: Double): Boolean =
        penHovering || nowMs - lastPenMs < RECENT_PEN_MS || contactMm > MAX_FINGER_MM
}
