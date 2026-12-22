package app.gumpaper.app.study

import android.annotation.SuppressLint
import android.content.Context
import android.graphics.Canvas
import android.graphics.Paint
import android.graphics.Path
import android.graphics.Rect
import android.graphics.drawable.GradientDrawable
import android.text.InputType
import android.view.Gravity
import android.view.View
import android.view.inputmethod.EditorInfo
import android.view.inputmethod.InputMethodManager
import android.widget.EditText
import android.widget.FrameLayout
import android.widget.HorizontalScrollView
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.SeekBar
import android.widget.TextView
import app.gumpaper.app.Ui
import app.gumpaper.app.bag.SwatchGrid
import app.gumpaper.app.create.BindingWorkshop
import app.gumpaper.app.create.NotebookWorkshop
import app.gumpaper.app.pictures.ObjectArt
import app.gumpaper.app.pictures.SheetCell
import app.gumpaper.core.Id
import app.gumpaper.core.MmRect
import app.gumpaper.core.model.CutEdge
import app.gumpaper.core.model.CutShape
import app.gumpaper.core.model.ObjectLook
import app.gumpaper.core.model.Sheet
import app.gumpaper.core.model.SheetPattern
import app.gumpaper.core.model.SheetRuling
import app.gumpaper.core.model.SurfaceKind
import app.gumpaper.ink.text.AndroidFonts
import app.gumpaper.ink.text.BibleArt
import app.gumpaper.ink.text.PaperTexture
import app.gumpaper.ink.text.PrintedText
import app.gumpaper.ink.text.TextColours
import app.gumpaper.text.layout.BibleBinding
import app.gumpaper.text.layout.BundledFonts
import app.gumpaper.text.layout.Clipping
import app.gumpaper.text.layout.FontRef
import app.gumpaper.text.layout.FrozenLayout
import app.gumpaper.text.layout.NotebookBinding
import app.gumpaper.text.paste.PasteReader
import app.gumpaper.text.paste.PasteStyle
import app.gumpaper.text.paste.TypedText
import java.util.concurrent.Executors
import kotlin.math.ceil
import kotlin.math.roundToInt

/**
 * Pasted text before it is placed (PASTE-01): the scrap as it will be printed, scrolling when it
 * is long (PASTE-04), beside the few choices that are fixed once it is on the page (PASTE-02):
 * the source line, typeface, size, width, text colour and paper. It opens over the page, which
 * stays where it was. The text is set again on a worker as choices change, always the newest one,
 * so dragging a slider never waits for a long paste.
 */
