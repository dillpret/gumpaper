package app.gumpaper.app.create

import app.gumpaper.app.graph.TrialDesk

/**
 * A binding workshop's sample, open full screen in the real reader (CREATE-04). The reader is a
 * later part of the app than the workshops, so they ask for it through this.
 */
interface TryOut {
    /** Android's Back: undoes the last step in the reader, or closes the try-out when there is none. */
    fun back()
    fun close()
}

/** Opens a sample; [closed] is told the share of the screen its magic margin was left at. */
fun interface TryOuts {
    fun open(what: TrialDesk.Trying, closed: (marginShare: Double?) -> Unit): TryOut
}
