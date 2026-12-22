package app.gumpaper.core.nav

import kotlin.math.max

/**
 * Where the study controls along the top edge go (CTRL-01, NAV-01), so that none ever covers
 * another however narrow the Bible panel gets beside the magic margin.
 *
 * The satchel hangs in the non-writing-hand corner and never moves. The control cluster (New
 * note, Undo, Redo) keeps to the panel's writing-hand edge: level with the satchel when there is
 * room beside it, otherwise in a row of its own just below. The reference pills take the first
 * free row: between the satchel and the cluster, beside the lowered cluster, or below everything.
 *
 * All values are screen pixels, for right-handed use; for left-handed use the caller mirrors x.
 */
object TopChrome {
    /** [clusterLeft] and [navLeft] are left edges, [clusterTop] and [navTop] top edges; [bottom] is the lowest edge of all. */
    data class Places(val clusterLeft: Float, val clusterTop: Float, val navLeft: Float, val navTop: Float, val bottom: Float)

    /**
     * [panelLeft]..[panelRight] is the panel the controls belong to, [restTop] the top of the
     * cluster and pills when they are level with the satchel, [edge] the space kept to the
     * panel's edge, [gap] the space between neighbours in a row and [rowGap] between rows.
     */
    fun place(
        screenWidth: Float, panelLeft: Float, panelRight: Float, satchelRight: Float, satchelBottom: Float,
        clusterWidth: Float, clusterHeight: Float, navWidth: Float, navHeight: Float,
        restTop: Float, edge: Float, gap: Float, rowGap: Float,
    ): Places {
        val wanted = panelRight - edge - clusterWidth
        val beside = wanted >= satchelRight + gap
        // A panel narrower than the cluster: it runs on over the margin rather than off the screen.
        val clusterLeft = if (beside) wanted else max(wanted, edge)
        val clusterTop = if (beside) restTop else max(restTop, satchelBottom + rowGap)
        val clusterBottom = clusterTop + clusterHeight

        // The free stretch beside the cluster, in whichever row it is.
        val from = (if (beside) max(satchelRight, panelLeft) else panelLeft) + gap
        val to = clusterLeft - gap
        val inRow = to - from >= navWidth
        val centre = if (inRow) (from + to) / 2 else (panelLeft + panelRight) / 2
        val navLeft = (centre - navWidth / 2).coerceIn(0f, max(0f, screenWidth - navWidth))
        val navTop = if (inRow) clusterTop else max(satchelBottom, clusterBottom) + rowGap
        return Places(clusterLeft, clusterTop, navLeft, navTop, maxOf(satchelBottom, clusterBottom, navTop + navHeight))
    }
}