@SuppressLint("ViewConstructor")
class PastePreview(
    context: Context,
    private val fonts: AndroidFonts,
    private val art: ClipArt,
    text: TypedText,
    style: PasteStyle,
    private val page: NotebookBinding,
    /** The bag's swatch box, offered for the text colour. */
    swatches: List<Int>,
    /** The bag's paper scraps, offered beside plain clipping paper. */
    papers: List<Sheet>,
    paper: ObjectLook?,
    private val objects: ObjectArt,
    private val bag: Id,
    private val onPlace: (TypedText, PasteStyle, FrozenLayout, ObjectLook?) -> Unit,
    private val onClose: () -> Unit,
) : FrameLayout(context) {
    private val text = text.limited(PasteReader.MAX_CHARS)
    /** Longer than a clipping holds, so its end was left out (PASTE-04 [Gate]). */
    private val cut = text.plain.length > this.text.plain.length
    private val words = this.text.plain.split(Regex("\\s+")).count { it.isNotEmpty() }

    /** A scrap is never wider than its page. */
    private val widest = (page.widthMm?.let { it - 4.0 } ?: PasteStyle.MAX_WIDTH_MM).coerceIn(PasteStyle.MIN_WIDTH_MM, PasteStyle.MAX_WIDTH_MM)

    internal var style = style.copy(widthMm = style.widthMm.coerceAtMost(widest))
        private set
    /** The bag's paper it is printed on, or null for plain clipping paper. */
    internal var paper: ObjectLook? = paper
        private set
    /** The set text for [style], or null while it is being set. */
    internal var layout: FrozenLayout? = null
        private set
    @Volatile private var asked = 0
    private var placeWhenSet = false

    private val gap = Ui.dp(context, 8f).toInt()
    private val refreshers = ArrayList<() -> Unit>()
    private val options = LinearLayout(context).apply {
        orientation = LinearLayout.VERTICAL
        // Room for the scroll bar beside the values, and for the ring round the first swatch.
        setPadding(Ui.dp(context, 4f).toInt(), 0, Ui.dp(context, 14f).toInt(), Ui.dp(context, 8f).toInt()); clipToPadding = false; clipChildren = false
    }
    private val note = TextView(context).apply { typeface = Ui.font(context); textSize = 14f; setTextColor(Ui.INK); alpha = 0.8f }
    private val print = PrintView(context)
    internal val scroller = ScrollView(context).apply {
        addView(print, LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.WRAP_CONTENT))
        setOnScrollChangeListener { _, _, _, _, _ -> print.invalidate() }
        // The desk the scrap lies on, so its own paper stands out whatever its colour.
        background = GradientDrawable().apply { cornerRadius = Ui.dp(context, 12f); setColor(Ui.palette.desk) }
        clipToOutline = true
    }
    private val sourceField = EditText(context).apply {
        typeface = Ui.font(context); textSize = 16f; setTextColor(Ui.INK)
        setHintTextColor((Ui.INK and 0xFFFFFF) or 0x99000000.toInt())
        hint = "Author, title or link (optional)"; contentDescription = "Source"
        inputType = InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_FLAG_CAP_SENTENCES
        isSingleLine = true
        imeOptions = EditorInfo.IME_ACTION_DONE or EditorInfo.IME_FLAG_NO_EXTRACT_UI
        filters = arrayOf(android.text.InputFilter.LengthFilter(MAX_SOURCE))
        val p = Ui.dp(context, 12f).toInt(); setPadding(p, 0, p, 0)
        minHeight = Ui.dp(context, 48f).toInt()
        background = GradientDrawable().apply { cornerRadius = Ui.dp(context, 12f); setColor(Ui.palette.cell); setStroke(Ui.dp(context, 1f).toInt(), Ui.palette.line) }
        setText(this@PastePreview.style.source)
        setOnEditorActionListener { _, _, _ -> hideKeyboard(); true }
        addTextChangedListener(object : android.text.TextWatcher {
            override fun beforeTextChanged(s: CharSequence?, a: Int, b: Int, c: Int) = Unit
            override fun onTextChanged(s: CharSequence?, a: Int, b: Int, c: Int) = Unit
            override fun afterTextChanged(s: android.text.Editable?) { change { it.copy(source = s?.toString().orEmpty().trim()) } }
        })
    }
    private val place = Ui.pill(context, "Place it") { layout?.let { onPlace(this.text, this.style, it, this.paper) } ?: run { placeWhenSet = true } }.apply { contentDescription = "Place it"; Ui.selected(this, true) }

    init {
        setBackgroundColor(if (Ui.palette.dark) 0x88000000.toInt() else 0x55000000)
        // A tap beside the card only puts the keyboard away: closing it here would lose the choices.
        setOnClickListener { hideKeyboard() }
        val pad = Ui.dp(context, 18f).toInt()
        val card = LinearLayout(context).apply {
            orientation = LinearLayout.VERTICAL; setPadding(pad, pad, pad, pad); isClickable = true
            background = GradientDrawable().apply { cornerRadius = Ui.dp(context, 16f); setColor(Ui.CARD) }
            elevation = Ui.dp(context, 8f)
        }
        val wrap = LinearLayout.LayoutParams.WRAP_CONTENT; val fill = LinearLayout.LayoutParams.MATCH_PARENT
        val head = LinearLayout(context).apply { orientation = LinearLayout.HORIZONTAL; gravity = Gravity.CENTER_VERTICAL }
        head.addView(Ui.iconPill(context, app.gumpaper.app.IconDrawable.Icon.CLOSE, "Don't paste") { onClose() }, LinearLayout.LayoutParams(wrap, wrap))
        head.addView(Ui.title(context, "Paste text", 20f), LinearLayout.LayoutParams(0, wrap, 1f))
        head.addView(place, LinearLayout.LayoutParams(wrap, wrap))
        card.addView(head)
        // First, near the top: the keyboard covers the lower half of the card while this is typed in.
        card.addView(LinearLayout(context).apply {
            orientation = LinearLayout.HORIZONTAL; gravity = Gravity.CENTER_VERTICAL
            addView(label("Source"), LinearLayout.LayoutParams(wrap, wrap).apply { rightMargin = gap * 3 / 2 })
            addView(sourceField, LinearLayout.LayoutParams(0, wrap, 1f))
        }, LinearLayout.LayoutParams(fill, wrap).apply { topMargin = gap; bottomMargin = gap * 3 / 2 })

        val dm = resources.displayMetrics
        val cardW = minOf(Ui.dp(context, 980f).toInt(), dm.widthPixels - 2 * Ui.dp(context, 24f).toInt())
        val beside = cardW > Ui.dp(context, 640f)
        val body = LinearLayout(context).apply { orientation = if (beside) LinearLayout.HORIZONTAL else LinearLayout.VERTICAL }
        val choices = ScrollView(context).apply { addView(options); isScrollbarFadingEnabled = false }
        if (beside) {
            body.addView(scroller, LinearLayout.LayoutParams(0, fill, 1.35f))
            body.addView(choices, LinearLayout.LayoutParams(0, fill, 1f).apply { leftMargin = gap * 2 })
        } else {
            body.addView(scroller, LinearLayout.LayoutParams(fill, 0, 1f))
            body.addView(choices, LinearLayout.LayoutParams(fill, 0, 1f).apply { topMargin = gap })
        }
        card.addView(body, LinearLayout.LayoutParams(fill, 0, 1f))
        card.addView(note, LinearLayout.LayoutParams(fill, wrap).apply { topMargin = gap })
        val top = Ui.dp(context, 84f).toInt()
        val cardH = minOf(Ui.dp(context, 720f).toInt(), dm.heightPixels - top - Ui.dp(context, 32f).toInt())
        addView(card, LayoutParams(cardW, cardH, Gravity.TOP or Gravity.CENTER_HORIZONTAL).apply { topMargin = top })

        typefaces()
        slider("Text size", PasteStyle.MIN_SIZE_MM.toDouble(), PasteStyle.MAX_SIZE_MM.toDouble(), 0.1, { it.sizeMm.toDouble() }, { "%.0f pt".format(it / 0.3528) }) { s, v -> s.copy(sizeMm = v.toFloat()) }
        slider("Width", PasteStyle.MIN_WIDTH_MM, widest, 2.0, { it.widthMm }, { "${it.roundToInt()} mm" }) { s, v -> s.copy(widthMm = v) }
        colours("Paper", NotebookWorkshop.PAPERS, { it.paperArgb }) { s, c -> this.paper = null; readable(s.copy(paperArgb = c)) }
        if (papers.isNotEmpty()) scraps(papers)
        pills("Paper texture", PaperTexture.KINDS.map { Triple(it.first, it.second, null) }, { it.paperTexture }) { s, v -> s.copy(paperTexture = v) }
        colours("Text colour", (BindingWorkshop.TEXT_COLOURS.take(5) + BindingWorkshop.TEXT_COLOURS.drop(6).take(2) + swatches.map { it or 0xFF000000.toInt() }).distinct(), { it.inkArgb }) { s, c -> s.copy(inkArgb = c) }
        set()
    }

    // ---- Setting the text ----

    internal fun change(f: (PasteStyle) -> PasteStyle) {
        val had = paper
        val next = f(style)
        if (next == style && had == paper) return
        val again = next.copy(inkArgb = style.inkArgb, paperArgb = style.paperArgb, paperTexture = style.paperTexture) != style
        style = next
        refreshers.forEach { it() }
        // Colours and paper only change how it is printed.
        if (again) set() else layout?.let(::show)
    }

    private fun set() {
        val mine = ++asked; val s = style
        layout = null
        worker.execute {
            if (mine != asked) return@execute // a newer choice is already waiting
            val l = art.typesetPaste(text, s)
            post { if (mine == asked) { layout = l; show(l); if (placeWhenSet) onPlace(text, style, l, this.paper) } }
        }
    }

    private fun show(l: FrozenLayout) {
        print.show(l, style)
        val size = "%,d word".format(words) + (if (words == 1) "" else "s") + ", ${l.widthMm.roundToInt()} by ${l.heightMm.roundToInt()} mm"
        val h = page.heightMm
        val more = when {
            cut -> " This is as much as one clipping holds, so the end was left out. Paste the rest separately."
            h != null && l.heightMm > h - 4 -> " That is ${if (l.heightMm < h * 1.5) "taller than" else "about ${(l.heightMm / h).roundToInt()} times as tall as"} the page. Try a smaller size or more width, or copy less of it."
            else -> ""
        }
        note.text = "$size.$more"
    }

    // ---- Choices ----

    private fun label(name: String) = TextView(context).apply { typeface = Ui.font(context); textSize = 15.5f; setTextColor(Ui.INK); text = name }

    private fun heading(name: String, end: View? = null) = options.addView(LinearLayout(context).apply {
        orientation = LinearLayout.HORIZONTAL; gravity = Gravity.CENTER_VERTICAL
        addView(label(name), LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f))
        end?.let { addView(it) }
    }, LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT).apply { topMargin = if (options.childCount == 0) 0 else gap * 3 / 2; bottomMargin = gap / 2 })

    /** Each typeface is offered in its own letters. */
    private fun typefaces() = pills("Typeface", BundledFonts.all.map { Triple(it.id, it.displayName, fonts.typeface(FontRef(it.id))) }, { it.family }) { s, v -> s.copy(family = v) }

    private fun pills(name: String, values: List<Triple<String, String, android.graphics.Typeface?>>, get: (PasteStyle) -> String, set: (PasteStyle, String) -> PasteStyle) {
        heading(name)
        val row = LinearLayout(context).apply { orientation = LinearLayout.HORIZONTAL; setPadding(0, gap / 4, gap, gap / 2); isBaselineAligned = false }
        val pills = values.map { (v, caption, face) -> v to Ui.pill(context, caption) { change { set(it, v) } }.apply { contentDescription = caption; elevation = 0f; face?.let { typeface = it } } }
        pills.forEach { (_, p) -> row.addView(p, LinearLayout.LayoutParams(LinearLayout.LayoutParams.WRAP_CONTENT, LinearLayout.LayoutParams.WRAP_CONTENT).apply { rightMargin = gap }) }
        val scroll = HorizontalScrollView(context).apply { isHorizontalScrollBarEnabled = false; isHorizontalFadingEdgeEnabled = true; setFadingEdgeLength(gap * 3); addView(row) }
        // In a frame of its own, which trims the row at its edge ([options] lets swatch rings out).
        options.addView(FrameLayout(context).apply { addView(scroll) })
        val refresh = { pills.forEach { (v, p) -> Ui.selected(p, get(style) == v) } }
        refreshers += refresh; refresh()
        // The chosen one may be past the edge.
        scroll.post { pills.firstOrNull { it.first == get(style) }?.let { (_, p) -> if (p.right > scroll.width) scroll.scrollTo(p.left - gap * 3, 0) } }
    }

    /** The papers in the bag, each a small piece of itself; tapping the chosen one goes back to plain paper. */
    private fun scraps(papers: List<Sheet>) {
        heading("Paper from your bag")
        val row = LinearLayout(context).apply { orientation = LinearLayout.HORIZONTAL }
        val cells = papers.map { sheet ->
            val on = printable(sheet.look)
            on to SheetCell(context, nameOf(on), objects, bag, SurfaceKind.SCRAP, { sheet }) {
                change { s -> if (isOn(on)) { paper = null; s } else { paper = on; readable(s.copy(paperArgb = on.paperArgb)) } }
            }
        }
        cells.forEach { (_, c) -> row.addView(c, LinearLayout.LayoutParams(Ui.dp(context, 96f).toInt(), Ui.dp(context, 104f).toInt()).apply { rightMargin = gap }) }
        options.addView(FrameLayout(context).apply { addView(HorizontalScrollView(context).apply { isHorizontalScrollBarEnabled = false; isHorizontalFadingEdgeEnabled = true; setFadingEdgeLength(gap * 3); addView(row) }) })
        val refresh = { cells.forEach { (p, c) -> c.on(isOn(p)) } }
        refreshers += refresh; refresh()
    }

    private fun isOn(p: ObjectLook) = paper?.copy(seed = 0) == p.copy(seed = 0)

    private fun nameOf(p: ObjectLook) = when {
        p.pattern != SheetPattern.PLAIN -> p.pattern.name
        p.ruling != SheetRuling.BLANK -> p.ruling.name
        p.edge != CutEdge.STRAIGHT -> p.edge.name
        else -> "PLAIN"
    }.lowercase().replaceFirstChar { it.uppercase() }

    /** A pad's paper with words on it: it keeps its paper and edge, but no shape or frame that would cut into them. */
    private fun printable(look: ObjectLook) = ObjectLook(
        shape = if (look.shape == CutShape.ROUNDED) CutShape.ROUNDED else CutShape.RECT, cornerMm = look.cornerMm, edge = look.edge,
        paperArgb = look.paperArgb, texture = look.texture, ruling = look.ruling, rulingMm = look.rulingMm,
        pattern = look.pattern, patternArgb = look.patternArgb, patternMm = look.patternMm, seed = 1 + kotlin.random.Random.nextInt(1_000_000),
    )

    private fun slider(name: String, min: Double, max: Double, step: Double, get: (PasteStyle) -> Double, show: (Double) -> String, set: (PasteStyle, Double) -> PasteStyle) {
        val value = TextView(context).apply { typeface = Ui.font(context); textSize = 14f; setTextColor(Ui.INK); alpha = 0.8f }
        heading(name, value)
        val steps = ((max - min) / step).roundToInt().coerceAtLeast(1)
        val bar = SeekBar(context).apply {
            this.max = steps; contentDescription = name
            setOnSeekBarChangeListener(object : SeekBar.OnSeekBarChangeListener {
                override fun onProgressChanged(sb: SeekBar, p: Int, fromUser: Boolean) { if (fromUser) change { set(it, (min + p * step).coerceAtMost(max)) } }
                override fun onStartTrackingTouch(sb: SeekBar) = Unit
                override fun onStopTrackingTouch(sb: SeekBar) = Unit
            })
        }
        options.addView(bar, LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, Ui.dp(context, 48f).toInt()))
        val refresh = { val v = get(style); value.text = show(v); val p = ((v - min) / step).roundToInt().coerceIn(0, steps); if (bar.progress != p) bar.progress = p }
        refreshers += refresh; refresh()
    }

    private fun colours(name: String, list: List<Int>, get: (PasteStyle) -> Int, set: (PasteStyle, Int) -> PasteStyle) {
        heading(name)
        val grid = SwatchGrid(context, { list }, { get(style) }) { c -> change { set(it, c) } }.apply { contentDescription = name }
        options.addView(grid, LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT))
        refreshers += { grid.invalidate() }
    }

    /** As in the Bible workshop: dark paper turns dark letters light, and back, so it stays readable. */
    private fun readable(s: PasteStyle): PasteStyle {
        val dark = BibleBinding.dark(s.paperArgb)
        return if (BibleBinding.dark(s.inkArgb) != dark) s else s.copy(inkArgb = if (dark) 0xFFECE6DA.toInt() else 0xFF262320.toInt())
    }

    fun hideKeyboard() {
        sourceField.clearFocus()
        context.getSystemService(InputMethodManager::class.java)?.hideSoftInputFromWindow(windowToken, 0)
    }

    /**
     * The scrap at about its real size, or as wide as fits. Only the part scrolled into view is
     * drawn, so metres of text scroll as easily as one line.
     */
    private inner class PrintView(context: Context) : View(context) {
        private var layout: FrozenLayout? = null
        private var look = BibleBinding()
        private var printed: BibleArt? = null
        private var outline: Path? = null
        private var outlineK = 0f
        private val shadow = Paint().apply { color = 0x30000000 }
        private val seen = Rect()
        private val side = Ui.dp(context, 14f)
        private val real = Ui.dp(context, 160f) / 25.4f

        fun show(l: FrozenLayout, s: PasteStyle) {
            look = s.look()
            layout = l; outline = null
            printed = BibleArt(PrintedText(l, fonts, TextColours(look.bodyArgb, look.verseNumberArgb, look.headingArgb, look.christArgb, look.chapterNumberArgb)), look.paperArgb, look.paperTexture)
            requestLayout(); invalidate()
        }

        private fun k(w: Int, l: FrozenLayout) = minOf(real, ((w - 2 * side) / (l.widthMm + 2 * ClipFade.PAD_MM)).toFloat())

        override fun onMeasure(widthMeasureSpec: Int, heightMeasureSpec: Int) {
            val w = MeasureSpec.getSize(widthMeasureSpec)
            setMeasuredDimension(w, layout?.let { ceil((it.heightMm + 2 * ClipFade.PAD_MM) * k(w, it) + 2 * side).toInt() } ?: 0)
        }

        override fun onDraw(canvas: Canvas) {
            val l = layout ?: return; val art = printed ?: return
            val k = k(width, l)
            if (!getLocalVisibleRect(seen)) return
            val on = paper
            if (on != null) {
                canvas.save(); canvas.clipRect(seen)
                canvas.translate((width - (l.widthMm * k).toFloat()) / 2f - (this@PastePreview.art.padOf(on) * k).toFloat(), side)
                this@PastePreview.art.drawScrap(canvas, l, look, k, Ui.palette.desk, cut = on)
                canvas.restore()
                return
            }
            val pad = ClipFade.PAD_MM.toFloat() * k
            val left = (width - (l.widthMm * k).toFloat()) / 2f
            val f = Clipping.Fragment(0, (l.lines.size - 1).coerceAtLeast(0), 0.0, 0.0, l.widthMm, l.heightMm)
            val edge = outline?.takeIf { outlineK == k } ?: ClipFade.scrapPath(f, k).also { outline = it; outlineK = k }
            canvas.save()
            canvas.clipRect(seen)
            val w = (l.widthMm * k).toFloat(); val h = (l.heightMm * k).toFloat()
            canvas.drawRect(left + 0.3f * k, side + pad + 0.7f * k, left + w + 0.3f * k, side + pad + h + 0.6f * k, shadow)
            canvas.translate(left - pad, side)
            canvas.save()
            canvas.clipPath(edge)
            canvas.translate(pad, pad); canvas.scale(k, k)
            val region = MmRect(-ClipFade.PAD_MM, (seen.top - side - pad) / k - 1.0, l.widthMm + ClipFade.PAD_MM, (seen.bottom - side - pad) / k + 1.0)
            art.drawPaper(canvas, region, k.toDouble())
            art.drawPrinted(canvas, region, k.toDouble())
            canvas.restore()
            ClipFade.drawEdge(canvas, f, k, look.paperArgb)
            canvas.restore()
        }
    }

    companion object {
        private const val MAX_SOURCE = 300
        /** Reads and sets pasted text off the UI thread. */
        internal val worker = Executors.newSingleThreadExecutor { r -> Thread(r, "paste-typeset").apply { isDaemon = true } }
    }
}
