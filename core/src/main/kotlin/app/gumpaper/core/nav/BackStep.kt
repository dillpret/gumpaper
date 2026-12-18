package app.gumpaper.core.nav

/** What one Back step through the history did (NAV-07 to NAV-09). */
sealed interface BackStep {
    /** Arrived at [to]. */
    data class Went(val to: NavLocation) : BackStep
    /** The history is used up: Back stays put (NAV-03). */
    data object Empty : BackStep
    /**
     * [to] exists but could not be opened (I/O error, corruption). It is never skipped silently
     * (NAV-09): the entry stays in the history for a retry and [error] names what failed.
     */
    data class Failed(val to: NavLocation, val error: Throwable) : BackStep
}

/**
 * One Back step: pops entries until one still [exists] (deleted ones are skipped, NAV-08), then
 * [open]s it. A failure to open keeps the entry on top of the history.
 */
fun NavHistory.back(exists: (NavLocation) -> Boolean, open: (NavLocation) -> Unit): BackStep {
    while (true) {
        val to = pop() ?: return BackStep.Empty
        if (!exists(to)) continue
        return try {
            open(to)
            BackStep.Went(to)
        } catch (e: Exception) {
            push(to)
            BackStep.Failed(to, e)
        }
    }
}
