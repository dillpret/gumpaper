package app.gumpaper.app.debug

import android.content.Context
import android.os.Build
import android.os.Debug
import android.os.PowerManager
import android.os.Process
import android.os.SystemClock
import app.gumpaper.BuildConfig
import java.io.File
import java.time.ZonedDateTime
import java.time.format.DateTimeFormatter
import java.util.Locale

/** What the log says about the tablet and the app as a whole. Only asked on the log's own thread. */
class Tablet(private val context: Context) {
    @Volatile var app: () -> String = { "" }

    /** The top of a log; [pen]: it holds what the pen does too. */
    fun header(pen: Boolean): List<String> {
        val m = context.resources.displayMetrics
        return listOf(
            "GumPaper ${BuildConfig.VERSION_NAME} (${BuildConfig.COMMIT}) ${BuildConfig.APPLICATION_ID} ${BuildConfig.BUILD_TYPE}",
            "Debug mode started ${ZonedDateTime.now().format(DateTimeFormatter.ofPattern("yyyy-MM-dd HH:mm:ss xxx", Locale.ROOT))}",
            "Device ${Build.MANUFACTURER} ${Build.MODEL}, Android ${Build.VERSION.RELEASE} (API ${Build.VERSION.SDK_INT}), ${Runtime.getRuntime().availableProcessors()} cores, " +
                "screen ${m.widthPixels}x${m.heightPixels} at ${m.densityDpi} dpi, app heap up to ${Runtime.getRuntime().maxMemory() shr 20} MB",
            "Times are the tablet's own. SLOW: one thing took long. FRAME: a picture came late, in ms by part. STUCK: what the UI thread was doing, innermost first. " +
                "SUMS: everything since the last sums. It holds no verses${if (pen) "" else ", writing"} or pictures.",
            if (pen) "${DebugSession.PEN_TOO}: PEN, time in ms, what it did, x and y in pixels, pressure, before any smoothing. ${m.xdpi} by ${m.ydpi} pixels to the inch. What was written can be read from it." else "", "",
        )
    }

    private var cpuAt = Process.getElapsedCpuTime()
    private var logAt = Debug.threadCpuTimeNanos()
    private var wallAt = SystemClock.elapsedRealtime()
    private val gc = HashMap<String, Long>()

    fun state(): String {
        val cpu = Process.getElapsedCpuTime(); val wall = SystemClock.elapsedRealtime(); val log = Debug.threadCpuTimeNanos()
        val span = (wall - wallAt).coerceAtLeast(1)
        val rt = Runtime.getRuntime()
        val power = context.getSystemService(PowerManager::class.java)
        val s = "over ${span / 1000} s: processor ${(cpu - cpuAt) * 100 / span}% of one core, this log ${"%.2f".format(Locale.ROOT, (log - logAt) / 1e4 / span)}%, " +
            "memory ${resident()} MB (heap ${(rt.totalMemory() - rt.freeMemory()) shr 20}, native ${Debug.getNativeHeapAllocatedSize() shr 20}), " +
            "clean-ups ${since("art.gc.gc-count")} in ${since("art.gc.gc-time")} ms, holding up ${since("art.gc.blocking-gc-count")} in ${since("art.gc.blocking-gc-time")} ms, " +
            "heat ${power.currentThermalStatus}${if (power.isPowerSaveMode) ", battery saver on" else ""}, ${app()}"
        cpuAt = cpu; wallAt = wall; logAt = log
        return s
    }

    private fun since(stat: String): Long {
        val v = Debug.getRuntimeStat(stat)?.toLongOrNull() ?: 0L
        return v - (gc.put(stat, v) ?: 0L)
    }

    /** Asking Android for the exact memory would hold the app up; this file doesn't. */
    private fun resident(): Long = File("/proc/self/statm").readText().split(' ')[1].toLong() * PAGE / (1 shl 20)

    private companion object { val PAGE = android.system.Os.sysconf(android.system.OsConstants._SC_PAGESIZE) }
}
