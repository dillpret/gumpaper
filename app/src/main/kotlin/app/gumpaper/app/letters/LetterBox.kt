package app.gumpaper.app.letters

import android.annotation.SuppressLint
import android.content.Context
import android.graphics.Paint
import android.graphics.Typeface
import android.text.Editable
import android.text.InputType
import android.text.Layout
import android.text.Spanned
import android.text.TextPaint
import android.text.TextWatcher
import android.text.style.AlignmentSpan
import android.text.style.CharacterStyle
import android.text.style.LineHeightSpan
import android.text.style.MetricAffectingSpan
import android.view.inputmethod.EditorInfo
import android.widget.EditText
import app.gumpaper.app.pictures.LetterArt
import app.gumpaper.core.model.LetterAlign
import app.gumpaper.core.model.LetterStyle
import app.gumpaper.text.layout.FontRef
import app.gumpaper.text.letter.LetterSetting
import app.gumpaper.text.letter.LetterTypesetter
import app.gumpaper.text.paste.TypedText
import kotlin.math.ceil
import kotlin.math.roundToInt

/**
 * Lettering under the cursor (LETTER-03, LETTER-05): Android's own editor, so the keyboard, S Pen
 * handwriting to text, selection, copy and paste all work as everywhere, but with the lettering's
 * typeface, line height and wrap, so what is typed stands where it will be set. Only this view
 * redraws while typing; the page's tiles wait until it is done.
 *
 * It is laid out once at [k] pixels per millimetre and scaled by its owner as the page zooms.
 */
@SuppressLint("ViewConstructor", "AppCompatCustomView")
class LetterBox(context: Context, private val art: LetterArt, start: TypedText, setting: LetterSetting, val k: Float, private val roomMm: Double, private val behindArgb: Int) : EditText(context) {
    var setting: LetterSetting = setting
        private set
    /** Told after anything typed or changed. */
    var onChanged: (() -> Unit)? = null
    /** Told when the cursor or selection moved. */
    var onCursor: (() -> Unit)? = null

    /** Room beside the words for the cursor. */
    val pad = ceil(2.5f * resources.displayMetrics.density).toInt()
    private var loading = true

    // ---- What a stretch of letters has of its own ----

    private inner class Bold : MetricAffectingSpan() {
        override fun updateMeasureState(p: TextPaint) { p.typeface = if (p.typeface === face(false, true)) face(true, true) else face(true, false) }
        override fun updateDrawState(p: TextPaint) = updateMeasureState(p)
    }
    private inner class Slant : MetricAffectingSpan() {
        override fun updateMeasureState(p: TextPaint) { p.typeface = if (p.typeface === face(true, false)) face(true, true) else face(false, true) }
        override fun updateDrawState(p: TextPaint) = updateMeasureState(p)
    }
    private inner class Size(val mm: Float) : MetricAffectingSpan() {
        override fun updateMeasureState(p: TextPaint) { p.textSize = mm * k }
        override fun updateDrawState(p: TextPaint) = updateMeasureState(p)
    }
    private inner class Colour(val argb: Int) : CharacterStyle() {
        override fun updateDrawState(p: TextPaint) { p.color = LetterArt.typingArgb(this@LetterBox.setting.style, argb, behindArgb) }
    }
    private class Aligned(val align: LetterAlign) : AlignmentSpan { override fun getAlignment() = layoutAlign(align) }

    /** Between stacked words: a space too wide for its line, so each word stands on its own (LETTER-01). */
    private class Gap : MetricAffectingSpan() {
        override fun updateMeasureState(p: TextPaint) { p.textScaleX = 60f }
        override fun updateDrawState(p: TextPaint) = updateMeasureState(p)
    }

    /** Lines as high as the typesetter makes them, however large their letters are. */
    private inner class Lines : LineHeightSpan {
        override fun chooseHeight(text: CharSequence, start: Int, end: Int, spanstartv: Int, lineHeight: Int, fm: Paint.FontMetricsInt) {
            val size = tallest(text as Spanned, start, end)
            val top = (LetterTypesetter.baselineOf(size) * k).roundToInt()
            fm.ascent = -top; fm.top = -top; fm.descent = (size * LetterTypesetter.LINE * k).roundToInt() - top; fm.bottom = fm.descent
        }
    }

    private fun tallest(text: Spanned, start: Int, end: Int): Float {
        val own = text.getSpans(start, end, Size::class.java)
        if (own.isEmpty()) return setting.style.sizeMm
        var at = start; var most = 0f
        while (at < end) {
            val next = text.nextSpanTransition(at, end, Size::class.java)
            // The line break itself has no height.
            if (!(next - at == 1 && text[at] == '\n' && most > 0f)) most = maxOf(most, own.firstOrNull { text.getSpanStart(it) <= at && text.getSpanEnd(it) > at }?.mm ?: setting.style.sizeMm)
            at = next
        }
        return if (most > 0f) most else setting.style.sizeMm
    }

