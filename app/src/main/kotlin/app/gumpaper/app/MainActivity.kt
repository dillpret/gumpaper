package app.gumpaper.app

import android.app.Activity
import android.content.Intent
import android.graphics.Color
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.util.Log
import android.view.Gravity
import android.view.MotionEvent
import android.view.View
import android.view.ViewGroup
import android.view.WindowInsetsController
import android.widget.FrameLayout
import android.widget.LinearLayout
import android.widget.TextView
import app.gumpaper.BuildConfig
import app.gumpaper.app.backup.BackupView
import app.gumpaper.app.create.BibleChange
import app.gumpaper.app.create.BibleSetup
import app.gumpaper.app.create.BindingWorkshop
import app.gumpaper.app.create.BoundWorkshop
import app.gumpaper.app.create.NotebookChange
import app.gumpaper.app.create.NotebookWorkshop
import app.gumpaper.app.graph.AppGraph
import app.gumpaper.app.graph.TrialDesk
import app.gumpaper.app.data.refusal
import app.gumpaper.app.debug.DebugMode
import app.gumpaper.app.settings.CrashLog
import app.gumpaper.app.settings.DebugCard
import app.gumpaper.app.study.StudyScreen
import app.gumpaper.app.study.TryOutScreen
import app.gumpaper.app.ui.StatusBarInk
import app.gumpaper.app.ui.Ui
import app.gumpaper.core.Id
import app.gumpaper.core.debug.Watch
import app.gumpaper.core.debug.What
import app.gumpaper.core.model.Book
import app.gumpaper.core.model.BookKind
import app.gumpaper.core.notes.NoteFocus
import app.gumpaper.store.NewerSchemaException
import app.gumpaper.store.NotebookShelf
import app.gumpaper.store.SaveQueue
import app.gumpaper.store.SaveStatus
import app.gumpaper.store.Settings
import app.gumpaper.store.backup.DataSwap
import app.gumpaper.text.layout.NotebookBinding
import java.lang.ref.WeakReference

