package app.gumpaper.app.backup

import android.content.Context
import android.content.res.ColorStateList
import android.graphics.drawable.GradientDrawable
import android.view.Gravity
import android.view.View
import android.widget.FrameLayout
import android.widget.LinearLayout
import android.widget.ProgressBar
import android.widget.ScrollView
import android.widget.TextView
import app.gumpaper.BuildConfig
import app.gumpaper.app.MainActivity
import app.gumpaper.app.Ui
import app.gumpaper.app.WrapRow
import app.gumpaper.app.pictures.BagStorage
import app.gumpaper.store.backup.Problem
import app.gumpaper.store.backup.RestorePoint
import app.gumpaper.store.backup.folderName

/**
 * The backup card (Section 15): connecting Google Drive, how the last backup went, backing up now,
 * and the restore points to go back to. Words rather than icons, as all of it is rare (UX-13).
 * It is the same card from the settings and from the first screen of a fresh install (BACKUP-06).
 */
class BackupView(context: Context, private val backups: Backups, internal val signIn: DriveSignIn?, private val onClose: () -> Unit) : FrameLayout(context) {
    private val gap = Ui.dp(context, 12f).toInt()
    private val card = LinearLayout(context).apply { orientation = LinearLayout.VERTICAL }
    private var points: List<RestorePoint>? = null
    /** Why the list of backups, connecting or a restore did not work; shown until the next try. */
    private var trouble: Problem? = null
    /** The restore point being asked about. */
    private var asking: RestorePoint? = null
    private var askingBack = false
    private var progress: Pair<ProgressBar, TextView>? = null
    private var shown = Backups.Doing.NOTHING
    private var stopping = false
    private var ended = backups.ended
    private var released = false
    private var good = backups.lastGood

    private val listener: () -> Unit = {
        if (backups.doing == Backups.Doing.NOTHING) stopping = false
        if (backups.doing != shown || backups.ended != ended) {
            val made = ended != backups.ended && backups.lastGood != good
            build()
            // Or the list was never read, because Drive was busy with the backup.
            if (made || points == null && shown == Backups.Doing.NOTHING && trouble == null && backups.problem == null) load()
        } else showProgress()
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
        signIn?.onEnd = { p ->
            trouble = p
            // A bag that was only on this tablet a moment ago is backed up at once.
            if (p == null && !backups.backUp(byHand = true)) load() else build()
        }
        backups.addListener(listener)
        build()
        load()
    }

    fun release() { released = true; backups.removeListener(listener) }

    private fun load() {
        if (!backups.connected) return
        backups.list { p, why -> if (!released) { points = p ?: points; if (why != null) trouble = why; build() } }
    }

    private fun build() {
        shown = backups.doing; ended = backups.ended; good = backups.lastGood; progress = null
        card.removeAllViews()
        card.addView(LinearLayout(context).apply {
            orientation = LinearLayout.HORIZONTAL; gravity = Gravity.CENTER_VERTICAL
            addView(Ui.title(context, "Backup", 22f).apply { gravity = Gravity.START }, LinearLayout.LayoutParams(0, LayoutParams.WRAP_CONTENT, 1f))
            if (shown != Backups.Doing.RESTORE) addView(Ui.closePill(context) { onClose() })
        })
        when {
            shown == Backups.Doing.RESTORE -> { words("Bringing your backup back. Keep GumPaper open. Nothing here changes until all of it has arrived and been checked."); working() }
            asking != null -> confirm(asking!!)
            askingBack -> confirmBack()
            !backups.connected -> unconnected()
            else -> connected()
        }
    }

    private fun unconnected() {
        words("Your bag is only on this tablet. GumPaper can keep copies of all of it in your own Google Drive: every Bible and notebook, your notes and ink, your photos and everything in the bag.")
        words("It makes one a day on Wi-Fi and never while you write. You can bring any of them back, here or on another tablet. GumPaper can only see the files it puts there itself.")
        trouble?.let { warn(it) }
        pills("Connect Google Drive" to { connect() }, main = true)
        safety()
    }

    private fun connect() { trouble = null; build(); signIn?.start() }

