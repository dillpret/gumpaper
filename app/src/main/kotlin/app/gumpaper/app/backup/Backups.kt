package app.gumpaper.app.backup

import android.app.Activity
import android.app.AlertDialog
import android.app.job.JobInfo
import android.app.job.JobScheduler
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.database.sqlite.SQLiteDatabaseCorruptException
import android.graphics.Canvas
import android.graphics.ColorFilter
import android.graphics.Paint
import android.graphics.PixelFormat
import android.graphics.drawable.Drawable
import android.net.Uri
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
import app.gumpaper.app.data.AndroidDb
import app.gumpaper.app.pictures.PictureStore
import app.gumpaper.app.ui.Ui
import app.gumpaper.core.Id
import app.gumpaper.store.DamagedBag
import app.gumpaper.store.Db
import app.gumpaper.store.SaveQueue
import app.gumpaper.store.SaveStatus
import app.gumpaper.store.Store
import app.gumpaper.store.backup.BackupException
import app.gumpaper.store.backup.BackupFile
import app.gumpaper.store.backup.BackupHost
import app.gumpaper.store.backup.BackupStopped
import app.gumpaper.store.backup.DataSwap
import app.gumpaper.store.backup.Manifest
import app.gumpaper.store.backup.Problem
import app.gumpaper.store.backup.RestoreFile
import app.gumpaper.store.backup.RestoreHost
import java.io.File
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.Executors

/**
 * Backup files in the running app (Section 15): when one is made, where it goes, and how the last
 * one went. GumPaper only writes and reads ordinary files in the places the owner picks on
 * Android's own screens; Google Drive is one of those places, and sending the file on is Drive's
 * job (ADR 0033). All work is on one low-priority thread that waits whenever the screen is being
 * touched or written on (BACKUP-04). Everything here is about this installation only, so none of
 * it is part of a backup.
 */
class Backups(private val app: Context, private val data: Data) {
    /** The app's data as a backup needs it. */
    interface Data {
        val dbFile: File
        val swap: DataSwap
        /** What came of a restore that was waiting when the app started. */
        val restored: DataSwap.Outcome
        val damaged: DamagedBag
        val reader: Store
        val saves: SaveQueue
        val pictures: PictureStore
        /** One more connection to the bag in use. */
        fun connect(): AndroidDb
        /** Runs [block] on the save thread and waits for its result. */
        fun <T> onSaveThread(block: (Store) -> T): T
    }

    /** Whoever has the backups, for Android's own wake-up call ([BackupJob]): the application. */
    interface Keeper { fun backups(): Backups }

    private val prefs = app.getSharedPreferences("backup", Context.MODE_PRIVATE)
    private val main = Handler(Looper.getMainLooper())
    private val worker = Executors.newSingleThreadExecutor { r -> Thread({ Process.setThreadPriority(Process.THREAD_PRIORITY_BACKGROUND); r.run() }, "gumpaper-backup") }
    private val place = BackupPlace(app)

    // What is remembered

    /** The file that is written afresh every day (BACKUP-03), or null when there is none. */
    val daily: Uri? get() = prefs.getString("file", null)?.let(Uri::parse)
    /** That file in the owner's words: its name, and Google Drive when it is there. */
    val dailyName: String get() = prefs.getString("name", null) ?: "a file"
    val inDrive: Boolean get() = daily?.let(place::inDrive) == true
    /** When the last whole backup was made, by hand or by itself. */
    val lastGood: Long? get() = prefs.getLong("good", 0).takeIf { it > 0 }
    /** When the daily file was last known to hold everything. */
    private val dailyGood: Long? get() = prefs.getLong("dailyGood", 0).takeIf { it > 0 }
    /** What stopped the last try, or null when it went well. */
    val problem: Problem? get() = prefs.getString("problem", null)?.let { p -> Problem.entries.firstOrNull { it.name == p } }
    /** True from the moment the daily file is opened for writing until all of it is there. */
    private val halfWritten get() = prefs.getBoolean("writing", false)

    // What is going on

    enum class Doing { NOTHING, BACKUP, READING, RESTORE }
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

    init {
        // The owner put another bag in place on purpose: from now on that is the one to keep.
        if (data.restored == DataSwap.Outcome.Restored) prefs.edit().remove("bags").apply()
    }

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
     * Stops what is running at its next small step. The daily backup comes back by itself soon,
     * unless the owner did the stopping: [carryOn] is false then.
     */
    fun stop(carryOn: Boolean = true) { later = carryOn; stop = true }

