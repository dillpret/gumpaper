package app.gumpaper.app.settings

import android.app.AlertDialog
import android.content.Context
import android.content.Intent
import android.graphics.drawable.GradientDrawable
import android.view.Gravity
import android.view.View
import android.widget.FrameLayout
import android.widget.TextView
import app.gumpaper.app.debug.DebugMode
import app.gumpaper.app.ui.Ui
import app.gumpaper.core.debug.PenTrace

/** What the owner sees of debug mode (ENG-17): how it stops, and the log it leaves. */
object DebugCard {
    const val WORDS = "Writes a log of how long everything takes, to find out why something is slow or goes wrong. Each start makes a new log, and stopping puts it in your Downloads folder. " +
        "It holds no verses, writing or pictures. If your lines shake or jump, record the pen too: that log also holds every movement of the pen, so what you write while it is on can be read from it."

    /** Ends debug mode, then says where the log is and offers to share it. */
    fun stop(context: Context): AlertDialog? {
        if (!DebugMode.on) return null
        val wait = AlertDialog.Builder(context).setMessage("Finishing the log…").setCancelable(false).show()
        DebugMode.stop(context) { r -> wait.dismiss(); saved(context, r) }
        return wait
    }

    private fun saved(context: Context, r: DebugMode.Saved) {
        val uri = r.uri
        val box = AlertDialog.Builder(context)
        if (uri == null) box.setTitle("The debug log is not saved yet").setMessage(DebugMode.NOT_SAVED)
            .setPositiveButton("Try again") { _, _ -> DebugMode.saveAgain(context) { saved(context, it) } }
        else box.setTitle("Debug log saved").setMessage("It is in your Downloads folder, as ${r.name}.")
            .setPositiveButton("Share") { _, _ ->
                val send = Intent(Intent.ACTION_SEND).setType("text/plain").putExtra(Intent.EXTRA_STREAM, uri).putExtra(Intent.EXTRA_SUBJECT, r.name).addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
                context.startActivity(Intent.createChooser(send, r.name))
            }
        box.setNegativeButton("Close", null).show()
    }

    /** What the badge opens. */
    fun offer(context: Context): AlertDialog = AlertDialog.Builder(context).setTitle("Debug mode is on")
        .setMessage("If something was just slow or went wrong, mark it, so that it is easy to find in the log. Then go on as before.")
        .setPositiveButton("Mark this moment") { _, _ -> DebugMode.mark() }
        .setNeutralButton("Stop and save the log") { _, _ -> stop(context) }
        .setNegativeButton("Close", null).show()

    /**
     * The small badge in the bottom corner while debug mode is on, so it is never left on unnoticed.
     * It never moves or changes, so it costs no frame anything.
     */
    fun badge(context: Context): View = Ui.pill(context, if (PenTrace.on) "Debug, pen recorded" else "Debug") { offer(context) }.apply {
        (background as? GradientDrawable)?.setStroke(Ui.dp(context, 2f).toInt(), Ui.palette.danger)
        textSize = 13f; elevation = Ui.dp(context, 60f)
        contentDescription = "Debug mode is on${if (PenTrace.on) " and the pen is recorded" else ""}. Mark this moment, or stop"
        // Clear of Android's bar, and of the bag's own controls, which are in the other corner.
        val gap = Ui.dp(context, 12f).toInt()
        val at = FrameLayout.LayoutParams(FrameLayout.LayoutParams.WRAP_CONTENT, FrameLayout.LayoutParams.WRAP_CONTENT, Gravity.BOTTOM or Gravity.START).apply { marginStart = gap; bottomMargin = gap }
        layoutParams = at
        setOnApplyWindowInsetsListener { v, insets ->
            @Suppress("DEPRECATION") val foot = gap + insets.systemWindowInsetBottom
            if (at.bottomMargin != foot) { at.bottomMargin = foot; v.layoutParams = at }
            insets
        }
    }
}
