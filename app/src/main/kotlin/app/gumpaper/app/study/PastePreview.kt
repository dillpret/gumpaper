package app.gumpaper.app.study

import android.annotation.SuppressLint
import android.content.Context
import android.graphics.Typeface
import android.graphics.drawable.GradientDrawable
import android.text.Editable
import android.text.InputFilter
import android.text.InputType
import android.text.TextWatcher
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
import app.gumpaper.app.clip.ClipArt
import app.gumpaper.app.create.BindingWorkshop
import app.gumpaper.app.create.NotebookWorkshop
import app.gumpaper.app.pictures.ObjectArt
import app.gumpaper.app.pictures.SheetCell
import app.gumpaper.app.ui.ColourPicker
import app.gumpaper.app.ui.HardToRead
import app.gumpaper.app.ui.Mixing
import app.gumpaper.app.ui.SwatchBox
import app.gumpaper.app.ui.Ui
import app.gumpaper.core.Id
import app.gumpaper.core.model.CutEdge
import app.gumpaper.core.model.CutShape
import app.gumpaper.core.model.Legible
import app.gumpaper.core.model.ObjectLook
import app.gumpaper.core.model.Sheet
import app.gumpaper.core.model.SheetPattern
import app.gumpaper.core.model.SheetRuling
import app.gumpaper.core.model.SurfaceKind
import app.gumpaper.ink.text.AndroidFonts
import app.gumpaper.ink.text.PaperTexture
import app.gumpaper.text.layout.BibleBinding
import app.gumpaper.text.layout.BundledFonts
import app.gumpaper.text.layout.FontRef
import app.gumpaper.text.layout.FrozenLayout
import app.gumpaper.text.layout.NotebookBinding
import app.gumpaper.text.paste.PasteReader
import app.gumpaper.text.paste.PasteStyle
import app.gumpaper.text.paste.TypedText
import java.util.concurrent.Executors
import kotlin.math.roundToInt
import kotlin.random.Random

/**
 * The paste box (PASTE-01): pasted words on the paper they will be printed on, where they can be
 * corrected, cut and added to ([PasteBox]), scrolling when there are many (PASTE-04), beside the
 * choices of source line, typeface, size, text colour and paper. How wide it wraps is changed on
 * the page (PASTE-02). It opens over the page, which stays where it was, and again on the words
 * of a clipping that is not finished yet ([editing]). The text is typeset on a worker as it
 * changes, always the newest, so typing in a long paste never waits.
 */
