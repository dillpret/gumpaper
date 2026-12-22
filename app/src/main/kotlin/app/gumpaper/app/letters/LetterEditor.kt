package app.gumpaper.app.letters

import android.annotation.SuppressLint
import android.content.Context
import android.graphics.Canvas
import android.graphics.Matrix
import android.graphics.Paint
import android.graphics.Rect
import android.graphics.drawable.GradientDrawable
import android.view.Gravity
import android.view.KeyEvent
import android.view.MotionEvent
import android.view.View
import android.view.ViewTreeObserver
import android.view.inputmethod.InputMethodManager
import android.widget.FrameLayout
import android.widget.HorizontalScrollView
import android.widget.LinearLayout
import android.widget.PopupWindow
import android.widget.TextView
import app.gumpaper.app.IconDrawable
import app.gumpaper.app.Ui
import app.gumpaper.app.bag.SwatchGrid
import app.gumpaper.app.pictures.LetterArt
import app.gumpaper.core.model.LetterAlign
import app.gumpaper.core.model.LetterStyle
import app.gumpaper.core.model.LetterTreatment
import app.gumpaper.text.layout.FontRef
import app.gumpaper.text.letter.LetterSetting
import app.gumpaper.text.letter.Lettering
import app.gumpaper.text.paste.TypedText
import kotlin.math.cos
import kotlin.math.hypot
import kotlin.math.max
import kotlin.math.min
import kotlin.math.sin

/**
 * Typing lettering where it stands (LETTER-03, LETTER-05): the words in a [LetterBox] over the
 * paper, turned and sized as they lie there, and one bar along the top with what can be changed.
 * Everything done until it closes is one edit. A tap beside the words, Done or Back finishes; undo
 * is there for a change of mind. The paper slides up when the keyboard would cover the cursor.
 */
