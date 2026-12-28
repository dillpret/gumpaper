package app.gumpaper.app.study

/** Text shared from another app, waiting for a notebook to paste it into (PASTE-01). */
class SharedText(val html: String?, val plain: String?, val source: String) {
    /** The owner was already told to make a notebook for it. */
    var told = false

    companion object {
        /** Set and taken on the UI thread. */
        var waiting: SharedText? = null
    }
}
