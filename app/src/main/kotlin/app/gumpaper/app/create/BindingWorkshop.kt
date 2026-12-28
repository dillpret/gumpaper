package app.gumpaper.app.create

import android.app.Activity
import android.app.AlertDialog
import android.content.Context
import android.content.res.Configuration
import android.graphics.BlurMaskFilter
import android.graphics.Canvas
import android.graphics.DashPathEffect
import android.graphics.Paint
import android.graphics.Path
import android.graphics.RectF
import android.graphics.Typeface
import android.graphics.drawable.GradientDrawable
import android.graphics.drawable.InsetDrawable
import android.text.StaticLayout
import android.text.TextPaint
import android.text.TextUtils
import android.os.Handler
import android.os.Looper
import android.util.Log
import android.view.Gravity
import android.view.HapticFeedbackConstants
import android.view.MotionEvent
import android.view.View
import android.view.ViewConfiguration
import android.widget.FrameLayout
import android.widget.HorizontalScrollView
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.SeekBar
import android.widget.Switch
import android.widget.TextView
import app.gumpaper.app.AppGraph
import app.gumpaper.app.HelpDot
import app.gumpaper.app.IconDrawable
import app.gumpaper.app.Ui
import app.gumpaper.app.surface.BuildInTurn
import app.gumpaper.core.Id
import app.gumpaper.core.finiteDouble
import app.gumpaper.core.model.Book
import app.gumpaper.ink.text.PaintMeasurer
import app.gumpaper.ink.text.PaperTexture
import app.gumpaper.store.BibleShelf
import app.gumpaper.store.PendingWrite
import app.gumpaper.store.SaveQueue
import app.gumpaper.store.StarterBag
import app.gumpaper.text.layout.BibleBinding
import app.gumpaper.text.layout.BundledFonts
import app.gumpaper.text.layout.FontRef
import app.gumpaper.text.layout.FrozenLayout
import app.gumpaper.text.layout.Markers
import java.util.concurrent.Executors
import kotlin.math.abs
import kotlin.math.hypot
import kotlin.math.max
import kotlin.math.min
import kotlin.math.roundToInt

/**
 * The book-creation workshop for a Bible (WU-17, CREATE-01 to CREATE-08). Options on the left,
 * an actual-size live sample page with its magic margin on the right that updates as each
 * option changes and always shows every toggled feature (CREATE-04). Every change is saved to
 * the draft at once (CREATE-03); Bind asks first and then freezes the layout (CREATE-05).
 */
