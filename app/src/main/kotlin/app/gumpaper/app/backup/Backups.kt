package app.gumpaper.app.backup

import android.app.Activity
import android.app.AlertDialog
import android.app.job.JobInfo
import android.app.job.JobScheduler
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.graphics.Canvas
import android.graphics.ColorFilter
import android.graphics.Paint
import android.graphics.PixelFormat
import android.graphics.drawable.Drawable
import android.os.Build
import android.os.Handler
import android.os.Looper
import android.os.Process
import android.os.SystemClock
import android.provider.Settings
import android.text.format.DateUtils
import android.util.Log
import android.view.View
import android.widget.Toast
import app.gumpaper.BuildConfig
import app.gumpaper.app.AppGraph
import app.gumpaper.app.Ui
import app.gumpaper.app.data.AndroidDb
import app.gumpaper.core.Id
import app.gumpaper.store.Db
import app.gumpaper.store.SaveStatus
import app.gumpaper.store.backup.BackupException
import app.gumpaper.store.backup.BackupHost
import app.gumpaper.store.backup.BackupResult
import app.gumpaper.store.backup.BackupRun
import app.gumpaper.store.backup.BackupStopped
import app.gumpaper.store.backup.DataSwap
import app.gumpaper.store.backup.Drive
import app.gumpaper.store.backup.Problem
import app.gumpaper.store.backup.RestoreHost
import app.gumpaper.store.backup.RestorePoint
import app.gumpaper.store.backup.RestoreRun
import java.io.File
import java.util.UUID
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.Executors

/**
 * Google Drive backup in the running app (Section 15): when it runs, what it is doing, and how the
 * last one went. All work is on one low-priority thread that waits whenever the screen is being
 * touched or written on (BACKUP-04). Everything here is about this installation only, so none of
 * it is part of a backup.
 */
class Backups(private val app: Context, private val graph: AppGraph) {
    private val prefs = app.getSharedPreferences("backup", Context.MODE_PRIVATE)
    private val main = Handler(Looper.getMainLooper())
    private val worker = Executors.newSingleThreadExecutor { r -> Thread({ Process.setThreadPriority(Process.THREAD_PRIORITY_BACKGROUND); r.run() }, "gumpaper-backup") }
    /** How Drive is reached; tests put a pretend one here. */
    internal var drive: () -> Drive = { Drive(GoogleTokens(app) { email }) }

    // What is remembered

    /** The connected Google account, or null when Drive is not connected. */
    val email: String? get() = prefs.getString("email", null)
    val connected get() = email != null
    var daily: Boolean
        get() = prefs.getBoolean("daily", true)
        set(v) { prefs.edit().putBoolean("daily", v).apply(); plan(); tell() }
    /** When the bag was last known to be wholly in Drive: a backup finished, or found nothing new. */
    val lastGood: Long? get() = prefs.getLong("good", 0).takeIf { it > 0 }
    /** What stopped the last try, or null when it went well. */
    val problem: Problem? get() = prefs.getString("problem", null)?.let { p -> Problem.entries.firstOrNull { it.name == p } }

    // What is going on

    enum class Doing { NOTHING, BACKUP, LISTING, RESTORE }
    @Volatile var doing = Doing.NOTHING; private set
    @Volatile var sent = 0L; private set
    @Volatile var toSend = 0L; private set
    /** How many pieces of work have ended, for a screen that may miss a short one. */
    @Volatile var ended = 0; private set
    @Volatile private var stop = false
    @Volatile private var later = true
    @Volatile private var touchedAt = 0L

    private val listeners = CopyOnWriteArrayList<() -> Unit>()
    fun addListener(l: () -> Unit) { listeners += l }
    fun removeListener(l: () -> Unit) { listeners -= l }
    private fun tell() { main.post { listeners.forEach { it() } } }

    /** The screen was touched, or a pen is near it. */
    fun touched() { touchedAt = SystemClock.uptimeMillis() }

    private var shownAt = 0L
    private fun progress(done: Long, all: Long) {
        sent = done; toSend = all
        val now = SystemClock.uptimeMillis(); if (now - shownAt > 250 || done >= all) { shownAt = now; tell() }
    }

    /** Runs [work] on the backup thread as [what]; refused while something else runs. */
    private fun begin(what: Doing, work: () -> Unit): Boolean {
        synchronized(this) { if (doing != Doing.NOTHING) return false; doing = what; stop = false; later = true; sent = 0; toSend = 0 }
        tell()
        worker.execute { try { work() } finally { ended++; doing = Doing.NOTHING; tell() } }
        return true
    }

