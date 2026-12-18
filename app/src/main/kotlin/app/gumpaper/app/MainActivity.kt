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

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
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
        if (bible != null) openStudy(bible) else showSetup(null)
    }

    private fun openStudy(bible: Book) {
        study?.release()
        study = StudyScreen(this, graph, bible).also { setContentView(it) }
    }

    private fun showSetup(message: String?) {
        val status = Ui.title(this, message ?: "Choose the Bible text package (esv-2016.zip) to set up your Bible.", 18f)
        val button = Ui.pill(this, "Choose package") {
            startActivityForResult(Intent(Intent.ACTION_OPEN_DOCUMENT).addCategory(Intent.CATEGORY_OPENABLE).setType("*/*"), REQUEST_PACKAGE)
        }
        val version = TextView(this).apply {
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
                BibleSetup.importAndBind(graph, files) { done, total -> runOnUiThread { status?.text = "Setting the type: book $done of $total" } }
            }
            runOnUiThread {
                result.onSuccess { openStudy(it) }.onFailure { showSetup("That package could not be used: ${it.message}") }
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
        if (study?.closePicker() == true) return
        if (study?.backInWorkshop() == true) return
        // The open bag closes on Back like a tap outside (BAG-08).
        if (study?.closeBag() == true) return
        // NAV-11: Back first ends the annotation (or cancels an armed one).
        study?.notes?.let { if (it.state != app.gumpaper.core.notes.NoteFocus.State.Idle) { it.clear(app.gumpaper.core.notes.NoteFocus.Reason.BACK); return } }
        @Suppress("DEPRECATION") super.onBackPressed()
    }

    override fun onDestroy() {
        study?.release(); study = null
        super.onDestroy()
    }

    private companion object { const val REQUEST_PACKAGE = 1 }
}
