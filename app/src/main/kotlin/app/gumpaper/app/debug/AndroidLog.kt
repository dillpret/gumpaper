package app.gumpaper.app.debug

import android.os.Process
import android.util.Log
import java.io.IOException

/**
 * What Android's own log says about this app meanwhile: the app's notes and every warning. Android
 * lets an app read only its own lines. The reading thread sleeps until there is one.
 */
internal class AndroidLog(private val each: (String) -> Unit) {
    private var process: java.lang.Process? = null

    fun start() {
        Thread({
            Process.setThreadPriority(Process.THREAD_PRIORITY_BACKGROUND)
            try { read() } catch (e: IOException) { if (process != null) Log.w("GumPaper", "Android's log can't be read", e) }
        }, "gumpaper-logcat").apply { isDaemon = true; start() }
    }

    private fun read() {
        val p = ProcessBuilder("logcat", "--pid=${Process.myPid()}", "-v", "threadtime", "-T", "1", "GumPaper:V", "Choreographer:I", "*:W").redirectErrorStream(true).start()
        synchronized(this) { if (stopped) { p.destroy(); return }; process = p }
        var second = 0L; var inIt = 0
        p.inputStream.bufferedReader().forEachLine { l ->
            // A flood of the same warning is cut short.
            val s = System.nanoTime() / 1_000_000_000
            if (s != second) { second = s; inIt = 0 }
            if (inIt++ < MOST_A_SECOND && !l.startsWith("---")) each(l.take(MOST_LETTERS))
        }
    }

    private var stopped = false
    fun stop() = synchronized(this) { stopped = true; process?.destroy(); process = null }

    private companion object { const val MOST_A_SECOND = 40; const val MOST_LETTERS = 400 }
}