    /**
     * Stops what is running at its next small step. What is sent already is kept for the next time,
     * which comes by itself soon, unless the owner did the stopping: [carryOn] is false then.
     */
    fun stop(carryOn: Boolean = true) { later = carryOn; stop = true }

    // Connecting

    fun connect(who: String) {
        if (who != email) prefs.edit().putString("email", who).remove("good").apply()
        prefs.edit().remove("problem").apply()
        plan(); tell()
    }

    /** Forgets the account. What is in Drive stays there, and so does Google's own record of the permission. */
    fun disconnect() {
        stop(carryOn = false)
        prefs.edit().remove("email").remove("good").remove("problem").apply()
        plan(); tell()
    }

    // Backing up

    private val host = object : BackupHost, RestoreHost {
        override val app = BuildConfig.APPLICATION_ID
        override val appVersion = BuildConfig.VERSION_NAME
        override val device get() = Settings.Global.getString(this@Backups.app.contentResolver, Settings.Global.DEVICE_NAME)?.takeIf { it.isNotBlank() } ?: "${Build.MANUFACTURER} ${Build.MODEL}"
        override val set get() = prefs.getString("set", null) ?: UUID.randomUUID().toString().also { prefs.edit().putString("set", it).commit() }

        override fun copyDatabase(to: File) {
            graph.onSaveThread { graph.saves.flush() }
            (graph.saves.status as? SaveStatus.Failing)?.let { throw BackupException(Problem.UNSAVED, "saving fails: ${it.reason}") }
            if (this@Backups.app.filesDir.usableSpace < graph.dbFile.length() * 2 + SPARE) throw BackupException(Problem.TABLET_FULL, "no room for the copy")
            // A connection of its own reads one moment of the database while saving goes on beside it.
            if (Build.VERSION.SDK_INT >= 30) AndroidDb(graph.dbFile).use { it.exec("VACUUM INTO ?", to.path) }
            // Android 10's SQLite can't: there both files are copied while nothing is being saved.
            else graph.onSaveThread { s -> s.db.transaction { graph.dbFile.copyTo(to); File(graph.dbFile.path + "-wal").takeIf { it.exists() }?.copyTo(File(to.path + "-wal")) } }
        }
        override fun open(db: File): Db = AndroidDb(db)
        override fun settings() = AppChoices.read(this@Backups.app)
        override fun picture(bag: Id, hash: String) = graph.pictures.file(bag, hash)
        override fun room() = this@Backups.app.filesDir.usableSpace
        override fun pause() {
            while (true) {
                if (stop) throw BackupStopped()
                val rest = touchedAt + QUIET_MS - SystemClock.uptimeMillis()
                if (doing == Doing.RESTORE || touchedAt == 0L || rest <= 0) return
                Thread.sleep(minOf(rest, 250))
            }
        }
    }

    /** Whether there is anything worth keeping: a book that is bound. */
    private fun worthKeeping() = graph.reader.bags().any { b -> graph.reader.books(b.id).isNotEmpty() }

    /**
     * Starts a backup unless one is running. [byHand] makes a new copy of the bag as it is now;
     * a daily one first finishes a copy that was only partly sent. [told] hears on the backup
     * thread whether trying again soon by itself makes sense.
     */
    fun backUp(byHand: Boolean, told: (again: Boolean) -> Unit = {}): Boolean = begin(Doing.BACKUP) {
        var again = false
        try {
            if (worthKeeping()) {
                val r = BackupRun(drive(), host, File(app.filesDir, "backup")).run(if (byHand) MINUTES_15 else DAY, ::progress)
                val missing = (r as? BackupResult.Done)?.missing ?: 0
                if (missing > 0) Log.w("GumPaper", "$missing pictures were not on the tablet any more")
                prefs.edit().putLong("good", (r as? BackupResult.Done)?.manifest?.createdAt ?: System.currentTimeMillis()).remove("problem").apply()
            }
        } catch (e: BackupStopped) { again = later } catch (e: Exception) { again = failed(e) in SELF_CURING }
        if (again) carryOnLater()
        told(again)
    }

