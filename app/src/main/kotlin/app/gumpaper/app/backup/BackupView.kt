package app.gumpaper.app.backup

import android.content.Intent
import android.content.res.ColorStateList
import android.graphics.drawable.GradientDrawable
import android.net.Uri
import android.view.Gravity
import android.view.View
import android.widget.FrameLayout
import android.widget.LinearLayout
import android.widget.ProgressBar
import android.widget.ScrollView
import android.widget.TextView
import app.gumpaper.app.MainActivity
import app.gumpaper.app.Ui
import app.gumpaper.app.WrapRow
import app.gumpaper.app.pictures.BagStorage
import app.gumpaper.store.backup.Manifest
import app.gumpaper.store.backup.Problem
import java.time.ZoneId

/**
 * The backup card (Section 15): how the last backup went, saving one now, the file that is kept up
 * to date every day, and restoring from a file. Where files go and come from is chosen on Android's
 * own screens. Words rather than icons, as all of it is rare (UX-13). It is the same card from the
 * settings and from the first screen of a fresh install (BACKUP-06).
 */
class BackupView(private val activity: MainActivity, private val backups: Backups, private val onClose: () -> Unit) : FrameLayout(activity) {
    private val gap = Ui.dp(context, 12f).toInt()
    private val card = LinearLayout(context).apply { orientation = LinearLayout.VERTICAL }
    /** Why a restore did not work; shown until the next try. */
    private var trouble: Problem? = null
    /** The backup that was read and is being asked about. */
    private var asking: Manifest? = null
    private var askingBack = false
    private var progress: Pair<ProgressBar, TextView>? = null
    private var shown = Backups.Doing.NOTHING
    private var stopping = false
    private var ended = backups.ended
    private var released = false
    /** Something in GumPaper to back up; not so on a fresh install. */
    private val something = backups.worthKeeping

    private val listener: () -> Unit = {
        if (backups.doing == Backups.Doing.NOTHING) stopping = false
        if (backups.doing != shown || backups.ended != ended) build() else showProgress()
    }

    init {
        setBackgroundColor(0x66000000)
        elevation = Ui.dp(context, 55f)
        isClickable = true
        setOnClickListener { if (backups.doing != Backups.Doing.RESTORE) onClose() }
        val scroll = ScrollView(context).apply {
            isVerticalScrollBarEnabled = false; isClickable = true
            background = GradientDrawable().apply { cornerRadius = Ui.dp(context, 18f); setColor(Ui.CARD) }
            clipToOutline = true
            addView(card.apply { setPadding(gap * 2, gap * 2, gap * 2, gap * 2) })
        }
        val width = minOf(Ui.dp(context, 600f).toInt(), resources.displayMetrics.widthPixels - gap * 2)
        addView(scroll, LayoutParams(width, LayoutParams.WRAP_CONTENT, Gravity.CENTER).apply { setMargins(gap, gap, gap, gap) })
        setOnApplyWindowInsetsListener { v, insets -> @Suppress("DEPRECATION") v.setPadding(insets.systemWindowInsetLeft, insets.systemWindowInsetTop, insets.systemWindowInsetRight, insets.systemWindowInsetBottom); insets }
        backups.addListener(listener)
        build()
    }

    fun release() {
        released = true; backups.removeListener(listener)
        if (backups.doing == Backups.Doing.READING) backups.stop(carryOn = false) else if (asking != null) backups.forgetRead()
    }

    // Android's own screens for files

