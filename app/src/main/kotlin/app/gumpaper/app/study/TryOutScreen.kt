package app.gumpaper.app.study

import android.annotation.SuppressLint
import android.content.Context
import android.net.Uri
import android.util.Log
import android.view.Gravity
import android.widget.FrameLayout
import android.widget.LinearLayout
import android.widget.TextView
import app.gumpaper.app.create.TryOut
import app.gumpaper.app.graph.AppGraph
import app.gumpaper.app.graph.TrialDesk
import app.gumpaper.app.ui.Ui
import app.gumpaper.core.nav.BackPriority
import kotlin.concurrent.thread

/**
 * "Try it full screen" (CREATE-04; Dillon, 2026-12-30: it should use the actual viewer). The sample
 * is bound for real in a copy of the bag ([TrialDesk]) and opened in the study screen itself, so
 * chapter pages, zoom, the magic margin, the pens and the bag all work as they will once it is
 * bound. The copy is thrown away on leaving.
 */
@SuppressLint("ViewConstructor")
class TryOutScreen(context: Context, private val own: AppGraph, private val what: TrialDesk.Trying, private val pickPicture: () -> Unit, private val closed: (Double?) -> Unit) : FrameLayout(context), TryOut {
    /** The reader, once the sample is bound. */
    var study: StudyScreen? = null
        private set
    private var desk: TrialDesk? = null
    private var gone = false
    /** Covers the workshop until the reader is there. */
    private val cover = Ui.title(context, "Opening your sample…", 20f).apply { setBackgroundColor(Ui.DESK); elevation = Ui.dp(context, 60f) }

    init {
        isClickable = true
        setBackgroundColor(Ui.DESK)
        addView(cover, LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.MATCH_PARENT))
        addWayBack()
        thread(name = "gumpaper-try-out") {
            val made = runCatching { TrialDesk.open(context, own, what) }.onFailure { Log.w("GumPaper", "the sample was not opened", it) }.getOrNull()
            // Not this view's own queue: that stands still once the view is gone, and the copy must go all the same.
            context.mainExecutor.execute { arrived(made) }
        }
    }

    private fun arrived(made: TrialDesk?) {
        if (gone) { made?.close(); return }
        if (made == null) { cover.text = "Your sample could not be opened just now. Your choices are kept."; return }
        desk = made
        study = StudyScreen(context, made.graph, made.bible).also { s ->
            s.pictures.onPickPicture = pickPicture
            addView(s, 0, LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.MATCH_PARENT))
            // Not a step to go back from: under a notebook's sample lies only the Bible it needs.
            made.notebook?.let { s.notebookOver.open(it, record = false) }
        }
        requestApplyInsets()
        // The reader lays out, turns to the sample's page and draws its first frame under the cover.
        post { post { openAt(); post { removeView(cover) } } }
    }

    /** Turns to the page that was open beside the options. */
    private fun openAt() {
        val reading = study?.reading ?: return; val (book, chapter) = what.at ?: return
        val i = reading.scrolls.indexOfFirst { it.bookId == book && (it.chapter ?: chapter) == chapter }
        // From its top, at the zoom that suits its lines: the sample holds no more of a book than what is shown.
        if (i > 0) reading.openBook(i, 0.0, zoom = 0f)
    }

    /** The way back to the options, over everything, with a word on what this is. */
    private fun addWayBack() {
        val gap = Ui.dp(context, 10f).toInt()
        val row = LinearLayout(context).apply { orientation = LinearLayout.HORIZONTAL; gravity = Gravity.CENTER_VERTICAL; elevation = Ui.dp(context, 61f) }
        row.addView(TextView(context).apply {
            typeface = Ui.font(context); textSize = 13.5f; setTextColor(Ui.INK); text = "Nothing you do here is kept"
            background = Ui.pill(context, "") {}.background; setPadding(gap * 3 / 2, gap, gap * 3 / 2, gap)
        }, LinearLayout.LayoutParams(LayoutParams.WRAP_CONTENT, LayoutParams.WRAP_CONTENT).apply { rightMargin = gap })
        row.addView(Ui.pill(context, "Back to the options") { close() })
        val side = if (Ui.leftHanded(context)) Gravity.START else Gravity.END
        addView(row, LayoutParams(LayoutParams.WRAP_CONTENT, LayoutParams.WRAP_CONTENT, Gravity.BOTTOM or side).apply { setMargins(gap * 2, gap * 2, gap * 2, gap * 2) })
        setOnApplyWindowInsetsListener { _, insets ->
            @Suppress("DEPRECATION") row.translationY = -insets.systemWindowInsetBottom.toFloat()
            insets
        }
    }

    override fun back() {
        val s = study ?: return close()
        // Closing the notebook itself is leaving: it is what is being tried.
        val atRest = s.backState() == AT_REST && !(s.notebook != null && s.notebookOver.fromContents)
        if (atRest) close() else s.back()
    }

    override fun close() {
        if (gone) return
        gone = true
        val share = study?.marginPanel?.openSplit
        study?.release(); study = null
        desk?.close(); desk = null
        closed(share)
    }

    /** A picture was chosen for the page being tried. */
    fun takePicture(uri: Uri) { study?.pictures?.takePicture(uri) }

    private companion object {
        /** Nothing open and nowhere to go back to. */
        val AT_REST = BackPriority.State()
    }
}
