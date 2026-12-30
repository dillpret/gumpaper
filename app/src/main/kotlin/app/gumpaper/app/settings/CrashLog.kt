package app.gumpaper.app.settings

import android.content.Context
import android.os.Build
import app.gumpaper.BuildConfig
import app.gumpaper.app.debug.DebugMode
import java.io.File
import java.io.PrintWriter
import java.io.StringWriter
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

/**
 * Local crash log (ENG-09). Crashes are written to app-private storage and never sent anywhere;
 * the owner opens and shares them by hand. File names have no spaces and carry a sortable local
 * timestamp (EXPORT-02), e.g. `gumpaper-crash-2026-12-11-1931.txt`.
 */
object CrashLog {
    fun dir(context: Context) = File(context.filesDir, "logs").apply { mkdirs() }

    fun install(context: Context) {
        val app = context.applicationContext
        val previous = Thread.getDefaultUncaughtExceptionHandler()
        Thread.setDefaultUncaughtExceptionHandler { thread, error ->
            runCatching { write(app, thread, error) }
            // expected: the crash itself is what matters now, and it is written down already.
            runCatching { DebugMode.crashed(error) }
            previous?.uncaughtException(thread, error)
        }
    }

    fun fileName(now: Date = Date()): String =
        "gumpaper-crash-" + SimpleDateFormat("yyyy-MM-dd-HHmmss", Locale.ROOT).format(now) + ".txt"

    /** Something that stopped GumPaper opening, though it did not end the app. */
    // expected: a full tablet, often the very error noted here; logcat has it already.
    fun note(context: Context, error: Throwable) { runCatching { write(context, Thread.currentThread(), error) } }

    private fun write(context: Context, thread: Thread, error: Throwable) {
        val trace = StringWriter().also { error.printStackTrace(PrintWriter(it)) }
        File(dir(context), fileName()).writeText(
            buildString {
                appendLine("GumPaper ${BuildConfig.VERSION_NAME} (${BuildConfig.COMMIT}) ${BuildConfig.APPLICATION_ID}")
                appendLine("Device ${Build.MANUFACTURER} ${Build.MODEL}, Android ${Build.VERSION.RELEASE} (API ${Build.VERSION.SDK_INT})")
                appendLine("Thread ${thread.name}")
                append(trace)
            },
        )
    }
}