    private fun pickSave() = ask(REQUEST_SAVE, Intent(Intent.ACTION_CREATE_DOCUMENT).setType("application/zip").putExtra(Intent.EXTRA_TITLE, Manifest.nameAt(System.currentTimeMillis(), ZoneId.systemDefault()) + ".zip"))
    private fun pickDaily() = ask(REQUEST_DAILY, Intent(Intent.ACTION_CREATE_DOCUMENT).setType("application/zip").putExtra(Intent.EXTRA_TITLE, Backups.DAILY_NAME)
        .addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION or Intent.FLAG_GRANT_WRITE_URI_PERMISSION or Intent.FLAG_GRANT_PERSISTABLE_URI_PERMISSION))
    /** Any kind of file: not every place knows that a backup is a zip file. */
    fun pickRestore() = ask(REQUEST_RESTORE, Intent(Intent.ACTION_OPEN_DOCUMENT).setType("*/*"))

    private fun ask(request: Int, i: Intent) {
        if (backups.doing != Backups.Doing.NOTHING) return
        trouble = null
        @Suppress("DEPRECATION") activity.startActivityForResult(i.addCategory(Intent.CATEGORY_OPENABLE), request)
    }

    /** The owner picked [file] on one of those screens. */
    fun picked(request: Int, file: Uri) {
        trouble = null
        when (request) {
            REQUEST_SAVE -> backups.save(file)
            REQUEST_DAILY -> backups.keepDaily(file)
            REQUEST_RESTORE -> backups.read(file) { m, why ->
                if (released) { if (m != null) backups.forgetRead() } else { asking = m; trouble = why; build() }
            }
        }
    }

    private fun build() {
        shown = backups.doing; ended = backups.ended; progress = null
        card.removeAllViews()
        card.addView(LinearLayout(context).apply {
            orientation = LinearLayout.HORIZONTAL; gravity = Gravity.CENTER_VERTICAL
            addView(Ui.title(context, "Backup", 22f).apply { gravity = Gravity.START }, LinearLayout.LayoutParams(0, LayoutParams.WRAP_CONTENT, 1f))
            if (shown != Backups.Doing.RESTORE) addView(Ui.closePill(context) { onClose() })
        })
        val m = asking
        when {
            shown == Backups.Doing.RESTORE -> words("Bringing your backup back…")
            m != null -> confirm(m)
            askingBack -> confirmBack()
            shown == Backups.Doing.READING -> { words("Reading and checking the backup. Nothing here changes yet."); working() }
            else -> overview()
        }
    }

    private fun overview() {
        trouble?.let { warn(Backups.restoreWords(it)) }
        if (something) {
            words(if (backups.lastGood == null) "Your bag is only on this tablet. A backup is one file with all of it: every Bible and notebook, your notes and ink, your photos and everything in the bag. Keep it in Google Drive, or anywhere else you like." else backups.last())
            backups.problem?.takeIf { shown != Backups.Doing.BACKUP }?.let { warn(Backups.words(it)) }
            if (shown == Backups.Doing.BACKUP) working()
            else if (backups.daily == null) pills("Save a backup" to ::pickSave, main = true)
            else if (backups.problem == Problem.GONE) pills("Choose a place" to ::pickDaily, "Save a separate copy" to ::pickSave)
            else pills("Back up now" to { backups.backUpDaily(byHand = true); Unit }, "Save a separate copy" to ::pickSave)

            heading("Every day")
            if (backups.daily == null) {
                words("Choose a place once, such as your Google Drive, and GumPaper keeps one backup file there up to date by itself: once a day on Wi-Fi, and never while you write.")
                pills("Choose a place" to ::pickDaily)
            } else {
                words("GumPaper keeps ${backups.dailyName} up to date once a day, on Wi-Fi and never while you write." + if (backups.inDrive) " Google Drive keeps its older versions for 30 days." else "")
                val end = "Stop daily backups" to { backups.endDaily(); build() }
                if (backups.problem == Problem.GONE) pills(end) else pills("Change place" to ::pickDaily, end, main = false)
            }
        }
        heading("Restore")
        words("Open a backup file to bring everything in it back, here or on another tablet.")
        pills("Choose a backup file" to ::pickRestore)
        safety()
    }

    private fun about(m: Manifest) = listOf(m.device.takeIf { it.isNotBlank() }?.let { "Made on $it" }, BagStorage.words(m.dbBytes + m.pictures.sumOf { it.bytes }), when (m.pictures.size) { 0 -> "no pictures"; 1 -> "1 picture"; else -> "${m.pictures.size} pictures" }).filterNotNull().joinToString(", ") + "."

    /** BACKUP-07: says what goes and what stays before anything changes. */
    private fun confirm(m: Manifest) {
        heading("Restore the backup from ${backups.time(m.createdAt)}?")
        words(about(m))
        if (something) {
            words("It takes the place of everything in GumPaper now: every Bible and notebook, your notes and ink, the bag and the settings. What is here now is not mixed in with it.")
            words("What is here now is set aside for 14 days, so you can change your mind. GumPaper starts again when it is done.")
        } else words("GumPaper starts again when it is done.")
        pills("Restore it" to { asking = null; backups.restore(::failed, ::restart); Unit }, (if (something) "Keep what I have" else "Not now") to { asking = null; backups.forgetRead(); build() })
    }

    private fun failed(p: Problem) { trouble = p; if (!released) build() }

    private fun restart() = backups.restart(activity)

    private fun safety() {
        val at = backups.safetyMadeAt ?: return
        heading("Before your last restore")
        words("What was here until ${backups.time(at)} is still on this tablet. It is deleted 14 days after the restore.")
        pills("Go back to it" to { if (backups.doing == Backups.Doing.NOTHING) { askingBack = true; build() } })
    }

    private fun confirmBack() {
        heading("Go back to how it was before the restore?")
        words("What is here now is set aside for 14 days in its place, so you can change your mind again. GumPaper starts again when it is done.")
        pills("Go back" to { askingBack = false; backups.goBack(::failed, ::restart); Unit }, "Keep what I have" to { askingBack = false; build() })
    }

    private fun working() {
        val bar = ProgressBar(context, null, android.R.attr.progressBarStyleHorizontal).apply { max = 1000; progressTintList = ColorStateList.valueOf(Ui.ACCENT); indeterminateTintList = progressTintList }
        val said = text("", 14f, 0.85f)
        card.addView(bar, LinearLayout.LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.WRAP_CONTENT).apply { topMargin = gap })
        card.addView(said, below(gap / 2))
        progress = bar to said
        showProgress()
        pills("Stop" to { stopping = true; backups.stop(carryOn = false); showProgress() })
    }

    private fun showProgress() {
        val (bar, said) = progress ?: return
        val all = backups.toSend; val done = backups.sent
        bar.isIndeterminate = all <= 0
        if (all > 0) bar.progress = (done * 1000 / all).toInt()
        said.text = when {
            stopping -> "Stopping…"
            all <= 0 -> "Getting ready…"
            done >= all -> "Finishing…"
            else -> "${BagStorage.words(done)} of ${BagStorage.words(all)}"
        }
    }

    private fun text(t: String, sp: Float, alpha: Float) = TextView(context).apply { typeface = Ui.font(context); text = t; textSize = sp; setTextColor(Ui.INK); this.alpha = alpha }
    private fun below(top: Int) = LinearLayout.LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.WRAP_CONTENT).apply { topMargin = top }
    private fun words(t: String) = card.addView(text(t, 15f, 0.85f), below(gap / 2))
    private fun heading(t: String) = card.addView(text(t, 16f, 1f), below(gap * 2))
    private fun warn(t: String) = card.addView(text(t, 15f, 1f).apply { setTextColor(Ui.palette.danger); accessibilityLiveRegion = View.ACCESSIBILITY_LIVE_REGION_POLITE }, below(gap / 2))

    /** A row of buttons; with [main], or when there are two, the first is the one to press. */
    private fun pills(vararg all: Pair<String, () -> Unit>, main: Boolean = all.size > 1) {
        val row = WrapRow(context)
        all.forEachIndexed { i, (label, act) -> row.addView(Ui.pill(context, label) { act() }.apply { if (main && i == 0) Ui.selected(this, true) }) }
        card.addView(row, below(gap))
    }

    companion object {
        const val REQUEST_SAVE = 3
        const val REQUEST_DAILY = 4
        const val REQUEST_RESTORE = 5
        val REQUESTS = REQUEST_SAVE..REQUEST_RESTORE
    }
}
