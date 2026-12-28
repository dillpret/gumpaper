package app.gumpaper.app.export

import android.content.Context
import android.graphics.drawable.GradientDrawable
import android.util.Log
import android.view.Gravity
import android.widget.FrameLayout
import android.widget.LinearLayout
import android.widget.TextView
import app.gumpaper.app.ui.IconDrawable
import app.gumpaper.app.ui.Ui
import app.gumpaper.core.export.ExportPlan
import app.gumpaper.core.export.ExportPlan.Format
import app.gumpaper.store.SaveQueue
import java.io.File
import java.util.concurrent.Executors

/**
 * The share card (EXPORT-01): which pages (this one, a range, or all, for a paged notebook) and
 * whether as one PDF or as pictures, then the Android share sheet. Exporting runs off the UI
 * thread; the card says what it is doing and closes when the share sheet opens.
 *
 * [pages] is the number of pages to choose from, or 0 when there is nothing to choose (a note,
 * a continuous canvas); [current] counts from 1. [export] writes the files for the chosen pages
 * and format on a worker thread.
 */
class ExportCard(
    context: Context,
    title: String,
    private val pages: Int,
    private val current: Int,
    private val export: (IntRange, Format, Boolean, ExportPlan.Quality) -> List<File>,
    private val onClose: () -> Unit,
    /** What is counted: "page", or "chapter" for a Bible (EXPORT-04). */
    private val unit: String = "page",
    /** An extra choice shown as an on/off pill, on to begin with (a Bible's "With margin notes"), or null. */
    private val option: String? = null,
    /** Whether the pages chosen hold photos: then their quality is a choice (EXPORT-03). */
    private val hasPhotos: (IntRange, Boolean) -> Boolean = { _, _ -> false },
) : FrameLayout(context) {
    private enum class Which { THIS, RANGE, ALL }

    private val gap = Ui.dp(context, 12f).toInt()
    private var which = Which.THIS
    private var format = Format.PDF
    private var from = current.coerceIn(1, pages.coerceAtLeast(1))
    private var to = from
    private val worker = Executors.newSingleThreadExecutor { r -> Ui.worker("gumpaper-export", r) }
    @Volatile private var closed = false

    /** EXPORT-04 (owner, 2026-12-22): a chapter brings its margin notes unless they are turned off. */
    private var optionOn = option != null
    private var quality = ExportPlan.Quality.PRINT
    private val thisPill = Ui.pill(context, "This $unit ($current)") { which = Which.THIS; refresh() }
    private val rangePill = Ui.pill(context, "Choose ${unit}s") { which = Which.RANGE; refresh() }
    private val allPill = Ui.pill(context, "All $pages ${unit}s") { which = Which.ALL; refresh() }
    private val optionPill = option?.let { Ui.pill(context, it) { optionOn = !optionOn; refresh() } }
    private val rangeRow = LinearLayout(context).apply { orientation = LinearLayout.HORIZONTAL; gravity = Gravity.CENTER_VERTICAL }
    private val fromText = number(); private val toText = number()
    private val pdfPill = Ui.pill(context, "PDF") { format = Format.PDF; refresh() }
    private val pngPill = Ui.pill(context, "Pictures (PNG)") { format = Format.PNG; refresh() }
    private val printPill = Ui.pill(context, "For printing") { quality = ExportPlan.Quality.PRINT; refresh() }
    private val smallPill = Ui.pill(context, "For sending") { quality = ExportPlan.Quality.SHARE; refresh() }
    private val photoRow = LinearLayout(context).apply { orientation = LinearLayout.VERTICAL }
    private val about = text(14f, 0.75f)
    private val status = text(14f, 0.85f)
    private val share = Ui.iconTextPill(context, IconDrawable.Icon.SHARE, "Share") { go() }

    init {
        setBackgroundColor(0x66000000)
        isClickable = true
        setOnClickListener { if (share.isEnabled) close() }
        val card = LinearLayout(context).apply {
            orientation = LinearLayout.VERTICAL; isClickable = true
            background = GradientDrawable().apply { cornerRadius = Ui.dp(context, 18f); setColor(Ui.CARD) }
            setPadding(gap * 2, gap * 2, gap * 2, gap * 2)
            elevation = Ui.dp(context, 8f)
        }
        card.addView(Ui.title(context, title, 22f).apply { gravity = Gravity.START })
        if (pages > 1) {
            card.addView(heading(unit.replaceFirstChar { it.uppercase() } + "s"))
            card.addView(row(thisPill, rangePill, allPill))
            rangeRow.addView(text(15f, 0.9f).apply { text = "From" })
            rangeRow.addView(Ui.pill(context, "−") { from = (from - 1).coerceAtLeast(1); refresh() }, lp(left = gap / 2))
            rangeRow.addView(fromText)
            rangeRow.addView(Ui.pill(context, "+") { from = (from + 1).coerceAtMost(pages); if (to < from) to = from; refresh() })
            rangeRow.addView(text(15f, 0.9f).apply { text = "to" }, lp(left = gap))
            rangeRow.addView(Ui.pill(context, "−") { to = (to - 1).coerceAtLeast(1); if (from > to) from = to; refresh() }, lp(left = gap / 2))
            rangeRow.addView(toText)
            rangeRow.addView(Ui.pill(context, "+") { to = (to + 1).coerceAtMost(pages); refresh() })
            card.addView(rangeRow, LinearLayout.LayoutParams(LayoutParams.WRAP_CONTENT, LayoutParams.WRAP_CONTENT).apply { topMargin = gap })
        }
        optionPill?.let { card.addView(it, LinearLayout.LayoutParams(LayoutParams.WRAP_CONTENT, LayoutParams.WRAP_CONTENT).apply { topMargin = gap * 2 }) }
        card.addView(heading("As"))
        card.addView(row(pdfPill, pngPill))
        photoRow.addView(heading("Photos")); photoRow.addView(row(printPill, smallPill))
        card.addView(photoRow)
        card.addView(about, LinearLayout.LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.WRAP_CONTENT).apply { topMargin = gap })
        val foot = LinearLayout(context).apply { orientation = LinearLayout.HORIZONTAL; gravity = Gravity.CENTER_VERTICAL }
        foot.addView(status, LinearLayout.LayoutParams(0, LayoutParams.WRAP_CONTENT, 1f))
        foot.addView(Ui.closePill(context) { close() })
        foot.addView(share, lp(left = gap))
        card.addView(foot, LinearLayout.LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.WRAP_CONTENT).apply { topMargin = gap * 2 })
        addView(card, LayoutParams(Ui.dp(context, 520f).toInt(), LayoutParams.WRAP_CONTENT, Gravity.CENTER))
        refresh()
    }

    private fun lp(left: Int = 0) = LinearLayout.LayoutParams(LayoutParams.WRAP_CONTENT, LayoutParams.WRAP_CONTENT).apply { leftMargin = left }
    private fun text(sp: Float, alpha: Float) = TextView(context).apply { typeface = Ui.font(context); textSize = sp; setTextColor(Ui.INK); this.alpha = alpha }
    private fun number() = text(17f, 1f).apply { gravity = Gravity.CENTER; minWidth = Ui.dp(context, 44f).toInt() }
    private fun heading(t: String) = text(15f, 0.7f).apply { text = t; setPadding(0, gap * 2, 0, gap / 2) }
    private fun row(vararg pills: TextView) = LinearLayout(context).apply {
        orientation = LinearLayout.HORIZONTAL
        pills.forEachIndexed { i, p -> addView(p, lp(left = if (i == 0) 0 else gap)) }
    }

    /** The pages chosen, counting from 1. */
    val range: IntRange get() = when {
        pages <= 1 -> 1..1
        which == Which.THIS -> current..current
        which == Which.ALL -> 1..pages
        else -> ExportPlan.clampRange(from, to, pages)
    }

    private fun refresh() {
        Ui.selected(thisPill, which == Which.THIS); Ui.selected(rangePill, which == Which.RANGE); Ui.selected(allPill, which == Which.ALL)
        optionPill?.let { Ui.selected(it, optionOn); it.text = (if (optionOn) "✓ " else "") + option }
        Ui.selected(pdfPill, format == Format.PDF); Ui.selected(pngPill, format == Format.PNG)
        rangeRow.visibility = if (which == Which.RANGE) VISIBLE else GONE
        fromText.text = from.toString(); toText.text = to.toString()
        Ui.selected(printPill, quality == ExportPlan.Quality.PRINT); Ui.selected(smallPill, quality == ExportPlan.Quality.SHARE)
        val photos = hasPhotos(range, optionOn)
        photoRow.visibility = if (photos) VISIBLE else GONE
        val n = range.count()
        about.text = when (format) {
            Format.PDF -> if (n > 1) "One PDF with $n ${unit}s. Writing stays sharp at any size and prints well." else "A PDF. Writing stays sharp at any size and prints well."
            Format.PNG -> if (unit != "page") "Pictures at print quality, one for each page of the PDF." else if (n > 1) "$n pictures, one for each page, at print quality." else "A picture at print quality, ready for messages and photos."
        } + if (!photos) "" else if (quality == ExportPlan.Quality.PRINT) " Photos are as sharp as they are kept, so the file is larger."
            else if (format == Format.PDF) " Photos are made smaller, so the file is quick to send." else " Made half the size, so it is quick to send."
    }

    /** For tests: choose pages [first]..[last] and a format without tapping. */
    fun choose(first: Int, last: Int, f: Format, withOption: Boolean = false, photos: ExportPlan.Quality = ExportPlan.Quality.PRINT) {
        optionOn = withOption; quality = photos
        which = if (first == 1 && last == pages) Which.ALL else if (first == last && first == current) Which.THIS else Which.RANGE
        from = first; to = last; format = f; refresh()
    }

    /** Called with the written files instead of opening the share sheet (tests). */
    var onWritten: ((List<File>) -> Unit)? = null

    internal fun go() {
        val r = range; val f = format; val o = optionOn; val q = if (hasPhotos(r, o)) quality else ExportPlan.Quality.PRINT
        share.isEnabled = false; share.alpha = 0.5f
        status.text = if (r.count() > 1) "Preparing ${r.count()} pages…" else "Preparing…"
        worker.execute {
            val result = runCatching { export(r, f, o, q) }
            post {
                if (closed) return@post
                result.onSuccess { files ->
                    val hook = onWritten
                    if (hook != null) hook(files)
                    else context.startActivity(Exporter.shareIntent(context, files, f))
                    close()
                }.onFailure(::failed)
            }
        }
    }

    private fun failed(e: Throwable) {
        Log.w("GumPaper", "export failed", e)
        share.isEnabled = true; share.alpha = 1f
        status.text = if (SaveQueue.isDiskFull(e)) "There is no room on the tablet for this export. Free some space, then try again."
            else "That didn't work. Nothing was changed; try again."
    }

    private fun close() {
        if (closed) return
        closed = true
        worker.shutdown()
        onClose()
    }
}
