package app.gumpaper.app.study

import android.view.View

/** The one book and verse picker that can be open over the page (NAV-01, CLIP-02), whoever opened it. */
internal class PickerCard(table: StudyTable) : StudyPart(table) {
    var view: View? = null
        private set
    /** It was put away, or would have been had it been open. */
    var onClose: () -> Unit = {}

    fun show(v: View, dp: Float) { view = v; table.layOver(v, dp) }

    fun close(): Boolean {
        onClose()
        val p = view ?: return false
        screen.removeView(p); view = null
        return true
    }
}