    private fun face(bold: Boolean, italic: Boolean): Typeface {
        val s = setting.style
        return art.fonts.typeface(FontRef(s.family, if (bold) (if (s.weight >= LetterTypesetter.BOLD) 400 else LetterTypesetter.BOLD) else s.weight, italic != s.italic))
    }

    // ---- Set up ----

    init {
        background = null
        setPadding(pad, 0, pad, 0)
        includeFontPadding = false
        minWidth = 0; minHeight = 0
        breakStrategy = Layout.BREAK_STRATEGY_SIMPLE; hyphenationFrequency = Layout.HYPHENATION_FREQUENCY_NONE
        inputType = InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_FLAG_MULTI_LINE or InputType.TYPE_TEXT_FLAG_CAP_SENTENCES or InputType.TYPE_TEXT_FLAG_AUTO_CORRECT
        imeOptions = EditorInfo.IME_FLAG_NO_EXTRACT_UI or EditorInfo.IME_FLAG_NO_FULLSCREEN
        setTextIsSelectable(true); isFocusableInTouchMode = true
        paint.flags = paint.flags or Paint.LINEAR_TEXT_FLAG or Paint.SUBPIXEL_TEXT_FLAG; paint.hinting = Paint.HINTING_OFF
        contentDescription = "Lettering"
        look()
        load(start)
        addTextChangedListener(object : TextWatcher {
            override fun beforeTextChanged(s: CharSequence?, a: Int, b: Int, c: Int) = Unit
            override fun onTextChanged(s: CharSequence?, at: Int, before: Int, count: Int) {
                natural = -1f
                val f = flip
                // Bold chosen with nothing selected is for what is typed next. The keyboard may put in the whole word again.
                if (f == 0 || count <= before || flipAt !in at..at + count) return
                flip = 0
                if (f and BOLD != 0) flipBold(flipAt, at + count)
                if (f and ITALIC != 0) flipItalic(flipAt, at + count)
            }
            override fun afterTextChanged(s: Editable?) { if (!loading) { cover(); changed() } }
        })
        loading = false
    }

    private fun look() {
        natural = -1f
        val s = setting.style
        typeface = face(false, false)
        setTextSize(android.util.TypedValue.COMPLEX_UNIT_PX, s.sizeMm * k)
        letterSpacing = s.spacing
        setTextColor(LetterArt.typingArgb(s, null, behindArgb))
        gravity = android.view.Gravity.TOP or when (if (setting.stacked) LetterAlign.CENTRE else s.align) {
            LetterAlign.LEFT -> android.view.Gravity.START; LetterAlign.CENTRE -> android.view.Gravity.CENTER_HORIZONTAL; LetterAlign.RIGHT -> android.view.Gravity.END
        }
    }

    private val open = Spanned.SPAN_EXCLUSIVE_INCLUSIVE

    private fun load(t: TypedText) {
        setText(t.plain)
        val e = text
        var at = 0
        for (p in t.paragraphs) {
            val from = at
            for (r in p.runs) {
                val to = at + r.text.length
                if (r.bold) e.setSpan(Bold(), at, to, open)
                if (r.italic) e.setSpan(Slant(), at, to, open)
                r.sizeMm?.let { e.setSpan(Size(it), at, to, open) }
                r.argb?.let { e.setSpan(Colour(it), at, to, open) }
                at = to
            }
            p.align?.let { e.setSpan(Aligned(it), from, at, Spanned.SPAN_INCLUSIVE_INCLUSIVE) }
            at++
        }
        cover()
        setSelection(e.length)
    }

    private var lines: Lines? = null
    /** The line heights cover every line, also ones just typed at either end. */
    private fun cover() {
        val e = text; val l = lines ?: Lines().also { lines = it }
        if (e.getSpanStart(l) != 0 || e.getSpanEnd(l) != e.length) e.setSpan(l, 0, e.length, Spanned.SPAN_INCLUSIVE_INCLUSIVE)
        val gaps = e.getSpans(0, e.length, Gap::class.java)
        if (!setting.stacked) { gaps.forEach(e::removeSpan); return }
        // One to each space; typing may have stretched one or split it.
        val at = gaps.associateBy { e.getSpanStart(it) }
        for ((i, g) in at) if (e.getSpanEnd(g) != i + 1 || !e[i].isWhitespace() || e[i] == '\n') e.removeSpan(g)
        for (i in e.indices) if (e[i] == ' ' && e.getSpans(i, i + 1, Gap::class.java).isEmpty()) e.setSpan(Gap(), i, i + 1, Spanned.SPAN_EXCLUSIVE_EXCLUSIVE)
    }

