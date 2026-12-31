package app.gumpaper.app.graph

import android.app.ActivityManager
import android.content.ComponentCallbacks2
import android.content.Context
import android.content.res.Configuration
import android.database.sqlite.SQLiteDatabaseCorruptException
import android.os.Handler
import android.os.HandlerThread
import android.os.Looper
import android.util.Log
import app.gumpaper.app.backup.AppChoices
import app.gumpaper.app.backup.Backups
import app.gumpaper.app.bag.BagArt
import app.gumpaper.app.clip.ClipArt
import app.gumpaper.app.data.AndroidDb
import app.gumpaper.app.data.refusal
import app.gumpaper.app.pictures.LetterArt
import app.gumpaper.app.pictures.ObjectArt
import app.gumpaper.app.pictures.PictureStore
import app.gumpaper.app.pictures.StartingLooks
import app.gumpaper.core.Id
import app.gumpaper.core.cache.CacheBudget
import app.gumpaper.core.debug.Watch
import app.gumpaper.core.debug.What
import app.gumpaper.core.input.StylusHint
import app.gumpaper.core.model.ToolLook
import app.gumpaper.core.nav.NavHistory
import app.gumpaper.ink.Strokes
import app.gumpaper.ink.text.AndroidFonts
import app.gumpaper.store.DamagedBag
import app.gumpaper.store.PendingWrite
import app.gumpaper.store.SaveQueue
import app.gumpaper.store.SaveStatus
import app.gumpaper.store.Schema
import app.gumpaper.store.StarterBag
import app.gumpaper.store.Store
import app.gumpaper.store.Workshop
import app.gumpaper.store.backup.DataSwap
import app.gumpaper.store.pastedText
import java.io.File
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.CountDownLatch

/**
 * The app's long-lived parts, created once per process. One write connection used only on the
 * save thread (and for start-up migration before that thread does anything), one read
 * connection for tiles and screens (WAL lets them overlap).
 */
class AppGraph(context: Context, private val lender: AppGraph? = null) : Backups.Data {
    private val app = context.applicationContext
    /** A copied bag to try a binding in ([TrialDesk]). It borrows its caches and fonts from the app's own. */
    val trial get() = lender != null

    override val dbFile = File(app.filesDir, "gumpaper.db")

    /** Restoring a backup trades the bag for another here, before anything opens it (BACKUP-07, ADR 0033). */
    override val swap = DataSwap(app.filesDir) { bag, hash -> File(app.filesDir, "pictures/$bag/$hash") }
    /** What came of a restore that was waiting when the app started. */
    override val restored: DataSwap.Outcome = swap.finish(tryOut = { f ->
        AndroidDb(f).use { db ->
            Schema.migrator.migrate(db) { from -> snapshot(from) }
            check(db.query("PRAGMA quick_check(1)") { it.string(0) }.firstOrNull() == "ok") { "the restored bag fails its check" }
        }
    }, settings = { AppChoices.apply(app, it) })

    private fun stamp() = SimpleDateFormat("yyyy-MM-dd-HHmmss", Locale.US).format(Date())

    /** Safety snapshot before upgrading (ADR 0009): no spaces, timestamped (EXPORT-02). */
    private fun snapshot(from: Int): String =
        File(File(app.filesDir, "snapshots").apply { mkdirs() }, "gumpaper-before-v$from-${stamp()}.db").path

    /** A database that is damaged is kept, whatever happens. */
    override val damaged = DamagedBag(app.filesDir)

    /** One more connection to the bag in use. */
    override fun connect() = AndroidDb(dbFile) { damaged.found() }

    private fun openBag(): Store = connect().let { db ->
        try { Schema.migrator.migrate(db) { from -> snapshot(from) }; Store(db) } catch (e: Exception) { db.close(); throw e }
    }

    val writer: Store = try { openBag() } catch (e: SQLiteDatabaseCorruptException) {
        Log.e("GumPaper", "the bag does not open; set aside in ${damaged.setAside(stamp()).name}", e)
        openBag()
    }
    override val reader: Store = Store(connect())

    /**
     * Part of the bag is damaged, though it opens: the owner is asked what to do before anything
     * else. The whole file is only checked when damage was met before, as that takes a while.
     */
    var partlyDamaged: Boolean = damaged.suspected && restored != DataSwap.Outcome.Restored &&
        runCatching { reader.db.query("PRAGMA quick_check(1)") { it.string(0) }.firstOrNull() == "ok" }.onFailure { Log.w("GumPaper", "the damaged bag was not checked", it) }.getOrDefault(false).not()
        private set
    /** The owner goes on with the bag as it is, until damage is met again. */
    fun goOnDamaged() { partlyDamaged = false; damaged.cleared() }

    private val saveThread = HandlerThread("gumpaper-save").apply { start() }
    val saveHandler = Handler(saveThread.looper)
    private val main = Handler(Looper.getMainLooper())
    private val saveListeners = CopyOnWriteArrayList<(SaveStatus) -> Unit>()