    // The daily file

    /** From now on [file], just picked by the owner, is written afresh every day; the first time at once. */
    fun keepDaily(file: Uri): Boolean {
        if (!place.keep(file)) { prefs.edit().putString("problem", Problem.GONE.name).apply(); tell(); return false }
        val old = daily
        prefs.edit().putString("file", file.toString()).putString("name", place.name(file)).remove("content").remove("dailyGood").remove("writing").remove("problem").remove("bags").commit()
        if (old != null && old != file) place.letGo(old)
        plan(); tell()
        return backUpDaily(byHand = true)
    }

    /** Leaves the file where it is and writes to it no more. */
    fun endDaily() {
        stop(carryOn = false)
        daily?.let(place::letGo)
        for (k in listOf("file", "name", "content", "dailyGood", "writing", "problem", "bags")) prefs.edit().remove(k).apply()
        plan(); tell()
    }

    // Backing up

    private val host = object : BackupHost, RestoreHost {
        override val app = BuildConfig.APPLICATION_ID
        override val appVersion = BuildConfig.VERSION_NAME
        override val device get() = Settings.Global.getString(this@Backups.app.contentResolver, Settings.Global.DEVICE_NAME)?.takeIf { it.isNotBlank() } ?: "${Build.MANUFACTURER} ${Build.MODEL}"

        override fun copyDatabase(to: File) {
            data.onSaveThread { data.saves.flush() }
            (data.saves.status as? SaveStatus.Failing)?.let { throw BackupException(Problem.UNSAVED, "saving fails: ${it.reason}") }
            if (this@Backups.app.filesDir.usableSpace < data.dbFile.length() * 2 + SPARE) throw BackupException(Problem.TABLET_FULL, "no room for the copy")
            // A connection of its own reads one moment of the database while saving goes on beside it.
            if (Build.VERSION.SDK_INT >= 30) try { data.connect().use { it.exec("VACUUM INTO ?", to.path) } }
            catch (e: SQLiteDatabaseCorruptException) { throw BackupException(Problem.BAG_DAMAGED, "the bag is damaged", e) }
            // Android 10's SQLite can't: there both files are copied while nothing is being saved.
            else data.onSaveThread { s -> s.db.transaction { data.dbFile.copyTo(to); File(data.dbFile.path + "-wal").takeIf { it.exists() }?.copyTo(File(to.path + "-wal")) } }
        }
        override fun open(db: File): Db = AndroidDb(db)
        override fun settings() = AppChoices.read(this@Backups.app)
        override fun picture(bag: Id, hash: String) = data.pictures.file(bag, hash)
        override fun room() = this@Backups.app.filesDir.usableSpace
        override fun pause() {
            while (true) {
                if (stop) throw BackupStopped()
                val rest = touchedAt + QUIET_MS - SystemClock.uptimeMillis()
                if (doing != Doing.BACKUP || touchedAt == 0L || rest <= 0) return
                Thread.sleep(minOf(rest, 250))
            }
        }
    }

    /** Whether there is anything worth keeping: a book that is bound, or a bag too damaged to tell. */
    val worthKeeping: Boolean get() = runCatching { data.reader.bags().any { b -> data.reader.books(b.id).isNotEmpty() } }
        .onFailure { Log.w("GumPaper", "the bag could not be looked through", it) }.getOrDefault(true)

    private val maker get() = BackupFile(host, File(app.filesDir, "backup"))

    /** Saves a backup once in [file], a new file the owner just made; what does not arrive whole is deleted again. */
    fun save(file: Uri): Boolean = begin(Doing.BACKUP) {
        val maker = maker
        try {
            val made = maker.make(progress = ::progress)!!
            place.write(made, file, host::pause, ::progress)
            prefs.edit().putLong("good", made.manifest.createdAt).apply()
            // The daily file's own trouble is not put right by this.
            if (daily == null) prefs.edit().remove("problem").apply()
        } catch (e: Exception) {
            place.delete(file)
            if (e !is BackupStopped) failed(e)
        } finally { maker.clear() }
    }

    /**
     * Writes the daily file afresh, unless a backup is running or it already holds everything as it
     * is now. [told] hears on the backup thread whether trying again soon by itself makes sense.
     */
    fun backUpDaily(byHand: Boolean, told: (again: Boolean) -> Unit = {}): Boolean = begin(Doing.BACKUP) {
        var again = false
        val file = daily
        val maker = maker
        try {
            if (file != null && worthKeeping) writeDaily(file, maker, byHand)
        } catch (e: BackupStopped) { again = later } catch (e: Exception) { again = failed(e) in SELF_CURING } finally { maker.clear() }
        again = again && daily != null
        if (again) carryOnLater()
        told(again)
    }