    private fun changed() { natural = -1f; requestLayout(); onChanged?.invoke() }

    /** Pasted words take the lettering's own look, not another app's. */
    override fun onTextContextMenuItem(id: Int): Boolean = super.onTextContextMenuItem(if (id == android.R.id.paste) android.R.id.pasteAsPlainText else id)

    override fun onSelectionChanged(from: Int, to: Int) {
        super.onSelectionChanged(from, to)
        if (loading) return
        // Moved somewhere else before typing: forgotten. (While typing, the cursor moves first.)
        if (flip != 0 && from != flipAt) post { if (flip != 0 && selectionStart != flipAt) { flip = 0; onCursor?.invoke() } }
        onCursor?.invoke()
    }

    // ---- As wide as its words, or as wide as it wraps ----

    /** How wide its words are when nothing wraps: measured once for each change, as it is asked for on every frame. */
    private fun naturalPx(): Float { if (natural < 0f) natural = measureNatural(); return natural }
    private var natural = -1f
    private fun measureNatural(): Float {
        var w = 0f; var at = 0; val t = text
        if (setting.stacked) { while (at < t.length) { var to = at; while (to < t.length && !t[to].isWhitespace()) to++; if (to > at) w = maxOf(w, Layout.getDesiredWidth(t, at, to, paint)); at = to + 1 }; return w }
        while (at <= t.length) {
            val to = android.text.TextUtils.indexOf(t, '\n', at).let { if (it < 0) t.length else it }
            if (to > at) w = maxOf(w, Layout.getDesiredWidth(t, at, to, paint))
            at = to + 1
        }
        return w
    }

    /** The width it wraps at: its own, or the edge of the paper once a line has reached it. */
    val wrapMm: Double? get() = setting.wrapMm ?: roomMm.takeIf { !setting.stacked && naturalPx() > it * k }
    val widthMm: Double get() = wrapMm?.takeIf { !setting.stacked } ?: (naturalPx() / k).toDouble()

    override fun onMeasure(w: Int, h: Int) {
        val px = (wrapMm?.takeIf { !setting.stacked }?.let { it * k } ?: maxOf(naturalPx().toDouble() + 1, setting.style.sizeMm * k * 0.4)).toFloat()
        super.onMeasure(MeasureSpec.makeMeasureSpec(ceil(px).toInt() + 2 * pad, MeasureSpec.EXACTLY), MeasureSpec.makeMeasureSpec(0, MeasureSpec.UNSPECIFIED))
    }

    // ---- Changing how it looks ----

    /** Bold or italic waiting for the next letters typed, at [flipAt]. */
    private var flip = 0
    private var flipAt = -1

    private inline fun <reified T : Any> has(from: Int, to: Int): T? = text.getSpans(from, to, T::class.java).firstOrNull { text.getSpanStart(it) <= from && text.getSpanEnd(it) >= to && text.getSpanEnd(it) > text.getSpanStart(it) }

    /** Takes every [T] off [from] to [to], keeping it on either side. */
    private inline fun <reified T : Any> strip(from: Int, to: Int, again: (T) -> T) {
        for (s in text.getSpans(from, to, T::class.java)) {
            val a = text.getSpanStart(s); val b = text.getSpanEnd(s)
            text.removeSpan(s)
            if (a < from) text.setSpan(s, a, from, open)
            if (b > to) text.setSpan(again(s), to, b, open)
        }
    }

    private fun flipBold(from: Int, to: Int) { val on = has<Bold>(from, to) == null; strip<Bold>(from, to) { Bold() }; if (on) text.setSpan(Bold(), from, to, open) }
    private fun flipItalic(from: Int, to: Int) { val on = has<Slant>(from, to) == null; strip<Slant>(from, to) { Slant() }; if (on) text.setSpan(Slant(), from, to, open) }

    val bold: Boolean get() = (has<Bold>(selectionStart, selectionEnd) != null) != (flip and BOLD != 0)
    val italic: Boolean get() = (has<Slant>(selectionStart, selectionEnd) != null) != (flip and ITALIC != 0)
    fun toggleBold() = toggle(BOLD, ::flipBold)
    fun toggleItalic() = toggle(ITALIC, ::flipItalic)
    private fun toggle(what: Int, act: (Int, Int) -> Unit) {
        if (selectionStart != selectionEnd) { act(selectionStart, selectionEnd); changed() }
        else { if (flipAt != selectionStart) flip = 0; flip = flip xor what; flipAt = selectionStart; onCursor?.invoke() }
    }

    private fun selected(act: (Int, Int) -> Unit) { act(selectionStart, selectionEnd); changed() }

    val sizeMm: Float get() = has<Size>(selectionStart, selectionEnd)?.mm ?: setting.style.sizeMm
    val argb: Int get() = has<Colour>(selectionStart, selectionEnd)?.argb ?: setting.style.argb

