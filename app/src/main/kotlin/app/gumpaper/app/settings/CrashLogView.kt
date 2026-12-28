package app.gumpaper.app.settings

import android.app.AlertDialog
import android.content.Context
import android.content.Intent
import android.graphics.Typeface
import android.widget.ScrollView
import android.widget.TextView
import app.gumpaper.app.ui.Ui
import java.io.File

/**
 * The crash logbook (ENG-09): lists the local crash logs, shows one, and shares it by hand
 * through Android's share sheet. Nothing is ever sent automatically. Logs are plain text, so
 * they are shared as text (no file provider needed); the file name rides along as the subject.
 */
object CrashLogView {
    /** Crash logs, newest first. */
    fun logs(context: Context): List<File> =
        CrashLog.dir(context).listFiles { f -> f.isFile && f.name.endsWith(".txt") }?.sortedByDescending { it.name } ?: emptyList()

    fun open(context: Context) {
        val logs = logs(context)
        if (logs.isEmpty()) {
            AlertDialog.Builder(context).setMessage("No crashes have been recorded.").setPositiveButton("OK", null).show()
            return
        }
        AlertDialog.Builder(context).setTitle("Crash logs")
            .setItems(logs.map { it.name }.toTypedArray()) { _, i -> show(context, logs[i]) }
            .setNegativeButton("Close", null).show()
    }

    private fun show(context: Context, log: File) {
        val text = runCatching { log.readText() }.getOrElse { "This log could not be read: ${it.message}" }
        val body = TextView(context).apply {
            setText(text); textSize = 12f; setTextIsSelectable(true)
            typeface = Typeface.MONOSPACE
            val pad = Ui.dp(context, 16f).toInt(); setPadding(pad, pad, pad, pad)
        }
        AlertDialog.Builder(context).setTitle(log.name)
            .setView(ScrollView(context).apply { addView(body) })
            .setPositiveButton("Share") { _, _ -> share(context, log.name, text) }
            .setNegativeButton("Close", null).show()
    }

    /** The share intent for one log: plain text, the file name as subject. */
    fun shareIntent(name: String, text: String): Intent = Intent(Intent.ACTION_SEND).apply {
        type = "text/plain"
        putExtra(Intent.EXTRA_SUBJECT, name)
        putExtra(Intent.EXTRA_TEXT, text)
    }

    private fun share(context: Context, name: String, text: String) {
        context.startActivity(Intent.createChooser(shareIntent(name, text), name))
    }
}
