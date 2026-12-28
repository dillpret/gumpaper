package app.gumpaper.app.study

import android.R
import android.annotation.SuppressLint
import android.content.Context
import android.graphics.Canvas
import android.graphics.ColorFilter
import android.graphics.Paint
import android.graphics.Path
import android.graphics.PixelFormat
import android.graphics.Rect
import android.graphics.Typeface
import android.graphics.drawable.Drawable
import android.text.Editable
import android.text.InputFilter
import android.text.InputType
import android.text.Layout
import android.text.SpannableStringBuilder
import android.text.Spanned
import android.text.StaticLayout
import android.text.TextPaint
import android.text.TextWatcher
import android.text.style.LeadingMarginSpan
import android.text.style.LineHeightSpan
import android.text.style.MetricAffectingSpan
import android.util.TypedValue
import android.view.Gravity
import android.view.inputmethod.EditorInfo
import android.widget.EditText
import app.gumpaper.app.clip.ClipArt
import app.gumpaper.app.clip.ClipFade
import app.gumpaper.app.ui.Ui
import app.gumpaper.core.MmRect
import app.gumpaper.core.model.ObjectLook
import app.gumpaper.ink.text.AndroidFonts
import app.gumpaper.ink.text.BibleArt
import app.gumpaper.ink.text.PrintedText
import app.gumpaper.ink.text.TextColours
import app.gumpaper.text.layout.BibleBinding
import app.gumpaper.text.layout.ClipText
import app.gumpaper.text.layout.Clipping
import app.gumpaper.text.layout.FontRef
import app.gumpaper.text.layout.FrozenLayout
import app.gumpaper.text.paste.PasteReader
import app.gumpaper.text.paste.PasteStyle
import app.gumpaper.text.paste.PasteTypesetter
import app.gumpaper.text.paste.TypedText
import app.gumpaper.text.paste.TypedText.Kind
import kotlin.math.ceil
import kotlin.math.roundToInt

/**
 * Pasted words under the cursor (PASTE-01): Android's own editor, so the keyboard, S Pen
 * handwriting to text, selection and undo all work as everywhere, drawn as the piece of paper it
 * will be, in its own type, at about its real size. Headings, lists, bold and italic from the copy
 * stay as they are edited (PASTE-04). Only the part in view is drawn, so a long paste scrolls easily.
 *
 * A paragraph ends at a line break, unless that break is marked [Soft]: a new line inside its
 * paragraph, as in a poem. What kind of paragraph it is hangs on a [Block]; plain ones have none.
 */
@SuppressLint("ViewConstructor", "AppCompatCustomView")
class PasteBox(context: Context, private val fonts: AndroidFonts, private val art: ClipArt, start: TypedText, style: PasteStyle, paper: ObjectLook?) : EditText(context) {
    var style: PasteStyle = style
        private set
    private var paper: ObjectLook? = paper
    /** Told after anything typed or taken out. */
    var onChanged: (() -> Unit)? = null

    /** Pixels per millimetre: the scrap's real size, or as wide as fits. */
    private var k = 1f
    private val side = Ui.dp(context, 14f)
    private val real = Ui.dp(context, 160f) / 25.4f
    private var busy = true

    // ---- What stretches of words have of their own ----

    private abstract class Styled : MetricAffectingSpan() {
        override fun updateDrawState(p: TextPaint) = updateMeasureState(p)
    }
    private inner class Bold : Styled() { override fun updateMeasureState(p: TextPaint) { p.typeface = face(true, slanted(p)) } }
    private inner class Slant : Styled() { override fun updateMeasureState(p: TextPaint) { p.typeface = face(heavy(p), true) } }
    /** A line break inside its paragraph. */
    private class Soft

