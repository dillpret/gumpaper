package app.gumpaper.core.notes

import app.gumpaper.core.Id
import kotlin.math.max

/**
 * Where each margin section sits (MARGIN-06, MARGIN-09, MARGIN-11), derived from content and
 * never stored (MARGIN-10). Units are margin millimetres; y grows downward from the margin top.
 */
object MarginLayout {
    /** GATE-07 starting values. */
    const val BUFFER_MM = 30.0
    const val TOP_GAP_MM = 8.0
    /** Space between a section's ruled line and its clipping. */
    const val HEADER_MM = 2.0

    class Input(
        val note: Id,
        /** Where its text starts (MARGIN-11); null sorts last. */
        val startKey: String?,
        val createdAt: Long,
        val clippingHeight: Double,
        /** Lowest written content below the ruled line, section-local; 0 when empty. */
        val contentBottom: Double,
    )

    class Placed(val note: Id, val top: Double, val height: Double) {
        val bottom get() = top + height
    }

    /** Sections in reading order (ties: older first), stacked top to bottom. */
    fun place(inputs: List<Input>, buffer: Double = BUFFER_MM): List<Placed> {
        var y = TOP_GAP_MM
        return inputs.sortedWith(compareBy<Input>({ it.startKey == null }, { it.startKey }, { it.createdAt }, { it.note.toString() })).map { s ->
            val h = HEADER_MM + max(s.clippingHeight, s.contentBottom) + buffer
            Placed(s.note, y, h).also { y += h }
        }
    }

    /**
     * MARGIN-16: the scroll offset that keeps what the user is looking at still when sections
     * above it change height. [anchor] is the note whose section was at the top of the view.
     */
    fun compensate(old: List<Placed>, new: List<Placed>, scrollY: Double, anchor: Id?): Double {
        val a = anchor ?: return scrollY
        val before = old.firstOrNull { it.note == a } ?: return scrollY
        val after = new.firstOrNull { it.note == a } ?: return scrollY
        return scrollY + (after.top - before.top)
    }
}