    /** With nothing selected, size and colour are the whole piece's (a title is one size far more often than not). */
    fun size(mm: Float) {
        val v = mm.coerceIn(LetterStyle.MIN_SIZE_MM, LetterStyle.MAX_SIZE_MM)
        if (selectionStart == selectionEnd) { strip<Size>(0, text.length) { it }; restyle(setting.style.copy(sizeMm = v)) }
        else selected { a, b -> strip<Size>(a, b) { Size(it.mm) }; text.setSpan(Size(v), a, b, open) }
    }
    fun colour(argb: Int) {
        if (selectionStart == selectionEnd) { strip<Colour>(0, text.length) { it }; restyle(setting.style.copy(argb = argb)) }
        else selected { a, b -> strip<Colour>(a, b) { Colour(it.argb) }; text.setSpan(Colour(argb), a, b, open) }
    }

    val align: LetterAlign get() = lineOf(selectionStart).let { (a, b) -> text.getSpans(a, b, Aligned::class.java).firstOrNull { text.getSpanStart(it) <= a }?.align } ?: setting.style.align
    /** Paragraphs line up on their own (LETTER-03); when all of them do, it is the piece that does. */
    fun align(to: LetterAlign) {
        val from = lineOf(minOf(selectionStart, selectionEnd)).first; val end = lineOf(maxOf(selectionStart, selectionEnd)).second
        if (from == 0 && end == text.length) { strip<Aligned>(0, text.length) { it }; restyle(setting.style.copy(align = to)); return }
        var at = from
        while (at <= end) {
            val (a, b) = lineOf(at)
            text.getSpans(a, b, Aligned::class.java).forEach { if (text.getSpanStart(it) >= a && text.getSpanStart(it) <= b) text.removeSpan(it) }
            if (b > a) text.setSpan(Aligned(to), a, b, Spanned.SPAN_INCLUSIVE_INCLUSIVE)
            at = b + 1
        }
        changed()
    }
    private fun lineOf(at: Int): Pair<Int, Int> = (text.toString().lastIndexOf('\n', at - 1) + 1) to text.indexOf('\n', at).let { if (it < 0) text.length else it }

    /** The whole piece in another style; what single words were given stays. */
    fun restyle(style: LetterStyle) { setting = setting.copy(style = style); look(); text.setSpan(lines ?: return, 0, text.length, Spanned.SPAN_INCLUSIVE_INCLUSIVE); changed() }
    /** Takes on a style from the type case whole: its size, colour and everything else (LETTER-03). */
    fun takeStyle(style: LetterStyle) { strip<Size>(0, text.length) { it }; strip<Colour>(0, text.length) { it }; restyle(style) }
    fun stack(on: Boolean) { setting = setting.copy(stacked = on); look(); cover(); changed() }

    /** What was typed, as structured text (ENG-16). */
    fun typed(): TypedText {
        val out = ArrayList<TypedText.Paragraph>(); val e = text; var from = 0
        while (from <= e.length) {
            val to = android.text.TextUtils.indexOf(e, '\n', from).let { if (it < 0) e.length else it }
            val runs = ArrayList<TypedText.Run>(); var at = from
            while (at < to) {
                val end = e.nextSpanTransition(at, to, CharacterStyle::class.java)
                fun <T> on(c: Class<T>): T? = e.getSpans(at, end, c).firstOrNull { e.getSpanStart(it) <= at && e.getSpanEnd(it) >= end }
                val r = TypedText.Run(e.subSequence(at, end).toString(), on(Bold::class.java) != null, on(Slant::class.java) != null, on(Size::class.java)?.mm, on(Colour::class.java)?.argb)
                val last = runs.lastOrNull()
                // The keyboard's own underlines split a run in two for a moment.
                if (last != null && last.copy(text = "") == r.copy(text = "")) runs[runs.lastIndex] = last.copy(text = last.text + r.text) else runs += r
                at = end
            }
            val align = e.getSpans(from, to, Aligned::class.java).firstOrNull { e.getSpanStart(it) in from..to && to > from }?.align
            out += TypedText.Paragraph(runs, align = align)
            from = to + 1
        }
        // Blank lines left at the end would only make its box longer.
        while (out.size > 1 && out.last().plain.isBlank()) out.removeAt(out.lastIndex)
        return TypedText(out)
    }

    private companion object {
        const val BOLD = 1
        const val ITALIC = 2
        fun layoutAlign(a: LetterAlign) = when (a) { LetterAlign.LEFT -> Layout.Alignment.ALIGN_NORMAL; LetterAlign.CENTRE -> Layout.Alignment.ALIGN_CENTER; LetterAlign.RIGHT -> Layout.Alignment.ALIGN_OPPOSITE }
    }
}