    /** A heading or list item, over its whole paragraph and the break that ends it. */
    private inner class Block(val kind: Kind, val level: Int, var number: Int) : MetricAffectingSpan(), LeadingMarginSpan {
        override fun updateMeasureState(p: TextPaint) { if (kind == Kind.HEADING) { p.typeface = face(true, slanted(p)); p.textSize = PasteTypesetter.sizeMm(kind, level, style.sizeMm) * k } }
        override fun updateDrawState(p: TextPaint) = updateMeasureState(p)
        private val mark get() = when (kind) { Kind.BULLET -> "\u2022"; Kind.NUMBERED -> "$number."; else -> "" }
        private val pen = TextPaint(Paint.ANTI_ALIAS_FLAG or Paint.LINEAR_TEXT_FLAG or Paint.SUBPIXEL_TEXT_FLAG)
        private fun markPx(): Float { pen.typeface = face(false, false); pen.textSize = style.sizeMm * k; return pen.measureText(mark) }
        override fun getLeadingMargin(first: Boolean): Int = if (mark.isEmpty()) 0
            else (PasteTypesetter.indentMm(level, (markPx() / k).toDouble(), style.sizeMm, style.widthMm - 2 * ClipText.PAD_MM) * k).roundToInt()
        override fun drawLeadingMargin(c: Canvas, p: Paint, x: Int, dir: Int, top: Int, baseline: Int, bottom: Int, text: CharSequence, start: Int, end: Int, first: Boolean, layout: Layout?) {
            if (mark.isEmpty() || start != (text as Spanned).getSpanStart(this)) return
            val w = markPx(); pen.color = style.inkArgb
            c.drawText(mark, x + getLeadingMargin(true) - style.sizeMm * PasteTypesetter.MARK_GAP * k - w, baseline.toFloat(), pen)
        }
    }

    /** Lines as high, and paragraphs as far apart, as the typesetter makes them. */
    private inner class Lines : LineHeightSpan {
        override fun chooseHeight(text: CharSequence, start: Int, end: Int, spanstartv: Int, lineHeight: Int, fm: Paint.FontMetricsInt) {
            val size = blockAt(text as Spanned, start)?.let { PasteTypesetter.sizeMm(it.kind, it.level, style.sizeMm) } ?: style.sizeMm
            val high = size * PasteTypesetter.LINE; val base = (high - size) / 2 + size * 0.8
            fm.ascent = -((base + gapMm(text, start)) * k).roundToInt(); fm.top = fm.ascent
            fm.descent = ((high - base) * k).roundToInt(); fm.bottom = fm.descent
        }
    }
    private val lines = Lines()

    /** The space above the line starting at [start]: none unless a paragraph starts there. */
    private fun gapMm(t: Spanned, start: Int): Double =
        if (start == 0 || t[start - 1] != '\n' || soft(t, start - 1)) 0.0
        else PasteTypesetter.gapMm(blockAt(t, start - 1)?.kind ?: Kind.BODY, blockAt(t, start)?.kind ?: Kind.BODY, style.sizeMm)

    private fun face(bold: Boolean, italic: Boolean): Typeface = fonts.typeface(FontRef(style.family, if (bold) 700 else 400, italic))
    private fun heavy(p: TextPaint) = p.typeface.let { it === face(true, false) || it === face(true, true) }
    private fun slanted(p: TextPaint) = p.typeface.let { it === face(false, true) || it === face(true, true) }

    private fun soft(t: Spanned, at: Int) = t.getSpans(at, at + 1, Soft::class.java).isNotEmpty()
    private fun blockAt(t: Spanned, at: Int): Block? = t.getSpans(at, minOf(at + 1, t.length), Block::class.java)
        .filter { t.getSpanStart(it) <= at && (t.getSpanEnd(it) > at || at == t.length && (at == 0 || t[at - 1] != '\n' || t.getSpanStart(it) == at)) }.maxByOrNull { t.getSpanStart(it) }

    // ---- Set up ----

    init {
        background = null
        includeFontPadding = false
        gravity = Gravity.TOP or Gravity.START
        breakStrategy = Layout.BREAK_STRATEGY_SIMPLE; hyphenationFrequency = Layout.HYPHENATION_FREQUENCY_NONE
        inputType = InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_FLAG_MULTI_LINE or InputType.TYPE_TEXT_FLAG_CAP_SENTENCES or InputType.TYPE_TEXT_FLAG_AUTO_CORRECT
        imeOptions = EditorInfo.IME_FLAG_NO_EXTRACT_UI or EditorInfo.IME_FLAG_NO_FULLSCREEN
        paint.flags = paint.flags or Paint.LINEAR_TEXT_FLAG or Paint.SUBPIXEL_TEXT_FLAG; paint.hinting = Paint.HINTING_OFF
        contentDescription = "Pasted words"
        textCursorDrawable = Cursor()
        look()
        setText(spanned(start), BufferType.EDITABLE)
        filters = arrayOf(InputFilter.LengthFilter(PasteReader.MAX_CHARS))
        addTextChangedListener(object : TextWatcher {
            private var at = 0; private var out = 0; private var come = 0
            override fun beforeTextChanged(s: CharSequence?, a: Int, b: Int, c: Int) = Unit
            override fun onTextChanged(s: CharSequence?, start: Int, before: Int, count: Int) { if (!busy) { at = start; out = before; come = count } }
            override fun afterTextChanged(s: Editable?) {
                if (busy || s == null) return
                busy = true
                try { tidy(s, at, come, typed = out == 0 && come == 1) } finally { busy = false }
                onChanged?.invoke()
            }
        })
        busy = false
    }