    private fun connected() {
        val p = backups.problem
        words(backups.last())
        when {
            p != null && shown != Backups.Doing.BACKUP -> warn(p)
            trouble != null -> warn(trouble!!)
        }
        val needsSignIn = p == Problem.SIGN_IN || trouble == Problem.SIGN_IN
        if (shown == Backups.Doing.BACKUP) working()
        else if (needsSignIn) pills("Sign in to Google" to { connect() }, main = true)
        else pills("Back up now" to { trouble = null; backups.backUp(byHand = true) }, main = true)

        heading("Every day")
        words("Android picks the moment, when the tablet is on Wi-Fi. The last 7 days and 4 more weeks are kept.")
        val row = WrapRow(context)
        for ((label, on) in listOf("On" to true, "Off" to false)) row.addView(Ui.pill(context, label) { if (backups.daily != on) { backups.daily = on; build() } }.apply { Ui.selected(this, backups.daily == on); contentDescription = "Daily backup ${label.lowercase()}" })
        card.addView(row, below(gap / 2))

        heading("Your backups")
        val list = points
        when {
            list == null -> words(if (trouble != null || p != null) "They can't be shown right now." else "Looking in your Drive…")
            list.isEmpty() -> words("There are none in your Drive yet.")
            else -> list.forEach { point(it) }
        }
        safety()
        heading("Google Drive")
        words("Connected as ${backups.email}. The backups are in the folder “${folder()}”.")
        pills("Disconnect" to { backups.disconnect(); points = null; trouble = null; build() })
    }

    private fun folder() = folderName(BuildConfig.APPLICATION_ID)

    private fun about(p: RestorePoint) = listOf(p.device, BagStorage.words(p.bytes), when (p.pictures) { 0 -> "no pictures"; 1 -> "1 picture"; else -> "${p.pictures} pictures" }).filter { it.isNotBlank() }.joinToString(", ")

    private fun point(p: RestorePoint) = card.addView(LinearLayout(context).apply {
        orientation = LinearLayout.HORIZONTAL; gravity = Gravity.CENTER_VERTICAL
        background = GradientDrawable().apply { cornerRadius = Ui.dp(context, 12f); setColor(Ui.palette.cell) }
        setPadding(gap, gap / 2, gap / 2, gap / 2)
        addView(LinearLayout(context).apply {
            orientation = LinearLayout.VERTICAL
            addView(text(backups.time(p.createdAt).replaceFirstChar { it.uppercase() }, 15f, 1f)); addView(text(about(p), 13f, 0.72f))
        }, LinearLayout.LayoutParams(0, LayoutParams.WRAP_CONTENT, 1f))
        addView(Ui.pill(context, "Restore") { if (backups.doing == Backups.Doing.NOTHING) { asking = p; build() } }.apply {
            contentDescription = "Restore the backup from ${backups.time(p.createdAt)}"
            if (shown != Backups.Doing.NOTHING) { isEnabled = false; alpha = 0.38f }
        })
    }, below(gap / 2))

    /** BACKUP-07: says what goes and what stays before anything is fetched. */
    private fun confirm(p: RestorePoint) {
        heading("Restore the backup from ${backups.time(p.createdAt)}?")
        words("It takes the place of everything in GumPaper now: every Bible and notebook, your notes and ink, the bag and the settings. What is here now is not mixed in with it.")
        words("What is here now is set aside for 14 days, so you can change your mind. GumPaper starts again when it is done.")
        pills("Restore it" to { asking = null; trouble = null; fetch(p) }, "Keep what I have" to { asking = null; build() })
    }

    private fun fetch(p: RestorePoint) {
        backups.restore(p, failed = { why -> trouble = why; if (!released) build() }, ready = ::restart)
    }

    private fun restart() { (context as? MainActivity)?.let { backups.restart(it) } }

    private fun safety() {
        val at = backups.safetyMadeAt ?: return
        heading("Before your last restore")
        words("What was here until ${backups.time(at)} is still on this tablet. It is deleted 14 days after the restore.")
        pills("Go back to it" to { if (backups.doing == Backups.Doing.NOTHING) { askingBack = true; build() } })
    }

    private fun confirmBack() {
        heading("Go back to how it was before the restore?")
        words("What is here now is set aside for 14 days in its place, so you can change your mind again. GumPaper starts again when it is done.")
        pills("Go back" to { askingBack = false; backups.goBack(::restart) }, "Keep what I have" to { askingBack = false; build() })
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
    private fun warn(p: Problem) = card.addView(text(Backups.words(p), 15f, 1f).apply { if (p != Problem.OFFLINE && p != Problem.BUSY) setTextColor(Ui.palette.danger); accessibilityLiveRegion = View.ACCESSIBILITY_LIVE_REGION_POLITE }, below(gap / 2))

    /** A row of buttons; with [main], or when there are two, the first is the one to press. */
    private fun pills(vararg all: Pair<String, () -> Unit>, main: Boolean = all.size > 1) {
        val row = WrapRow(context)
        all.forEachIndexed { i, (label, act) -> row.addView(Ui.pill(context, label) { act() }.apply { if (main && i == 0) Ui.selected(this, true) }) }
        card.addView(row, below(gap))
    }
}