class BindingWorkshop(
    context: Context,
    private val graph: AppGraph,
    val draft: Book,
    /** First launch: there is no Bible yet, so "Not now" is not offered and one tap binds (CREATE-01). */
    private val firstLaunch: Boolean,
    private val onBound: (Book) -> Unit,
    private val onLater: () -> Unit,
) : FrameLayout(context) {
    var binding: BibleBinding = BibleShelf.binding(graph.reader, draft.id) ?: BibleBinding()
        private set
    private var changed = false
    /** The sample and how it is drawn, shared by the sample beside the options and the full-screen try-out. */
    val art = SampleArt(context, graph, draft)

    /**
     * The magic margin's share of the screen in the sample (owner, 2026-12-19: show the margin at
     * the width it really takes, and let it be resized). Starts where the reader last left it.
     */
    internal var marginShare: Double = run {
        val portrait = resources.configuration.orientation == Configuration.ORIENTATION_PORTRAIT
        val saved = runCatching { graph.reader.meta("study.split." + if (portrait) "portrait" else "landscape") }.getOrNull()?.split(',')?.getOrNull(0)?.finiteDouble()
        (saved ?: if (portrait) 0.5 else 2.0 / 3).coerceIn(MIN_SHARE, MAX_SHARE)
    }
        set(v) { field = v.coerceIn(MIN_SHARE, MAX_SHARE); preview.invalidate(); tryOut?.board?.invalidate() }

    /** Test writing on the sample page, in spread millimetres, shared by both views; never saved. */
    private val strokes = ArrayList<Path>()
    private val inkPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.STROKE; strokeCap = Paint.Cap.ROUND; strokeJoin = Paint.Join.ROUND; strokeWidth = 0.5f }

    val preview = Preview()
    private val options = LinearLayout(context).apply { orientation = LinearLayout.VERTICAL }
    private val inTurn = BuildInTurn(options, atOnce = 2)
    private val scroll = ScrollView(context).apply { addView(options); isVerticalScrollBarEnabled = true }
    private val gap = Ui.dp(context, 10f).toInt()
    private val refreshers = ArrayList<() -> Unit>()
    private var busy: TextView? = null

    /** Fixed at the bottom of the options, always in reach (owner, 2026-12-18). */
    private val bindPill: TextView
    private val wipePill: TextView
    private val sizePill: TextView

    init {
        isClickable = true
        setBackgroundColor(Ui.DESK)
        val row = LinearLayout(context).apply { orientation = LinearLayout.HORIZONTAL }
        // Left: a heading, the options under text headings with "?" help, and Bind at the bottom.
        val column = LinearLayout(context).apply { orientation = LinearLayout.VERTICAL }
        column.background = GradientDrawable().apply { setColor(Ui.CARD and 0x00FFFFFF or 0xF7000000.toInt()) }
        column.addView(TextView(context).apply {
            typeface = Ui.font(context); textSize = 22f; setTextColor(Ui.INK)
            text = if (firstLaunch) "Your first Bible" else "Bind a Bible"
            setPadding(gap * 2, gap * 2, gap * 2, 0)
        })
        column.addView(TextView(context).apply {
            typeface = Ui.font(context); textSize = 14f; setTextColor(Ui.INK); alpha = 0.72f
            text = "Choose how it is printed. The sample page shows every change. Once bound, the paper and layout stay as they are, so take your time; covers can still be decorated later."
            setPadding(gap * 2, gap / 2, gap * 2, gap)
        })
        column.addView(lookRow(), LinearLayout.LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.WRAP_CONTENT))
        column.addView(View(context).apply { setBackgroundColor(Ui.palette.line) }, LinearLayout.LayoutParams(LayoutParams.MATCH_PARENT, Ui.dp(context, 1.5f).toInt()))
        column.addView(scroll, LinearLayout.LayoutParams(LayoutParams.MATCH_PARENT, 0, 1f))
        column.addView(View(context).apply { setBackgroundColor(Ui.palette.line) }, LinearLayout.LayoutParams(LayoutParams.MATCH_PARENT, Ui.dp(context, 1.5f).toInt()))
        val actions = LinearLayout(context).apply { orientation = LinearLayout.HORIZONTAL; gravity = Gravity.CENTER_VERTICAL or Gravity.END; setPadding(gap * 2, gap, gap * 2, gap) }
        if (!firstLaunch) actions.addView(Ui.notNowPill(context) { saveAndLeave() }, LinearLayout.LayoutParams(LayoutParams.WRAP_CONTENT, LayoutParams.WRAP_CONTENT).apply { rightMargin = gap })
        bindPill = Ui.pill(context, "Bind this Bible") { confirmBind() }.also {
            // The one main action, filled so it never reads as disabled.
            it.background = GradientDrawable().apply { cornerRadius = Ui.dp(context, 16f); setColor(Ui.ACCENT) }
            it.setTextColor(if (Ui.palette.dark) Ui.palette.desk else 0xFFFFFFFF.toInt())
            it.typeface = Typeface.create(Ui.font(context), Typeface.BOLD)
        }
        actions.addView(bindPill)
        column.addView(actions, LinearLayout.LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.WRAP_CONTENT))
        row.addView(column, LinearLayout.LayoutParams(0, LayoutParams.MATCH_PARENT, 0.36f))
        // Right: the sample page and its magic margin, with the cover seen closed above it.
        val box = FrameLayout(context)
        box.addView(preview, LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.MATCH_PARENT))
        val bar = LinearLayout(context).apply { orientation = LinearLayout.HORIZONTAL; gravity = Gravity.CENTER_VERTICAL; setPadding(gap * 2, gap, gap * 2, 0) }
        sizePill = Ui.pill(context, "") { showActualSize(!preview.actualSize) }
        bar.addView(sizePill)
        bar.addView(Ui.pill(context, "Try it full screen") { showTryOut(true) }, LinearLayout.LayoutParams(LayoutParams.WRAP_CONTENT, LayoutParams.WRAP_CONTENT).apply { leftMargin = gap })
        wipePill = Ui.pill(context, "Wipe the test writing") { preview.wipe() }
        wipePill.setCompoundDrawablesRelativeWithIntrinsicBounds(IconDrawable(IconDrawable.Icon.SPONGE, Ui.dp(context, 22f).toInt()), null, null, null)
        wipePill.compoundDrawablePadding = gap / 2
        wipePill.visibility = View.GONE
        bar.addView(wipePill, LinearLayout.LayoutParams(LayoutParams.WRAP_CONTENT, LayoutParams.WRAP_CONTENT).apply { leftMargin = gap })
        box.addView(bar, LayoutParams(LayoutParams.WRAP_CONTENT, LayoutParams.WRAP_CONTENT, Gravity.TOP or Gravity.START))
        row.addView(box, LinearLayout.LayoutParams(0, LayoutParams.MATCH_PARENT, 0.64f))
        addView(row, LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.MATCH_PARENT))
        buildOptions()
        refreshSizePill()
        setOnApplyWindowInsetsListener { v, insets -> @Suppress("DEPRECATION") v.setPadding(insets.systemWindowInsetLeft, insets.systemWindowInsetTop, insets.systemWindowInsetRight, insets.systemWindowInsetBottom); insets }
        preview.retypeset()
    }


    /** Opens the "?" help of option [name] and scrolls it into view (for checks and screenshots). */
    internal fun openHelp(name: String) {
        inTurn.finish()
        for (i in 0 until options.childCount) {
            val row = options.getChildAt(i) as? LinearLayout ?: continue
            for (j in 0 until row.childCount) {
                val dot = row.getChildAt(j)
                if (dot is HelpDot && dot.contentDescription == "What is $name?") { dot.performClick(); scroll.post { scroll.smoothScrollTo(0, (row.top - gap * 4).coerceAtLeast(0)) }; return }
            }
        }
    }

    /**
     * Light or dark, at the top of the options where it can be flipped at any time (owner,
     * 2026-12-19). It only sets the paper and print colours, which can all still be changed and
     * mixed; on first launch it also sets the app's own colours and, at binding, the starter pens.
     */
    private fun lookRow(): LinearLayout {
        val col = LinearLayout(context).apply { orientation = LinearLayout.VERTICAL; setPadding(gap * 2, 0, gap * 2, gap) }
        col.addView(TextView(context).apply { typeface = Ui.font(context); textSize = 15.5f; setTextColor(Ui.INK); text = "Light or dark" })
        val row = LinearLayout(context).apply { orientation = LinearLayout.HORIZONTAL; gravity = Gravity.CENTER_VERTICAL }
        val chips = listOf(false to "Light", true to "Dark").map { (night, caption) ->
            val chip = LinearLayout(context).apply {
                orientation = LinearLayout.HORIZONTAL; gravity = Gravity.CENTER_VERTICAL
                setPadding(gap, gap / 2, gap * 3 / 2, gap / 2)
                contentDescription = "$caption look"
                background = GradientDrawable().apply { cornerRadius = Ui.dp(context, 14f); setColor(Ui.palette.pill) }
                isClickable = true
                setOnClickListener { chooseLook(night) }
                addView(LookSwatch(night), LinearLayout.LayoutParams(Ui.dp(context, 44f).toInt(), Ui.dp(context, 36f).toInt()))
                addView(TextView(context).apply { typeface = Ui.font(context); textSize = 15f; setTextColor(Ui.INK); text = caption; setPadding(gap, 0, 0, 0) })
            }
            row.addView(chip, LinearLayout.LayoutParams(LayoutParams.WRAP_CONTENT, Ui.dp(context, 52f).toInt()).apply { rightMargin = gap })
            night to chip
        }
        col.addView(row, LinearLayout.LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.WRAP_CONTENT).apply { topMargin = gap / 2 })
        col.addView(TextView(context).apply {
            typeface = Ui.font(context); textSize = 13.5f; setTextColor(Ui.INK); alpha = 0.72f
            text = if (firstLaunch) "A starting point for the paper, the print, the app's own colours and your starter pens. Every colour can still be changed, mixed and matched."
                else "A starting point for the paper and print. Every colour below can still be changed, mixed and matched."
            setPadding(0, gap / 2, 0, 0)
        })
        val refresh = { chips.forEach { (night, c) -> val on = binding.night == night; (c.background as GradientDrawable).setStroke(Ui.dp(context, if (on) 2.5f else 1f).toInt(), if (on) Ui.ACCENT else Ui.palette.line); c.isSelected = on } }
        refreshers += refresh; refresh()
        return col
    }

    /** Picks the light or dark look; on first launch the app's own colours follow at once. */
    internal fun chooseLook(night: Boolean) {
        change { it.withLook(night) }
        if (!firstLaunch) return
        Ui.setThemeChoice(context, if (night) Ui.ThemeChoice.DARK else Ui.ThemeChoice.LIGHT)
        // Recreated once the draft is saved, so the workshop comes back as it was in the new colours.
        if (Ui.palette.dark != night) graph.saveHandler.post { post { (context as? Activity)?.recreate() } }
    }

    /** A scrap of page in the light or dark look: paper, a few lines of print, a margin strip. */
    inner class LookSwatch(private val night: Boolean) : View(context) {
        private val p = Paint(Paint.ANTI_ALIAS_FLAG)
        private val look = BibleBinding().withLook(night)
        override fun onDraw(canvas: Canvas) {
            val w = width.toFloat(); val h = height.toFloat(); val u = w / 44f
            p.style = Paint.Style.FILL
            p.color = look.paperArgb; canvas.drawRoundRect(0f, 0f, w * 0.66f, h, 3 * u, 3 * u, p)
            p.color = look.marginPaperArgb; canvas.drawRoundRect(w * 0.7f, 0f, w, h, 3 * u, 3 * u, p)
            p.style = Paint.Style.STROKE; p.strokeWidth = 0.8f * u; p.color = Ui.palette.line
            canvas.drawRoundRect(0f, 0f, w * 0.66f, h, 3 * u, 3 * u, p); canvas.drawRoundRect(w * 0.7f, 0f, w, h, 3 * u, 3 * u, p)
            p.strokeWidth = 2f * u; p.strokeCap = Paint.Cap.ROUND
            for (i in 0 until 4) {
                p.color = if (i == 0) look.headingArgb else look.bodyArgb
                canvas.drawLine(5 * u, (8 + i * 7) * u, (if (i == 3) 18 else 25) * u, (8 + i * 7) * u, p)
            }
            p.color = if (night) 0xFFF7F4EC.toInt() else 0xFF1F2A44.toInt(); p.strokeWidth = 1.2f * u
            canvas.drawLine(34 * u, 12 * u, 40 * u, 11 * u, p); canvas.drawLine(34 * u, 19 * u, 39 * u, 19 * u, p)
        }
    }

    internal fun showActualSize(on: Boolean) { preview.actualSize = on; refreshSizePill() }

    private fun refreshSizePill() {
        sizePill.text = if (preview.actualSize) "Actual size · show the whole page" else "Shrunk to fit · show actual size"
    }

    internal fun onTestInk(any: Boolean) { wipePill.visibility = if (any) View.VISIBLE else View.GONE }

    // ---- Options (CREATE-08) ----

    private fun buildOptions() {
        options.setPadding(gap * 2, 0, gap * 2, gap * 3)
        // Owner rule (2026-12-18): words where a choice is permanent and not obvious; each option
        // has a text heading, a faint "?" that explains it, and samples or swatches to pick from.
        group("Cover") {
            swatches("Cover colour", "The colour of the book in your bag, and the thin edge of cover that peeks out behind the pages while you read. Covers can still be decorated after binding.", COVER_COLOURS, { it.coverArgb }) { b, c -> b.copy(coverArgb = c) }
            choice("material", "Cover material", "What the cover is made of. It changes the cover's grain in your bag and behind the pages.",
                listOf("leather" to "Leather", "cloth" to "Cloth", "linen" to "Linen", "kraft" to "Kraft card"), { it.coverMaterial }) { b, v -> b.copy(coverMaterial = v) }
            choice("edges", "Page edges", "The edges of the pages, seen down the side of the page as you read and on the closed book: plain paper, gilt gold, or a colour of your choice.",
                listOf("plain" to "Plain", "gilt" to "Gilt", "coloured" to "Coloured"), { it.pageEdges }) { b, v -> b.copy(pageEdges = v) }
            swatches("Edge colour", "Used when the page edges are coloured.", EDGE_COLOURS, { it.edgeArgb }, enabled = { it.pageEdges == "coloured" }) { b, c -> b.copy(edgeArgb = c) }
        }

        group("Paper") {
            swatches("Paper colour", "The colour of every page. Picking a dark paper switches the print to light ink so it stays readable.", PAPER_COLOURS, { it.paperArgb }) { b, c -> nightOrDay(b.copy(paperArgb = c)) }
            choice("texture", "Paper texture", "A faint grain in the paper, like real paper stock. Smooth has none.",
                PaperTexture.KINDS, { it.paperTexture }) { b, v -> b.copy(paperTexture = v) }
        }

        group("Type") {
            choice("family", "Body typeface", "The typeface for the Bible text. Atkinson Hyperlegible and Lexend are designed to be easy to read, including with dyslexia.",
                FAMILIES, { it.bodyFamily }) { b, v -> b.copy(bodyFamily = v) }
            choice("family", "Heading typeface", "The typeface for section headings and Psalm titles.", FAMILIES, { it.headingFamily }) { b, v -> b.copy(headingFamily = v) }
            slider("Text size", "How big the Bible text is printed. You can still zoom in and out while reading; this sets the size of the print itself.", 2.6, 5.4, 0.05, { it.bodySizeMm.toDouble() }, { "%.1f pt".format(it / 0.3528) }) { b, v -> b.copy(bodySizeMm = v.toFloat()) }
            slider("Line spacing", "The space between lines of text. More space leaves room to underline and write between the lines.", 1.1, 1.9, 0.02, { it.lineSpacing }, { "%.2f".format(it) }) { b, v -> b.copy(lineSpacing = v) }
        }

        group("Lines and paragraphs") {
            choice("lines", "Line endings", "Justified: both edges of the text are straight, as in most printed Bibles. Ragged right: words are evenly spaced and the right edge is uneven.",
                listOf("j" to "Justified", "r" to "Ragged right"), { if (it.justify) "j" else "r" }) { b, v -> b.copy(justify = v == "j") }
            toggle("Hyphenation", "Breaks long words at the end of a line with a hyphen, so lines have fewer wide gaps.", { it.hyphenate }) { b, v -> b.copy(hyphenate = v) }
            choice("paragraphs", "Paragraphs", "Indented: the first line of each paragraph starts a little further in. Spaced: a small gap between paragraphs instead.",
                listOf("i" to "Indented", "s" to "Spaced"), { if (it.paragraphIndent) "i" else "s" }) { b, v -> b.copy(paragraphIndent = v == "i") }
        }

        group("Verses and chapters") {
            choice("verseNumbers", "Verse numbers", "In the text: small raised numbers before each verse. In the margin: numbers sit in the page margin beside the line where the verse starts.",
                listOf("SUPERSCRIPT" to "In the text", "MARGIN" to "In the margin"), { it.verseNumbers.name }) { b, v -> b.copy(verseNumbers = BibleBinding.VerseNumbers.valueOf(v)) }
            toggle("Large chapter numbers", "Starts each chapter with a big number, two lines tall, instead of a small one.", { it.dropChapterNumeral }) { b, v -> b.copy(dropChapterNumeral = v) }
            choice("verseLayout", "Verse layout", "Paragraphs: verses run on as in a printed Bible. One verse per line: every verse starts on a new line, which makes verses easy to find and mark.",
                listOf("PARAGRAPHS" to "Paragraphs", "VERSE_PER_LINE" to "One per line"), { it.verseLayout.name }) { b, v -> b.copy(verseLayout = BibleBinding.VerseLayout.valueOf(v)) }
            slider("Space between verses", "Extra space between verses. Used only with one verse per line.", 0.0, 5.0, 0.1, { it.verseGapMm }, { "%.1f mm".format(it) }, enabled = { it.verseLayout == BibleBinding.VerseLayout.VERSE_PER_LINE }) { b, v -> b.copy(verseGapMm = v) }
            choice("chapterPages", "Scroll or pages", "One scroll: each book is one long page you scroll through. Pages: every chapter is its own page with an end, and arrows by the reference move between chapters.",
                listOf("off" to "One scroll", "on" to "Chapter pages"), { if (it.chapterPages) "on" else "off" }) { b, v -> b.copy(chapterPages = v == "on") }
        }

        group("Page layout") {
            slider("Text column", "How wide the column of text is. Narrower columns mean shorter lines and a longer book.", 70.0, 170.0, 1.0, { it.columnWidthMm }, { "${it.roundToInt()} mm" }) { b, v -> b.copy(columnWidthMm = v) }
            slider("Left margin", "Blank paper to the left of the text, on the page itself. Handy for notes and drawings right beside the verses.", 6.0, 50.0, 1.0, { it.marginLeftMm }, { "${it.roundToInt()} mm" }) { b, v -> b.copy(marginLeftMm = v) }
            slider("Right margin", "Blank paper to the right of the text, on the page itself. The magic margin beside the page is separate and always there.", 6.0, 50.0, 1.0, { it.marginRightMm }, { "${it.roundToInt()} mm" }) { b, v -> b.copy(marginRightMm = v) }
        }

        group("Printed in the text") {
            toggle("Section headings and Psalm titles", "Headings such as \"The Beatitudes\" and the titles above Psalms. They are not part of the original text.", { it.showHeadings }) { b, v -> b.copy(showHeadings = v) }
            toggle("Small caps for LORD", "Prints LORD in small capitals where the Hebrew has God's name, as most English Bibles do.", { it.smallCapsLord }) { b, v -> b.copy(smallCapsLord = v) }
            toggle("Words of Christ in red", "Prints the words Jesus speaks in red, as in a red-letter Bible.", { it.redLetters }) { b, v -> b.copy(redLetters = v) }
            toggle("Footnote markers", "Small raised letters where the translation has a footnote, for example about another reading. Press and hold one with your finger to read its footnote; try it on the sample page.", { it.footnoteMarkers }) { b, v -> b.copy(footnoteMarkers = v) }
            toggle("Cross-reference letters", "Small raised letters, as in a printed reference Bible, marking words where related verses are listed. Press and hold one with your finger to see its list; try it on the sample page.", { it.xrefLetters }) { b, v -> b.copy(xrefLetters = v) }
        }

        group("Ink colours") {
            swatches("Text", "The colour of the Bible text.", TEXT_COLOURS, { it.bodyArgb }) { b, c -> b.copy(bodyArgb = c) }
            swatches("Verse numbers", "The colour of verse numbers.", ACCENT_COLOURS, { it.verseNumberArgb }) { b, c -> b.copy(verseNumberArgb = c) }
            swatches("Headings", "The colour of section headings and Psalm titles.", TEXT_COLOURS + ACCENT_COLOURS.take(4), { it.headingArgb }) { b, c -> b.copy(headingArgb = c) }
            swatches("Words of Christ", "The colour used when words of Christ are printed in red.", RED_COLOURS, { it.christArgb }, enabled = { it.redLetters }) { b, c -> b.copy(christArgb = c) }
            swatches("Chapter numbers", "The colour of chapter numbers.", ACCENT_COLOURS, { it.chapterNumberArgb }) { b, c -> b.copy(chapterNumberArgb = c) }
        }

        group("Magic margin") {
            options.addView(explain("The magic margin is the strip of note paper beside your Bible where notes are written; each note shows a clipping of the verses it is about."))
            swatches("Margin paper", "The colour of the magic margin's paper.", PAPER_COLOURS + listOf(0xFFF7EFD9.toInt()), { it.marginPaperArgb }) { b, c -> b.copy(marginPaperArgb = c) }
            choice("ruling", "Margin ruling", "Blank, dotted or lined note paper in the magic margin.", listOf("blank" to "Blank", "dots" to "Dots", "lines" to "Lines"), { it.marginRuling }) { b, v -> b.copy(marginRuling = v) }
        }
    }

    /**
     * Dark paper wants light print (owner, 2026-12-18: dark-mode people write light inks on greys
     * and dark blues). Switching between light and dark paper swaps any text colour that would no
     * longer read for its counterpart; colours that still read are left alone.
     */
    internal fun nightOrDay(b: BibleBinding): BibleBinding {
        val dark = isDark(b.paperArgb)
        fun fix(c: Int, light: Int, deep: Int) = if (isDark(c) == dark) (if (dark) light else deep) else c
        return b.copy(
            bodyArgb = fix(b.bodyArgb, 0xFFECE6DA.toInt(), 0xFF262320.toInt()),
            headingArgb = fix(b.headingArgb, 0xFFDCE3EE.toInt(), 0xFF2F3A48.toInt()),
            verseNumberArgb = fix(b.verseNumberArgb, 0xFFC9B48E.toInt(), 0xFF8A7A62.toInt()),
            chapterNumberArgb = fix(b.chapterNumberArgb, 0xFFE2C28A.toInt(), 0xFF7A3B2E.toInt()),
            christArgb = fix(b.christArgb, 0xFFF0938A.toInt(), 0xFF9E2B22.toInt()),
            marginPaperArgb = if (isDark(b.marginPaperArgb) != dark) b.paperArgb else b.marginPaperArgb,
        )
    }

    /** A group heading in words (owner, 2026-12-18). */
    private fun group(title: String, rows: () -> Unit) = inTurn.add {
        options.addView(TextView(context).apply { typeface = Ui.font(context); textSize = 19f; setTextColor(Ui.INK); text = title },
            LinearLayout.LayoutParams(LayoutParams.WRAP_CONTENT, LayoutParams.WRAP_CONTENT).apply { topMargin = gap * 2 + gap / 2 })
        rows()
    }

    private fun explain(text: String) = TextView(context).apply {
        typeface = Ui.font(context); textSize = 13.5f; setTextColor(Ui.INK); alpha = 0.72f; this.text = text
        setPadding(0, 0, 0, gap / 2)
    }

    /**
     * An option's heading: its name, an optional current value, and a faint "?" that opens a line
     * of help underneath. [end] sits at the far end of the row (a switch).
     */
    private fun heading(name: String, help: String, value: TextView? = null, end: View? = null): LinearLayout {
        val row = LinearLayout(context).apply { orientation = LinearLayout.HORIZONTAL; gravity = Gravity.CENTER_VERTICAL }
        row.addView(TextView(context).apply { typeface = Ui.font(context); textSize = 15.5f; setTextColor(Ui.INK); text = name },
            LinearLayout.LayoutParams(LayoutParams.WRAP_CONTENT, LayoutParams.WRAP_CONTENT).apply { topMargin = gap / 2 })
        val helpText = explain(help).apply { visibility = View.GONE }
        row.addView(HelpDot(context, name) { helpText.visibility = if (helpText.visibility == View.VISIBLE) View.GONE else View.VISIBLE }, LinearLayout.LayoutParams(Ui.dp(context, 48f).toInt(), Ui.dp(context, 48f).toInt()))
        if (value != null) row.addView(value, LinearLayout.LayoutParams(LayoutParams.WRAP_CONTENT, LayoutParams.WRAP_CONTENT))
        if (end != null) {
            row.addView(View(context), LinearLayout.LayoutParams(0, 1, 1f))
            row.addView(end, LinearLayout.LayoutParams(LayoutParams.WRAP_CONTENT, Ui.dp(context, 48f).toInt()))
        }
        options.addView(row, LinearLayout.LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.WRAP_CONTENT).apply { topMargin = gap / 2 })
        options.addView(helpText)
        return row
    }

    /** A drawn option sample (BindSample). */
    inner class SampleView(val kind: String, val value: String, private val face: Typeface? = null) : View(context) {
        override fun onDraw(canvas: Canvas) {
            val k = min(width / BindSample.W, height / BindSample.H)
            canvas.save()
            canvas.translate((width - BindSample.W * k) / 2, (height - BindSample.H * k) / 2); canvas.scale(k, k)
            BindSample.draw(canvas, kind, value, Ui.INK, face)
            canvas.restore()
        }
    }

    /** Applies a change: saved to the draft at once, the preview retypesets only when the layout changes. */
    fun change(f: (BibleBinding) -> BibleBinding) {
        val next = f(binding)
        if (next == binding) return
        val relayout = next.layoutOnly() != binding.layoutOnly()
        art.dropClips(binding, next)
        binding = next; changed = true
        refreshers.forEach { it() }
        val snapshot = next
        keep(snapshot)
        if (relayout) preview.retypeset() else preview.invalidate()
        tryOut?.board?.invalidate()
    }

    /** A choice drawn as samples, each named underneath. */
    private fun choice(kind: String, name: String, help: String, values: List<Pair<String, String>>, get: (BibleBinding) -> String, set: (BibleBinding, String) -> BibleBinding) {
        heading(name, help)
        val row = LinearLayout(context).apply { orientation = LinearLayout.HORIZONTAL; setPadding(0, 0, 0, gap / 3) }
        // Every chip in a row is the same width, and a row whose names need two lines gives them
        // all two (owner, 2026-12-19: captions were cut to "In the", and a longer typeface name
        // made its chip odd one out).
        val captionPaint = TextPaint().apply { typeface = Ui.font(context); textSize = Ui.dp(context, 12.5f) }
        val chipW = Ui.dp(context, 100f).toInt()
        val twoLines = values.any { captionPaint.measureText(it.second) > chipW - gap }
        val chips = values.map { (v, caption) ->
            val face = if (kind == "family") runCatching { graph.fonts.typeface(FontRef(v)) }.getOrNull() else null
            val chip = LinearLayout(context).apply {
                orientation = LinearLayout.VERTICAL; gravity = Gravity.CENTER_HORIZONTAL
                setPadding(gap / 2, gap / 2, gap / 2, gap / 2)
                contentDescription = "$name: $caption"
                background = GradientDrawable().apply { cornerRadius = Ui.dp(context, 14f); setColor(Ui.palette.pill) }
                isClickable = true
                setOnClickListener { change { b -> set(b, v) } }
                addView(SampleView(kind, v, face), LinearLayout.LayoutParams(Ui.dp(context, 60f).toInt(), Ui.dp(context, 40f).toInt()))
                addView(TextView(context).apply {
                    typeface = Ui.font(context); textSize = 12.5f; setTextColor(Ui.INK); text = caption; gravity = Gravity.CENTER
                    maxLines = 2; setLines(if (twoLines) 2 else 1); ellipsize = TextUtils.TruncateAt.END
                }, LinearLayout.LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.WRAP_CONTENT))
            }
            v to chip
        }
        chips.forEach { (_, c) -> row.addView(c, LinearLayout.LayoutParams(chipW, LayoutParams.WRAP_CONTENT).apply { rightMargin = gap / 2 }) }
        options.addView(HorizontalScrollView(context).apply { isHorizontalScrollBarEnabled = false; addView(row) })
        val refresh = { chips.forEach { (v, c) -> val on = get(binding) == v; (c.background as GradientDrawable).setStroke(Ui.dp(context, if (on) 2.5f else 1f).toInt(), if (on) Ui.ACCENT else Ui.palette.line); c.isSelected = on } }
        refreshers += refresh; refresh()
    }

    /** On and off: a switch, with the sample page showing the difference. */
    private fun toggle(name: String, help: String, get: (BibleBinding) -> Boolean, set: (BibleBinding, Boolean) -> BibleBinding) {
        @Suppress("UseSwitchCompatOrMaterialCode")
        val sw = Switch(context).apply { contentDescription = name; minimumWidth = Ui.dp(context, 48f).toInt() }
        sw.setOnCheckedChangeListener { _, on -> change { b -> set(b, on) } }
        heading(name, help, end = sw)
        val refresh = { if (sw.isChecked != get(binding)) sw.isChecked = get(binding) }
        refreshers += refresh; refresh()
    }

    private fun slider(name: String, help: String, min: Double, max: Double, step: Double, get: (BibleBinding) -> Double, show: (Double) -> String,
                       enabled: (BibleBinding) -> Boolean = { true }, set: (BibleBinding, Double) -> BibleBinding) {
        val l = TextView(context).apply { typeface = Ui.font(context); textSize = 14f; setTextColor(Ui.INK); alpha = 0.8f }
        heading(name, help, l)
        val steps = ((max - min) / step).roundToInt()
        val bar = SeekBar(context).apply {
            this.max = steps
            contentDescription = name
            setOnSeekBarChangeListener(object : SeekBar.OnSeekBarChangeListener {
                override fun onProgressChanged(sb: SeekBar, p: Int, fromUser: Boolean) { if (fromUser) change { b -> set(b, min + p * step) } }
                override fun onStartTrackingTouch(sb: SeekBar) { preview.holdScale = true }
                override fun onStopTrackingTouch(sb: SeekBar) { preview.holdScale = false; preview.invalidate() }
            })
        }
        options.addView(bar, LinearLayout.LayoutParams(LayoutParams.MATCH_PARENT, Ui.dp(context, 48f).toInt()))
        val refresh = {
            val v = get(binding)
            l.text = show(v)
            val p = ((v - min) / step).roundToInt().coerceIn(0, steps)
            if (bar.progress != p) bar.progress = p
            val on = enabled(binding); bar.isEnabled = on; bar.alpha = if (on) 1f else 0.4f
        }
        refreshers += refresh; refresh()
    }

    private fun swatches(name: String, help: String, colours: List<Int>, get: (BibleBinding) -> Int, enabled: (BibleBinding) -> Boolean = { true }, set: (BibleBinding, Int) -> BibleBinding) {
        heading(name, help)
        val row = LinearLayout(context).apply { orientation = LinearLayout.HORIZONTAL }
        val size = Ui.dp(context, 48f).toInt()
        val chips = colours.map { c ->
            c to View(context).apply {
                contentDescription = "$name ${Integer.toHexString(c)}"
                background = InsetDrawable(GradientDrawable().apply { shape = GradientDrawable.OVAL; setColor(c) }, Ui.dp(context, 4f).toInt())
                setOnClickListener { change { b -> set(b, c) } }
            }
        }
        chips.forEach { (_, v) -> row.addView(v, LinearLayout.LayoutParams(size, size)) }
        val scroller = HorizontalScrollView(context).apply { isHorizontalScrollBarEnabled = false; addView(row) }
        options.addView(scroller)
        val refresh = {
            chips.forEach { (c, v) -> (((v.background as InsetDrawable).drawable) as GradientDrawable).setStroke(Ui.dp(context, if (get(binding) == c) 3f else 1f).toInt(), if (get(binding) == c) Ui.ACCENT else Ui.palette.line) }
            scroller.alpha = if (enabled(binding)) 1f else 0.4f
        }
        refreshers += refresh; refresh()
    }

    // ---- Leaving and binding ----

    /** Back (NAV-11 step 4): the draft is already saved, so just leave. False on first launch: there is nowhere to go. */
    fun back(): Boolean { if (closeTryOut()) return true; if (firstLaunch) return false; saveAndLeave(); return true }

    /** Saved behind with everything else, so it is kept trying while storage is full (SAVE-06). */
    private fun keep(b: BibleBinding) = graph.saves.submit(PendingWrite("a Bible's choices") { BibleShelf.saveDraft(it, draft.id, b) })

    private fun saveAndLeave() {
        val b = binding
        keep(b)
        onLater()
    }

    private fun confirmBind() {
        if (firstLaunch && !changed) { bind(); return }
        AlertDialog.Builder(context)
            .setMessage("Binding fixes this Bible's paper and layout for good. Covers can still be decorated later. Bind it now?")
            .setPositiveButton("Bind") { _, _ -> bind() }.setNegativeButton("Not yet", null).show()
    }

    private val main = Handler(Looper.getMainLooper())
    /** Why the last try to bind did not work, as it was said (tests). */
    internal var problem: String? = null
        private set

    /** Binds now; the whole text is typeset on the save thread (CREATE-05). */
    fun bind() {
        if (busy != null) return
        val b = binding
        val status = Ui.title(context, "Setting the type…", 20f).apply { setBackgroundColor(Ui.CARD and 0x00FFFFFF or 0xEE000000.toInt()); isClickable = true; elevation = Ui.dp(context, 20f) }
        busy = status
        addView(status, LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.MATCH_PARENT))
        graph.saveHandler.post {
            val result = runCatching {
                // Choices still waiting to be saved would come too late for a bound book.
                graph.saves.flush()
                BibleShelf.saveDraft(graph.writer, draft.id, b)
                // BIBLE-10: binding another Bible keeps the default; the first one bound becomes it.
                val before = BibleShelf.defaultBible(graph.writer, draft.bag)
                BibleShelf.bindDraft(graph.writer, draft.id, PaintMeasurer(graph.fonts), System.currentTimeMillis(), Id::new, progress = { done, total ->
                    main.post { status.text = "Setting the type: book $done of $total" }
                }) { book ->
                    if (graph.writer.meta("bible.default.${book.bag}").isNullOrEmpty()) BibleShelf.setDefaultBible(graph.writer, book.bag, (before ?: book).id)
                    // First launch: the starter pens suit the chosen look (owner, 2026-12-19).
                    if (firstLaunch) StarterBag.seedIfEmpty(graph.writer, book.bag, Id::new, System.currentTimeMillis(), night = b.night)
                }
            }
            // Not this view's own queue: that stands still once the view is gone, and the Bible is bound all the same.
            main.post {
                removeView(status); busy = null
                result.onSuccess { onBound(it) }.onFailure {
                    Log.w("GumPaper", "the Bible was not bound", it)
                    problem = if (SaveQueue.isDiskFull(it)) "Storage is full, so this Bible is not bound yet. Your choices are kept. Free some space on the tablet, then bind it again."
                        else "This Bible could not be bound. Your choices are kept. Try again."
                    if (isAttachedToWindow) AlertDialog.Builder(context).setMessage(problem).setPositiveButton("OK", null).show()
                }
            }
        }
    }

    fun release() { preview.release() }

    // ---- The live sample page (CREATE-04) ----

    private fun drawStrokes(canvas: Canvas, line: TestLine) {
        inkPaint.color = if (binding.night) 0xFFF7F4EC.toInt() else 0xFF1F2A44.toInt()
        strokes.forEach { canvas.drawPath(it, inkPaint) }
        line.draw(canvas, inkPaint)
    }

    /** What the reader's starting zoom beside this margin means for the print, in words. */
    private fun zoomNote(z: Float): String {
        val pct = (z / art.actualPxPerMm * 100).roundToInt()
        return if (pct >= 98) "Beside the magic margin, the text starts at full print size."
            else "Beside the magic margin, the text starts at $pct% of print size. A narrower column or margin keeps it bigger."
    }

    private var tryOut: TryOut? = null

    /** "Try it full screen" (owner, 2026-12-19): the sample as the reader shows it, Bible and magic margin side by side. */
    internal fun showTryOut(on: Boolean) {
        if (on == (tryOut != null)) return
        if (on) TryOut().also { tryOut = it; addView(it, LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.MATCH_PARENT)); it.elevation = Ui.dp(context, 24f) }
        else { tryOut?.let { removeView(it) }; tryOut = null; preview.invalidate() }
    }

    /** Back closes the try-out first. */
    private fun closeTryOut(): Boolean { if (tryOut == null) return false; showTryOut(false); return true }

    inner class Preview : View(context) {
        private val worker = Executors.newSingleThreadExecutor()
        @Volatile private var generation = 0
        val pages: List<FrozenLayout> get() = art.sheets.map { it.layout }
        /** Actual size, panned by finger; otherwise the whole page and margin shrunk to fit. */
        var actualSize = false
            set(v) { field = v; panXMm = 0f; scale = 0f; invalidate() }
        /** While a slider or the margin's edge is dragged the scale holds still, so the page doesn't jitter. */
        var holdScale = false
        private var scale = 0f
        private var scrollMm = 0f
        private var panXMm = 0f
        private val fill = Paint(Paint.ANTI_ALIAS_FLAG)
        private val line = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.STROKE }
        private val caption = Paint(Paint.ANTI_ALIAS_FLAG).apply { typeface = Ui.font(context); textSize = Ui.dp(context, 13f) }
        private val live = TestLine(this)
        private var lastX = 0f
        private var lastY = 0f
        private var downX = 0f
        private var downY = 0f
        private var moved = false
        private var resizing = false
        private var touchedEdge = false
        private val r = RectF()
        private val bookShadow = BlurMaskFilter(Ui.dp(context, 5f), BlurMaskFilter.Blur.NORMAL)
        /** A pressed marker's slip, until the next touch. */
        var slip: SampleArt.Slip? = null
            private set
        // Where the last frame put things, for touches.
        private var drawnScale = 1f
        private var drawnLeft = 0f
        private var drawnTop = 0f
        private var edgeX = 0f
        private var tops: List<Float> = emptyList()

        /** Typesets the sample off the main thread; a newer change makes older work skip itself. */
        fun retypeset() {
            val b = binding
            val g = ++generation
            worker.execute {
                if (g != generation) return@execute
                val result = runCatching { art.typeset(b) }.onFailure { Log.w("GumPaper", "the sample page was not set", it) }.getOrNull() ?: return@execute
                post { if (g == generation) { art.use(result); invalidate() } }
            }
        }

        fun wipe() { strokes.clear(); live.up(); onTestInk(false); invalidate(); tryOut?.board?.invalidate() }
        fun release() { worker.shutdownNow() }

        private val gapMm = 4f
        private val padPx get() = Ui.dp(context, 24f)
        private val gripPx get() = Ui.dp(context, 22f)
        /** Room above the page for the size pills, the zoom note, the captions and the closed book (F14). */
        private val topPx get() = Ui.dp(context, 150f)

        private fun currentScale(b: BibleBinding, marginMm: Float): Float {
            val k = art.actualPxPerMm
            if (actualSize) return k
            if (scale <= 0f || !holdScale) scale = min(k, (width - 2 * padPx - gripPx) / (b.pageWidthMm.toFloat() + 3f + gapMm + marginMm)).coerceAtLeast(k * 0.2f)
            return scale
        }

        private fun sheetGap(s: Float) = max(8f, Ui.dp(context, 30f) / s)

        override fun onDraw(canvas: Canvas) {
            val b = binding
            canvas.drawColor(Ui.DESK)
            val z = art.studyZoom(b, marginShare)
            val mm = art.marginMm(marginShare, z)
            val s = currentScale(b, mm)
            val pw = b.pageWidthMm.toFloat()
            tops = art.tops(sheetGap(s))
            val totalMm = art.totalMm(sheetGap(s))
            val left = padPx - panXMm * s
            val top = topPx - scrollMm * s
            drawnScale = s; drawnLeft = left; drawnTop = top
            caption.color = Ui.INK
            // Each sheet is named above it, clear of the cover (F13).
            for ((i, sh) in art.sheets.withIndex()) {
                caption.alpha = 150
                val y = top + (tops[i] - 1.5f) * s - Ui.dp(context, 10f)
                canvas.drawText(sh.caption + if (i == 0 && actualSize) ", actual size" else "", left, y, caption)
            }
            val ml = left + (pw + 3f + gapMm) * s
            caption.alpha = 150
            canvas.drawText("Magic margin", ml, top - 1.5f * s - Ui.dp(context, 10f), caption)
            art.showSheets(canvas, b, left, top, s, tops)
            canvas.save(); canvas.translate(left, top); canvas.scale(s, s)
            drawStrokes(canvas, live)
            canvas.restore()
            // The magic margin beside it, as wide as it really is beside the Bible (owner, 2026-12-19).
            art.showMargin(canvas, b, ml, top, mm, totalMm, s, tops)
            edgeX = ml + mm * s
            drawGrip(canvas, edgeX, max(top, topPx), min(top + totalMm * s, height.toFloat()))
            // What that margin means for the size of the print.
            caption.alpha = 200
            canvas.drawText(zoomNote(z), padPx, Ui.dp(context, 92f), caption)
            if (edgeX + gripPx > width) plate(canvas, "Drag with a finger to see more", width - padPx, true)
            val hint = when {
                strokes.isNotEmpty() || live.path != null -> null
                !touchedEdge -> "Drag the margin's edge to try it wider or narrower. Your pen writes on the page; nothing is kept."
                (b.footnoteMarkers || b.xrefLetters) && slip == null -> "Press and hold a small raised letter to read it."
                else -> "Try your pen on the page: this writing is never kept."
            }
            if (hint != null) plate(canvas, hint, padPx, false)
            // The book as it sits closed in the bag: cover, material and page edges at a glance,
            // big enough to judge them (F14), in a printed Bible's proportions, on a soft shadow.
            val bh = Ui.dp(context, 104f)
            val bw = bh * 0.7f
            val bx = width - padPx - bw; val by = Ui.dp(context, 14f)
            fill.color = 0x386B4A2A; fill.maskFilter = bookShadow
            r.set(bx + Ui.dp(context, 3f), by + Ui.dp(context, 5f), bx + bw + Ui.dp(context, 2f), by + bh + Ui.dp(context, 4f)); canvas.drawRoundRect(r, bw * 0.06f, bw * 0.06f, fill)
            fill.maskFilter = null
            val edge = when (b.pageEdges) { "gilt" -> 0xFFC9A54A.toInt(); "coloured" -> b.edgeArgb; else -> 0xFFE7DFCF.toInt() }
            BindSample.closedBook(canvas, bx, by, bw, bh, b.coverArgb, b.coverMaterial, edge)
            caption.alpha = 150
            canvas.drawText("Your Bible, closed", bx - caption.measureText("Your Bible, closed") - Ui.dp(context, 12f), by + bh / 2, caption)
            slip?.let { art.drawSlip(canvas, it, left + it.xMm * s, top + it.yMm * s, width, height) }
        }

        /** The margin's outer edge: a tab with a grip, dragged to make the margin wider or narrower. */
        private fun drawGrip(canvas: Canvas, x: Float, y0: Float, y1: Float) {
            if (y1 <= y0) return
            val cy = (y0 + min(y1, height - padPx * 3)) / 2
            val h = Ui.dp(context, 64f); val w = gripPx * 0.7f
            r.set(x + Ui.dp(context, 2f), cy - h / 2, x + Ui.dp(context, 2f) + w, cy + h / 2)
            fill.color = Ui.CARD; canvas.drawRoundRect(r, w / 2, w / 2, fill)
            line.color = Ui.palette.line; line.strokeWidth = Ui.dp(context, 1f); canvas.drawRoundRect(r, w / 2, w / 2, line)
            fill.color = Ui.INK; fill.alpha = 140
            for (d in -1..1) canvas.drawCircle(r.centerX(), cy + d * Ui.dp(context, 9f), Ui.dp(context, 2f), fill)
            fill.alpha = 255
        }

        /** A hint on a small desk-coloured card, so it stays readable over the page. */
        private fun plate(canvas: Canvas, text: String, x: Float, alignEnd: Boolean) {
            val w = caption.measureText(text); val p = Ui.dp(context, 8f)
            val left = if (alignEnd) x - w - 2 * p else x
            val base = height - padPx
            // Opaque: at actual size the hint sits over scripture, which showed through before.
            fill.color = Ui.CARD; fill.alpha = 255
            r.set(left, base + caption.ascent() - p, left + w + 2 * p, base + caption.descent() + p)
            canvas.drawRoundRect(r, p, p, fill); fill.alpha = 255
            line.color = Ui.palette.line; line.strokeWidth = Ui.dp(context, 1f); canvas.drawRoundRect(r, p, p, line)
            caption.color = Ui.INK; caption.alpha = 200
            canvas.drawText(text, left + p, base, caption)
        }

        private fun toPage(x: Float, y: Float): Pair<Float, Float> = ((x - drawnLeft) / drawnScale) to ((y - drawnTop) / drawnScale)

        /** Shows the slip of the marker at view point ([x], [y]), if there is one there. */
        internal fun pressMarker(x: Float, y: Float): Boolean {
            val (px, py) = toPage(x, y)
            slip = art.markerAt(px, py, tops) ?: return false
            performHapticFeedback(HapticFeedbackConstants.LONG_PRESS)
            invalidate(); return true
        }

        /** For checks and screenshots: presses the first marker on the first sheet. */
        internal fun pressFirstMarker(): Boolean {
            val sh = art.sheets.firstOrNull() ?: return false
            val run = sh.layout.runs.firstOrNull { Markers.isMarker(sh.layout, it) } ?: return false
            return pressMarker(drawnLeft + (run.x + run.width / 2).toFloat() * drawnScale, drawnTop + (tops[0] + run.baseline.toFloat() - 1f) * drawnScale)
        }

        private val hold = Runnable { if (!moved) pressMarker(downX, downY) }

        /** The margin share whose width at the reader's zoom is [targetMm] (wider share, wider margin). */
        private fun shareFor(targetMm: Float): Double {
            var lo = MIN_SHARE; var hi = MAX_SHARE
            repeat(30) { val mid = (lo + hi) / 2; if (art.marginMm(mid, art.studyZoom(binding, mid)) < targetMm) lo = mid else hi = mid }
            return (lo + hi) / 2
        }

        override fun onTouchEvent(e: MotionEvent): Boolean {
            val stylus = e.getToolType(0) == MotionEvent.TOOL_TYPE_STYLUS
            val s = drawnScale
            when (e.actionMasked) {
                MotionEvent.ACTION_DOWN -> {
                    if (slip != null) { slip = null; invalidate() }
                    downX = e.x; downY = e.y; lastX = e.x; lastY = e.y; moved = false
                    when {
                        stylus -> live.down(e, ::toPage)
                        abs(e.x - (edgeX + gripPx * 0.4f)) < Ui.dp(context, 28f) -> { resizing = true; holdScale = true; touchedEdge = true }
                        else -> postDelayed(hold, ViewConfiguration.getLongPressTimeout().toLong())
                    }
                }
                MotionEvent.ACTION_MOVE -> when {
                    live.path != null -> live.move(e, ::toPage)
                    resizing -> {
                        val z = art.studyZoom(binding, marginShare)
                        marginShare = shareFor(art.marginMm(marginShare, z) + (e.x - lastX) / s)
                        lastX = e.x; lastY = e.y
                    }
                    else -> {
                        if (hypot(e.x - downX, e.y - downY) > Ui.dp(context, 8f)) { moved = true; removeCallbacks(hold) }
                        if (moved) {
                            val totalMm = art.totalMm(sheetGap(s))
                            scrollMm = (scrollMm + (lastY - e.y) / s).coerceIn(0f, (totalMm - height / 2f / s).coerceAtLeast(0f))
                            val spread = binding.pageWidthMm.toFloat() + 3f + gapMm + art.marginMm(marginShare, art.studyZoom(binding, marginShare))
                            panXMm = (panXMm + (lastX - e.x) / s).coerceIn(0f, (spread - (width - 2 * padPx - gripPx) / s).coerceAtLeast(0f))
                            lastX = e.x; lastY = e.y; invalidate()
                        }
                    }
                }
                MotionEvent.ACTION_UP, MotionEvent.ACTION_CANCEL -> {
                    removeCallbacks(hold)
                    live.up()?.let { strokes += it; onTestInk(true) }
                    if (resizing) { resizing = false; holdScale = false }
                    invalidate()
                }
            }
            return true
        }
    }

    /**
     * The sample as the reader shows it, full screen (owner, 2026-12-19: "try it on full page"):
     * the Bible panel at the zoom the reader would start at, clear of the satchel, the divider,
     * and the magic margin with its sample notes. Drag the divider to try other margin widths;
     * the pen writes on the page; nothing is kept.
     */
    inner class TryOut : FrameLayout(context) {
        val board = Board()
        init {
            isClickable = true
            setBackgroundColor(Ui.DESK)
            addView(board, LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.MATCH_PARENT))
            val back = Ui.pill(context, "Back to the options") { showTryOut(false) }
            addView(back, LayoutParams(LayoutParams.WRAP_CONTENT, LayoutParams.WRAP_CONTENT, Gravity.TOP or Gravity.END).apply { topMargin = gap * 2; rightMargin = gap * 2 })
        }

        inner class Board : View(context) {
            private var scrollMm = 0f
            private val live = TestLine(this)
            private var lastY = 0f
            private var downX = 0f
            private var downY = 0f
            private var moved = false
            private var dragging = false
            private var slip: SampleArt.Slip? = null
            private var z = 1f
            private var pageLeft = 0f
            private var top = 0f
            private var tops: List<Float> = emptyList()
            private val fill = Paint(Paint.ANTI_ALIAS_FLAG)
            private val line = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.STROKE }
            private val note = TextPaint(Paint.ANTI_ALIAS_FLAG).apply { typeface = Ui.font(context); textSize = Ui.dp(context, 14f) }
            private val r = RectF()
            private val stitch = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.STROKE; color = 0x99F3E3C8.toInt(); strokeWidth = Ui.dp(context, 1.2f); pathEffect = DashPathEffect(floatArrayOf(Ui.dp(context, 4f), Ui.dp(context, 3f)), 0f) }
            private val startTop get() = Ui.dp(context, 96f)

            override fun onDraw(canvas: Canvas) {
                val b = binding
                val share = marginShare
                z = art.studyZoom(b, share)
                val panel = art.panelPx(share)
                pageLeft = art.pageLeftPx(share, z)
                val gapMm = max(8f, Ui.dp(context, 30f) / z)
                tops = art.tops(gapMm)
                val total = art.totalMm(gapMm)
                top = startTop - scrollMm * z
                canvas.drawColor(Ui.DESK)
                // The Bible panel.
                canvas.save(); canvas.clipRect(0f, 0f, panel, height.toFloat())
                art.showSheets(canvas, b, pageLeft, top, z, tops)
                canvas.save(); canvas.translate(pageLeft, top); canvas.scale(z, z)
                drawStrokes(canvas, live)
                canvas.restore()
                // The satchel at the Bible's outer edge, where the reader keeps it (its outline only).
                val sw = art.chromePx - Ui.dp(context, 64f); val sh = Ui.dp(context, 360f)
                r.set(-Ui.dp(context, 12f), height - sh - Ui.dp(context, 40f), sw, height - Ui.dp(context, 40f))
                fill.color = 0xFF7A5232.toInt(); fill.alpha = 150; canvas.drawRoundRect(r, Ui.dp(context, 10f), Ui.dp(context, 10f), fill); fill.alpha = 255
                r.inset(Ui.dp(context, 7f), Ui.dp(context, 7f)); canvas.drawRoundRect(r, Ui.dp(context, 6f), Ui.dp(context, 6f), stitch)
                canvas.restore()
                // The divider, with its grip.
                val dl = panel; val dr = panel + art.dividerPx
                fill.color = Ui.palette.pill; canvas.drawRect(dl, 0f, dr, height.toFloat(), fill)
                line.color = Ui.palette.line; line.strokeWidth = Ui.dp(context, 1f)
                canvas.drawLine(dl, 0f, dl, height.toFloat(), line); canvas.drawLine(dr, 0f, dr, height.toFloat(), line)
                fill.color = Ui.INK; fill.alpha = 120
                r.set((dl + dr) / 2 - Ui.dp(context, 2f), height / 2f - Ui.dp(context, 28f), (dl + dr) / 2 + Ui.dp(context, 2f), height / 2f + Ui.dp(context, 28f))
                canvas.drawRoundRect(r, Ui.dp(context, 2f), Ui.dp(context, 2f), fill); fill.alpha = 255
                // The magic margin, from the divider to the screen's edge.
                fill.color = b.marginPaperArgb; canvas.drawRect(dr, 0f, width.toFloat(), height.toFloat(), fill)
                val mw = width - dr
                art.showMargin(canvas, b, dr, top, mw / z, total + height / z, z, tops)
                // What this means for the print, on a card clear of the satchel.
                val text = zoomNote(z) + " Drag the divider to try other widths; your pen writes on the page and nothing is kept."
                val w = (panel - art.chromePx - Ui.dp(context, 32f)).toInt().coerceAtLeast(Ui.dp(context, 160f).toInt())
                note.color = Ui.INK
                val sl = StaticLayout.Builder.obtain(text, 0, text.length, note, w).build()
                val p = Ui.dp(context, 10f)
                val x = art.chromePx; val y = Ui.dp(context, 16f)
                r.set(x - p, y - p, x + sl.width + p, y + sl.height + p)
                fill.color = Ui.CARD; canvas.drawRoundRect(r, p, p, fill)
                canvas.drawRoundRect(r, p, p, line)
                canvas.save(); canvas.translate(x, y); sl.draw(canvas); canvas.restore()
                slip?.let { art.drawSlip(canvas, it, pageLeft + it.xMm * z, top + it.yMm * z, width, height) }
            }

            private fun toPage(x: Float, y: Float) = ((x - pageLeft) / z) to ((y - top) / z)

            private val hold = Runnable {
                if (moved) return@Runnable
                val (x, y) = toPage(downX, downY)
                slip = art.markerAt(x, y, tops) ?: return@Runnable
                performHapticFeedback(HapticFeedbackConstants.LONG_PRESS); invalidate()
            }

            override fun onTouchEvent(e: MotionEvent): Boolean {
                val stylus = e.getToolType(0) == MotionEvent.TOOL_TYPE_STYLUS
                val panel = art.panelPx(marginShare)
                when (e.actionMasked) {
                    MotionEvent.ACTION_DOWN -> {
                        if (slip != null) { slip = null; invalidate() }
                        downX = e.x; downY = e.y; lastY = e.y; moved = false
                        when {
                            e.x > panel - Ui.dp(context, 14f) && e.x < panel + art.dividerPx + Ui.dp(context, 14f) -> dragging = true
                            stylus && e.x < panel -> live.down(e, ::toPage)
                            !stylus -> postDelayed(hold, ViewConfiguration.getLongPressTimeout().toLong())
                        }
                    }
                    MotionEvent.ACTION_MOVE -> when {
                        dragging -> marginShare = 1.0 - e.x / width.toDouble()
                        live.path != null -> live.move(e, ::toPage)
                        else -> {
                            if (hypot(e.x - downX, e.y - downY) > Ui.dp(context, 8f)) { moved = true; removeCallbacks(hold) }
                            if (moved) {
                                val total = art.totalMm(max(8f, Ui.dp(context, 30f) / z))
                                scrollMm = (scrollMm + (lastY - e.y) / z).coerceIn(0f, (total - height / 2f / z).coerceAtLeast(0f))
                                lastY = e.y; invalidate()
                            }
                        }
                    }
                    MotionEvent.ACTION_UP, MotionEvent.ACTION_CANCEL -> {
                        removeCallbacks(hold)
                        live.up()?.let { strokes += it; onTestInk(true) }
                        dragging = false
                        invalidate(); preview.invalidate()
                    }
                }
                return true
            }
        }
    }

    companion object {
        /** The narrowest and widest the sample's magic margin goes, as shares of the screen. */
        const val MIN_SHARE = 0.15
        const val MAX_SHARE = 0.8
        val FAMILIES = BundledFonts.all.map { it.id to it.displayName }
        /** Light papers, then night papers: warm and cool greys and dark blues. */
        val PAPER_COLOURS = listOf(0xFFFBF7EC, 0xFFFFFFFF, 0xFFF6F1E4, 0xFFF3EAD7, 0xFFEFE6D2, 0xFFE9DFC8, 0xFFF4EFE9, 0xFFEEF0EA, 0xFFEAF0F2, 0xFFF3ECEF, 0xFFF5EBDD, 0xFFE8E4DA, 0xFFDCD5C5,
            0xFF2E2B27, 0xFF34363C, 0xFF2A2D35, 0xFF232838, 0xFF1C2333, 0xFF26324A, 0xFF2C3A4A).map { it.toInt() }
        /** True for a paper or ink dark enough to need light marks on it. */
        fun isDark(c: Int): Boolean = (0.299 * ((c shr 16) and 255) + 0.587 * ((c shr 8) and 255) + 0.114 * (c and 255)) < 110
        val COVER_COLOURS = listOf(0xFF5A3A2A, 0xFF2F2A26, 0xFF7A2E2A, 0xFF2D4A3E, 0xFF2D3E5A, 0xFF6B5B4A, 0xFF8C6A4F, 0xFFC9A27A, 0xFF4A3B5C, 0xFFB8860B, 0xFFD9C7A7, 0xFF9DB89A).map { it.toInt() }
        val EDGE_COLOURS = listOf(0xFF9E2B22, 0xFF2D3E5A, 0xFF2D4A3E, 0xFF6A4C93, 0xFF2F2A26, 0xFFC0507A).map { it.toInt() }
        val TEXT_COLOURS = listOf(0xFF262320, 0xFF000000, 0xFF3A3630, 0xFF2B2F38, 0xFF2F3A48, 0xFF3B2E25, 0xFFECE6DA, 0xFFDCE3EE, 0xFFF5F2EA, 0xFFC9D1DD).map { it.toInt() }
        val ACCENT_COLOURS = listOf(0xFF8A7A62, 0xFF7A3B2E, 0xFF9E2B22, 0xFF2F3A48, 0xFF4F7CC4, 0xFF2F6B4F, 0xFFB8860B, 0xFF6A4C93, 0xFFC9B48E, 0xFFE2C28A, 0xFF9FB8D9, 0xFFB7A6E0).map { it.toInt() }
        val RED_COLOURS = listOf(0xFF9E2B22, 0xFFB22222, 0xFFC0392B, 0xFF8B1E1E, 0xFF7A3B2E, 0xFFF0938A, 0xFFE57373).map { it.toInt() }
    }
}
