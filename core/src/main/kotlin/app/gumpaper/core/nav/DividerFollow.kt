package app.gumpaper.core.nav

import kotlin.math.abs
import kotlin.math.min
import kotlin.math.sign

/**
 * Whether the Bible page moves with the divider (MARGIN-03, AC-05; owner 2026-12-19): as the
 * Bible panel narrows, blank paper is trimmed before any text is covered, and as it widens the
 * text comes back before blank paper does.
 *
 * The page never rescales and never jumps. Each step it may slide only the way the divider moved,
 * and never further than the divider moved, towards where it rests best:
 * - the text column fits: centred in the clear part of the panel, so the paper either side
 *   shrinks evenly and the text stays whole;
 * - the text column does not fit: its line starts just clear of the left edge, and the rest of
 *   each line runs under the right edge (reading starts at the line start).
 *
 * Moving the divider back and forth retraces the same positions. A page the reader panned away
 * from its rest slides towards it only while the divider moves that way, so it never snaps back.
 *
 * All values are screen pixels measured with the page held still where it was before the step.
 */
object DividerFollow {
    /**
     * How far the page slides (positive is rightwards) after the panel's moving edge slid by
     * [edgeMove] (positive is rightwards). [textLeft]..[textRight] is the text column on screen
     * (or the whole page, when the whole page fits); [clearLeft]..[clearRight] is the part of the
     * panel not under the divider, satchel or cluster; [gap] is the paper kept beside the text.
     */
    fun shift(edgeMove: Double, textLeft: Double, textRight: Double, clearLeft: Double, clearRight: Double, gap: Double): Double {
        if (edgeMove == 0.0) return 0.0
        val left = textLeft - (clearLeft + gap)
        val right = (clearRight - gap) - textRight
        val target = if (left + right >= 0) (right - left) / 2 else -left
        if (target * edgeMove <= 0) return 0.0
        return sign(edgeMove) * min(abs(target), abs(edgeMove))
    }
}