    private fun look() { typeface = face(false, false); setTextColor(style.inkArgb); setTextSize(TypedValue.COMPLEX_UNIT_PX, style.sizeMm * k) }

    /** The same words with other choices. */
    fun restyle(next: PasteStyle, on: ObjectLook?) {
        val set = next.family != style.family || next.sizeMm != style.sizeMm || next.source != style.source || next.widthMm != style.widthMm
        style = next; paper = on; printed = null
        look()
        fitted = -1
        if (set) text.setSpan(lines, 0, text.length, Spanned.SPAN_INCLUSIVE_INCLUSIVE)
        requestLayout(); invalidate()
    }

    private fun spanned(t: TypedText): SpannableStringBuilder {
        val b = SpannableStringBuilder(); val spans = ArrayList<() -> Unit>()
        t.paragraphs.forEachIndexed { i, p ->
            if (i > 0) b.append('\n')
            val from = b.length
            for (r in p.runs) {
                val a = b.length; b.append(r.text); val z = b.length
                if (r.bold) spans += { b.setSpan(Bold(), a, z, Spanned.SPAN_EXCLUSIVE_INCLUSIVE) }
                if (r.italic) spans += { b.setSpan(Slant(), a, z, Spanned.SPAN_EXCLUSIVE_INCLUSIVE) }
                for (j in a until z) if (b[j] == '\n') spans += { b.setSpan(Soft(), j, j + 1, Spanned.SPAN_EXCLUSIVE_EXCLUSIVE) }
            }
            val to = b.length
            if (p.kind != Kind.BODY) spans += { setBlock(b, Block(p.kind, p.level, p.number), from, to) }
        }
        // Once all the words are there, as text put in after a span would stretch it.
        spans.forEach { it() }
        b.setSpan(lines, 0, b.length, Spanned.SPAN_INCLUSIVE_INCLUSIVE)
        return b
    }

    /** Puts [b] on the paragraph [from] to [to], and on the break after it so that an empty one still shows its mark. */
    private fun setBlock(e: Editable, b: Block, from: Int, to: Int) =
        if (to < e.length) e.setSpan(b, from, to + 1, Spanned.SPAN_INCLUSIVE_EXCLUSIVE) else e.setSpan(b, from, to, Spanned.SPAN_INCLUSIVE_INCLUSIVE)

    // ---- Keeping paragraphs whole as they are typed in ----

    /** Where the paragraph [at] is in starts, and where it ends (before its break). */
    private fun startOf(t: Spanned, at: Int): Int { var i = at; while (i > 0 && !(t[i - 1] == '\n' && !soft(t, i - 1))) i--; return i }
    private fun endOf(t: Spanned, at: Int): Int { var i = at; while (i < t.length && !(t[i] == '\n' && !soft(t, i))) i++; return i }

    /**
     * [come] characters came in at [at]. A new line in a list is the next item, after a heading
     * plain text, and in a poem its next line; on an empty item or line it ends the list or verse.
     */
    private fun tidy(e: Editable, at: Int, come: Int, typed: Boolean) {
        if (typed && e[at] == '\n') {
            val from = startOf(e, at)
            val b = e.getSpans(from, from, Block::class.java).filter { e.getSpanStart(it) == from }.maxByOrNull { e.getSpanEnd(it) }
            if (from == at && b != null && b.kind != Kind.HEADING) { e.removeSpan(b); e.delete(at, at + 1); renumber(e, at); return }
            if (b == null && at > from) {
                val breaks = e.getSpans(from, endOf(e, at + 1), Soft::class.java)
                if (e[at - 1] == '\n') { breaks.filter { e.getSpanStart(it) == at - 1 }.forEach(e::removeSpan); e.delete(at, at + 1); return }
                if (breaks.isNotEmpty()) { e.setSpan(Soft(), at, at + 1, Spanned.SPAN_EXCLUSIVE_EXCLUSIVE); return }
            }
        }
        class Had(val b: Block, val from: Int, val to: Int)
        val first = startOf(e, at); val last = endOf(e, at + come)
        val had = e.getSpans(first, minOf(last + 1, e.length), Block::class.java).map { Had(it, e.getSpanStart(it), e.getSpanEnd(it)) }.filter { it.from <= last }
        if (had.isEmpty()) return
        val used = HashSet<Block>()
        var from = first
        while (true) {
            val to = endOf(e, from)
            val own = had.filter { it.from == from && it.b !in used }.maxByOrNull { it.to }
            // A paragraph split in two: both halves are items, but only the first is a heading.
            val split = if (own == null && from - 1 >= at && from - 1 < at + come) had.firstOrNull { it.from < from && it.to >= from && it.b.kind != Kind.HEADING }?.b else null
            (own?.b ?: split?.let { Block(it.kind, it.level, if (it.kind == Kind.NUMBERED) it.number + 1 else 0) })?.let { setBlock(e, it, from, to); used += it }
            if (to >= last) break
            from = to + 1
        }
        had.forEach { if (it.b !in used) e.removeSpan(it.b) }
        renumber(e, at)
    }

