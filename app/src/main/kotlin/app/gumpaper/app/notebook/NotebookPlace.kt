package app.gumpaper.app.notebook

import app.gumpaper.core.Id
import app.gumpaper.core.finiteDouble
import app.gumpaper.core.finiteFloat

/**
 * A place in a notebook (NAV-02): its [page], and on it the point ([x], [y]) in millimetres at the
 * top left of the screen, at [zoom] pixels a millimetre. Places kept before pages could be turned
 * one at a time name no page: they count from the top of the first one, however far down they are.
 */
class NotebookPlace(val page: Id?, val x: Double, val y: Double, val zoom: Float) {
    fun encode() = "$x,$y,$zoom" + (page?.let { ",$it" } ?: "")

    companion object {
        fun decode(s: String): NotebookPlace? {
            val p = s.split(',')
            return NotebookPlace(pageOf(p.getOrNull(3)), p[0].finiteDouble() ?: return null, p.getOrNull(1)?.finiteDouble() ?: return null, p.getOrNull(2)?.finiteFloat() ?: return null)
        }

        /** The page [s] names, or null when it names none. */
        // expected: words that are no page's id are treated as no page, and the notebook opens on its first.
        fun pageOf(s: String?): Id? = s?.takeIf { it.isNotEmpty() }?.let { runCatching { Id.parse(it) }.getOrNull() }
    }
}