    /** SAVE-06: told on the UI thread whenever the save status changes (only failures are shown). */
    fun addSaveListener(l: (SaveStatus) -> Unit) { saveListeners += l }
    fun removeSaveListener(l: (SaveStatus) -> Unit) { saveListeners -= l }

    override val saves = SaveQueue(writer, { delayMs, task -> saveHandler.postDelayed(task, delayMs) },
        onStatus = { s -> main.post { saveListeners.forEach { it(s) } } },
        onTrouble = { what, why -> Log.w("GumPaper", what, why) })

    /** One byte budget for every cache (PERF-13): a quarter of the app's heap allowance. */
    val budget: CacheBudget = lender?.budget ?: CacheBudget(
        (app.getSystemService(ActivityManager::class.java).largeMemoryClass.toLong() shl 20) / 4,
    )
    /** The coarse stand-ins kept ready round the screen, so a hard fling never shows bare paper: about a hundred pages. */
    val standIns: CacheBudget = lender?.standIns ?: CacheBudget(16L shl 20)
    val meshes: Strokes.MeshCache = lender?.meshes ?: Strokes.MeshCache(budget)
    val fonts: AndroidFonts = lender?.fonts ?: AndroidFonts(app.assets)
    /** The bags' picture files and their display copies (IMPORT-01 to IMPORT-03). */
    override val pictures = PictureStore(app, budget)
    /** Lettering, drawn from its stored layouts (Section 9.4). */
    val letters = LetterArt(fonts) { reader.pastedText(it) }
    val objectArt = ObjectArt(pictures, letters)
    /** The edge and frame new photos and new clippings start with (OBJECT-28). */
    val starting = StartingLooks(reader, ::saveMeta)

    /** Clippings, for one screen or one worker: each keeps what it has read. */
    fun clipArt() = ClipArt(reader, saves, fonts)

    /** Backup files and restores (Section 15). */
    val backups: Backups = Backups(app, this)

    init {
        if (!partlyDamaged) damaged.cleared()
        // The safety copy of a restore goes after two weeks, and with it the pictures only it had.
        if (!trial) saveHandler.post {
            TrialDesk.clear(app)
            runCatching {
                val now = System.currentTimeMillis()
                if (swap.safetyMadeAt.let { it == null || now - it > Backups.SAFETY_MS }) swap.dropSafety()
                if (!damaged.any) swap.sweep(File(app.filesDir, "pictures"), writer.bags().flatMap { b -> writer.pictures(b.id).map { "${b.id}" to it.hash } }.toSet(), now)
            }.onFailure { Log.w("GumPaper", "old pictures were not cleared", it) }
        }
    }

    /** Runs [block] on the save thread and waits for its result (only for short, rare writes). It throws what [block] throws: see [change]. */
    override fun <T> onSaveThread(block: (Store) -> T): T {
        var result: Result<T>? = null
        val done = CountDownLatch(1)
        saveHandler.post { result = runCatching { block(writer) }; done.countDown() }
        Watch.time(What.SAVE_WAITED_FOR) { done.await() }
        return result!!.getOrThrow()
    }

    /** Told on the UI thread, in the owner's words, when something that was asked for could not be saved. */
    @Volatile var onRefused: ((String) -> Unit)? = null
    internal fun refuse(why: Throwable) {
        Log.w("GumPaper", "not done", why)
        main.post { onRefused?.invoke(refusal(why)) }
    }

    /**
     * Does what the owner asked for with a button, on the save thread: all of [block] or none of it.
     * What was written before goes first. When it can't be saved (SAVE-06) nothing has changed, the
     * owner is told, and the answer is null. For the UI thread, which a full disk must never stop.
     */
    fun <T : Any> change(block: (Store) -> T): T? = try {
        onSaveThread { s ->
            // Outside the transaction: writing that was just saved must not be undone with the rest.
            saves.flush()
            (saves.status as? SaveStatus.Failing)?.let { throw ChangeRefused(it) }
            s.db.transaction { block(s) }
        }
    } catch (e: Exception) { refuse(e); null }

    /** Looks that could not be stored at once, and the ids they will have. UI thread only. */
    private val lateLooks = HashMap<ToolLook, Id>()

    /** Stores a look a tool was given. When it can't be saved yet it waits with the writing, and is drawn with meanwhile. */
    private fun keepLook(look: ToolLook): Id = lateLooks[look] ?: try { onSaveThread { it.internStyle(look, Id.new()) } } catch (e: Exception) {
        Log.w("GumPaper", "a look is not saved yet", e)
        Id.new().also { id ->
            lateLooks[look] = id
            reader.assumeLook(id, look); writer.assumeLook(id, look)
            saves.submit(PendingWrite("a look") { it.internStyle(look, id) })
        }
    }