@SuppressLint("ViewConstructor")
class LetterEditor(
    context: Context,
    private val art: LetterArt,
    private val paper: Paper,
    start: TypedText,
    setting: LetterSetting,
    private val spot: Spot,
    /** The type case's styles, offered along the bar. */
    styles: List<LetterStyle>,
    private val swatches: List<Int>,
    /** The bar keeps this far below the top of the screen. */
    top: Int,
    /** On a spine, words may also stand one above the other (LETTER-01). */
    spine: Boolean = false,
    private val onDone: (Typed?) -> Unit,
) : FrameLayout(context) {
    /** Where the lettering lies, as seen by this view. */
    interface Paper {
        /** Its point ([xMm], [yMm]) in this view's pixels. */
        fun at(xMm: Double, yMm: Double): Pair<Float, Float>
        val pxPerMm: Float
        val argb: Int
        /** How far the paper itself is turned on the screen (a spine lies on its side to be read). */
        val turnDeg: Float get() = 0f
        /** Slides the paper by [dyPx] (up when negative) to keep the cursor clear of the keyboard. */
        fun slide(dyPx: Float)
    }

    /** Where it stands, how it is turned and scaled, and how wide it may grow before it wraps. */
    class Spot(
        val xMm: Double, val yMm: Double, val rotDeg: Float = 0f, val scale: Float = 1f, val roomMm: Double = 120.0,
        /** New lettering: ([xMm], [yMm]) is where it was begun: the left end, middle or right end of its line, as it lines up. */
        val fresh: Boolean = false,
    )

    /** What came of it: the lettering as set, its top-left on the paper, and how it is turned there. */
    class Typed(val lettering: Lettering, val xMm: Double, val yMm: Double, val rotDeg: Float)

    private val k0 = (paper.pxPerMm * spot.scale).coerceIn(2f, 60f)
    internal val box = LetterBox(context, art, start, setting, k0, spot.roomMm, paper.argb)
    private var closed = false

    // ---- The point that stays put as the words grow ----

    /** How it is turned on the paper: along a spine or, stacked, across it. */
    private var turned = spot.rotDeg
    private val rad get() = Math.toRadians(turned.toDouble())
    /** Its share of the width: 0 at the left end, 0.5 in the middle, 1 at the right end. */
    private var hold = 0.0
    private var holdX = spot.xMm; private var holdY = spot.yMm

    private fun wanted() = when {
        box.setting.wrapMm != null && !spot.fresh -> 0.0
        box.setting.stacked -> 0.5
        else -> when (box.setting.style.align) { LetterAlign.LEFT -> 0.0; LetterAlign.CENTRE -> 0.5; LetterAlign.RIGHT -> 1.0 }
    }

    /** Its top-left on the paper as it is now. */
    private fun origin(): Pair<Double, Double> { val w = box.widthMm * hold * spot.scale; return holdX - w * cos(rad) to holdY - w * sin(rad) }

    /** Lines up another way: the words stay where they are, and grow from their new end. */
    private fun holdAgain() {
        val h = wanted(); if (h == hold) return
        val (x, y) = origin(); hold = h
        val w = box.widthMm * h * spot.scale; holdX = x + w * cos(rad); holdY = y + w * sin(rad)
    }

    /** Stacks the words, or runs them along the spine again: they turn a quarter about their middle. */
    internal fun turnStack() {
        fun set() = box.typed().let { t -> if (t.isEmpty) 0.0 to box.sizeMm.toDouble() else art.set(t, box.setting).let { it.widthMm * spot.scale to it.heightMm * spot.scale } }
        val (x, y) = origin(); val (w, h) = set()
        val mx = x + w / 2 * cos(rad) - h / 2 * sin(rad); val my = y + w / 2 * sin(rad) + h / 2 * cos(rad)
        turned += if (box.setting.stacked) 90f else -90f
        box.stack(!box.setting.stacked)
        // Words are longer than a spine is wide, so they are set as small as it takes.
        val wide = set().first
        if (box.setting.stacked && wide > acrossMm) box.restyle(box.setting.style.copy(sizeMm = (box.setting.style.sizeMm * acrossMm / wide).toFloat()))
        val (w2, h2) = set()
        hold = 0.5; holdX = mx + h2 / 2 * sin(rad); holdY = my - h2 / 2 * cos(rad)
        if (w2 == 0.0) { holdX = mx; holdY = my }
        onTurn?.invoke(box.setting.stacked)
        refresh(); keepInSight()
    }
    /** The spine was asked to show its words the other way: true when they are stacked. */
    var onTurn: ((Boolean) -> Unit)? = null
    /** The room across a spine for stacked words. */
    var acrossMm = 12.0

    // ---- The bar ----

    private val frame = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.STROKE; color = (Ui.ACCENT and 0xFFFFFF) or 0x70000000 }
    private val gap = Ui.dp(context, 6f).toInt()
    private val samples = styles.distinct().map { st -> st to StyleSample(context, art, { st }) { box.takeStyle(st) } }
    private val bold = letter("B", "Bold") { box.toggleBold() }.apply { typeface = art.fonts.typeface(FontRef("eb-garamond", 700)) }
    private val italic = letter("I", "Italic") { box.toggleItalic() }.apply { typeface = art.fonts.typeface(FontRef("eb-garamond", 500, true)) }
    private val smaller = letter("A", "Smaller") { step(-1) }.apply { textSize = 14f }
    private val size = TextView(context).apply { typeface = Ui.font(context); textSize = 14f; setTextColor(Ui.INK); gravity = Gravity.CENTER; minWidth = Ui.dp(context, 44f).toInt() }
    private val larger = letter("A", "Larger") { step(1) }.apply { textSize = 22f }
    private val colour = ColourDot(context) { offerColours() }
    private val align = flat(Ui.iconPill(context, IconDrawable.Icon.ALIGN_LEFT, "Line up") { box.align(LetterAlign.entries[(box.align.ordinal + 1) % LetterAlign.entries.size]) })
    private val stack = if (spine) flat(Ui.iconPill(context, IconDrawable.Icon.STACKED, "Stack the words") { turnStack() }) else null
    internal val bar = LinearLayout(context).apply {
        orientation = LinearLayout.HORIZONTAL; gravity = Gravity.CENTER_VERTICAL; isClickable = true
        val p = Ui.dp(context, 8f).toInt(); setPadding(p, p, p, p)
        background = card(22f); elevation = Ui.dp(context, 8f)
    }

    private fun card(radius: Float) = GradientDrawable().apply { cornerRadius = Ui.dp(context, radius); setColor(Ui.CARD); setStroke(Ui.dp(context, 1f).toInt(), Ui.palette.line) }
    /** Buttons lie flat on the bar, which already stands off the page. */
    private fun flat(v: TextView) = v.apply { elevation = 0f }
    private fun letter(text: String, name: String, act: () -> Unit) = flat(Ui.pill(context, text, act)).apply {
        contentDescription = name; tooltipText = name; val p = Ui.dp(context, 10f).toInt(); setPadding(p, 0, p, 0)
    }

    init {
        if (spot.fresh) hold = wanted() else holdAgain()
        addView(box, LayoutParams(LayoutParams.WRAP_CONTENT, LayoutParams.WRAP_CONTENT))

        val wrap = LinearLayout.LayoutParams.WRAP_CONTENT
        fun lp() = LinearLayout.LayoutParams(wrap, wrap).apply { rightMargin = gap }
        if (samples.isNotEmpty()) {
            val row = LinearLayout(context).apply { orientation = LinearLayout.HORIZONTAL; samples.forEach { (_, v) -> addView(v, lp()) } }
            bar.addView(HorizontalScrollView(context).apply { isHorizontalScrollBarEnabled = false; isHorizontalFadingEdgeEnabled = true; setFadingEdgeLength(gap * 4); addView(row) }, LinearLayout.LayoutParams(0, wrap, 1f).apply { rightMargin = gap })
            bar.addView(View(context).apply { setBackgroundColor(Ui.palette.line) }, LinearLayout.LayoutParams(Ui.dp(context, 1f).toInt().coerceAtLeast(1), Ui.dp(context, 32f).toInt()).apply { rightMargin = gap })
        }
        for (v in listOfNotNull(bold, italic, smaller, size, larger, colour, align, stack)) bar.addView(v, lp())
        bar.addView(flat(Ui.iconTextPill(context, IconDrawable.Icon.DONE, "Done") { finish() }).apply { contentDescription = "Done"; Ui.selected(this, true) }, LinearLayout.LayoutParams(wrap, wrap))
        val m = Ui.dp(context, 14f).toInt()
        addView(bar, LayoutParams(if (samples.isEmpty()) LayoutParams.WRAP_CONTENT else LayoutParams.MATCH_PARENT, LayoutParams.WRAP_CONTENT, Gravity.TOP or Gravity.CENTER_HORIZONTAL).apply { setMargins(m, top + m, m, 0) })

        box.onChanged = { holdAgain(); refresh(); keepInSight() }
        box.onCursor = { refresh(); keepInSight() }
        setOnApplyWindowInsetsListener { _, i -> keepInSight(); i }
        refresh()
    }

    /** The next cast size up or down. */
    private fun step(by: Int) {
        val now = box.sizeMm
        (if (by > 0) SIZES.firstOrNull { it > now + 0.05f } else SIZES.lastOrNull { it < now - 0.05f })?.let(box::size)
    }

    private fun icon(v: TextView, i: IconDrawable.Icon, name: String) {
        v.setCompoundDrawablesRelativeWithIntrinsicBounds(IconDrawable(i, Ui.dp(context, 26f).toInt()), null, null, null)
        v.contentDescription = name; v.tooltipText = name
    }

    /** What the bar shows. Most letters typed change none of it, and then the bar is left alone (LETTER-05). */
    private data class Shown(val setting: LetterSetting, val bold: Boolean, val italic: Boolean, val sizeMm: Float, val argb: Int, val align: LetterAlign)
    private var shown: Shown? = null

    private fun refresh() {
        invalidate()
        val now = Shown(box.setting, box.bold, box.italic, box.sizeMm, box.argb, box.align)
        if (now == shown) return
        shown = now
        val s = now.setting.style
        samples.forEach { (st, v) -> v.on = st.copy(sizeMm = s.sizeMm, align = s.align) == s }
        Ui.selected(bold, now.bold); Ui.selected(italic, now.italic)
        size.text = "%.0f pt".format(now.sizeMm / PT_MM)
        colour.argb = now.argb
        // A blind press takes the colour of what it is pressed into.
        colour.visibility = if (s.treatment.coloured) View.VISIBLE else View.GONE
        align.visibility = if (box.setting.stacked) View.GONE else View.VISIBLE
        when (now.align) {
            LetterAlign.LEFT -> icon(align, IconDrawable.Icon.ALIGN_LEFT, "Lined up left")
            LetterAlign.CENTRE -> icon(align, IconDrawable.Icon.ALIGN_CENTRE, "Centred")
            LetterAlign.RIGHT -> icon(align, IconDrawable.Icon.ALIGN_RIGHT, "Lined up right")
        }
        stack?.let { if (box.setting.stacked) icon(it, IconDrawable.Icon.STACKED, "Word above word") else icon(it, IconDrawable.Icon.ALONG, "Along the spine") }
    }

    private var colours: PopupWindow? = null
    /** The swatch box under its dot; the keyboard stays up. */
    private fun offerColours() {
        colours?.let { it.dismiss(); return }
        val metals = if (box.setting.style.treatment == LetterTreatment.FOIL) METALS else emptyList()
        val list = (metals + LetterStyle.INK + swatches.map { it or 0xFF000000.toInt() }).distinct()
        val grid = SwatchGrid(context, { list }, { box.argb }) { c -> box.colour(c); colours?.dismiss() }.apply { contentDescription = "Colours" }
        val p = Ui.dp(context, 14f).toInt(); val w = Ui.dp(context, 300f).toInt()
        val sheet = FrameLayout(context).apply { setPadding(p, p, p, p); background = card(16f); addView(grid, LayoutParams(w, LayoutParams.WRAP_CONTENT)) }
        colours = PopupWindow(sheet, w + 2 * p, LayoutParams.WRAP_CONTENT, false).apply {
            isOutsideTouchable = true; elevation = Ui.dp(context, 8f); setOnDismissListener { colours = null }
            showAsDropDown(colour, 0, gap)
        }
    }

    // ---- Lying on the paper ----

    private val lie = Matrix()
    private val onScreen get() = turned + paper.turnDeg
    private val zoom get() = paper.pxPerMm * spot.scale / k0

    /** Lays the box over its place on the paper, wherever the paper now is. */
    private fun settle() {
        val (ox, oy) = origin(); val (x, y) = paper.at(ox, oy); val s = zoom; val pad = box.pad.toFloat()
        lie.setTranslate(-pad, 0f); lie.postScale(s, s); lie.postRotate(onScreen); lie.postTranslate(x, y)
        if (box.pivotX != pad || box.pivotY != 0f) { box.pivotX = pad; box.pivotY = 0f }
        val tx = x - pad - box.left; val ty = y - box.top
        if (box.translationX != tx || box.translationY != ty || box.scaleX != s || box.rotation != onScreen) {
            box.translationX = tx; box.translationY = ty; box.scaleX = s; box.scaleY = s; box.rotation = onScreen; invalidate()
        }
    }
    private val beforeDraw = ViewTreeObserver.OnPreDrawListener { settle(); true }

    override fun dispatchDraw(canvas: Canvas) {
        // A light frame says where the words are and how far they may run.
        canvas.save(); canvas.concat(lie)
        val m = Ui.dp(context, 5f) / zoom; frame.strokeWidth = m * 0.24f
        canvas.drawRoundRect(box.pad - m, -m, box.width - box.pad + m, box.height + m, m * 1.2f, m * 1.2f, frame)
        canvas.restore()
        super.dispatchDraw(canvas)
    }

    /** How much of the bottom of this view the keyboard covers. */
    private fun keyboardPx(): Int {
        val r = rootWindowInsets ?: return 0
        if (android.os.Build.VERSION.SDK_INT >= 30) return r.getInsets(android.view.WindowInsets.Type.ime() or android.view.WindowInsets.Type.systemBars()).bottom
        // Before Android 11 a window that doesn't resize is told nothing: what is left of it shows.
        val seen = Rect(); getWindowVisibleDisplayFrame(seen)
        @Suppress("DEPRECATION")
        return max(r.systemWindowInsetBottom, rootView.height - seen.bottom)
    }

    private val inSight = Runnable {
        val l = box.layout
        if (closed || !isAttachedToWindow || l == null) return@Runnable
        settle()
        val at = box.selectionEnd.coerceAtLeast(0); val line = l.getLineForOffset(at); val x = l.getPrimaryHorizontal(at) + box.pad
        val pts = floatArrayOf(x, l.getLineTop(line).toFloat(), x, l.getLineBottom(line).toFloat()); lie.mapPoints(pts)
        val low = max(pts[1], pts[3]); val high = min(pts[1], pts[3])
        val floor = height - keyboardPx() - Ui.dp(context, 24f); val ceiling = bar.bottom + Ui.dp(context, 14f)
        // A line taller than what is left keeps its foot in sight.
        val dy = if (low > floor) floor - low else if (high < ceiling) min(ceiling - high, floor - low) else 0f
        if (dy != 0f) { paper.slide(dy); settle(); invalidate() }
    }
    private fun keepInSight() { removeCallbacks(inSight); post(inSight) }

    // ---- Opening and finishing ----

    private val keyboard get() = context.getSystemService(InputMethodManager::class.java)

    override fun onAttachedToWindow() {
        super.onAttachedToWindow()
        viewTreeObserver.addOnPreDrawListener(beforeDraw)
        box.requestFocus()
        // The window takes a moment to be ready for a keyboard.
        box.post { if (!closed) { keyboard?.showSoftInput(box, InputMethodManager.SHOW_IMPLICIT); keepInSight() } }
    }

    override fun onDetachedFromWindow() {
        viewTreeObserver.removeOnPreDrawListener(beforeDraw); removeCallbacks(inSight); colours?.dismiss()
        super.onDetachedFromWindow()
    }

    override fun dispatchKeyEvent(e: KeyEvent): Boolean {
        if (e.keyCode == KeyEvent.KEYCODE_ESCAPE) { if (e.action == KeyEvent.ACTION_UP) finish(); return true }
        return super.dispatchKeyEvent(e)
    }

    override fun dispatchKeyShortcutEvent(e: KeyEvent): Boolean {
        if (e.isCtrlPressed && e.action == KeyEvent.ACTION_DOWN) when (e.keyCode) {
            KeyEvent.KEYCODE_B -> { box.toggleBold(); return true }
            KeyEvent.KEYCODE_I -> { box.toggleItalic(); return true }
        }
        return super.dispatchKeyShortcutEvent(e)
    }

    private var downX = 0f; private var downY = 0f; private var lastY = 0f; private var moved = false

    /** Beside the words: a tap finishes, a drag up or down slides the paper under a long text. */
    @SuppressLint("ClickableViewAccessibility")
    override fun onTouchEvent(e: MotionEvent): Boolean {
        when (e.actionMasked) {
            MotionEvent.ACTION_DOWN -> { downX = e.x; downY = e.y; moved = false }
            MotionEvent.ACTION_MOVE -> {
                if (!moved && hypot(e.x - downX, e.y - downY) > Ui.dp(context, 10f)) { moved = true; lastY = e.y }
                if (moved) { paper.slide(e.y - lastY); lastY = e.y; invalidate() }
            }
            MotionEvent.ACTION_UP -> if (!moved) finish()
        }
        return true
    }

    /** Puts the keyboard away and hands over what was typed, or null when no words are left. Once only. */
    fun finish() {
        if (closed) return
        closed = true
        colours?.dismiss()
        keyboard?.hideSoftInputFromWindow(windowToken, 0)
        val text = box.typed()
        if (text.isEmpty) { onDone(null); return }
        val (x, y) = origin()
        onDone(Typed(art.set(text, box.setting.copy(wrapMm = if (box.setting.stacked) box.setting.wrapMm else box.wrapMm)), x, y, turned))
    }

    companion object {
        const val PT_MM = 0.3528f
        /** Type sizes in millimetres: 6 pt and up, as cast. */
        private val SIZES = listOf(6, 7, 8, 9, 10, 11, 12, 14, 16, 18, 21, 24, 28, 32, 36, 42, 48, 60, 72, 84, 96, 112).map { it * PT_MM }
        val METALS = listOf(LetterStyle.GOLD, LetterStyle.SILVER, LetterStyle.COPPER)
    }
}