    private fun failed(e: Exception): Problem {
        Log.w("GumPaper", "the backup did not finish", e)
        val p = (e as? BackupException)?.problem ?: Problem.OTHER
        // Disconnected meanwhile: then there is nothing to put right.
        if (connected) prefs.edit().putString("problem", p.name).apply()
        return p
    }

    // Restoring

    /** Every restore point in Drive, newest first, or what went wrong; answered on the UI thread. */
    fun list(answer: (List<RestorePoint>?, Problem?) -> Unit): Boolean = begin(Doing.LISTING) {
        val r = runCatching { RestoreRun(drive(), host, graph.swap).points() }
        main.post { answer(r.getOrNull(), r.exceptionOrNull()?.let { Log.w("GumPaper", "backups not listed", it); (it as? BackupException)?.problem ?: Problem.OTHER }) }
    }

    /** Fetches and checks [p]; [ready] on the UI thread means only the restart is left. Nothing has changed until then. */
    fun restore(p: RestorePoint, failed: (Problem?) -> Unit, ready: () -> Unit): Boolean = begin(Doing.RESTORE) {
        try {
            RestoreRun(drive(), host, graph.swap).fetch(p, ::progress)
            trade { settings, pictures, now -> graph.swap.ready(settings, pictures, now, offer = worthKeeping()) }
            main.post(ready)
        } catch (e: BackupStopped) { main.post { failed(null) } } catch (e: Exception) {
            Log.w("GumPaper", "the backup was not restored", e)
            main.post { failed((e as? BackupException)?.problem ?: Problem.OTHER) }
        }
    }

    /** When what was here before the last restore was set aside, while it can still be brought back. */
    val safetyMadeAt: Long? get() = graph.swap.safetyMadeAt

    fun goBack(ready: () -> Unit): Boolean = begin(Doing.RESTORE) {
        trade { settings, pictures, now -> graph.swap.readyToGoBack(settings, pictures, now) }
        main.post(ready)
    }

    /** Saves everything first, so the safety copy is the bag as it is now. */
    private fun trade(ask: (String, List<String>, Long) -> Unit) = graph.onSaveThread { s ->
        graph.saves.flush()
        (graph.saves.status as? SaveStatus.Failing)?.let { throw BackupException(Problem.UNSAVED, "saving fails: ${it.reason}") }
        ask(AppChoices.read(app), s.bags().flatMap { s.pictures(it.id) }.map { it.hash }, System.currentTimeMillis())
    }

    /** Starts GumPaper afresh, which is when a restore takes its place. Nothing of the old bag may stay in memory. */
    internal var restart: (Activity) -> Unit = { a ->
        a.startActivity(Intent.makeRestartActivityTask(a.packageManager.getLaunchIntentForPackage(a.packageName)!!.component))
        Runtime.getRuntime().exit(0)
    }

    private var said = false
    /** Once after such a start: how it went. */
    fun sayRestored(a: Activity) {
        if (said) return
        said = true
        when (val r = graph.restored) {
            DataSwap.Outcome.None -> {}
            DataSwap.Outcome.Restored -> Toast.makeText(a, "Your bag is back.", Toast.LENGTH_LONG).show()
            is DataSwap.Outcome.PutBack -> { Log.w("GumPaper", "restore put back: ${r.why}"); AlertDialog.Builder(a).setTitle("The backup was not restored").setMessage("It could not be opened, so everything is just as it was before.").setPositiveButton("OK", null).show() }
        }
    }

    // When it runs by itself (BACKUP-03)

    /** Plans the daily backup, or takes it off the plan. Android picks the moment, on Wi-Fi and with some battery left. */
    fun plan() {
        val jobs = app.getSystemService(JobScheduler::class.java) ?: return
        if (!connected || !daily) { jobs.cancel(DAILY); jobs.cancel(CARRY_ON); return }
        if (jobs.getPendingJob(DAILY) == null) jobs.schedule(job(DAILY).setPeriodic(DAY).setPersisted(true).build())
    }

    /** What was cut short goes on when there is Wi-Fi again, even if GumPaper is closed by then. */
    private fun carryOnLater() {
        if (!connected) return
        app.getSystemService(JobScheduler::class.java)?.let { if (it.getPendingJob(CARRY_ON) == null) it.schedule(job(CARRY_ON).setMinimumLatency(MINUTES_15).setPersisted(true).build()) }
    }

    private fun job(id: Int) = JobInfo.Builder(id, ComponentName(app, BackupJob::class.java))
        .setRequiredNetworkType(JobInfo.NETWORK_TYPE_UNMETERED).setRequiresBatteryNotLow(true)

