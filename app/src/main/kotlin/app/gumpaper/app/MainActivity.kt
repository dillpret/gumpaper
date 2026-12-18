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
        graph = AppGraph.get(this)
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
            s.onOpenBible = { b -> if (b.id != s.bible.id) openStudy(b) }
            setContentView(s)
        }
    }

    /** The book-creation workshop for a Bible draft (WU-17). */
    internal fun showBinding(draft: Book, firstLaunch: Boolean) {
        study?.remember(); study?.release(); study = null
        binding?.release()
        binding = app.gumpaper.app.create.BindingWorkshop(this, graph, draft, firstLaunch,
            onBound = { openStudy(it) },
            onLater = { BibleSetup.firstBible(graph)?.let(::openStudy) },
        ).also { setContentView(it); it.requestApplyInsets() }
    }

    private fun showSetup(message: String?) {
        val status = Ui.title(this, message ?: "Choose the Bible text package (esv-2016.zip) to set up your Bible.", 18f)
        val button = Ui.pill(this, "Choose package") {
            startActivityForResult(Intent(Intent.ACTION_OPEN_DOCUMENT).addCategory(Intent.CATEGORY_OPENABLE).setType("*/*"), REQUEST_PACKAGE)
        }
        val version = TextView(this).apply { typeface = app.gumpaper.app.Ui.font(context);
            text = "GumPaper ${BuildConfig.VERSION_NAME} (${BuildConfig.COMMIT})"; textSize = 12f; setTextColor(0x88000000.toInt()); gravity = Gravity.CENTER
        }
        setContentView(LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL; gravity = Gravity.CENTER; setBackgroundColor(Ui.DESK)
            val gap = Ui.dp(context, 16f).toInt()
            setPadding(gap * 3, gap, gap * 3, gap)
            addView(Ui.title(context, "Welcome to GumPaper", 28f))
            addView(status, LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT).apply { topMargin = gap })
            addView(button, LinearLayout.LayoutParams(LinearLayout.LayoutParams.WRAP_CONTENT, LinearLayout.LayoutParams.WRAP_CONTENT).apply { topMargin = gap * 2 })
            addView(version, LinearLayout.LayoutParams(LinearLayout.LayoutParams.WRAP_CONTENT, LinearLayout.LayoutParams.WRAP_CONTENT).apply { topMargin = gap * 3 })
            tag = status
        })
    }

    @Deprecated("Activity result API without AndroidX")
    override fun onActivityResult(requestCode: Int, resultCode: Int, data: Intent?) {
        super.onActivityResult(requestCode, resultCode, data)
        val uri = data?.data
        if (requestCode != REQUEST_PACKAGE || resultCode != RESULT_OK || uri == null) return
        val status = (window.decorView.findViewById<View>(android.R.id.content) as android.view.ViewGroup).getChildAt(0).tag as? TextView
        status?.text = "Reading the package…"
        graph.saveHandler.post {
            val result = runCatching {
                val files = BibleSetup.readZip(contentResolver, uri)
                BibleSetup.importAndDraft(graph, files)
            }
            runOnUiThread {
                result.onSuccess { showBinding(it, firstLaunch = true) }.onFailure { showSetup("That package could not be used: ${it.message}") }
            }
        }
    }

    override fun onPause() {
        super.onPause()
        study?.remember()
    }

    override fun onStop() {
        super.onStop()
        // ANNO-16: backgrounding or locking, even briefly, ends the annotation.
        study?.notes?.clear(app.gumpaper.core.notes.NoteFocus.Reason.BACKGROUND)
    }

    @Deprecated("Back handling without AndroidX")
    override fun onBackPressed() {
        // NAV-11 lives in the study screen; Back never exits, closes or backgrounds GumPaper (NAV-03).
        binding?.let { it.back(); return }
        study?.back()
    }

    override fun onDestroy() {
        study?.release(); study = null
        binding?.release(); binding = null
        super.onDestroy()
    }

    private companion object { const val REQUEST_PACKAGE = 1 }
}
