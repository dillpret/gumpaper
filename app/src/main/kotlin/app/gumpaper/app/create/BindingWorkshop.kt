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
    private val gap = Ui.dp(context, 10f).toInt()
    private val refreshers = ArrayList<() -> Unit>()
    private var busy: TextView? = null

    init {
        isClickable = true
        setBackgroundColor(Ui.DESK)
        val row = LinearLayout(context).apply { orientation = LinearLayout.HORIZONTAL }
        val scroll = ScrollView(context).apply { addView(options); isVerticalScrollBarEnabled = true }
        scroll.background = GradientDrawable().apply { setColor(Ui.CARD and 0x00FFFFFF or 0xF7000000.toInt()) }
        row.addView(scroll, LinearLayout.LayoutParams(0, LayoutParams.MATCH_PARENT, 0.4f))
        row.addView(preview, LinearLayout.LayoutParams(0, LayoutParams.MATCH_PARENT, 0.6f))
        addView(row, LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.MATCH_PARENT))
        buildOptions()
        setOnApplyWindowInsetsListener { v, insets -> @Suppress("DEPRECATION") v.setPadding(insets.systemWindowInsetLeft, insets.systemWindowInsetTop, insets.systemWindowInsetRight, insets.systemWindowInsetBottom); insets }
        preview.retypeset()
    }

    // ---- Options (CREATE-08) ----

    private fun buildOptions() {
        options.setPadding(gap * 2, gap * 2, gap * 2, gap * 4)
        options.addView(Ui.title(context, if (firstLaunch) "Your Bible" else "A new Bible", 24f).apply { gravity = Gravity.START })
        options.addView(TextView(context).apply { typeface = app.gumpaper.app.Ui.font(context);
            text = if (firstLaunch) "Everything is ready as it is. Bind it now, or make it your own first; you can bind other Bibles later."
            else "Changes are saved as you go. Binding fixes the paper and layout for good."
            textSize = 14f; setTextColor(Ui.INK); alpha = 0.75f; setPadding(0, gap / 2, 0, gap)
        })
        val actions = LinearLayout(context).apply { orientation = LinearLayout.HORIZONTAL }
        actions.addView(Ui.pill(context, if (firstLaunch) "Bind with defaults" else "Bind") { confirmBind() }.also { it.contentDescription = "Bind" })
        if (!firstLaunch) actions.addView(Ui.pill(context, "Later") { saveAndLeave() }, LinearLayout.LayoutParams(LayoutParams.WRAP_CONTENT, LayoutParams.WRAP_CONTENT).apply { leftMargin = gap })
        actions.addView(Ui.iconPill(context, app.gumpaper.app.IconDrawable.Icon.SPONGE, "Wipe test ink") { preview.wipe() }, LinearLayout.LayoutParams(LayoutParams.WRAP_CONTENT, LayoutParams.WRAP_CONTENT).apply { leftMargin = gap })
        options.addView(actions)

        section("Cover and paper")
        swatches("Cover colour", COVER_COLOURS, { it.coverArgb }) { b, c -> b.copy(coverArgb = c) }
        choice("Cover material", listOf("leather" to "Leather", "cloth" to "Cloth", "linen" to "Linen", "kraft" to "Kraft card"), { it.coverMaterial }) { b, v -> b.copy(coverMaterial = v) }
        choice("Page edges", listOf("plain" to "Plain", "gilt" to "Gilt", "coloured" to "Coloured"), { it.pageEdges }) { b, v -> b.copy(pageEdges = v) }
        swatches("Edge colour", EDGE_COLOURS, { it.edgeArgb }) { b, c -> b.copy(edgeArgb = c) }
        swatches("Paper colour", PAPER_COLOURS, { it.paperArgb }) { b, c -> nightOrDay(b.copy(paperArgb = c)) }
        choice("Paper texture", app.gumpaper.ink.text.PaperTexture.KINDS, { it.paperTexture }) { b, v -> b.copy(paperTexture = v) }

        section("Type")
        choice("Body typeface", FAMILIES, { it.bodyFamily }, layout = true) { b, v -> b.copy(bodyFamily = v) }
        choice("Heading typeface", FAMILIES, { it.headingFamily }, layout = true) { b, v -> b.copy(headingFamily = v) }
        slider("Text size", 2.6, 5.4, 0.05, { it.bodySizeMm.toDouble() }, { "%.1f pt".format(it / 0.3528) }) { b, v -> b.copy(bodySizeMm = v.toFloat()) }
        slider("Line spacing", 1.1, 1.9, 0.02, { it.lineSpacing }, { "%.2f".format(it) }) { b, v -> b.copy(lineSpacing = v) }
        choice("Lines", listOf("j" to "Justified", "r" to "Ragged right"), { if (it.justify) "j" else "r" }, layout = true) { b, v -> b.copy(justify = v == "j") }
        toggle("Hyphenation", { it.hyphenate }) { b, v -> b.copy(hyphenate = v) }
        choice("Paragraphs", listOf("i" to "First-line indent", "s" to "Space between"), { if (it.paragraphIndent) "i" else "s" }, layout = true) { b, v -> b.copy(paragraphIndent = v == "i") }

        section("Verses and chapters")
        choice("Verse numbers", listOf("SUPERSCRIPT" to "In the text", "MARGIN" to "In the margin"), { it.verseNumbers.name }, layout = true) { b, v -> b.copy(verseNumbers = BibleBinding.VerseNumbers.valueOf(v)) }
        toggle("Large chapter numbers", { it.dropChapterNumeral }) { b, v -> b.copy(dropChapterNumeral = v) }
        toggle("Each chapter on its own page", { it.chapterPages }) { b, v -> b.copy(chapterPages = v) }
        choice("Verse layout", listOf("PARAGRAPHS" to "Paragraphs", "VERSE_PER_LINE" to "One verse per line"), { it.verseLayout.name }, layout = true) { b, v -> b.copy(verseLayout = BibleBinding.VerseLayout.valueOf(v)) }
        slider("Space between verses", 0.0, 5.0, 0.1, { it.verseGapMm }, { "%.1f mm".format(it) }) { b, v -> b.copy(verseGapMm = v) }

        section("Page")
        slider("Text column", 70.0, 170.0, 1.0, { it.columnWidthMm }, { "${it.roundToInt()} mm" }) { b, v -> b.copy(columnWidthMm = v) }
        slider("Left margin", 6.0, 50.0, 1.0, { it.marginLeftMm }, { "${it.roundToInt()} mm" }) { b, v -> b.copy(marginLeftMm = v) }
        slider("Right margin", 6.0, 50.0, 1.0, { it.marginRightMm }, { "${it.roundToInt()} mm" }) { b, v -> b.copy(marginRightMm = v) }

        section("What the text shows")
        toggle("Section headings and Psalm titles", { it.showHeadings }) { b, v -> b.copy(showHeadings = v) }
        toggle("Small caps for LORD", { it.smallCapsLord }) { b, v -> b.copy(smallCapsLord = v) }
        toggle("Words of Christ in red", { it.redLetters }) { b, v -> b.copy(redLetters = v) }
        toggle("Footnote markers", { it.footnoteMarkers }) { b, v -> b.copy(footnoteMarkers = v) }
        toggle("Cross-reference letters", { it.xrefLetters }) { b, v -> b.copy(xrefLetters = v) }

        section("Text colours")
        swatches("Text", TEXT_COLOURS, { it.bodyArgb }) { b, c -> b.copy(bodyArgb = c) }
        swatches("Verse numbers", ACCENT_COLOURS, { it.verseNumberArgb }) { b, c -> b.copy(verseNumberArgb = c) }
        swatches("Headings", TEXT_COLOURS + ACCENT_COLOURS.take(4), { it.headingArgb }) { b, c -> b.copy(headingArgb = c) }
        swatches("Words of Christ", RED_COLOURS, { it.christArgb }) { b, c -> b.copy(christArgb = c) }
        swatches("Chapter numbers", ACCENT_COLOURS, { it.chapterNumberArgb }) { b, c -> b.copy(chapterNumberArgb = c) }

        section("Magic margin")
        swatches("Margin paper", PAPER_COLOURS + listOf(0xFFF7EFD9.toInt()), { it.marginPaperArgb }) { b, c -> b.copy(marginPaperArgb = c) }
        choice("Ruling", listOf("blank" to "Blank", "dots" to "Dots", "lines" to "Lines"), { it.marginRuling }) { b, v -> b.copy(marginRuling = v) }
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

    private fun section(title: String) {
        options.addView(TextView(context).apply { typeface = app.gumpaper.app.Ui.font(context);
            text = title; textSize = 18f; setTextColor(Ui.ACCENT); setPadding(0, gap * 2, 0, gap / 2)
        })
    }

    private fun label(text: String) = TextView(context).apply { typeface = app.gumpaper.app.Ui.font(context); this.text = text; textSize = 14f; setTextColor(Ui.INK); setPadding(0, gap / 2, 0, gap / 3) }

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

    private fun choice(name: String, values: List<Pair<String, String>>, get: (BibleBinding) -> String, @Suppress("UNUSED_PARAMETER") layout: Boolean = false, set: (BibleBinding, String) -> BibleBinding) {
        options.addView(label(name))
        val row = LinearLayout(context).apply { orientation = LinearLayout.HORIZONTAL }
        val pills = values.map { (v, text) -> v to Ui.pill(context, text) { change { b -> set(b, v) } }.also { it.textSize = 14f } }
        pills.forEach { (_, p) -> row.addView(p, LinearLayout.LayoutParams(LayoutParams.WRAP_CONTENT, LayoutParams.WRAP_CONTENT).apply { rightMargin = gap / 2 }) }
        options.addView(android.widget.HorizontalScrollView(context).apply { isHorizontalScrollBarEnabled = false; addView(row) })
        val refresh = { pills.forEach { (v, p) -> Ui.selected(p, get(binding) == v) } }
        refreshers += refresh; refresh()
    }

    private fun toggle(name: String, get: (BibleBinding) -> Boolean, set: (BibleBinding, Boolean) -> BibleBinding) =
        choice(name, listOf("on" to "On", "off" to "Off"), { if (get(it)) "on" else "off" }) { b, v -> set(b, v == "on") }

    private fun slider(name: String, min: Double, max: Double, step: Double, get: (BibleBinding) -> Double, show: (Double) -> String, set: (BibleBinding, Double) -> BibleBinding) {
        val l = label(name)
        options.addView(l)
        val steps = ((max - min) / step).roundToInt()
        val bar = SeekBar(context).apply {
            this.max = steps
            contentDescription = name
            setOnSeekBarChangeListener(object : SeekBar.OnSeekBarChangeListener {
                override fun onProgressChanged(sb: SeekBar, p: Int, fromUser: Boolean) { if (fromUser) change { b -> set(b, min + p * step) } }
                override fun onStartTrackingTouch(sb: SeekBar) = Unit
                override fun onStopTrackingTouch(sb: SeekBar) = Unit
            })
        }
        options.addView(bar, LinearLayout.LayoutParams(LayoutParams.MATCH_PARENT, Ui.dp(context, 48f).toInt()))
        val refresh = {
            val v = get(binding)
            l.text = "$name: ${show(v)}"
            val p = ((v - min) / step).roundToInt().coerceIn(0, steps)
            if (bar.progress != p) bar.progress = p
        }
        refreshers += refresh; refresh()
    }

    private fun swatches(name: String, colours: List<Int>, get: (BibleBinding) -> Int, set: (BibleBinding, Int) -> BibleBinding) {
        options.addView(label(name))
        val row = LinearLayout(context).apply { orientation = LinearLayout.HORIZONTAL }
        val size = Ui.dp(context, 40f).toInt()
        val chips = colours.map { c ->
            c to View(context).apply {
                contentDescription = "$name ${Integer.toHexString(c)}"
                background = GradientDrawable().apply { shape = GradientDrawable.OVAL; setColor(c) }
                setOnClickListener { change { b -> set(b, c) } }
            }
        }
        chips.forEach { (_, v) -> row.addView(v, LinearLayout.LayoutParams(size, size).apply { rightMargin = gap / 2 }) }
        options.addView(android.widget.HorizontalScrollView(context).apply { isHorizontalScrollBarEnabled = false; addView(row) })
        val refresh = {
            chips.forEach { (c, v) -> (v.background as GradientDrawable).setStroke(Ui.dp(context, if (get(binding) == c) 3f else 1f).toInt(), if (get(binding) == c) Ui.ACCENT else Ui.palette.line) }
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
        private val k = context.resources.displayMetrics.xdpi / 25.4f
        private val worker = Executors.newSingleThreadExecutor()
        @Volatile private var generation = 0
        var pages: List<FrozenLayout> = emptyList()
            private set
        private var scrollPx = 0f
        private val fill = Paint(Paint.ANTI_ALIAS_FLAG)
        private val line = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.STROKE }
        private val ink = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.STROKE; strokeCap = Paint.Cap.ROUND; strokeJoin = Paint.Join.ROUND; color = 0xFF1F2A44.toInt() }
        private val strokes = ArrayList<Path>()
        private var live: Path? = null
        private var lastY = 0f
        private val r = RectF()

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

        fun retypeset() {
            val b = binding
            val g = ++generation
            worker.execute {
                val measurer = PaintMeasurer(graph.fonts)
                val out = sample.map { ch ->
                    BibleTypesetter(b.copy(bottomMm = 6.0), measurer, fontHashes = BundledFonts.identities(b.bodyFamily, b.headingFamily)).typeset(listOf(ch))
                }
                post { if (g == generation) { pages = out; invalidate() } }
            }
        }

        fun wipe() { strokes.clear(); live = null; invalidate() }
        fun release() { worker.shutdownNow() }

        private val pageLeft get() = Ui.dp(context, 24f)
        private val pageTop get() = Ui.dp(context, 24f) - scrollPx

        override fun onDraw(canvas: Canvas) {
            val b = binding
            canvas.drawColor(Ui.DESK)
            val pw = b.pageWidthMm.toFloat() * k
            val total = pages.sumOf { it.heightMm }.toFloat() * k
            val left = pageLeft; val top = pageTop
            // The cover peeks out a little behind the page edges, as in study (CREATE-08).
            fill.color = b.coverArgb
            r.set(left - 1.5f * k, top - 1.5f * k, left + pw + 1.5f * k, top + total + 1.5f * k); canvas.drawRoundRect(r, 1.5f * k, 1.5f * k, fill)
            fill.color = when (b.pageEdges) { "gilt" -> 0xFFC9A54A.toInt(); "coloured" -> b.edgeArgb; else -> 0xFFE7DFCF.toInt() }
            r.set(left + pw - 0.2f * k, top - 0.6f * k, left + pw + 0.8f * k, top + total + 0.6f * k); canvas.drawRect(r, fill)
            fill.color = b.paperArgb
            canvas.drawRect(left, top, left + pw, top + total, fill)
            app.gumpaper.ink.text.PaperTexture.paint(b.paperTexture, k, left, top)?.let { canvas.drawRect(left, top, left + pw, top + total, it) }
            // The magic margin beside it, in its own paper and ruling (MARGIN-15).
            val ml = left + pw + 2f * k; val mr = width.toFloat() - Ui.dp(context, 12f)
            if (mr > ml + 10 * k) {
                fill.color = b.marginPaperArgb
                canvas.drawRect(ml, top, mr, top + total, fill)
                line.color = 0x22000000; line.strokeWidth = 0.15f * k
                var y = top + 9f * k
                while (y < top + total) {
                    when (b.marginRuling) {
                        "lines" -> canvas.drawLine(ml + 3 * k, y, mr - 3 * k, y, line)
                        "dots" -> { var x = ml + 4 * k; fill.color = 0x33000000; while (x < mr - 3 * k) { canvas.drawCircle(x, y, 0.25f * k, fill); x += 5 * k }; fill.color = b.marginPaperArgb }
                    }
                    y += 7f * k
                }
            }
            val colours = TextColours(b.bodyArgb, b.verseNumberArgb, b.headingArgb, b.christArgb, b.chapterNumberArgb)
            var y = top
            for (l in pages) {
                canvas.save(); canvas.translate(left, y); canvas.scale(k, k)
                PrintedText(l, graph.fonts, colours).draw(canvas, app.gumpaper.core.MmRect(0.0, 0.0, l.widthMm, l.heightMm))
                canvas.restore()
                y += l.heightMm.toFloat() * k
            }
            // The disposable writing test: never saved.
            ink.strokeWidth = 0.5f * k
            canvas.save(); canvas.translate(0f, -scrollPx)
            strokes.forEach { canvas.drawPath(it, ink) }
            live?.let { canvas.drawPath(it, ink) }
            canvas.restore()
        }

        override fun onTouchEvent(e: MotionEvent): Boolean {
            val stylus = e.getToolType(0) == MotionEvent.TOOL_TYPE_STYLUS
            when (e.actionMasked) {
                MotionEvent.ACTION_DOWN -> if (stylus) live = Path().apply { moveTo(e.x, e.y + scrollPx) } else lastY = e.y
                MotionEvent.ACTION_MOVE -> if (live != null) {
                    for (i in 0 until e.historySize) live!!.lineTo(e.getHistoricalX(i), e.getHistoricalY(i) + scrollPx)
                    live!!.lineTo(e.x, e.y + scrollPx); invalidate()
                } else {
                    val total = pages.sumOf { it.heightMm }.toFloat() * k
                    scrollPx = (scrollPx + lastY - e.y).coerceIn(0f, (total - height / 2f).coerceAtLeast(0f)); lastY = e.y; invalidate()
                }
                MotionEvent.ACTION_UP, MotionEvent.ACTION_CANCEL -> { live?.let { strokes += it }; live = null; invalidate() }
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