    /** Numbers the list round [at] on from its first item. */
    private fun renumber(e: Editable, at: Int) {
        fun starting(from: Int) = e.getSpans(from, from, Block::class.java).firstOrNull { e.getSpanStart(it) == from && it.kind != Kind.HEADING }
        var from = startOf(e, at.coerceAtMost(e.length))
        while (from > 0) { val before = startOf(e, from - 1); if (starting(before) == null) break; from = before }
        if (starting(from) == null) { val next = endOf(e, from); if (next >= e.length) return; from = next + 1 }
        val at2 = HashMap<Int, Int>()
        while (true) {
            val b = starting(from) ?: return
            at2.keys.removeAll { it > b.level }
            if (b.kind == Kind.NUMBERED) {
                val n = at2[b.level]?.plus(1) ?: b.number
                at2[b.level] = n
                if (n != b.number) { b.number = n; e.setSpan(b, e.getSpanStart(b), e.getSpanEnd(b), e.getSpanFlags(b)) }
            }
            val end = endOf(e, from)
            if (end >= e.length) return
            from = end + 1
        }
    }

    /** Words from another app take on the look of these. */
    override fun onTextContextMenuItem(id: Int): Boolean = super.onTextContextMenuItem(if (id == R.id.paste) R.id.pasteAsPlainText else id)

    /** The words as they stand, as structured text (ENG-16); empty paragraphs are left out. */
    fun typed(): TypedText {
        val e = text; val out = ArrayList<TypedText.Paragraph>(); var from = 0
        while (from <= e.length) {
            val to = endOf(e, from)
            val runs = ArrayList<TypedText.Run>(); var at = from
            while (at < to) {
                val end = e.nextSpanTransition(at, to, Styled::class.java)
                val on = e.getSpans(at, end, Styled::class.java).filter { e.getSpanStart(it) <= at && e.getSpanEnd(it) >= end }
                val r = TypedText.Run(e.subSequence(at, end).toString().replace('\t', ' '), on.any { it is Bold }, on.any { it is Slant })
                val last = runs.lastOrNull()
                if (last != null && last.bold == r.bold && last.italic == r.italic) runs[runs.lastIndex] = last.copy(text = last.text + r.text) else runs += r
                at = end
            }
            if (runs.any { it.text.isNotBlank() }) {
                val b = e.getSpans(from, from, Block::class.java).filter { e.getSpanStart(it) == from }.maxByOrNull { e.getSpanEnd(it) }
                out += TypedText.Paragraph(runs, b?.kind ?: Kind.BODY, b?.level ?: 0, b?.number ?: 0)
            }
            from = to + 1
        }
        return TypedText(out)
    }

    // ---- The paper it lies on ----

    private var fitted = -1
    private var sourceLine: StaticLayout? = null

    /** Lines the words up with the scrap for a box [w] wide. */
    private fun fit(w: Int) {
        if (w == fitted || w <= 0) return
        fitted = w
        k = minOf(real, ((w - 2 * side) / (style.widthMm + 2 * ClipFade.PAD_MM)).toFloat())
        setTextSize(TypedValue.COMPLEX_UNIT_PX, style.sizeMm * k)
        val inner = ((style.widthMm - 2 * ClipText.PAD_MM) * k).roundToInt()
        val st = style
        sourceLine = st.source.trim().takeIf { it.isNotEmpty() }?.let { s ->
            val p = TextPaint(paint).apply { typeface = face(false, true); textSize = st.sizeMm * PasteTypesetter.SOURCE_SCALE * k; color = st.look().verseNumberArgb }
            StaticLayout.Builder.obtain(s, 0, s.length, p, inner).setIncludePad(false).setLineSpacing(0f, PasteTypesetter.LINE.toFloat()).build()
        }
        val across = (w - inner) / 2; val down = (side + (ClipFade.PAD_MM + ClipText.PAD_MM) * k).roundToInt()
        setPadding(across, down, w - inner - across, down + (sourceLine?.let { it.height + (PasteTypesetter.sourceGapMm(style.sizeMm) * k).roundToInt() } ?: 0))
    }

