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
        // UX-13: no words on the page of options. Every row shows what it changes, drawn.
        val actions = LinearLayout(context).apply { orientation = LinearLayout.HORIZONTAL }
        actions.addView(Ui.iconPill(context, app.gumpaper.app.IconDrawable.Icon.DONE, if (firstLaunch) "Bind with defaults" else "Bind") { confirmBind() })
        if (!firstLaunch) actions.addView(Ui.iconPill(context, app.gumpaper.app.IconDrawable.Icon.CLOSE, "Later") { saveAndLeave() }, LinearLayout.LayoutParams(LayoutParams.WRAP_CONTENT, LayoutParams.WRAP_CONTENT).apply { leftMargin = gap })
        actions.addView(Ui.iconPill(context, app.gumpaper.app.IconDrawable.Icon.SPONGE, "Wipe test ink") { preview.wipe() }, LinearLayout.LayoutParams(LayoutParams.WRAP_CONTENT, LayoutParams.WRAP_CONTENT).apply { leftMargin = gap })
        options.addView(actions)

        section()
        swatches("cover", "Cover colour", COVER_COLOURS, { it.coverArgb }) { b, c -> b.copy(coverArgb = c) }
        choice("material", "Cover material", listOf("leather", "cloth", "linen", "kraft"), { it.coverMaterial }) { b, v -> b.copy(coverMaterial = v) }
        choice("edges", "Page edges", listOf("plain", "gilt", "coloured"), { it.pageEdges }) { b, v -> b.copy(pageEdges = v) }
        swatches("edge", "Edge colour", EDGE_COLOURS, { it.edgeArgb }) { b, c -> b.copy(edgeArgb = c) }
        swatches("paper", "Paper colour", PAPER_COLOURS, { it.paperArgb }) { b, c -> nightOrDay(b.copy(paperArgb = c)) }
        choice("texture", "Paper texture", app.gumpaper.ink.text.PaperTexture.KINDS.map { it.first }, { it.paperTexture }) { b, v -> b.copy(paperTexture = v) }

        section()
        choice("family", "Body typeface", FAMILIES.map { it.first }, { it.bodyFamily }) { b, v -> b.copy(bodyFamily = v) }
        choice("family", "Heading typeface", FAMILIES.map { it.first }, { it.headingFamily }, heading = "heading") { b, v -> b.copy(headingFamily = v) }
        slider("size", "Text size", 2.6, 5.4, 0.05, { it.bodySizeMm.toDouble() }, { "%.1f pt".format(it / 0.3528) }) { b, v -> b.copy(bodySizeMm = v.toFloat()) }
        slider("spacing", "Line spacing", 1.1, 1.9, 0.02, { it.lineSpacing }, { "%.2f".format(it) }) { b, v -> b.copy(lineSpacing = v) }
        choice("lines", "Lines", listOf("j", "r"), { if (it.justify) "j" else "r" }) { b, v -> b.copy(justify = v == "j") }
        toggle("hyphenate", "Hyphenation", { it.hyphenate }) { b, v -> b.copy(hyphenate = v) }
        choice("paragraphs", "Paragraphs", listOf("i", "s"), { if (it.paragraphIndent) "i" else "s" }) { b, v -> b.copy(paragraphIndent = v == "i") }

        section()
        choice("verseNumbers", "Verse numbers", listOf("SUPERSCRIPT", "MARGIN"), { it.verseNumbers.name }) { b, v -> b.copy(verseNumbers = BibleBinding.VerseNumbers.valueOf(v)) }
        toggle("dropNumeral", "Large chapter numbers", { it.dropChapterNumeral }) { b, v -> b.copy(dropChapterNumeral = v) }
        toggle("chapterPages", "Each chapter on its own page", { it.chapterPages }) { b, v -> b.copy(chapterPages = v) }
        choice("verseLayout", "Verse layout", listOf("PARAGRAPHS", "VERSE_PER_LINE"), { it.verseLayout.name }) { b, v -> b.copy(verseLayout = BibleBinding.VerseLayout.valueOf(v)) }
        slider("versegap", "Space between verses", 0.0, 5.0, 0.1, { it.verseGapMm }, { "%.1f mm".format(it) }) { b, v -> b.copy(verseGapMm = v) }

        section()
        slider("column", "Text column", 70.0, 170.0, 1.0, { it.columnWidthMm }, { "${it.roundToInt()} mm" }) { b, v -> b.copy(columnWidthMm = v) }
        slider("marginLeft", "Left margin", 6.0, 50.0, 1.0, { it.marginLeftMm }, { "${it.roundToInt()} mm" }) { b, v -> b.copy(marginLeftMm = v) }
        slider("marginRight", "Right margin", 6.0, 50.0, 1.0, { it.marginRightMm }, { "${it.roundToInt()} mm" }) { b, v -> b.copy(marginRightMm = v) }

        section()
        toggle("headings", "Section headings and Psalm titles", { it.showHeadings }) { b, v -> b.copy(showHeadings = v) }
        toggle("smallCaps", "Small caps for LORD", { it.smallCapsLord }) { b, v -> b.copy(smallCapsLord = v) }
        toggle("redLetters", "Words of Christ in red", { it.redLetters }) { b, v -> b.copy(redLetters = v) }
        toggle("footnotes", "Footnote markers", { it.footnoteMarkers }) { b, v -> b.copy(footnoteMarkers = v) }
        toggle("xrefs", "Cross-reference letters", { it.xrefLetters }) { b, v -> b.copy(xrefLetters = v) }

        section()
        swatches("text", "Text", TEXT_COLOURS, { it.bodyArgb }) { b, c -> b.copy(bodyArgb = c) }
        swatches("verse", "Verse numbers", ACCENT_COLOURS, { it.verseNumberArgb }) { b, c -> b.copy(verseNumberArgb = c) }
        swatches("heading", "Headings", TEXT_COLOURS + ACCENT_COLOURS.take(4), { it.headingArgb }) { b, c -> b.copy(headingArgb = c) }
        swatches("christ", "Words of Christ", RED_COLOURS, { it.christArgb }) { b, c -> b.copy(christArgb = c) }
        swatches("chapter", "Chapter numbers", ACCENT_COLOURS, { it.chapterNumberArgb }) { b, c -> b.copy(chapterNumberArgb = c) }

        section()
        swatches("margin", "Margin paper", PAPER_COLOURS + listOf(0xFFF7EFD9.toInt()), { it.marginPaperArgb }) { b, c -> b.copy(marginPaperArgb = c) }
        choice("ruling", "Ruling", listOf("blank", "dots", "lines"), { it.marginRuling }) { b, v -> b.copy(marginRuling = v) }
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

    /** A soft stitched line between groups of options, instead of a written section title. */
    private fun section() {
        options.addView(View(context).apply {
            background = GradientDrawable().apply { setColor(Ui.palette.line) }
        }, LinearLayout.LayoutParams(LayoutParams.MATCH_PARENT, Ui.dp(context, 1.5f).toInt()).apply { topMargin = gap * 2; bottomMargin = gap })
    }

    /** A row heading: a small drawing of what the row changes; [name] is for TalkBack and long-press. */
    private fun heading(icon: String, name: String, value: TextView? = null): LinearLayout = LinearLayout(context).apply {
        orientation = LinearLayout.HORIZONTAL; gravity = Gravity.CENTER_VERTICAL
        setPadding(0, gap / 2, 0, gap / 4)
        addView(SampleView("icon", icon).apply { contentDescription = name; tooltipText = name },
            LinearLayout.LayoutParams(Ui.dp(context, 42f).toInt(), Ui.dp(context, 28f).toInt()))
        if (value != null) addView(value, LinearLayout.LayoutParams(LayoutParams.WRAP_CONTENT, LayoutParams.WRAP_CONTENT).apply { leftMargin = gap })
        options.addView(this)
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

    /**
     * A choice drawn as samples (UX-13): each chip shows what the option does. [kind] picks the
     * drawing, [heading] the row's icon (none when the samples speak for themselves).
     */
    private fun choice(kind: String, name: String, values: List<String>, get: (BibleBinding) -> String, heading: String? = null, set: (BibleBinding, String) -> BibleBinding) {
        heading?.let { heading(it, name) }
        val row = LinearLayout(context).apply { orientation = LinearLayout.HORIZONTAL; setPadding(0, gap / 3, 0, gap / 3) }
        val chips = values.map { v ->
            val face = if (kind == "family") runCatching { graph.fonts.typeface(app.gumpaper.text.layout.FontRef(v)) }.getOrNull() else null
            v to SampleView(kind, v, face).apply {
                contentDescription = "$name: $v"; tooltipText = contentDescription
                background = GradientDrawable().apply { cornerRadius = Ui.dp(context, 14f); setColor(Ui.palette.pill) }
                setOnClickListener { change { b -> set(b, v) } }
            }
        }
        chips.forEach { (_, c) -> row.addView(c, LinearLayout.LayoutParams(Ui.dp(context, 66f).toInt(), Ui.dp(context, 48f).toInt()).apply { rightMargin = gap / 2 }) }
        options.addView(android.widget.HorizontalScrollView(context).apply { isHorizontalScrollBarEnabled = false; addView(row) })
        val refresh = { chips.forEach { (v, c) -> (c.background as GradientDrawable).setStroke(Ui.dp(context, if (get(binding) == v) 2.5f else 1f).toInt(), if (get(binding) == v) Ui.ACCENT else Ui.palette.line); c.isSelected = get(binding) == v } }
        refreshers += refresh; refresh()
    }

    /** On and off as two samples of the feature: with it, and the same scrap without it. */
    private fun toggle(kind: String, name: String, get: (BibleBinding) -> Boolean, set: (BibleBinding, Boolean) -> BibleBinding) =
        choice(kind, name, listOf("on", "off"), { if (get(it)) "on" else "off" }) { b, v -> set(b, v == "on") }

    private fun slider(icon: String, name: String, min: Double, max: Double, step: Double, get: (BibleBinding) -> Double, show: (Double) -> String, set: (BibleBinding, Double) -> BibleBinding) {
        val l = TextView(context).apply { typeface = Ui.font(context); textSize = 14f; setTextColor(Ui.INK) }
        heading(icon, name, l)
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
            l.text = show(v)
            val p = ((v - min) / step).roundToInt().coerceIn(0, steps)
            if (bar.progress != p) bar.progress = p
        }
        refreshers += refresh; refresh()
    }

    private fun swatches(icon: String, name: String, colours: List<Int>, get: (BibleBinding) -> Int, set: (BibleBinding, Int) -> BibleBinding) {
        heading(icon, name)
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