/** Opens the default Bible, or the first-launch import when there is none yet. */
class MainActivity : Activity() {
    private lateinit var graph: AppGraph
    internal var study: StudyScreen? = null
        private set
    internal var binding: BindingWorkshop? = null
        private set

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        // UX-10: chrome follows the system light/dark setting (a change recreates the activity).
        applyTheme()
        // Edge to edge on every Android version: the window is the whole screen and never
        // resizes when system bars or the taskbar appear. Jetpack Ink rebuilds its front buffer
        // when the ink view changes size, and a resize during a stroke can crash its render
        // thread (seen on the Android 14 emulator), so the ink view's size must stay put.
        @Suppress("DEPRECATION")
        if (Build.VERSION.SDK_INT >= 30) window.setDecorFitsSystemWindows(false)
        else window.decorView.systemUiVisibility = View.SYSTEM_UI_FLAG_LAYOUT_STABLE or
            View.SYSTEM_UI_FLAG_LAYOUT_FULLSCREEN or View.SYSTEM_UI_FLAG_LAYOUT_HIDE_NAVIGATION
        @Suppress("DEPRECATION") run {
            window.statusBarColor = Color.TRANSPARENT
            window.navigationBarColor = Color.TRANSPARENT
        }
        graph = try { AppGraph.get(this) } catch (e: NewerSchemaException) {
            // ENG-05: a file from a newer GumPaper is refused, never opened or changed.
            showMessage("Your GumPaper data was saved by a newer version of GumPaper (data version ${e.found}; this app reads up to ${e.supported}). " +
                "Nothing has been opened or changed. Install the newer GumPaper to carry on.")
            return
        } catch (e: Exception) {
            // Nothing is made or cleared on the way in, so opening can simply be tried again.
            Log.e("GumPaper", "GumPaper does not open", e)
            CrashLog.note(this, e)
            showNotOpening(e)
            return
        }
        // A restore finishes as the bag opens and brings its own choice of light or dark (BACKUP-07).
        if (graph.restored != DataSwap.Outcome.None) applyTheme()
        latest = WeakReference(this)
        DebugMode.onChange = { said -> debugBadge(); said?.let(saveWarning::say) }
        DebugMode.describe(graph::state, graph::contents)
        graph.addSaveListener(saveListener)
        graph.onRefused = { saveWarning.say(it) }
        graph.backups.plan()
        if (graph.partlyDamaged) showDamaged() else openFirst()
        graph.backups.sayRestored(this)
    }

    private fun applyTheme() {
        Ui.applyTheme(this)
        window.decorView // makes the window's insets controller available
        @Suppress("DEPRECATION")
        if (Build.VERSION.SDK_INT >= 30) window.insetsController?.setSystemBarsAppearance(
            if (Ui.palette.dark) 0 else WindowInsetsController.APPEARANCE_LIGHT_STATUS_BARS or WindowInsetsController.APPEARANCE_LIGHT_NAVIGATION_BARS,
            WindowInsetsController.APPEARANCE_LIGHT_STATUS_BARS or WindowInsetsController.APPEARANCE_LIGHT_NAVIGATION_BARS)
    }

    private fun openFirst() {
        // A screen made anew reads what is saved: what the one before it had only just done goes first.
        if (graph.saves.unsaved > 0) graph.onSaveThread { graph.saves.flush() }
        val bible = BibleSetup.firstBible(graph)
        val draft = if (bible == null) BibleSetup.pendingDraft(graph) else null
        when {
            bible != null -> openStudy(bible)
            draft != null -> showBinding(draft, firstLaunch = true)
            else -> showSetup(if (graph.damaged.any) SET_ASIDE else null)
        }
    }

    /** Part of the bag is damaged: said before a damaged page can stop the app, and nothing changes until the owner chooses. */
    internal fun showDamaged() {
        show(LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL; gravity = Gravity.CENTER; setBackgroundColor(Ui.DESK)
            val gap = Ui.dp(context, 16f).toInt()
            setPadding(gap * 3, gap, gap * 3, gap)
            fun below(v: View, wide: Boolean) = addView(v, LinearLayout.LayoutParams(if (wide) LinearLayout.LayoutParams.MATCH_PARENT else LinearLayout.LayoutParams.WRAP_CONTENT, LinearLayout.LayoutParams.WRAP_CONTENT).apply { topMargin = gap })
            addView(Ui.title(context, "Part of your bag is damaged", 28f))
            below(Ui.title(context, "Nothing has been deleted. Restoring your last backup is safest: what is here now is kept for 14 days. You can also open the bag as it is, but some pages may not open and new writing may not be saved.", 18f), wide = true)
            below(Ui.pill(context, "Restore a backup") { showBackups(); backupView?.pickRestore() }, wide = false)
            below(Ui.pill(context, "Open it as it is") { graph.goOnDamaged(); openFirst() }, wide = false)
        })
    }

    internal fun openStudy(bible: Book) {
        binding?.release(); binding = null
        study?.release()
        graph.saveMeta(Settings.LAST_BIBLE, bible.id.toString())
        study = Watch.time(What.OPEN, text = "the study screen") { StudyScreen(this, graph, bible) }.also { s ->
            s.onNewBible = { BibleSetup.draftLike(graph, s.bible)?.let { showBinding(it, firstLaunch = false) } }
            s.onBackups = ::showBackups
            s.onNewNotebook = { showNotebookBinding(s.bible) }
            s.onChangeBook = { showChange(it, over = s.bible) }
            s.onOpenAgain = { openAgain(s) }
            s.pictures.onPickPicture = ::pickPicture
            s.onOpenBible = { b -> if (b.id != s.bible.id) openStudy(b) }
            // A place in another Bible (a history place, a clipping of a Keepsake) is gone to after any notebook it reopens.
            s.onOpenBibleThen = { b, go -> openStudy(b); study?.let { n -> n.post { go(n) } } }
            show(s)
            s.pasting.takeShared()
        }
    }

    // CTRL-05: a stylus touching or hovering anywhere in the app means the hint is never needed.
    override fun dispatchTouchEvent(e: MotionEvent): Boolean { noteStylus(e); if (::graph.isInitialized) graph.backups.touched(); return DebugMode.touch(e) { super.dispatchTouchEvent(e) } }
    override fun dispatchGenericMotionEvent(e: MotionEvent): Boolean { noteStylus(e); if (::graph.isInitialized) graph.backups.touched(); DebugMode.hovers(e); return super.dispatchGenericMotionEvent(e) }

    private fun noteStylus(e: MotionEvent) {
        if (!::graph.isInitialized || graph.stylusHint.stylusUsed) return
        if (e.getToolType(0).let { it == MotionEvent.TOOL_TYPE_STYLUS || it == MotionEvent.TOOL_TYPE_ERASER }) graph.stylusHint.usedStylus()
    }

    override fun onStart() { super.onStart(); DebugMode.shown(this) }

    override fun onResume() {
        super.onResume()
        study?.pasting?.takeShared()
    }

    /** The book-creation workshop for a Bible draft (WU-17). */
    internal fun showBinding(draft: Book, firstLaunch: Boolean) {
        study?.remember(); study?.release(); study = null
        binding?.release()
        binding = BindingWorkshop(this, graph, draft, ::tryOut, firstLaunch,
            onBound = { if (isDestroyed) carryOn() else { openStudy(it); study?.bag?.finishCover(it) } },
            onLater = { BibleSetup.firstBible(graph)?.let(::openStudy) },
        ).also { show(it); it.requestApplyInsets() }
    }

    internal var notebookBinding: NotebookWorkshop? = null
    /** The workshop for changing a bound book, when open. */
    internal var change: BoundWorkshop<*>? = null
        private set

    /**
     * The book-creation workshop for a new notebook (WU-21): an unbound draft is picked up again,
     * else a new one starts with the defaults. Binding opens it full screen over [over], once its cover is done.
     */
    internal fun showNotebookBinding(over: Book) {
        val draft = graph.change { store ->
            NotebookShelf.drafts(store, over.bag).firstOrNull()
                ?: NotebookShelf.newDraft(store, over.bag, NotebookBinding(), System.currentTimeMillis(), Id::new)
        } ?: return
        study?.remember(); study?.release(); study = null
        notebookBinding = NotebookWorkshop(this, graph, draft, ::tryOut,
            onBound = { nb -> endNotebookBinding(); openStudy(over); study?.run { openNotebook(nb); bag.finishCover(nb) } },
            onLater = { endNotebookBinding(); openStudy(over) },
        ).also { show(it); it.requestApplyInsets() }
    }

    /** Changing a book that is bound (CREATE-12), and back to where it was opened from, over the Bible [over]. */
    internal fun showChange(book: Book, over: Book) {
        study?.remember(); study?.release(); study = null
        graph.onSaveThread { graph.saves.flush() }
        val done = { change?.release(); change = null; openStudy(over) }
        change = (if (book.kind == BookKind.NOTEBOOK) NotebookChange(this, graph, book, done) else BibleChange(this, graph, book, done)).also { show(it); it.requestApplyInsets() }
    }

    /** Opens [s] anew at the same place, unless what was just undone is not saved yet: it still shows the book as it was then. */
    private fun openAgain(s: StudyScreen) {
        if (study !== s) return
        s.remember()
        graph.onSaveThread { graph.saves.flush() }
        if (graph.saves.unsaved == 0) openStudy(s.bible)
    }

    private fun endNotebookBinding() { notebookBinding?.release(); notebookBinding = null }

    /** A binding workshop's sample in the real reader (CREATE-04), over the whole screen. */
    internal var trying: TryOutScreen? = null
        private set

    private fun tryOut(what: TrialDesk.Trying, closed: (Double?) -> Unit) = TryOutScreen(this, graph, what, ::pickPicture) { share ->
        trying?.let { (it.parent as? ViewGroup)?.removeView(it) }; trying = null
        StatusBarInk.icons(this, dark = !Ui.palette.dark)
        closed(share)
    }.also {
        trying = it
        addContentView(it, FrameLayout.LayoutParams(FrameLayout.LayoutParams.MATCH_PARENT, FrameLayout.LayoutParams.MATCH_PARENT))
        it.requestApplyInsets()
    }

    private fun pickPicture() = startActivityForResult(Intent(Intent.ACTION_OPEN_DOCUMENT).addCategory(Intent.CATEGORY_OPENABLE).setType("image/*"), REQUEST_PICTURE)

    /** What the first screen is doing or why a file was refused, under the sentence that always stays (TEXT-06). */
    internal var setupNotice: TextView? = null
        private set

    /** First launch (TEXT-06): what GumPaper is and the file it needs; [refusal] says why the last file was not used. */
    internal fun showSetup(refusal: String?) {
        val notice = Ui.title(this, "", 18f).apply { accessibilityLiveRegion = View.ACCESSIBILITY_LIVE_REGION_POLITE }
        setupNotice = notice
        val button = Ui.pill(this, "Choose file") {
            startActivityForResult(Intent(Intent.ACTION_OPEN_DOCUMENT).addCategory(Intent.CATEGORY_OPENABLE).setType("*/*"), REQUEST_PACKAGE)
        }
        val version = TextView(this).apply {
            typeface = Ui.font(context); text = "GumPaper ${BuildConfig.VERSION_NAME} (${BuildConfig.COMMIT})"; textSize = 12f; setTextColor(0x88000000.toInt()); gravity = Gravity.CENTER
        }
        show(LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL; gravity = Gravity.CENTER; setBackgroundColor(Ui.DESK)
            val gap = Ui.dp(context, 16f).toInt()
            setPadding(gap * 3, gap, gap * 3, gap)
            addView(Ui.title(context, "Welcome to GumPaper", 28f))
            addView(Ui.title(context, BibleSetup.WELCOME, 18f), LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT).apply { topMargin = gap })
            addView(notice, LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT).apply { topMargin = gap })
            addView(button, LinearLayout.LayoutParams(LinearLayout.LayoutParams.WRAP_CONTENT, LinearLayout.LayoutParams.WRAP_CONTENT).apply { topMargin = gap * 2 })
            // BACKUP-06: a new tablet, or a fresh install, starts from a backup instead.
            addView(Ui.pill(context, "Restore a backup") { showBackups(); backupView?.pickRestore() }, LinearLayout.LayoutParams(LinearLayout.LayoutParams.WRAP_CONTENT, LinearLayout.LayoutParams.WRAP_CONTENT).apply { topMargin = gap })
            addView(version, LinearLayout.LayoutParams(LinearLayout.LayoutParams.WRAP_CONTENT, LinearLayout.LayoutParams.WRAP_CONTENT).apply { topMargin = gap * 3 })
        })
        setupSays(refusal)
    }

    private fun setupSays(text: String?) {
        setupNotice?.let { it.text = text.orEmpty(); it.visibility = if (text == null) View.GONE else View.VISIBLE }
    }

    @Deprecated("Activity result API without AndroidX")
    override fun onActivityResult(requestCode: Int, resultCode: Int, data: Intent?) {
        super.onActivityResult(requestCode, resultCode, data)
        val uri = data?.data
        if (requestCode in BackupView.REQUESTS) { if (resultCode == RESULT_OK && uri != null) { showBackups(); backupView?.picked(requestCode, uri) }; return }
        if (requestCode == REQUEST_PICTURE) { if (resultCode == RESULT_OK && uri != null) trying?.takePicture(uri) ?: study?.pictures?.takePicture(uri); return }
        if (requestCode != REQUEST_PACKAGE || resultCode != RESULT_OK || uri == null) return
        importBible(uri)
    }

    /** Reads the chosen file, whatever its name (TEXT-06), and goes on to the binding workshop or says why not. */
    internal fun importBible(uri: Uri) {
        // SAVE-06: while storage is full, new imports are refused first.
        if (graph.saves.refuseImports) { setupSays("Storage is full, so nothing new can be imported until space is freed. Your writing is safe in memory and keeps retrying."); return }
        setupSays("Reading your Bible text file…")
        graph.saveHandler.post {
            val result = runCatching {
                val files = BibleSetup.readZip(contentResolver, uri)
                BibleSetup.importAndDraft(graph, files)
            }
            runOnUiThread {
                if (isDestroyed) { result.onSuccess { carryOn() }; return@runOnUiThread }
                result.onSuccess { showBinding(it, firstLaunch = true) }.onFailure {
                    Log.w("GumPaper", "Bible text file refused", it)
                    showSetup(BibleSetup.refusal(it))
                }
            }
        }
    }

    /** Long work ended after Android made this screen anew, for example for dark mode: the one in its place goes on from what is saved. */
    private fun carryOn() { latest.get()?.takeIf { !it.isDestroyed && it.study == null }?.openFirst() }

    override fun onPause() {
        super.onPause()
        study?.remember()
    }

    override fun onStop() {
        super.onStop()
        DebugMode.hidden(this)
        // Words still being typed are laid down, in case Android ends the app in the background.
        study?.lettering?.finishLetters()
        study?.bag?.workshop?.decorBoard?.finishTyping()
        // ANNO-16: backgrounding or locking, even briefly, ends the annotation.
        study?.notes?.clear(NoteFocus.Reason.BACKGROUND)
    }

    @Deprecated("Back handling without AndroidX")
    override fun onBackPressed() {
        if (closeBackups()) return
        // NAV-11 lives in the study screen; Back never exits, closes or backgrounds GumPaper (NAV-03).
        binding?.let { it.back(); return }
        notebookBinding?.let { it.back(); return }
        change?.let { it.back(); return }
        study?.back()
    }

    internal var backupView: BackupView? = null
        private set

    /** The backup card, over whatever is open (Section 15). */
    internal fun showBackups() {
        if (backupView != null) return
        study?.remember()
        backupView = BackupView(this, graph.backups, onClose = { closeBackups() }).also {
            addContentView(it, FrameLayout.LayoutParams(FrameLayout.LayoutParams.MATCH_PARENT, FrameLayout.LayoutParams.MATCH_PARENT))
            it.requestApplyInsets()
        }
    }

    private fun closeBackups(): Boolean {
        val v = backupView ?: return false
        backupView = null
        v.release(); (v.parent as? ViewGroup)?.removeView(v)
        return true
    }

    internal fun showNotOpening(e: Exception) = showMessage(if (SaveQueue.isStorageTrouble(e)) FULL else NOT_OPEN, "Try again") { recreate() }

    /** A whole-screen message, for errors that stop GumPaper opening (ENG-05). */
    private fun showMessage(text: String, button: String? = null, act: () -> Unit = {}) {
        setContentView(LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL; gravity = Gravity.CENTER; setBackgroundColor(Ui.DESK)
            val gap = Ui.dp(context, 16f).toInt()
            setPadding(gap * 4, gap, gap * 4, gap)
            addView(Ui.title(context, text, 18f))
            if (button != null) addView(Ui.pill(context, button, act), LinearLayout.LayoutParams(LinearLayout.LayoutParams.WRAP_CONTENT, LinearLayout.LayoutParams.WRAP_CONTENT).apply { topMargin = gap * 2 })
        })
    }

    /** SAVE-06: a persistent, non-blocking notice while saving fails; nothing when saving normally (SAVE-05). */
    internal val saveWarning by lazy { SaveWarning(this) }
    private val saveListener: (SaveStatus) -> Unit = { saveWarning.show(it) }

    /** Shows [v] with the save notice floating above it. */
    private fun show(v: View) {
        Watch.mark(What.SCREEN, v.javaClass.simpleName)
        // The study screen matches its paper from the first frame; every other screen has the theme's colours.
        StatusBarInk.icons(this, dark = !Ui.palette.dark)
        setContentView(v)
        (saveWarning.parent as? ViewGroup)?.removeView(saveWarning)
        addContentView(saveWarning, FrameLayout.LayoutParams(FrameLayout.LayoutParams.WRAP_CONTENT,
            FrameLayout.LayoutParams.WRAP_CONTENT, Gravity.TOP or Gravity.CENTER_HORIZONTAL).apply { topMargin = Ui.dp(this@MainActivity, 36f).toInt() })
        saveWarning.show(graph.saves.status)
        debugBadge()
    }

    private var badge: View? = null
    /** ENG-17: debug mode shows that it is on, above everything else here. */
    private fun debugBadge() {
        badge?.let { (it.parent as? ViewGroup)?.removeView(it) }; badge = null
        if (!DebugMode.on) return
        badge = DebugCard.badge(this).also { addContentView(it, it.layoutParams); it.requestApplyInsets() }
    }

    override fun onDestroy() {
        if (::graph.isInitialized) { graph.removeSaveListener(saveListener); if (latest.get() === this) { graph.onRefused = null; DebugMode.onChange = null } }
        study?.release(); study = null
        binding?.release(); binding = null
        endNotebookBinding()
        change?.release(); change = null
        closeBackups()
        super.onDestroy()
    }

    internal companion object {
        /** The activity on screen, or the last one that was. */
        private var latest = WeakReference<MainActivity>(null)
        const val FULL = "GumPaper can't open your bag, because the tablet's storage is full or can't be used just now. Nothing has been lost. Free some space on the tablet, then try again."
        const val NOT_OPEN = "GumPaper could not open your bag. Nothing has been deleted. Try again; if it keeps happening, restart the tablet."
        private const val REQUEST_PACKAGE = 1
        private const val REQUEST_PICTURE = 2
        /** The welcome of someone whose bag could not be opened any more. */
        const val SET_ASIDE = "Your bag was damaged and could not be opened. It is set aside on this tablet, not deleted. Restore your last backup to get your work back."
    }
}
