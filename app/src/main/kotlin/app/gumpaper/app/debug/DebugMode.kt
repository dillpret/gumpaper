package app.gumpaper.app.debug

import android.app.Activity
import android.content.ContentValues
import android.content.Context
import android.net.Uri
import android.os.Environment
import android.os.Handler
import android.os.Looper
import android.provider.MediaStore
import android.util.Log
import android.view.MotionEvent
import app.gumpaper.core.debug.PenTrace
import app.gumpaper.core.debug.Watch
import app.gumpaper.core.debug.What
import java.io.File
import java.io.IOException
import java.lang.ref.WeakReference
import java.time.LocalDateTime
import java.time.format.DateTimeFormatter
import java.util.Locale

/**
 * Debug mode (ENG-17): from "Start" to "Stop" on the settings card, one log is written, a new one
 * each time. It outlives GumPaper being closed or crashing, so a start-up or a crash can be caught
 * too. Stopping puts the log in the tablet's Downloads folder, where any app can pick it up.
 * Nothing is sent anywhere. UI thread only, unless said otherwise.
 */
object DebugMode {
    /** While it has this ending a log is still being written. */
    private const val OPEN = ".open"
    private val main = Handler(Looper.getMainLooper())
    @Volatile private var session: DebugSession? = null
    private var front = WeakReference<Activity>(null)
    private var app: () -> String = { "" }
    /** What the bag holds, once there is one. */
    private var bag: (() -> String)? = null

    val on: Boolean get() = session != null
    /** Told when debug mode starts or stops, and with what is to be said when it stopped by itself. */
    var onChange: ((String?) -> Unit)? = null

    private fun dir(context: Context) = File(context.filesDir, "debug-log").apply { mkdirs() }
    private fun files(context: Context, open: Boolean) = dir(context).listFiles { f -> f.name.endsWith(OPEN) == open }?.sortedBy { it.name }.orEmpty()

    fun fileName(at: LocalDateTime = LocalDateTime.now()): String = "gumpaper-log-" + at.format(DateTimeFormatter.ofPattern("yyyy-MM-dd-HHmmss", Locale.ROOT)) + ".txt"

    /** Named by the second; a later one while the log before it still has that name. */
    private fun freeName(dir: File): String = generateSequence(LocalDateTime.now()) { it.plusSeconds(1) }.map { fileName(it) }
        .first { !File(dir, it).exists() && !File(dir, it + OPEN).exists() }

    /** The app's process has started: a log that was still being written goes on. */
    fun carryOn(context: Context) { files(context, open = true).lastOrNull()?.let { PenTrace.on = DebugSession.recordsPen(it); begin(context, it, again = true) } }

    /** Starts a log. With [pen] it also holds everything the pen does, so what is written can be read from it (PRIV-01). */
    fun start(context: Context, pen: Boolean = false) {
        if (on) return
        PenTrace.on = pen
        begin(context, File(dir(context), freeName(dir(context)) + OPEN), again = false)
        front.get()?.let { session?.window(it.window) }
        onChange?.invoke(null)
    }

    private fun begin(context: Context, file: File, again: Boolean) {
        val tablet = context.applicationContext
        session = try { DebugSession(file, Tablet(tablet)) { main.post { full(tablet) } } } catch (e: IOException) {
            Log.w("GumPaper", "no debug log", e); null
        }?.also { it.appState(app); it.start(again); bag?.let(it::tell) }
    }

    private fun full(context: Context) = stop(context) { r ->
        onChange?.invoke("The debug log is full, so debug mode stopped by itself. " + if (r.uri != null) "It is in your Downloads folder, as ${r.name}." else NOT_SAVED)
    }

    /** What became of a log: its name, and where it can be read from, or null when it could not be put in Downloads. */
    class Saved(val name: String, val uri: Uri?)

    /** Ends the log and puts it in Downloads, then tells [done]. */
    fun stop(context: Context, done: (Saved) -> Unit) {
        val s = session ?: return
        session = null
        PenTrace.on = false
        s.letGo()
        onChange?.invoke(null)
        val tablet = context.applicationContext
        Thread({
            s.stop()
            // Not a newer one: debug mode may have been started again by now.
            files(tablet, open = true).filter { it.name <= s.file.name }.forEach { it.renameTo(File(it.path.removeSuffix(OPEN))) }
            val r = handOver(tablet)
            main.post { done(r) }
        }, "gumpaper-log-end").start()
    }

    /** Tries again to put a log in Downloads that could not be put there before. */
    fun saveAgain(context: Context, done: (Saved) -> Unit) {
        val tablet = context.applicationContext
        Thread({ val r = handOver(tablet); main.post { done(r) } }, "gumpaper-log-end").start()
    }

    /** Moves every finished log to Downloads, newest last, and says what became of that one. */
    private fun handOver(context: Context): Saved = files(context, open = false).map { f ->
        val uri = try { toDownloads(context, f) } catch (e: Exception) { Log.w("GumPaper", "the debug log is not in Downloads", e); null }
        if (uri != null) f.delete()
        Saved(f.name, uri)
    }.lastOrNull() ?: Saved("", null)

    private fun toDownloads(context: Context, f: File): Uri {
        val store = context.contentResolver
        val row = ContentValues().apply {
            put(MediaStore.Downloads.DISPLAY_NAME, f.name); put(MediaStore.Downloads.MIME_TYPE, "text/plain")
            put(MediaStore.Downloads.RELATIVE_PATH, Environment.DIRECTORY_DOWNLOADS); put(MediaStore.Downloads.IS_PENDING, 1)
        }
        val uri = store.insert(MediaStore.Downloads.EXTERNAL_CONTENT_URI, row) ?: throw IOException("no place in Downloads")
        try {
            (store.openOutputStream(uri) ?: throw IOException("Downloads can't be written to")).use { to -> f.inputStream().use { it.copyTo(to) } }
            store.update(uri, ContentValues().apply { put(MediaStore.Downloads.IS_PENDING, 0) }, null, null)
        } catch (e: Exception) { store.delete(uri, null, null); throw e }
        return uri
    }

    /** The owner marks this moment in the log. */
    fun mark() { session?.mark("something was wrong here, or just before") }

    /** The app is ending because of [error]. Any thread. */
    fun crashed(error: Throwable) { session?.crashed(error) }

    // ---- What the app tells it ----

    /** How the app is doing, asked now and then on the log's thread; and [once], what is in the bag. */
    fun describe(state: () -> String, once: () -> String) { app = state; bag = once; session?.run { appState(state); tell(once) } }

    /** [a] is on the screen now. */
    fun shown(a: Activity) { front = WeakReference(a); session?.window(a.window); Watch.mark(What.SCREEN, "GumPaper in front") }
    fun hidden(a: Activity) { if (front.get() === a) { front.clear(); session?.window(null) }; Watch.mark(What.SCREEN, "GumPaper put away") }

    val touches = TouchWatch { session?.touched() }

    /** [e] is given to the app by [act], which is timed while debug mode is on. */
    inline fun touch(e: MotionEvent, act: () -> Boolean): Boolean {
        if (Watch.notes == null) return act()
        touches.before(e)
        return try { act() } finally { touches.after(e) }
    }

    /** [e] was not a touch: the pen near the glass. */
    fun hovers(e: MotionEvent) { if (PenTrace.on) touches.trace(e) }

    const val NOT_SAVED = "It could not be put in your Downloads folder. Free some space on the tablet and try again; the log is kept until then."
}