    init {
        // PERF-13: other apps need the room. What is on screen was used last, so it goes last.
        if (!trial) app.registerComponentCallbacks(object : ComponentCallbacks2 {
            override fun onConfigurationChanged(c: Configuration) {}
            @Deprecated("Deprecated in Java") override fun onLowMemory() = trim(0.0)
            @Suppress("DEPRECATION")
            override fun onTrimMemory(level: Int) = trim(when {
                level >= ComponentCallbacks2.TRIM_MEMORY_MODERATE -> 0.0
                level >= ComponentCallbacks2.TRIM_MEMORY_BACKGROUND -> 0.25
                level >= ComponentCallbacks2.TRIM_MEMORY_RUNNING_LOW -> 0.5
                else -> 1.0
            })
        })
    }

    /** Leaves at most [share] of what the caches may hold; all of it is made again when it is next drawn. */
    private fun trim(share: Double) { budget.trimTo(share); standIns.trimTo(share) }

    /** CTRL-05: the one-time word that writing needs a stylus. Kept for the tablet, not in a bag. */
    val stylusHint: StylusHint = lender?.stylusHint ?: app.getSharedPreferences("hints", Context.MODE_PRIVATE).let { p ->
        StylusHint(p.getBoolean("stylus.used", false), p.getBoolean("stylus.hint.shown", false)) { used, shown ->
            p.edit().putBoolean("stylus.used", used).putBoolean("stylus.hint.shown", shown).apply()
        }
    }

    /** Saves a small setting behind, on the save thread. */
    fun saveMeta(key: String, value: String) { saveHandler.post { saves.setting(key, value) } }

    private val navs = HashMap<Id, NavHistory>()

    /**
     * The bag's one shared history (NAV-04), kept in memory so a Bible switch reads the same
     * entries before the save thread has written them.
     */
    fun nav(bag: Id, key: String): NavHistory =
        navs.getOrPut(bag) { NavHistory.decode(reader.meta(key)) }

    @Volatile private var workshopCache: Workshop? = null

    /**
     * The bag's contents and workshop edits, shared by study (which only reads them, BAG-10) and
     * the bag workshop. Seeds the starter bag on first use (BAG-18). Call on the UI thread.
     */
    fun workshop(bag: Id): Workshop = workshopCache?.takeIf { it.bag == bag } ?: run {
        // The bag opens with what it has when the rest can't be added now: each part is added whole, at some later start.
        try { onSaveThread { StarterBag.seedIfEmpty(it, bag, Id::new, System.currentTimeMillis()) } } catch (e: Exception) { Log.w("GumPaper", "the bag was not filled up", e) }
        Workshop.load(reader, bag, saves, ::keepLook).also {
            workshopCache = it
        }
    }

    private var artCache: BagArt? = null

    /** What [bag]'s things are drawn with, kept as long as it is the bag in use. Call on the UI thread. */
    fun art(bag: Id): BagArt = artCache?.takeIf { it.bag == bag } ?: BagArt(bag, letters, objectArt, meshes, budget, reader::look).also { artCache = it }

    /** Closes a trial's bag for good, then does [after]. What was still to be saved in it is dropped. */
    internal fun closeTrial(after: () -> Unit) {
        check(trial) { "the owner's own bag stays open" }
        saveHandler.post {
            try { reader.db.close(); writer.db.close() } finally { saveThread.quit(); after() }
        }
    }

    /** Some undo steps could not be read, and are gone; the paper itself is as it was. */
    fun noUndo(why: Throwable) { Log.w("GumPaper", "older undo steps can't be read", why) }

    /** For debug mode's log: how full the caches are and what is not saved yet. Any thread. */
    fun state() = "caches ${budget.usedBytes shr 20} of ${budget.maxBytes shr 20} MB, stand-ins ${standIns.usedBytes shr 20} MB, unsaved ${saves.unsaved}"

    /** For debug mode's log: how much the bag holds, in numbers only. Not for the UI thread. */
    fun contents(): String {
        fun rows(table: String) = reader.db.query("SELECT count(*) FROM $table") { it.long(0) }.first()
        return "The bag: ${dbFile.length() shr 20} MB, " + reader.db.query("SELECT name FROM sqlite_master WHERE type = 'table' AND name NOT LIKE '%sqlite%' AND name NOT LIKE '%_node' ORDER BY name") { it.string(0) }
            .joinToString { "$it ${rows(it)}" }
    }

    /** Nothing new is started while what was written before can't be saved. */
    private class ChangeRefused(s: SaveStatus.Failing) : Exception("saving fails: ${s.reason}")

    companion object {
        @Volatile private var instance: AppGraph? = null
        /** The next [get] starts afresh, as a new process does (test hook). */
        internal fun forget() { instance = null }
        fun get(context: Context): AppGraph = instance ?: synchronized(this) {
            instance ?: AppGraph(context).also { instance = it }
        }
    }
}