    /** Whether the daily job has something to do: not when a backup was made by hand a few hours ago. */
    internal fun due(id: Int) = connected && (id == CARRY_ON || daily && (problem != null || lastGood.let { it == null || System.currentTimeMillis() - it > DAY / 2 }))

    // In words (BACKUP-05)

    /** Only what the owner can put right, or days without a backup; a dropped connection is not worth a word. */
    val needsOwner: Boolean get() = connected && (problem.let { it != null && it !in SELF_CURING } || daily && lastGood.let { it != null && System.currentTimeMillis() - it > 4 * DAY })

    fun sentence(): String = when {
        !connected -> "Your bag is only on this tablet. GumPaper can keep a copy of it in your own Google Drive."
        needsOwner && problem != null -> words(problem!!)
        else -> last() + if (!daily) " Daily backup is off." else if (needsOwner) " GumPaper needs Wi-Fi now and then to make a new one." else ""
    }

    fun last(): String = lastGood?.let { "Last backup: ${time(it)}." } ?: "There is no backup yet."

    /** A mark on [v], the way to the settings, while backups need the owner. Nothing pops up over study. */
    fun markIfNeeded(v: View) {
        if (!needsOwner) return
        v.foreground = Dot(Ui.dp(v.context, 5f), Ui.palette.danger)
        v.contentDescription = "Settings. Backup needs you"
    }

    private class Dot(private val r: Float, argb: Int) : Drawable() {
        private val p = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = argb }
        override fun draw(c: Canvas) = c.drawCircle(bounds.right - r * 1.8f, bounds.top + r * 1.8f, r, p)
        override fun setAlpha(a: Int) { p.alpha = a }
        override fun setColorFilter(f: ColorFilter?) { p.colorFilter = f }
        @Deprecated("Deprecated in Java") override fun getOpacity() = PixelFormat.TRANSLUCENT
    }

    /** "today at 19:20", "Mon, Dec 21 at 19:20": in the tablet's own way of writing dates. */
    fun time(at: Long): String {
        val day = when {
            DateUtils.isToday(at) -> "today"
            DateUtils.isToday(at + DateUtils.DAY_IN_MILLIS) -> "yesterday"
            else -> DateUtils.formatDateTime(app, at, DateUtils.FORMAT_SHOW_DATE or DateUtils.FORMAT_SHOW_WEEKDAY or DateUtils.FORMAT_ABBREV_ALL)
        }
        return day + " at " + DateUtils.formatDateTime(app, at, DateUtils.FORMAT_SHOW_TIME)
    }

    companion object {
        const val DAILY = 1
        const val CARRY_ON = 2
        private const val MINUTES_15 = 15 * 60_000L
        private const val DAY = 24 * 3_600_000L
        /** How long the screen has to be left alone before work goes on. */
        private const val QUIET_MS = 3_000L
        private const val SPARE = 50L shl 20
        /** How long what a restore replaced can be brought back. */
        const val SAFETY_MS = 14 * DAY
        private val SELF_CURING = setOf(Problem.OFFLINE, Problem.BUSY)

        /** What went wrong and what to do about it, in plain words. */
        fun words(p: Problem): String = when (p) {
            Problem.OFFLINE -> "There is no connection to Google Drive. GumPaper tries again by itself."
            Problem.BUSY -> "Google Drive did not answer properly. GumPaper tries again by itself."
            Problem.SIGN_IN -> "Google wants you to sign in again before GumPaper can use your Drive."
            Problem.DRIVE_FULL -> "Your Google Drive is full. Free some space in it, then back up again."
            Problem.SETUP -> "Google does not know this copy of GumPaper yet, so it can't use Drive. Its setup in Google's console needs a look."
            Problem.TABLET_FULL -> "This tablet is too full for the working copy. Free some space on it, then try again."
            Problem.UNSAVED -> "Your latest work could not be saved on the tablet, so no backup was made of it. The older backups are safe."
            Problem.DAMAGED -> "That backup is incomplete or damaged, so it was not used. Nothing here has changed. Try another one."
            Problem.NEWER -> "That backup was made by a newer GumPaper. Install the newer one first. Nothing here has changed."
            Problem.OTHER -> "Something went wrong with the backup. Try again; if it keeps happening, tell whoever looks after GumPaper."
        }
    }
}