    private fun writeDaily(file: Uri, maker: BackupFile, byHand: Boolean) {
        if (!place.reaches(file)) throw BackupException(Problem.GONE, "the daily file can't be reached")
        // The file may hold all that is left of another bag, such as one that was damaged and set aside.
        val bags = data.reader.bags().map { "${it.id}" }.toSet()
        prefs.getStringSet("bags", null)?.let { if (it.none(bags::contains)) throw BackupException(Problem.OTHER_BAG, "the daily file holds another bag") }
        val now = System.currentTimeMillis()
        val made = maker.make(prefs.getString("content", null).takeIf { !byHand && !halfWritten }, ::progress)
        if (made != null) {
            // From here to the end the file holds neither backup, so nothing but the end of the app stops it.
            prefs.edit().putBoolean("writing", true).commit()
            place.write(made, file, {}, ::progress)
        }
        prefs.edit().putLong("good", now).putLong("dailyGood", now).putStringSet("bags", bags).remove("writing").remove("problem").apply {
            if (made != null) putString("content", made.manifest.content)
        }.commit()
    }

    private fun failed(e: Exception): Problem {
        Log.w("GumPaper", "the backup did not finish", e)
        val p = (e as? BackupException)?.problem ?: Problem.OTHER
        if (p == Problem.BAG_DAMAGED) data.damaged.found()
        prefs.edit().putString("problem", p.name).apply()
        return p
    }

    // Restoring

    /** Reads and checks the backup in [file]. What is in it, or what is wrong with it, is answered on the UI thread; nothing has changed yet. */
    fun read(file: Uri, answer: (Manifest?, Problem?) -> Unit): Boolean = begin(Doing.READING) {
        val r = runCatching { RestoreFile(host, data.swap).read({ place.open(file) }, place.size(file), ::progress) }
        main.post { answer(r.getOrNull(), r.exceptionOrNull()?.takeIf { it !is BackupStopped }?.let { Log.w("GumPaper", "the backup was not read", it); (it as? BackupException)?.problem ?: Problem.OTHER }) }
    }

    /** Puts what [read] found in place at the next start; [ready] on the UI thread means only that start is left. */
    fun restore(failed: (Problem) -> Unit, ready: () -> Unit): Boolean = trading(failed, ready) { settings, pictures, now -> data.swap.ready(settings, pictures, now, offer = worthKeeping) }

    /** The owner looked at the backup and kept what is here. */
    fun forgetRead() { begin(Doing.READING) { if (!data.swap.pending) data.swap.waiting.deleteRecursively() } }

    private fun trading(failed: (Problem) -> Unit, ready: () -> Unit, ask: (String, List<String>, Long) -> Unit) = begin(Doing.RESTORE) {
        try { trade(ask); main.post(ready) } catch (e: Exception) {
            Log.w("GumPaper", "the backup was not restored", e)
            main.post { failed((e as? BackupException)?.problem ?: Problem.OTHER) }
        }
    }

    /** When what was here before the last restore was set aside, while it can still be brought back. */
    val safetyMadeAt: Long? get() = data.swap.safetyMadeAt

    fun goBack(failed: (Problem) -> Unit, ready: () -> Unit): Boolean = trading(failed, ready, data.swap::readyToGoBack)

    /** Saves everything first, so the safety copy is the bag as it is now. */
    private fun trade(ask: (String, List<String>, Long) -> Unit) = data.onSaveThread { s ->
        data.saves.flush()
        (data.saves.status as? SaveStatus.Failing)?.let { throw BackupException(Problem.UNSAVED, "saving fails: ${it.reason}") }
        // A damaged bag must not stand in the way of its own backup.
        val pictures = try { s.bags().flatMap { s.pictures(it.id) }.map { it.hash } } catch (e: SQLiteDatabaseCorruptException) { Log.w("GumPaper", "the damaged bag does not list its pictures", e); emptyList() }
        ask(AppChoices.read(app), pictures, System.currentTimeMillis())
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
        when (val r = data.restored) {
            DataSwap.Outcome.None -> {}
            DataSwap.Outcome.Restored -> Toast.makeText(a, "Your bag is back.", Toast.LENGTH_LONG).show()
            is DataSwap.Outcome.PutBack -> { Log.w("GumPaper", "restore put back: ${r.why}"); AlertDialog.Builder(a).setTitle("The backup was not restored").setMessage("It could not be opened, so everything is just as it was before.").setPositiveButton("OK", null).show() }
        }
    }

