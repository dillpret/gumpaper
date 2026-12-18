package app.gumpaper.core.notes

import kotlin.math.abs

/**
 * Note labels that would overlap fan apart (LABEL-03): each later label beside the same line steps
 * outward, overlapping a little like a fanned stack of bookmark flags. Tapping a crowded stack
 * spreads it so every flag shows whole and can be tapped on its own.
 */
object LabelFan {
    /** Step between fanned flags, as a share of a flag's width. */
    const val FANNED = 0.45
    /** Step once spread by a tap: whole flags with a small gap. */
    const val SPREAD = 1.15

    /**
     * Outward offsets in mm, one per label, for labels at [ys] (in order) that are [heightMm] tall
     * and [widthMm] wide. The stack whose line is [spreadY], if any, is spread.
     */
    fun offsets(ys: List<Double>, heightMm: Double, widthMm: Double, spreadY: Double? = null): List<Double> =
        ys.mapIndexed { i, y ->
            val before = (0 until i).count { abs(ys[it] - y) < heightMm }
            val step = if (spreadY != null && abs(spreadY - y) < heightMm) SPREAD else FANNED
            before * widthMm * step
        }

    /** How many labels share [y]'s stack. */
    fun stackSize(ys: List<Double>, y: Double, heightMm: Double) = ys.count { abs(it - y) < heightMm }
}
