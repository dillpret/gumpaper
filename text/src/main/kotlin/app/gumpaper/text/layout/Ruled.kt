package app.gumpaper.text.layout

import app.gumpaper.core.MmRect
import kotlin.math.ceil
import kotlin.math.floor
import kotlin.math.max
import kotlin.math.min

/**
 * Where the ruling of a notebook's page runs (CREATE-13): in the paper left between its blank
 * sides, in one column or two. All in the page's own millimetres, so that every size of picture
 * and every print shows the same lines. An endless side of a page has no blank strip.
 */
class Ruled(private val b: NotebookBinding) {
    val step: Double = b.rulingSpacingMm.coerceAtLeast(2.0)
    /** How far apart rows are: slanted dots lie in triangles. */
    val rowStep: Double = if (b.ruling == "slanted") step * TRIANGLE else step

    private val left = b.blankLeftMm.coerceAtLeast(0.0)
    private val right = if (b.blankEven) left else b.blankRightMm.coerceAtLeast(0.0)
    private val head = if (b.blankEven) left else b.blankTopMm.coerceAtLeast(0.0)
    private val foot = if (b.blankEven) left else b.blankFootMm.coerceAtLeast(0.0)
    private val boxed = b.ruling == "grid" || b.ruling == "dots" || b.ruling == "slanted"

    /** What is ruled: whole squares where a side is blank, so that they close. */
    val area: MmRect = MmRect(left, head, end(b.widthMm, left, right, step, boxed), end(b.heightMm, head, foot, rowStep, true))

    private fun end(size: Double?, from: Double, blank: Double, step: Double, whole: Boolean): Double {
        if (size == null) return Double.MAX_VALUE
        val to = max(size - blank, from)
        return if (blank > 0.0 && whole) from + floor((to - from) / step + 1e-6) * step else to
    }

    /** The middle of the page, where two columns part, or null for one. */
    val middle: Double? = if (b.twoColumns && b.widthMm != null) (area.minX + area.maxX) / 2 else null

    /** The columns the ruling runs in, from the left. */
    val columns: List<MmRect> = middle?.let { m ->
        val half = if (boxed) floor((m - GAP_MM / 2 - area.minX) / step + 1e-6) * step else m - GAP_MM / 2 - area.minX
        if (half < step) listOf(area) else listOf(area.copy(maxX = area.minX + half), area.copy(minX = area.maxX - half))
    } ?: listOf(area)

    /** Where the rules across the head and the foot stand, or null without them; a page without an end has no foot. */
    val headY: Double? = if (b.headRule) max(head, HEAD_MM) else null
    val footY: Double? = b.heightMm?.takeIf { b.footRule }?.let { it - max(foot, HEAD_MM) }

    /** How far down the line between two columns runs: from the head's rule to the foot's, and never through the page number. */
    val parting: ClosedFloatingPointRange<Double>? = middle?.let {
        val end = b.heightMm?.let { h -> min(footY ?: area.maxY, if (b.pageNumbers) h - NUMBER_ROOM_MM else h) } ?: Double.MAX_VALUE
        val start = headY ?: area.minY
        if (end > start) start..end else null
    }

    /** The rows of the ruling between [from] and [to] down the page: with no blank strip above, the first is one step from its edge unless it is boxed. */
    fun rows(from: Double, to: Double): Sequence<Double> = along(area.minY, area.maxY, rowStep, from, to).filter { boxed || head > 0.0 || it > 0.0 }

    /** The upright lines, or dots of a row, of [column]; every other row of slanted dots is [shifted]. */
    fun across(column: MmRect, from: Double, to: Double, shifted: Boolean = false): Sequence<Double> =
        along(column.minX + if (shifted) step / 2 else 0.0, column.maxX, step, from, to)

    /** Whether the row at [y] is a shifted one. */
    fun shifted(y: Double): Boolean = b.ruling == "slanted" && Math.round((y - area.minY) / rowStep) % 2 != 0L

    private fun along(start: Double, end: Double, step: Double, from: Double, to: Double): Sequence<Double> {
        val first = max(0.0, ceil((from - start) / step - 1e-9)).toLong()
        return generateSequence(first) { it + 1 }.map { start + it * step }.takeWhile { it <= to && it <= end + 1e-6 }
    }

    companion object {
        private const val TRIANGLE = 0.8660254037844386
        /** Between two columns. */
        const val GAP_MM = 10.0
        /** The least a rule across the head or foot stands in from the edge. */
        const val HEAD_MM = 15.0
        /** What the page number takes up at the foot, with a little air. */
        private const val NUMBER_ROOM_MM = 10.0
    }
}