    // When it runs by itself (BACKUP-03)

    /** Plans the daily backup, or takes it off the plan. Android picks the moment, on Wi-Fi and with some battery left. */
    fun plan() {
        val jobs = app.getSystemService(JobScheduler::class.java) ?: return
        if (daily == null) { jobs.cancel(DAILY); jobs.cancel(CARRY_ON); return }
        if (jobs.getPendingJob(DAILY) == null) jobs.schedule(job(DAILY).setPeriodic(DAY).setPersisted(true).build())
    }

    /** What was cut short goes on when there is Wi-Fi again, even if GumPaper is closed by then. */
    private fun carryOnLater() {
        app.getSystemService(JobScheduler::class.java)?.let { if (it.getPendingJob(CARRY_ON) == null) it.schedule(job(CARRY_ON).setMinimumLatency(MINUTES_15).setPersisted(true).build()) }
    }

    private fun job(id: Int) = JobInfo.Builder(id, ComponentName(app, BackupJob::class.java))
        .setRequiredNetworkType(JobInfo.NETWORK_TYPE_UNMETERED).setRequiresBatteryNotLow(true)

    /** Whether the daily job has something to do: not when the file was written a few hours ago. */
    internal fun due(id: Int) = daily != null && (id == CARRY_ON || halfWritten || problem != null || dailyGood.let { it == null || System.currentTimeMillis() - it > DAY / 2 })

    // In words (BACKUP-05)

    /** Only what the owner can put right, or days without a backup; what cures itself is not worth a word. */
    val needsOwner: Boolean get() = daily != null && (problem.let { it != null && it !in SELF_CURING } || late)
    private val late get() = daily != null && dailyGood.let { it != null && System.currentTimeMillis() - it > 4 * DAY }

    fun sentence(): String = when {
        needsOwner && problem != null -> words(problem!!)
        lastGood == null -> "Your bag is only on this tablet. A backup is a file with all of it, which you can keep in Google Drive."
        else -> last() + if (late) " GumPaper needs Wi-Fi now and then to make a new one." else ""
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
        /** What the daily file is called: always the same file, so no time in its name. */
        const val DAILY_NAME = "gumpaper-backup.zip"
        const val DAILY = 1
        const val CARRY_ON = 2
        private const val MINUTES_15 = 15 * 60_000L
        private const val DAY = 24 * 3_600_000L
        /** How long the screen has to be left alone before work goes on. */
        private const val QUIET_MS = 3_000L
        private const val SPARE = 50L shl 20
        /** How long what a restore replaced can be brought back. */
        const val SAFETY_MS = 14 * DAY
        private val SELF_CURING = setOf(Problem.PLACE)

        /** What went wrong with a backup and what to do about it, in plain words. */
        fun words(p: Problem): String = when (p) {
            Problem.GONE -> "GumPaper can't reach its backup file any more. It may have been moved or deleted. Choose a place for it again."
            Problem.PLACE -> "The backup file could not be written in full. Check that there is room where you keep it, then try again."
            Problem.TABLET_FULL -> "This tablet is too full to put a backup together. Free some space on it, then try again."
            Problem.UNSAVED -> "Your latest work could not be saved on the tablet, so no backup was made of it. Your older backup is safe."
            Problem.BAG_DAMAGED -> "Part of your bag on this tablet is damaged, so no new backup was made. Your older backup was left as it is, and you can restore it."
            Problem.OTHER_BAG -> "Your backup file holds a different bag from this one, so it was left as it is. Restore it to get that bag back, or choose a new place for this one."
            Problem.DAMAGED, Problem.NEWER, Problem.OTHER -> "Something went wrong with the backup. Try again; if it keeps happening, look at the crash logs in the settings."
        }

        /** The same for a backup that was to be restored. */
        fun restoreWords(p: Problem): String = when (p) {
            Problem.DAMAGED -> "That file is not a whole GumPaper backup, so it was not used. Try another one."
            Problem.NEWER -> "That backup was made by a newer GumPaper. Install the newer one first."
            Problem.TABLET_FULL -> "This tablet is too full to restore that backup. Free some space on it, then try again."
            Problem.UNSAVED -> "Your latest work could not be saved on the tablet, so nothing was restored over it."
            else -> "That file could not be read. If it is in Google Drive, check your connection and try again."
        } + " Nothing here has changed."
    }
}
