package app.gumpaper.app.settings

import android.app.ActivityManager
import android.app.AlertDialog
import android.content.Context
import app.gumpaper.BuildConfig

/**
 * Temporary (owner, 2026-12-23): empties the app so its first launch can be tried again without
 * reinstalling it. The everyday (release) app never offers it, so it can't reach 1.0; delete this
 * file and its line in [SettingsCard] once first launch needs no more trying.
 */
object WipeData {
    val offered: Boolean get() = BuildConfig.BUILD_TYPE != "release"

    /** Asks once. Android itself then clears everything the app has saved, as on a new install, and closes it. */
    fun confirm(context: Context): AlertDialog = AlertDialog.Builder(context).setTitle("Wipe all data?")
        .setMessage("This deletes everything in this app: every Bible and notebook, your notes and ink, the bag, pictures, settings and crash logs. It can't be undone.\n\n" +
            "GumPaper then closes. Open it again to start from the very beginning, with your Bible text file at hand.")
        .setPositiveButton("Wipe everything") { _, _ ->
            if (!context.getSystemService(ActivityManager::class.java).clearApplicationUserData())
                AlertDialog.Builder(context).setMessage("Android refused to wipe the data. You can still do it in Android's settings for this app, under Storage.").setPositiveButton("OK", null).show()
        }
        .setNegativeButton("Keep", null).show()
}