@SuppressLint("ViewConstructor")
class PastePreview(
    context: Context,
    private val fonts: AndroidFonts,
    private val art: ClipArt,
    text: TypedText,
    style: PasteStyle,
    private val page: NotebookBinding,
    /** The bag's swatch box, offered for the paper and the text. */
    private val swatches: SwatchBox,
    /** The bag's paper scraps, offered beside plain clipping paper. */
    papers: List<Sheet>,
    paper: ObjectLook?,
    private val objects: ObjectArt,
    private val bag: Id,
    /** It opened on a clipping already on the page. */
    editing: Boolean,
    private val onPlace: (TypedText, PasteStyle, FrozenLayout, ObjectLook?) -> Unit,
    private val onClose: () -> Unit,
) : FrameLayout(context) {
    /** Longer than a clipping holds, so its end was left out (PASTE-04 [Gate]). */
    private val cut = text.plain.length > PasteReader.MAX_CHARS
    /** The words in the box, as they were last read from it. */
    private var text = text.limited(PasteReader.MAX_CHARS)
    /** Something was typed since [text] was read. */
    private var typing = false
    private val retyped = Runnable { typing = false; this.text = box.typed(); set() }

    /** A scrap is never wider than its page. */
    private val widest = (page.widthMm?.let { it - 4.0 } ?: PasteStyle.MAX_WIDTH_MM).coerceIn(PasteStyle.MIN_WIDTH_MM, PasteStyle.MAX_WIDTH_MM)

    internal var style = if (editing) style else style.copy(widthMm = style.widthMm.coerceAtMost(widest))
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
    /** The words being edited. */
    internal val box = PasteBox(context, fonts, art, text.limited(PasteReader.MAX_CHARS), this.style, paper).apply { onChanged = { retype() } }
    internal val scroller = ScrollView(context).apply {
        addView(box, LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.WRAP_CONTENT))
        setOnScrollChangeListener { _, _, _, _, _ -> box.invalidate() }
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
        filters = arrayOf(InputFilter.LengthFilter(MAX_SOURCE))
        val p = Ui.dp(context, 12f).toInt(); setPadding(p, 0, p, 0)
        minHeight = Ui.dp(context, 48f).toInt()
        background = GradientDrawable().apply { cornerRadius = Ui.dp(context, 12f); setColor(Ui.palette.cell); setStroke(Ui.dp(context, 1f).toInt(), Ui.palette.line) }
        setText(this@PastePreview.style.source)
        setOnEditorActionListener { _, _, _ -> hideKeyboard(); true }
        addTextChangedListener(object : TextWatcher {
            override fun beforeTextChanged(s: CharSequence?, a: Int, b: Int, c: Int) = Unit
            override fun onTextChanged(s: CharSequence?, a: Int, b: Int, c: Int) = Unit
            override fun afterTextChanged(s: Editable?) { change { it.copy(source = s?.toString().orEmpty().trim()) } }
        })
    }
    private val place = Ui.pill(context, if (editing) "Done" else "Place it") { place() }.apply { contentDescription = if (editing) "Done" else "Place it"; Ui.selected(this, true) }
    private val card = LinearLayout(context)

    /** Says when the words are hard to read on their paper (PASTE-01). */
    internal val hard = HardToRead(context, "Make it readable") { change { it.copy(inkArgb = Legible.readable(it.inkArgb, under(it), Legible.WORDS)) } }
    private fun under(s: PasteStyle) = paper?.paperArgb ?: s.paperArgb
    private fun warn() = hard.say("These words are hard to read on this paper.".takeUnless { Legible.reads(style.inkArgb, under(style), Legible.WORDS) })

    /** Lays it down, once what was typed last is set. */
    private fun place() {
        if (box.text.isBlank()) return
        if (typing) { removeCallbacks(retyped); retyped.run() }
        val l = layout
        if (l == null) placeWhenSet = true else onPlace(text, style, l, paper)
    }

    init {
        setBackgroundColor(if (Ui.palette.dark) 0x88000000.toInt() else 0x55000000)
        // A tap beside the card only puts the keyboard away: closing it here would lose the choices.
        setOnClickListener { hideKeyboard() }
        val pad = Ui.dp(context, 18f).toInt()
        card.apply {
            orientation = LinearLayout.VERTICAL; setPadding(pad, pad, pad, pad); isClickable = true
            background = GradientDrawable().apply { cornerRadius = Ui.dp(context, 16f); setColor(Ui.CARD) }
            elevation = Ui.dp(context, 8f)
        }
        val wrap = LinearLayout.LayoutParams.WRAP_CONTENT; val fill = LinearLayout.LayoutParams.MATCH_PARENT
        val head = LinearLayout(context).apply { orientation = LinearLayout.HORIZONTAL; gravity = Gravity.CENTER_VERTICAL }
        head.addView(Ui.cancelPill(context, if (editing) "leave it as it was" else "paste nothing") { onClose() }, LinearLayout.LayoutParams(wrap, wrap))
        head.addView(Ui.title(context, if (editing) "Edit words" else "Paste text", 20f), LinearLayout.LayoutParams(0, wrap, 1f))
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
        card.addView(hard, LinearLayout.LayoutParams(fill, wrap).apply { topMargin = gap })
        card.addView(note, LinearLayout.LayoutParams(fill, wrap).apply { topMargin = gap })
        addView(card, LayoutParams(cardW, LayoutParams.WRAP_CONTENT, Gravity.TOP or Gravity.CENTER_HORIZONTAL))
        fitCard()
        setOnApplyWindowInsetsListener { _, i -> fitCard(); i }

        typefaces()
        slider("Text size", PasteStyle.MIN_SIZE_MM.toDouble(), PasteStyle.MAX_SIZE_MM.toDouble(), 0.1, { it.sizeMm.toDouble() }, { "%.0f pt".format(it / 0.3528) }) { s, v -> s.copy(sizeMm = v.toFloat()) }
        colours("Paper", NotebookWorkshop.PAPERS, { it.paperArgb }, { mixed }) { s, c -> this.paper = null; readable(s.copy(paperArgb = c)) }
        if (papers.isNotEmpty()) scraps(papers)
        pills("Paper texture", PaperTexture.KINDS.map { Triple(it.first, it.second, null) }, { it.paperTexture }) { s, v -> s.copy(paperTexture = v) }
        colours("Text colour", (BindingWorkshop.TEXT_COLOURS.take(5) + BindingWorkshop.TEXT_COLOURS.drop(6).take(2)), { it.inkArgb }, { all }) { s, c -> s.copy(inkArgb = c) }
        warn(); set()
    }

    // ---- Setting the text ----

    internal fun change(f: (PasteStyle) -> PasteStyle) {
        val had = paper
        val next = f(style)
        if (next == style && had == paper) return
        val again = next.copy(inkArgb = style.inkArgb, paperArgb = style.paperArgb, paperTexture = style.paperTexture) != style
        style = next
        refreshers.forEach { it() }
        box.restyle(next, paper); warn()
        // Colours and paper only change how it is printed.
        if (again) set()
    }

    private fun retype() {
        typing = true; layout = null; asked++
        place.alpha = if (box.text.isBlank()) 0.4f else 1f
        removeCallbacks(retyped); postDelayed(retyped, PAUSE_MS)
    }

    private fun set() {
        val mine = ++asked; val s = style; val t = text
        layout = null
        if (t.isEmpty) { note.text = "There are no words here."; return }
        worker.execute {
            if (mine != asked) return@execute // a newer choice is already waiting
            val l = art.typesetPaste(t, s)
            post { if (mine == asked) { layout = l; show(l); if (placeWhenSet) onPlace(t, s, l, this.paper) } }
        }
    }

    /** As tall as the screen allows; while the keyboard is up, the room above it. */
    private fun fitCard(keys: Int = Ui.keyboardPx(this)) {
        val dm = resources.displayMetrics
        val up = keys > dm.heightPixels / 5
        @Suppress("DEPRECATION") val bar = rootWindowInsets?.systemWindowInsetTop ?: 0
        val top = if (up) bar + gap else Ui.dp(context, 84f).toInt()
        val full = if (height > 0) height else dm.heightPixels
        val high = minOf(Ui.dp(context, 720f).toInt(), full - top - if (up) keys + gap else Ui.dp(context, 32f).toInt())
        val at = card.layoutParams as LayoutParams
        if (at.topMargin == top && at.height == high) return
        at.topMargin = top; at.height = high; card.layoutParams = at
        // The words being typed stay in sight in the smaller box.
        if (up && box.isFocused) box.post { box.bringPointIntoView(box.selectionEnd.coerceAtLeast(0)) }
    }

    override fun onSizeChanged(w: Int, h: Int, oldw: Int, oldh: Int) { super.onSizeChanged(w, h, oldw, oldh); post { fitCard() } }

    private fun show(l: FrozenLayout) {
        val words = text.plain.split(BLANKS).count { it.isNotEmpty() }
        val size = "%,d word".format(words) + (if (words == 1) "" else "s") + ", ${l.widthMm.roundToInt()} by ${l.heightMm.roundToInt()} mm"
        val h = page.heightMm
        val more = when {
            cut || text.plain.length >= PasteReader.MAX_CHARS -> " This is as much as one clipping holds, so the end was left out. Paste the rest separately."
            h != null && l.heightMm > h - 4 -> " That is ${if (l.heightMm < h * 1.5) "taller than" else "about ${(l.heightMm / h).roundToInt()} times as tall as"} the page. Try a smaller size, make it wider once it is on the page, or cut some of it."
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

    private fun pills(name: String, values: List<Triple<String, String, Typeface?>>, get: (PasteStyle) -> String, set: (PasteStyle, String) -> PasteStyle) {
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
        paperArgb = look.paperArgb, texture = look.texture, crinkled = look.crinkled, ruling = look.ruling, rulingMm = look.rulingMm,
        pattern = look.pattern, patternArgb = look.patternArgb, patternMm = look.patternMm, seed = 1 + Random.nextInt(1_000_000),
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

    private fun colours(name: String, list: List<Int>, get: (PasteStyle) -> Int, from: SwatchBox.() -> List<Int>, set: (PasteStyle, Int) -> PasteStyle) {
        heading(name)
        val mixing = Mixing({ style }, ::change)
        val grid = ColourPicker(context, name, swatches, { list }, { get(style) }, from) { c, done -> mixing.use(c, done, set) }
        options.addView(grid, LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT))
        refreshers += { grid.refresh() }
    }

    /** As in the Bible workshop: dark paper turns dark letters light, and back, so it stays readable. */
    private fun readable(s: PasteStyle): PasteStyle {
        val dark = BibleBinding.dark(s.paperArgb)
        return if (BibleBinding.dark(s.inkArgb) != dark) s else s.copy(inkArgb = if (dark) 0xFFECE6DA.toInt() else 0xFF262320.toInt())
    }

    fun hideKeyboard() {
        sourceField.clearFocus(); box.clearFocus()
        context.getSystemService(InputMethodManager::class.java)?.hideSoftInputFromWindow(windowToken, 0)
    }

    companion object {
        private const val MAX_SOURCE = 300
        /** Typing rests this long before the words are set again. */
        private const val PAUSE_MS = 250L
        private val BLANKS = Regex("\\s+")
        /** Reads and sets pasted text off the UI thread. */
        internal val worker = Executors.newSingleThreadExecutor { r -> Ui.worker("paste-typeset", r).apply { isDaemon = true } }
    }
}