    override fun onMeasure(widthMeasureSpec: Int, heightMeasureSpec: Int) { fit(MeasureSpec.getSize(widthMeasureSpec)); super.onMeasure(widthMeasureSpec, heightMeasureSpec) }

    private var look = BibleBinding()
    private var bare: FrozenLayout? = null
    private var printed: BibleArt? = null
    private var outline: Path? = null
    private var outlineK = 0f
    private val shadow = Paint().apply { color = 0x30000000 }
    private val seen = Rect()

    override fun onDraw(canvas: Canvas) {
        if (getLocalVisibleRect(seen)) drawPaper(canvas)
        super.onDraw(canvas)
        sourceLine?.let { s ->
            canvas.save(); canvas.translate(paddingLeft.toFloat(), height - side - ((ClipFade.PAD_MM + ClipText.PAD_MM) * k).toFloat() - s.height)
            s.draw(canvas); canvas.restore()
        }
    }

    private fun drawPaper(canvas: Canvas) {
        val high = ((height - 2 * side) / k - 2 * ClipFade.PAD_MM).coerceAtLeast(1.0)
        // The paper alone: its words are the editor's.
        val l = bare?.takeIf { it.widthMm == style.widthMm && it.heightMm == high }
            ?: FrozenLayout(style.widthMm, high, emptyMap(), emptyList(), emptyList(), emptyList(), emptyList(), emptyList()).also { bare = it; outline = null; printed = null }
        val on = printed ?: style.look().let { look = it; BibleArt(PrintedText(l, fonts, TextColours(it.bodyArgb, it.verseNumberArgb, it.headingArgb, it.christArgb, it.chapterNumberArgb)), it.paperArgb, it.paperTexture) }.also { printed = it }
        val w = (l.widthMm * k).toFloat(); val h = (l.heightMm * k).toFloat(); val left = (width - w) / 2f
        canvas.save(); canvas.clipRect(seen)
        paper?.roundWords()?.let { cut ->
            val pad = (art.padOf(cut) * k).toFloat()
            canvas.translate(left - pad, side + ClipFade.PAD_MM.toFloat() * k - pad)
            art.drawScrap(canvas, l, look, k, Ui.palette.desk, cut = cut)
            canvas.restore()
            return
        }
        val pad = ClipFade.PAD_MM.toFloat() * k
        val f = Clipping.Fragment(0, 0, 0.0, 0.0, l.widthMm, l.heightMm)
        val edge = outline?.takeIf { outlineK == k } ?: ClipFade.scrapPath(f, k).also { outline = it; outlineK = k }
        canvas.drawRect(left + 0.3f * k, side + pad + 0.7f * k, left + w + 0.3f * k, side + pad + h + 0.6f * k, shadow)
        canvas.translate(left - pad, side)
        canvas.save()
        canvas.clipPath(edge)
        canvas.translate(pad, pad); canvas.scale(k, k)
        on.drawPaper(canvas, MmRect(-ClipFade.PAD_MM, (seen.top - side - pad) / k - 1.0, l.widthMm + ClipFade.PAD_MM, (seen.bottom - side - pad) / k + 1.0), k.toDouble())
        canvas.restore()
        ClipFade.drawEdge(canvas, f, k, look.paperArgb)
        canvas.restore()
    }

    /** The cursor stands as high as its line, not up into the space above a paragraph. */
    private inner class Cursor : Drawable() {
        private val pen = Paint().apply { color = Ui.ACCENT or 0xFF000000.toInt() }
        override fun draw(canvas: Canvas) {
            val l = this@PasteBox.layout ?: return
            val from = l.getLineStart(l.getLineForOffset(selectionEnd.coerceAtLeast(0)))
            canvas.drawRect(bounds.left.toFloat(), bounds.top + (gapMm(text, from) * k).toFloat(), bounds.right.toFloat(), bounds.bottom.toFloat(), pen)
        }
        override fun getIntrinsicWidth() = ceil(Ui.dp(context, 2f)).toInt()
        override fun setAlpha(alpha: Int) { pen.alpha = alpha }
        override fun setColorFilter(f: ColorFilter?) = Unit
        @Deprecated("Deprecated in Java") override fun getOpacity() = PixelFormat.TRANSLUCENT
    }
}
