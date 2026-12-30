package app.gumpaper.core.nav

import kotlin.math.max

/**
 * Where the study controls along the top edge go (CTRL-01, NAV-01), so that none ever covers
 * another. They belong to the Bible and its magic margin alike, so they float over both and the
 * divider between the two never moves them (owner, 2026-12-30).
 *
 * The satchel hangs in the non-writing-hand corner. The control cluster (New note, Undo, Redo)
 * keeps to the screen's writing-hand edge: level with the satchel when there is room beside it,
 * otherwise in a row of its own just below. The reference pills take the first free row: between
 * the satchel and the cluster, beside the lowered cluster, or below everything.
 *
 * All values are screen pixels, for right-handed use; for left-handed use the caller mirrors x.
 */
object TopChrome {
    /** [clusterLeft] and [navLeft] are left edges, [clusterTop] and [navTop] top edges; [bottom] is the lowest edge of all. */
    data class Places(val clusterLeft: Float, val clusterTop: Float, val navLeft: Float, val navTop: Float, val bottom: Float)

    /**
     * [restTop] is the top of the cluster and pills when they are level with the satchel, [edge]
     * the space kept to the screen's edge, [gap] the space between neighbours in a row and
     * [rowGap] between rows.
     */
    fun place(
        screenWidth: Float, satchelRight: Float, satchelBottom: Float,
        clusterWidth: Float, clusterHeight: Float, navWidth: Float, navHeight: Float,
        restTop: Float, edge: Float, gap: Float, rowGap: Float,
    ): Places {
        val wanted = screenWidth - edge - clusterWidth
        val beside = wanted >= satchelRight + gap
        val clusterLeft = if (beside) wanted else max(wanted, edge)
        val clusterTop = if (beside) restTop else max(restTop, satchelBottom + rowGap)
        val clusterBottom = clusterTop + clusterHeight

        // The free stretch beside the cluster, in whichever row it is.
        val from = (if (beside) satchelRight else 0f) + gap
        val to = clusterLeft - gap
        val inRow = to - from >= navWidth
        val centre = if (inRow) (from + to) / 2 else screenWidth / 2
        val navLeft = (centre - navWidth / 2).coerceIn(0f, max(0f, screenWidth - navWidth))
        val navTop = if (inRow) clusterTop else max(satchelBottom, clusterBottom) + rowGap
        return Places(clusterLeft, clusterTop, navLeft, navTop, maxOf(satchelBottom, clusterBottom, navTop + navHeight))
    }
}
