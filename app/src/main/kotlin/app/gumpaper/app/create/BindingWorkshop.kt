package app.gumpaper.app.create

import android.app.AlertDialog
import android.content.Context
import android.graphics.Canvas
import android.graphics.Paint
import android.graphics.Path
import android.graphics.RectF
import android.graphics.drawable.GradientDrawable
import android.view.Gravity
import android.view.MotionEvent
import android.view.View
import android.widget.FrameLayout
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.SeekBar
import android.widget.TextView
import app.gumpaper.app.AppGraph
import app.gumpaper.app.Ui
import app.gumpaper.core.Id
import app.gumpaper.core.model.Book
import app.gumpaper.ink.text.PaintMeasurer
import app.gumpaper.ink.text.PrintedText
import app.gumpaper.ink.text.TextColours
import app.gumpaper.store.BibleShelf
import app.gumpaper.text.ScriptureItem
import app.gumpaper.text.layout.BibleBinding
import app.gumpaper.text.layout.BibleTypesetter
import app.gumpaper.text.layout.BundledFonts
import app.gumpaper.text.layout.FrozenLayout
import java.util.concurrent.Executors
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
    /** First launch: there is no Bible yet, so "Later" is not offered and one tap binds (CREATE-01). */
    private val firstLaunch: Boolean,
    private val onBound: (Book) -> Unit,
    private val onLater: () -> Unit,
) : FrameLayout(context) {
    var binding: BibleBinding = BibleShelf.binding(graph.reader, draft.id) ?: BibleBinding()
        private set
    private var changed = false
    val preview = Preview()
    private val options = LinearLayout(context).apply { orientation = LinearLayout.VERTICAL }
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
        column.addView(scroll, LinearLayout.LayoutParams(LayoutParams.MATCH_PARENT, 0, 1f))
        column.addView(View(context).apply { setBackgroundColor(Ui.palette.line) }, LinearLayout.LayoutParams(LayoutParams.MATCH_PARENT, Ui.dp(context, 1.5f).toInt()))
        val actions = LinearLayout(context).apply { orientation = LinearLayout.HORIZONTAL; gravity = Gravity.CENTER_VERTICAL or Gravity.END; setPadding(gap * 2, gap, gap * 2, gap) }
        if (!firstLaunch) actions.addView(Ui.pill(context, "Not now") { saveAndLeave() }, LinearLayout.LayoutParams(LayoutParams.WRAP_CONTENT, LayoutParams.WRAP_CONTENT).apply { rightMargin = gap })
        bindPill = Ui.pill(context, "Bind this Bible") { confirmBind() }.also {
            // The one main action, filled so it never reads as disabled.
            it.background = GradientDrawable().apply { cornerRadius = Ui.dp(context, 16f); setColor(Ui.ACCENT) }
            it.setTextColor(if (Ui.palette.dark) Ui.palette.desk else 0xFFFFFFFF.toInt())
            it.typeface = android.graphics.Typeface.create(Ui.font(context), android.graphics.Typeface.BOLD)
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
        wipePill = Ui.pill(context, "Wipe the test writing") { preview.wipe() }
        wipePill.setCompoundDrawablesRelativeWithIntrinsicBounds(app.gumpaper.app.IconDrawable(app.gumpaper.app.IconDrawable.Icon.SPONGE, Ui.dp(context, 22f).toInt()), null, null, null)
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
        for (i in 0 until options.childCount) {
            val row = options.getChildAt(i) as? LinearLayout ?: continue
            for (j in 0 until row.childCount) {
                val dot = row.getChildAt(j)
                if (dot is HelpDot && dot.contentDescription == "What is $name?") { dot.performClick(); scroll.post { scroll.smoothScrollTo(0, (row.top - gap * 4).coerceAtLeast(0)) }; return }
            }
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
        group("Cover")
        swatches("Cover colour", "The colour of the book in your bag, and the thin edge of cover that peeks out behind the pages while you read. Covers can still be decorated after binding.", COVER_COLOURS, { it.coverArgb }) { b, c -> b.copy(coverArgb = c) }
        choice("material", "Cover material", "What the cover is made of. It changes the cover's grain in your bag and behind the pages.",
            listOf("leather" to "Leather", "cloth" to "Cloth", "linen" to "Linen", "kraft" to "Kraft card"), { it.coverMaterial }) { b, v -> b.copy(coverMaterial = v) }
        choice("edges", "Page edges", "The edges of the pages, seen down the side of the page as you read and on the closed book: plain paper, gilt gold, or a colour of your choice.",
            listOf("plain" to "Plain", "gilt" to "Gilt", "coloured" to "Coloured"), { it.pageEdges }) { b, v -> b.copy(pageEdges = v) }
        swatches("Edge colour", "Used when the page edges are coloured.", EDGE_COLOURS, { it.edgeArgb }, enabled = { it.pageEdges == "coloured" }) { b, c -> b.copy(edgeArgb = c) }

        group("Paper")
        swatches("Paper colour", "The colour of every page. Picking a dark paper switches the print to light ink so it stays readable.", PAPER_COLOURS, { it.paperArgb }) { b, c -> nightOrDay(b.copy(paperArgb = c)) }
        choice("texture", "Paper texture", "A faint grain in the paper, like real paper stock. Smooth has none.",
            app.gumpaper.ink.text.PaperTexture.KINDS, { it.paperTexture }) { b, v -> b.copy(paperTexture = v) }

        group("Type")
        choice("family", "Body typeface", "The typeface for the Bible text. Atkinson Hyperlegible and Lexend are designed to be easy to read, including with dyslexia.",
            FAMILIES, { it.bodyFamily }) { b, v -> b.copy(bodyFamily = v) }
        choice("family", "Heading typeface", "The typeface for section headings and Psalm titles.", FAMILIES, { it.headingFamily }) { b, v -> b.copy(headingFamily = v) }
        slider("Text size", "How big the Bible text is printed. You can still zoom in and out while reading; this sets the size of the print itself.", 2.6, 5.4, 0.05, { it.bodySizeMm.toDouble() }, { "%.1f pt".format(it / 0.3528) }) { b, v -> b.copy(bodySizeMm = v.toFloat()) }
        slider("Line spacing", "The space between lines of text. More space leaves room to underline and write between the lines.", 1.1, 1.9, 0.02, { it.lineSpacing }, { "%.2f".format(it) }) { b, v -> b.copy(lineSpacing = v) }

        group("Lines and paragraphs")
        choice("lines", "Line endings", "Justified: both edges of the text are straight, as in most printed Bibles. Ragged right: words are evenly spaced and the right edge is uneven.",
            listOf("j" to "Justified", "r" to "Ragged right"), { if (it.justify) "j" else "r" }) { b, v -> b.copy(justify = v == "j") }
        toggle("Hyphenation", "Breaks long words at the end of a line with a hyphen, so lines have fewer wide gaps.", { it.hyphenate }) { b, v -> b.copy(hyphenate = v) }
        choice("paragraphs", "Paragraphs", "Indented: the first line of each paragraph starts a little further in. Spaced: a small gap between paragraphs instead.",
            listOf("i" to "Indented", "s" to "Spaced"), { if (it.paragraphIndent) "i" else "s" }) { b, v -> b.copy(paragraphIndent = v == "i") }

        group("Verses and chapters")
        choice("verseNumbers", "Verse numbers", "In the text: small raised numbers before each verse. In the margin: numbers sit in the page margin beside the line where the verse starts.",
            listOf("SUPERSCRIPT" to "In the text", "MARGIN" to "In the margin"), { it.verseNumbers.name }) { b, v -> b.copy(verseNumbers = BibleBinding.VerseNumbers.valueOf(v)) }
        toggle("Large chapter numbers", "Starts each chapter with a big number, two lines tall, instead of a small one.", { it.dropChapterNumeral }) { b, v -> b.copy(dropChapterNumeral = v) }
        choice("verseLayout", "Verse layout", "Paragraphs: verses run on as in a printed Bible. One verse per line: every verse starts on a new line, which makes verses easy to find and mark.",
            listOf("PARAGRAPHS" to "Paragraphs", "VERSE_PER_LINE" to "One per line"), { it.verseLayout.name }) { b, v -> b.copy(verseLayout = BibleBinding.VerseLayout.valueOf(v)) }
        slider("Space between verses", "Extra space between verses. Used only with one verse per line.", 0.0, 5.0, 0.1, { it.verseGapMm }, { "%.1f mm".format(it) }, enabled = { it.verseLayout == BibleBinding.VerseLayout.VERSE_PER_LINE }) { b, v -> b.copy(verseGapMm = v) }
        choice("chapterPages", "Scroll or pages", "One scroll: each book is one long page you scroll through. Pages: every chapter is its own page with an end, and arrows by the reference move between chapters.",
            listOf("off" to "One scroll", "on" to "Chapter pages"), { if (it.chapterPages) "on" else "off" }) { b, v -> b.copy(chapterPages = v == "on") }

        group("Page layout")
        slider("Text column", "How wide the column of text is. Narrower columns mean shorter lines and a longer book.", 70.0, 170.0, 1.0, { it.columnWidthMm }, { "${it.roundToInt()} mm" }) { b, v -> b.copy(columnWidthMm = v) }
        slider("Left margin", "Blank paper to the left of the text, on the page itself. Handy for notes and drawings right beside the verses.", 6.0, 50.0, 1.0, { it.marginLeftMm }, { "${it.roundToInt()} mm" }) { b, v -> b.copy(marginLeftMm = v) }
        slider("Right margin", "Blank paper to the right of the text, on the page itself. The magic margin beside the page is separate and always there.", 6.0, 50.0, 1.0, { it.marginRightMm }, { "${it.roundToInt()} mm" }) { b, v -> b.copy(marginRightMm = v) }

        group("Printed in the text")
        toggle("Section headings and Psalm titles", "Headings such as \"The Beatitudes\" and the titles above Psalms. They are not part of the original text.", { it.showHeadings }) { b, v -> b.copy(showHeadings = v) }
        toggle("Small caps for LORD", "Prints LORD in small capitals where the Hebrew has God's name, as most English Bibles do.", { it.smallCapsLord }) { b, v -> b.copy(smallCapsLord = v) }
        toggle("Words of Christ in red", "Prints the words Jesus speaks in red, as in a red-letter Bible.", { it.redLetters }) { b, v -> b.copy(redLetters = v) }
        toggle("Footnote markers", "Small raised numbers where the translation has a footnote, for example about another reading. They are marks only; the footnotes themselves are not shown.", { it.footnoteMarkers }) { b, v -> b.copy(footnoteMarkers = v) }
        toggle("Cross-reference letters", "Small raised letters, as in a printed reference Bible, marking words where related verses are listed. They are marks only. To see related verses, press and hold any verse with your finger; that works either way.", { it.xrefLetters }) { b, v -> b.copy(xrefLetters = v) }

        group("Ink colours")
        swatches("Text", "The colour of the Bible text.", TEXT_COLOURS, { it.bodyArgb }) { b, c -> b.copy(bodyArgb = c) }
        swatches("Verse numbers", "The colour of verse numbers.", ACCENT_COLOURS, { it.verseNumberArgb }) { b, c -> b.copy(verseNumberArgb = c) }
        swatches("Headings", "The colour of section headings and Psalm titles.", TEXT_COLOURS + ACCENT_COLOURS.take(4), { it.headingArgb }) { b, c -> b.copy(headingArgb = c) }
        swatches("Words of Christ", "The colour used when words of Christ are printed in red.", RED_COLOURS, { it.christArgb }, enabled = { it.redLetters }) { b, c -> b.copy(christArgb = c) }
        swatches("Chapter numbers", "The colour of chapter numbers.", ACCENT_COLOURS, { it.chapterNumberArgb }) { b, c -> b.copy(chapterNumberArgb = c) }

        group("Magic margin")
        options.addView(explain("The magic margin is the strip of note paper beside your Bible where notes are written; each note shows a clipping of the verses it is about."))
        swatches("Margin paper", "The colour of the magic margin's paper.", PAPER_COLOURS + listOf(0xFFF7EFD9.toInt()), { it.marginPaperArgb }) { b, c -> b.copy(marginPaperArgb = c) }
        choice("ruling", "Margin ruling", "Blank, dotted or lined note paper in the magic margin.", listOf("blank" to "Blank", "dots" to "Dots", "lines" to "Lines"), { it.marginRuling }) { b, v -> b.copy(marginRuling = v) }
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
    private fun group(title: String) {
        options.addView(TextView(context).apply { typeface = Ui.font(context); textSize = 19f; setTextColor(Ui.INK); text = title },
            LinearLayout.LayoutParams(LayoutParams.WRAP_CONTENT, LayoutParams.WRAP_CONTENT).apply { topMargin = gap * 2 + gap / 2 })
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
        row.addView(HelpDot().apply {
            contentDescription = "What is $name?"
            setOnClickListener { helpText.visibility = if (helpText.visibility == View.VISIBLE) View.GONE else View.VISIBLE }
        }, LinearLayout.LayoutParams(Ui.dp(context, 48f).toInt(), Ui.dp(context, 48f).toInt()))
        if (value != null) row.addView(value, LinearLayout.LayoutParams(LayoutParams.WRAP_CONTENT, LayoutParams.WRAP_CONTENT))
        if (end != null) {
            row.addView(View(context), LinearLayout.LayoutParams(0, 1, 1f))
            row.addView(end, LinearLayout.LayoutParams(LayoutParams.WRAP_CONTENT, Ui.dp(context, 48f).toInt()))
        }
        options.addView(row, LinearLayout.LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.WRAP_CONTENT).apply { topMargin = gap / 2 })
        options.addView(helpText)
        return row
    }

    /** A faint pencilled "?" in a soft ring. */
    inner class HelpDot : View(context) {
        private val p = Paint(Paint.ANTI_ALIAS_FLAG).apply { textAlign = Paint.Align.CENTER; typeface = Ui.font(context) }
        init { isClickable = true; tooltipText = "What this does" }
        override fun onDraw(canvas: Canvas) {
            val r = Ui.dp(context, 10f); val cx = width / 2f; val cy = height / 2f
            p.style = Paint.Style.STROKE; p.strokeWidth = Ui.dp(context, 1.2f); p.color = Ui.INK; p.alpha = 90
            canvas.drawCircle(cx, cy, r, p)
            p.style = Paint.Style.FILL; p.textSize = Ui.dp(context, 13f)
            canvas.drawText("?", cx, cy - (p.descent() + p.ascent()) / 2, p)
        }
    }

    /** A drawn option sample (BindSample). */
    inner class SampleView(val kind: String, val value: String, private val face: android.graphics.Typeface? = null) : View(context) {
        override fun onDraw(canvas: android.graphics.Canvas) {
            val k = kotlin.math.min(width / BindSample.W, height / BindSample.H)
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
        binding = next; changed = true
        refreshers.forEach { it() }
        val snapshot = next
        graph.saveHandler.post { runCatching { BibleShelf.saveDraft(graph.writer, draft.id, snapshot) } }
        if (relayout) preview.retypeset() else preview.invalidate()
    }

    /** A choice drawn as samples, each named underneath. */
    private fun choice(kind: String, name: String, help: String, values: List<Pair<String, String>>, get: (BibleBinding) -> String, set: (BibleBinding, String) -> BibleBinding) {
        heading(name, help)
        val row = LinearLayout(context).apply { orientation = LinearLayout.HORIZONTAL; setPadding(0, 0, 0, gap / 3) }
        val chips = values.map { (v, caption) ->
            val face = if (kind == "family") runCatching { graph.fonts.typeface(app.gumpaper.text.layout.FontRef(v)) }.getOrNull() else null
            val chip = LinearLayout(context).apply {
                orientation = LinearLayout.VERTICAL; gravity = Gravity.CENTER_HORIZONTAL
                setPadding(gap / 2, gap / 2, gap / 2, gap / 2)
                contentDescription = "$name: $caption"
                background = GradientDrawable().apply { cornerRadius = Ui.dp(context, 14f); setColor(Ui.palette.pill) }
                isClickable = true
                setOnClickListener { change { b -> set(b, v) } }
                addView(SampleView(kind, v, face), LinearLayout.LayoutParams(Ui.dp(context, 60f).toInt(), Ui.dp(context, 40f).toInt()))
                addView(TextView(context).apply { typeface = Ui.font(context); textSize = 12.5f; setTextColor(Ui.INK); text = caption; gravity = Gravity.CENTER; maxWidth = Ui.dp(context, 96f).toInt() })
            }
            v to chip
        }
        chips.forEach { (_, c) -> row.addView(c, LinearLayout.LayoutParams(LayoutParams.WRAP_CONTENT, LayoutParams.WRAP_CONTENT).apply { rightMargin = gap / 2 }) }
        options.addView(android.widget.HorizontalScrollView(context).apply { isHorizontalScrollBarEnabled = false; addView(row) })
        val refresh = { chips.forEach { (v, c) -> val on = get(binding) == v; (c.background as GradientDrawable).setStroke(Ui.dp(context, if (on) 2.5f else 1f).toInt(), if (on) Ui.ACCENT else Ui.palette.line); c.isSelected = on } }
        refreshers += refresh; refresh()
    }

    /** On and off: a switch, with the sample page showing the difference. */
    private fun toggle(name: String, help: String, get: (BibleBinding) -> Boolean, set: (BibleBinding, Boolean) -> BibleBinding) {
        @Suppress("UseSwitchCompatOrMaterialCode")
        val sw = android.widget.Switch(context).apply { contentDescription = name; minimumWidth = Ui.dp(context, 48f).toInt() }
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
                background = android.graphics.drawable.InsetDrawable(GradientDrawable().apply { shape = GradientDrawable.OVAL; setColor(c) }, Ui.dp(context, 4f).toInt())
                setOnClickListener { change { b -> set(b, c) } }
            }
        }
        chips.forEach { (_, v) -> row.addView(v, LinearLayout.LayoutParams(size, size)) }
        val scroller = android.widget.HorizontalScrollView(context).apply { isHorizontalScrollBarEnabled = false; addView(row) }
        options.addView(scroller)
        val refresh = {
            chips.forEach { (c, v) -> (((v.background as android.graphics.drawable.InsetDrawable).drawable) as GradientDrawable).setStroke(Ui.dp(context, if (get(binding) == c) 3f else 1f).toInt(), if (get(binding) == c) Ui.ACCENT else Ui.palette.line) }
            scroller.alpha = if (enabled(binding)) 1f else 0.4f
        }
        refreshers += refresh; refresh()
    }

    // ---- Leaving and binding ----

    /** Back (NAV-11 step 4): the draft is already saved, so just leave. False on first launch: there is nowhere to go. */
    fun back(): Boolean { if (firstLaunch) return false; saveAndLeave(); return true }

    private fun saveAndLeave() {
        val b = binding
        graph.onSaveThread { BibleShelf.saveDraft(it, draft.id, b) }
        onLater()
    }

    private fun confirmBind() {
        if (firstLaunch && !changed) { bind(); return }
        AlertDialog.Builder(context)
            .setMessage("Binding fixes this Bible's paper and layout for good. Covers can still be decorated later. Bind it now?")
            .setPositiveButton("Bind") { _, _ -> bind() }.setNegativeButton("Not yet", null).show()
    }

    /** Binds now; the whole text is typeset on the save thread (CREATE-05). */
    fun bind() {
        if (busy != null) return
        val b = binding
        val status = Ui.title(context, "Setting the type…", 20f).apply { setBackgroundColor(Ui.CARD and 0x00FFFFFF or 0xEE000000.toInt()); isClickable = true; elevation = Ui.dp(context, 20f) }
        busy = status
        addView(status, LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.MATCH_PARENT))
        graph.saveHandler.post {
            val result = runCatching {
                BibleShelf.saveDraft(graph.writer, draft.id, b)
                // BIBLE-10: binding another Bible keeps the default; the first one bound becomes it.
                val before = BibleShelf.defaultBible(graph.writer, draft.bag)
                val book = BibleShelf.bindDraft(graph.writer, draft.id, PaintMeasurer(graph.fonts), System.currentTimeMillis(), Id::new) { done, total ->
                    post { status.text = "Setting the type: book $done of $total" }
                }
                if (graph.writer.meta("bible.default.${book.bag}").isNullOrEmpty()) BibleShelf.setDefaultBible(graph.writer, book.bag, (before ?: book).id)
                book
            }
            post {
                removeView(status); busy = null
                result.onSuccess { onBound(it) }.onFailure { AlertDialog.Builder(context).setMessage("Binding failed: ${it.message}").setPositiveButton("OK", null).show() }
            }
        }
    }

    fun release() { preview.release() }

    // ---- The live sample page (CREATE-04) ----

    inner class Preview : View(context) {
        /** Screen pixels per millimetre at actual size (CREATE-04). */
        private val k = context.resources.displayMetrics.xdpi / 25.4f
        private val worker = Executors.newSingleThreadExecutor()
        @Volatile private var generation = 0
        var pages: List<FrozenLayout> = emptyList()
            private set
        /** Actual size, panned by finger; otherwise the whole page and margin shrunk to fit. */
        var actualSize = false
            set(v) { field = v; panXMm = 0f; scale = 0f; invalidate() }
        /** While a slider is dragged the scale holds still, so the page doesn't jitter. */
        var holdScale = false
        private var scale = 0f
        private var scrollMm = 0f
        private var panXMm = 0f
        private val fill = Paint(Paint.ANTI_ALIAS_FLAG)
        private val line = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.STROKE }
        private val caption = Paint(Paint.ANTI_ALIAS_FLAG).apply { typeface = Ui.font(context); textSize = Ui.dp(context, 13f) }
        private val ink = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.STROKE; strokeCap = Paint.Cap.ROUND; strokeJoin = Paint.Join.ROUND; color = 0xFF1F2A44.toInt() }
        /** Test strokes in page millimetres, so they stay put when the scale changes. */
        private val strokes = ArrayList<Path>()
        private var live: Path? = null
        private var lastX = 0f
        private var lastY = 0f
        private val r = RectF()
        private val bookShadow = android.graphics.BlurMaskFilter(Ui.dp(context, 5f), android.graphics.BlurMaskFilter.Blur.NORMAL)

        /** The sample: a psalm with a superscription and LORD, and a Gospel passage with headings, red letters, notes and cross references. */
        private val sample: List<BibleTypesetter.Chapter> by lazy {
            val source = draft.textSource ?: return@lazy emptyList()
            val books = runCatching { app.gumpaper.store.BibleImport.books(graph.reader, source).map { it.first } }.getOrDefault(emptyList())
            fun chapter(book: String, n: Int, maxVerse: Int): BibleTypesetter.Chapter? {
                val json = app.gumpaper.store.BibleImport.chapterItems(graph.reader, source, book, n) ?: return null
                val items = ScriptureItem.parseChapter(json)
                val cut = items.indexOfFirst { it is ScriptureItem.Verse && it.verse > maxVerse }.let { if (it < 0) items.size else it }
                return BibleTypesetter.Chapter(n, items.take(cut))
            }
            listOfNotNull(
                if ("PSA" in books) chapter("PSA", 23, 99) else null,
                if ("MAT" in books) chapter("MAT", 5, 12) else null,
            ).ifEmpty { listOfNotNull(books.firstOrNull()?.let { chapter(it, 1, 12) }) }
        }

        /** Typesets the sample off the main thread; a newer change makes older work skip itself. */
        fun retypeset() {
            val b = binding
            val g = ++generation
            worker.execute {
                if (g != generation) return@execute
                val measurer = PaintMeasurer(graph.fonts)
                val out = sample.map { ch ->
                    BibleTypesetter(b.copy(bottomMm = 6.0), measurer, fontHashes = BundledFonts.identities(b.bodyFamily, b.headingFamily)).typeset(listOf(ch))
                }
                post { if (g == generation) { pages = out; invalidate() } }
            }
        }

        fun wipe() { strokes.clear(); live = null; onTestInk(false); invalidate() }
        fun release() { worker.shutdownNow() }

        private val marginMm = 48f
        private val gapMm = 4f
        private val padPx get() = Ui.dp(context, 24f)
        /** Room above the page for the size pill, the captions and the closed book (F14). */
        private val topPx get() = Ui.dp(context, 136f)

        /** The whole spread, page plus magic margin, in millimetres. */
        private fun spreadMm(b: BibleBinding) = b.pageWidthMm.toFloat() + 3f + gapMm + marginMm

        private fun currentScale(b: BibleBinding): Float {
            if (actualSize) return k
            if (scale <= 0f || !holdScale) scale = kotlin.math.min(k, (width - 2 * padPx) / spreadMm(b)).coerceAtLeast(k * 0.25f)
            return scale
        }

        /** Sheets to draw: one per chapter when chapters get their own pages, else one long one. */
        private fun sheets(): List<Pair<Float, Float>> {
            val gaps = if (binding.chapterPages) 8f else 0f
            var y = 0f
            return pages.map { l -> val h = l.heightMm.toFloat(); val s = y to h; y += h + gaps; s }
        }

        override fun onDraw(canvas: Canvas) {
            val b = binding
            canvas.drawColor(Ui.DESK)
            val s = currentScale(b)
            val pw = b.pageWidthMm.toFloat()
            val sheets = sheets()
            val totalMm = sheets.lastOrNull()?.let { it.first + it.second } ?: 60f
            val left = padPx - panXMm * s
            val top = topPx - scrollMm * s
            caption.color = Ui.INK; caption.alpha = 150
            // Captions sit clear of the cover, which reaches 1.5 mm above the page (F13).
            val captionY = top - 1.5f * s - Ui.dp(context, 10f)
            canvas.drawText("Sample page" + if (actualSize) ", actual size" else "", left, captionY, caption)
            val ml = left + (pw + 3f + gapMm) * s; val mr = ml + marginMm * s
            canvas.drawText("Magic margin", ml, captionY, caption)
            canvas.save(); canvas.translate(left, top); canvas.scale(s, s)
            val colours = TextColours(b.bodyArgb, b.verseNumberArgb, b.headingArgb, b.christArgb, b.chapterNumberArgb)
            val edge = when (b.pageEdges) { "gilt" -> 0xFFC9A54A.toInt(); "coloured" -> b.edgeArgb; else -> 0xFFE7DFCF.toInt() }
            for ((i, sh) in sheets.withIndex()) {
                val (y0, h) = sh
                // The cover peeks out behind the page and the page block's edge shows down its side (CREATE-08).
                fill.color = b.coverArgb
                r.set(-1.5f, y0 - 1.5f, pw + 3f, y0 + h + 1.5f); canvas.drawRoundRect(r, 1.5f, 1.5f, fill)
                BindSample.grain(canvas, b.coverMaterial, r)
                fill.color = edge
                r.set(pw - 0.2f, y0 - 0.5f, pw + 1.6f, y0 + h + 0.5f); canvas.drawRect(r, fill)
                line.color = 0x22000000; line.strokeWidth = 0.12f
                var ly = y0; while (ly < y0 + h) { canvas.drawLine(pw, ly, pw + 1.6f, ly + 0.4f, line); ly += 0.7f }
                fill.color = b.paperArgb
                canvas.drawRect(0f, y0, pw, y0 + h, fill)
                canvas.save(); canvas.scale(1f / s, 1f / s)
                app.gumpaper.ink.text.PaperTexture.paint(b.paperTexture, s, 0f, y0 * s)?.let { canvas.drawRect(0f, y0 * s, pw * s, (y0 + h) * s, it) }
                canvas.restore()
                canvas.save(); canvas.translate(0f, y0)
                pages.getOrNull(i)?.let { l -> PrintedText(l, graph.fonts, colours).draw(canvas, app.gumpaper.core.MmRect(0.0, 0.0, l.widthMm, l.heightMm)) }
                canvas.restore()
            }
            // The magic margin beside it, in its own paper and ruling (MARGIN-15).
            val mx = pw + 3f + gapMm
            fill.color = b.marginPaperArgb
            r.set(mx, 0f, mx + marginMm, totalMm); canvas.drawRect(r, fill)
            line.color = 0x30000000; line.strokeWidth = 0.15f; canvas.drawRect(r, line)
            line.color = 0x553B5B8C
            var y = 9f
            while (y < totalMm) {
                when (b.marginRuling) {
                    "lines" -> canvas.drawLine(mx + 3f, y, mx + marginMm - 3f, y, line)
                    "dots" -> { var x = mx + 4f; fill.color = 0x553B5B8C; while (x < mx + marginMm - 3f) { canvas.drawCircle(x, y, 0.3f, fill); x += 5f } }
                }
                y += 7f
            }
            // The disposable writing test: never saved.
            ink.strokeWidth = 0.5f
            strokes.forEach { canvas.drawPath(it, ink) }
            live?.let { canvas.drawPath(it, ink) }
            canvas.restore()
            if (mr > width) plate(canvas, "Drag with a finger to see more", width - padPx, true)
            if (strokes.isEmpty() && live == null) plate(canvas, "Try your pen on the page: this writing is never kept.", padPx, false)
            // The book as it sits closed in the bag: cover, material and page edges at a glance,
            // big enough to judge them (F14), in a printed Bible's proportions, on a soft shadow.
            val bh = Ui.dp(context, 104f)
            val bw = bh * 0.7f
            val bx = width - padPx - bw; val by = Ui.dp(context, 14f)
            fill.color = 0x386B4A2A; fill.maskFilter = bookShadow
            r.set(bx + Ui.dp(context, 3f), by + Ui.dp(context, 5f), bx + bw + Ui.dp(context, 2f), by + bh + Ui.dp(context, 4f)); canvas.drawRoundRect(r, bw * 0.06f, bw * 0.06f, fill)
            fill.maskFilter = null
            BindSample.closedBook(canvas, bx, by, bw, bh, b.coverArgb, b.coverMaterial, edge)
            caption.alpha = 150
            canvas.drawText("Your Bible, closed", bx - caption.measureText("Your Bible, closed") - Ui.dp(context, 12f), by + bh / 2, caption)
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

        private fun toPage(x: Float, y: Float): Pair<Float, Float> {
            val s = currentScale(binding)
            return ((x - padPx) / s + panXMm) to ((y - topPx) / s + scrollMm)
        }

        override fun onTouchEvent(e: MotionEvent): Boolean {
            val stylus = e.getToolType(0) == MotionEvent.TOOL_TYPE_STYLUS
            val s = currentScale(binding)
            when (e.actionMasked) {
                MotionEvent.ACTION_DOWN -> if (stylus) { val (x, y) = toPage(e.x, e.y); live = Path().apply { moveTo(x, y) } } else { lastX = e.x; lastY = e.y }
                MotionEvent.ACTION_MOVE -> if (live != null) {
                    for (i in 0 until e.historySize) { val (x, y) = toPage(e.getHistoricalX(i), e.getHistoricalY(i)); live!!.lineTo(x, y) }
                    val (x, y) = toPage(e.x, e.y); live!!.lineTo(x, y); invalidate()
                } else {
                    val totalMm = sheets().lastOrNull()?.let { it.first + it.second } ?: 0f
                    scrollMm = (scrollMm + (lastY - e.y) / s).coerceIn(0f, (totalMm - height / 2f / s).coerceAtLeast(0f))
                    val spread = spreadMm(binding)
                    panXMm = (panXMm + (lastX - e.x) / s).coerceIn(0f, (spread - (width - 2 * padPx) / s).coerceAtLeast(0f))
                    lastX = e.x; lastY = e.y; invalidate()
                }
                MotionEvent.ACTION_UP, MotionEvent.ACTION_CANCEL -> { live?.let { strokes += it; onTestInk(true) }; live = null; invalidate() }
            }
            return true
        }
    }

    companion object {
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
