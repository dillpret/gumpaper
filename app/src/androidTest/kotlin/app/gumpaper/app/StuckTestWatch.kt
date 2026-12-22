package app.gumpaper.app

import android.util.Log
import org.junit.runner.Description
import org.junit.runner.notification.RunListener
import java.util.concurrent.Executors
import java.util.concurrent.ScheduledFuture
import java.util.concurrent.TimeUnit

/**
 * Ends a run whose test hangs, with what every thread was doing in the log. Without it a hang only
 * shows as the whole job running into its time limit, with nothing to say why (2026-12-22).
 * Named as the runner's `listener` in app/build.gradle.kts, so it watches every test.
 */
class StuckTestWatch : RunListener() {
    private val clock = Executors.newSingleThreadScheduledExecutor { r -> Thread(r, "stuck-test-watch").apply { isDaemon = true } }
    private var alarm: ScheduledFuture<*>? = null

    override fun testStarted(description: Description) {
        alarm?.cancel(false)
        alarm = clock.schedule({ dump(description.displayName) }, LIMIT_MIN, TimeUnit.MINUTES)
    }

    override fun testFinished(description: Description) { alarm?.cancel(false) }

    private fun dump(test: String) {
        Log.e(TAG, "STUCK: $test has run for $LIMIT_MIN minutes")
        for ((t, stack) in Thread.getAllStackTraces()) if (stack.isNotEmpty())
            Log.e(TAG, "STUCK ${t.name} (${t.state})\n" + stack.take(40).joinToString("\n") { "  at $it" })
        // A few looks at the main thread and the drawing threads tell a loop, a block and a slow frame apart.
        repeat(6) {
            Log.e(TAG, "SAMPLE " + android.os.Looper.getMainLooper().thread.stackTrace.take(14).joinToString(" < ") { it.className.substringAfterLast('.') + "." + it.methodName })
            // user and system ticks, state and wait of the drawing threads: spinning, or blocked?
            for (d in java.io.File("/proc/self/task").listFiles().orEmpty()) runCatching {
                val name = java.io.File(d, "comm").readText().trim()
                if (name.startsWith("RenderThread") || name.startsWith("hwui") || name.startsWith("mali") || d.name == android.os.Process.myPid().toString()) {
                    val st = java.io.File(d, "stat").readText().substringAfterLast(") ").split(" ")
                    Log.e(TAG, "SAMPLE $name ${d.name} state=${st[0]} user=${st[11]} sys=${st[12]} wait=${runCatching { java.io.File(d, "wchan").readText() }.getOrDefault("?")}")
                }
            }
            Thread.sleep(400)
        }
        Thread.sleep(2_000) // the log is streamed off the device
        android.os.Process.killProcess(android.os.Process.myPid())
    }

    private companion object {
        const val TAG = "GumPaperTest"
        /** The longest test takes under 5 minutes on a slow runner. */
        const val LIMIT_MIN = 9L
    }
}
