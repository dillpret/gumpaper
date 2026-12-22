package app.gumpaper.app

import android.app.Activity
import android.content.Intent
import android.os.Bundle
import android.view.Gravity
import android.view.View
import android.widget.LinearLayout
import android.widget.TextView
import app.gumpaper.BuildConfig
import app.gumpaper.app.study.StudyScreen
import app.gumpaper.core.model.Book

/** Opens the default Bible, or the first-launch import when there is none yet. */
class MainActivity : Activity() {
    private lateinit var graph: AppGraph
    internal var study: StudyScreen? = null
        private set
    internal var binding: app.gumpaper.app.create.BindingWorkshop? = null
        private set

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        // UX-10: chrome follows the system light/dark setting (a change recreates the activity).
        Ui.applyTheme(this)
        window.decorView // makes the window's insets controller available
        @Suppress("DEPRECATION")
        if (android.os.Build.VERSION.SDK_INT >= 30) window.insetsController?.setSystemBarsAppearance(
            if (Ui.palette.dark) 0 else android.view.WindowInsetsController.APPEARANCE_LIGHT_STATUS_BARS or android.view.WindowInsetsController.APPEARANCE_LIGHT_NAVIGATION_BARS,
            android.view.WindowInsetsController.APPEARANCE_LIGHT_STATUS_BARS or android.view.WindowInsetsController.APPEARANCE_LIGHT_NAVIGATION_BARS)
        // Edge to edge on every Android version: the window is the whole screen and never
        // resizes when system bars or the taskbar appear. Jetpack Ink rebuilds its front buffer
        // when the ink view changes size, and a resize during a stroke can crash its render
        // thread (seen on the Android 14 emulator), so the ink view's size must stay put.
        @Suppress("DEPRECATION")
        if (android.os.Build.VERSION.SDK_INT >= 30) window.setDecorFitsSystemWindows(false)
        else window.decorView.systemUiVisibility = android.view.View.SYSTEM_UI_FLAG_LAYOUT_STABLE or
            android.view.View.SYSTEM_UI_FLAG_LAYOUT_FULLSCREEN or android.view.View.SYSTEM_UI_FLAG_LAYOUT_HIDE_NAVIGATION
        @Suppress("DEPRECATION") run {
            window.statusBarColor = android.graphics.Color.TRANSPARENT
            window.navigationBarColor = android.graphics.Color.TRANSPARENT
        }
        graph = try { AppGraph.get(this) } catch (e: app.gumpaper.store.NewerSchemaException) {
            // ENG-05: a file from a newer GumPaper is refused, never opened or changed.
            showMessage("Your GumPaper data was saved by a newer version of GumPaper (data version ${e.found}; this app reads up to ${e.supported}). " +
                "Nothing has been opened or changed. Install the newer GumPaper to carry on.")
            return
        }
        graph.addSaveListener(saveListener)
        val bible = BibleSetup.firstBible(graph)
        val draft = if (bible == null) BibleSetup.pendingDraft(graph) else null
        when {
            bible != null -> openStudy(bible)
            draft != null -> showBinding(draft, firstLaunch = true)
            else -> showSetup(null)
        }
    }

    internal fun openStudy(bible: Book) {
        binding?.release(); binding = null
        study?.release()
        graph.saveMeta(BibleSetup.LAST_KEY, bible.id.toString())
        study = StudyScreen(this, graph, bible).also { s ->
            s.onNewBible = { showBinding(BibleSetup.draftLike(graph, s.bible), firstLaunch = false) }
            s.onNewNotebook = { showNotebookBinding(s.bible) }
            s.onPickPicture = { startActivityForResult(Intent(Intent.ACTION_OPEN_DOCUMENT).addCategory(Intent.CATEGORY_OPENABLE).setType("image/*"), REQUEST_PICTURE) }
            s.onOpenBible = { b -> if (b.id != s.bible.id) openStudy(b) }
            // A place in another Bible (a history place, a clipping of a Keepsake) is gone to after any notebook it reopens.
            s.onOpenBibleThen = { b, go -> openStudy(b); study?.let { n -> n.post { go(n) } } }
            show(s)
            s.takeShared()
        }
    }

    // CTRL-05: a stylus touching or hovering anywhere in the app means the hint is never needed.
    override fun dispatchTouchEvent(e: android.view.MotionEvent): Boolean { noteStylus(e); return super.dispatchTouchEvent(e) }
    override fun dispatchGenericMotionEvent(e: android.view.MotionEvent): Boolean { noteStylus(e); return super.dispatchGenericMotionEvent(e) }

    private fun noteStylus(e: android.view.MotionEvent) {
        if (!::graph.isInitialized || graph.stylusHint.stylusUsed) return
        if (e.getToolType(0).let { it == android.view.MotionEvent.TOOL_TYPE_STYLUS || it == android.view.MotionEvent.TOOL_TYPE_ERASER }) graph.stylusHint.usedStylus()
    }

    override fun onResume() {
        super.onResume()
        study?.takeShared()
    }

    /** The book-creation workshop for a Bible draft (WU-17). */
    internal fun showBinding(draft: Book, firstLaunch: Boolean) {
        study?.remember(); study?.release(); study = null
        binding?.release()
        binding = app.gumpaper.app.create.BindingWorkshop(this, graph, draft, firstLaunch,
            onBound = { openStudy(it); study?.finishCover(it) },
            onLater = { BibleSetup.firstBible(graph)?.let(::openStudy) },
        ).also { show(it); it.requestApplyInsets() }
    }

    internal var notebookBinding: app.gumpaper.app.create.NotebookWorkshop? = null
        private set

    /**
     * The book-creation workshop for a new notebook (WU-21): an unbound draft is picked up again,
     * else a new one starts with the defaults. Binding opens it full screen over [over], once its cover is done.
     */
    internal fun showNotebookBinding(over: Book) {
        val draft = graph.onSaveThread { store ->
            app.gumpaper.store.NotebookShelf.drafts(store, over.bag).firstOrNull()
                ?: app.gumpaper.store.NotebookShelf.newDraft(store, over.bag, app.gumpaper.text.layout.NotebookBinding(), System.currentTimeMillis(), app.gumpaper.core.Id::new)
        }
        study?.remember(); study?.release(); study = null
        notebookBinding = app.gumpaper.app.create.NotebookWorkshop(this, graph, draft,
            onBound = { nb -> notebookBinding = null; openStudy(over); study?.run { openNotebook(nb); finishCover(nb) } },
            onLater = { notebookBinding = null; openStudy(over) },
        ).also { show(it); it.requestApplyInsets() }
    }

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
        val version = TextView(this).apply { typeface = app.gumpaper.app.Ui.font(context);
            text = "GumPaper ${BuildConfig.VERSION_NAME} (${BuildConfig.COMMIT})"; textSize = 12f; setTextColor(0x88000000.toInt()); gravity = Gravity.CENTER
        }
        show(LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL; gravity = Gravity.CENTER; setBackgroundColor(Ui.DESK)
            val gap = Ui.dp(context, 16f).toInt()
            setPadding(gap * 3, gap, gap * 3, gap)
            addView(Ui.title(context, "Welcome to GumPaper", 28f))
            addView(Ui.title(context, BibleSetup.WELCOME, 18f), LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT).apply { topMargin = gap })
            addView(notice, LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT).apply { topMargin = gap })
            addView(button, LinearLayout.LayoutParams(LinearLayout.LayoutParams.WRAP_CONTENT, LinearLayout.LayoutParams.WRAP_CONTENT).apply { topMargin = gap * 2 })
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
        if (requestCode == REQUEST_PICTURE) { if (resultCode == RESULT_OK && uri != null) study?.takePicture(uri); return }
        if (requestCode != REQUEST_PACKAGE || resultCode != RESULT_OK || uri == null) return
        importBible(uri)
    }

    /** Reads the chosen file, whatever its name (TEXT-06), and goes on to the binding workshop or says why not. */
    internal fun importBible(uri: android.net.Uri) {
        // SAVE-06: while storage is full, new imports are refused first.
        if (graph.saves.refuseImports) { setupSays("Storage is full, so nothing new can be imported until space is freed. Your writing is safe in memory and keeps retrying."); return }
        setupSays("Reading your Bible text file…")
        graph.saveHandler.post {
            val result = runCatching {
                val files = BibleSetup.readZip(contentResolver, uri)
                BibleSetup.importAndDraft(graph, files)
            }
            runOnUiThread {
                result.onSuccess { showBinding(it, firstLaunch = true) }.onFailure {
                    android.util.Log.w("GumPaper", "Bible text file refused", it)
                    showSetup(BibleSetup.refusal(it))
                }
            }
        }
    }

    override fun onPause() {
        super.onPause()
        study?.remember()
    }

    override fun onStop() {
        super.onStop()
        // Words still being typed are laid down, in case Android ends the app in the background.
        study?.finishLetters()
        study?.workshop?.decorBoard?.finishTyping()
        // ANNO-16: backgrounding or locking, even briefly, ends the annotation.
        study?.notes?.clear(app.gumpaper.core.notes.NoteFocus.Reason.BACKGROUND)
    }

    @Deprecated("Back handling without AndroidX")
    override fun onBackPressed() {
        // NAV-11 lives in the study screen; Back never exits, closes or backgrounds GumPaper (NAV-03).
        binding?.let { it.back(); return }
        notebookBinding?.let { it.back(); return }
        study?.back()
    }

    /** A whole-screen message, for errors that stop GumPaper opening (ENG-05). */
    private fun showMessage(text: String) {
        setContentView(LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL; gravity = Gravity.CENTER; setBackgroundColor(Ui.DESK)
            val gap = Ui.dp(context, 16f).toInt()
            setPadding(gap * 4, gap, gap * 4, gap)
            addView(Ui.title(context, text, 18f))
        })
    }

    /** SAVE-06: a persistent, non-blocking notice while saving fails; nothing when saving normally (SAVE-05). */
    internal val saveWarning by lazy { SaveWarning(this) }
    private val saveListener: (app.gumpaper.store.SaveStatus) -> Unit = { saveWarning.show(it) }

    /** Shows [v] with the save notice floating above it. */
    private fun show(v: View) {
        // The study screen matches its paper from the first frame; every other screen has the theme's colours.
        StatusBarInk.icons(this, dark = !Ui.palette.dark)
        setContentView(v)
        (saveWarning.parent as? android.view.ViewGroup)?.removeView(saveWarning)
        addContentView(saveWarning, android.widget.FrameLayout.LayoutParams(android.widget.FrameLayout.LayoutParams.WRAP_CONTENT,
            android.widget.FrameLayout.LayoutParams.WRAP_CONTENT, Gravity.TOP or Gravity.CENTER_HORIZONTAL).apply { topMargin = Ui.dp(this@MainActivity, 36f).toInt() })
        saveWarning.show(graph.saves.status)
    }

    override fun onDestroy() {
        if (::graph.isInitialized) graph.removeSaveListener(saveListener)
        study?.release(); study = null
        binding?.release(); binding = null
        super.onDestroy()
    }

    private companion object { const val REQUEST_PACKAGE = 1; const val REQUEST_PICTURE = 2 }
}
