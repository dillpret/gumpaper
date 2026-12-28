package app.gumpaper.app

import android.app.Activity
import android.content.Intent
import android.os.Bundle
import android.text.Html
import android.text.Spanned
import android.util.Log
import android.widget.Toast

/** Text shared from another app, waiting for a notebook to paste it into (PASTE-01). */
class SharedText(val html: String?, val plain: String?, val source: String) {
    /** The owner was already told to make a notebook for it. */
    var told = false

    companion object {
        /** Set and taken on the UI thread. */
        var waiting: SharedText? = null
    }
}

/**
 * "GumPaper" in another app's Share sheet (PASTE-01). It shows nothing itself: it keeps the text
 * and brings the open GumPaper forward, whose study screen opens the paste preview on it.
 */
class ShareInActivity : Activity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        // Any app can send anything here: what can't be unpacked counts as nothing, and never ends GumPaper.
        val (text, html) = try {
            val t = intent.getCharSequenceExtra(Intent.EXTRA_TEXT)
            t to (intent.getStringExtra(Intent.EXTRA_HTML_TEXT) ?: (t as? Spanned)?.let { Html.toHtml(it, Html.TO_HTML_PARAGRAPH_LINES_CONSECUTIVE) })
        } catch (e: RuntimeException) { Log.w("GumPaper", "what was shared can't be read", e); null to null }
        if (text.isNullOrBlank() && html.isNullOrBlank()) Toast.makeText(this, "GumPaper can take shared words, but there are none here.", Toast.LENGTH_LONG).show()
        else {
            SharedText.waiting = SharedText(html, text?.toString(), intent.getStringExtra(Intent.EXTRA_SUBJECT).orEmpty().trim())
            // The same intent as its launcher icon, so an open GumPaper comes forward as it was left.
            packageManager.getLaunchIntentForPackage(packageName)?.let { startActivity(it.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)) }
        }
        finish()
    }
}
