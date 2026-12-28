package app.gumpaper.app.bible

import android.animation.Animator
import android.animation.AnimatorListenerAdapter
import android.animation.ValueAnimator
import android.content.Context
import android.graphics.BlurMaskFilter
import android.graphics.Canvas
import android.graphics.Paint
import android.graphics.Path
import android.graphics.RectF
import android.graphics.Typeface
import android.text.Layout
import android.text.StaticLayout
import android.text.TextPaint
import android.text.TextUtils
import android.view.MotionEvent
import android.view.View
import android.view.animation.DecelerateInterpolator
import app.gumpaper.app.ui.IconDrawable
import app.gumpaper.app.ui.Ui
import app.gumpaper.text.CrossReferences
import app.gumpaper.text.layout.BibleBinding
import kotlin.math.max
import kotlin.math.min

/**
 * The cross-reference slip (XREF-02, XREF-03, XREF-08, XREF-10): a slip of the Bible's own paper
 * that slides out from under the pressed verse's line, with a tab pointing at the verse, placed
 * below the verse (or above it when there is no room) so it never covers the verse. It lists the
 * verse's references in OpenBible's vote order without counts, or the ones the Bible prints for a
 * cross-reference letter (CREATE-10), as many as fit the screen, with a "more" row to page on. Tapping a row reads that passage; the clip button at its end picks it up
 * as a clipping instead (XREF-05). Omitted verses are listed, labelled and offer neither.
 *
 * It fills its parent and takes every touch while open: a touch outside the slip closes it
 * (sliding back into the verse), and nothing under it reacts, so dismissing never writes, pans
 * or changes focus (XREF-01).
 */
class XrefSlip(
    context: Context,
    private val paperArgb: Int,
    private val inkArgb: Int,
    private val accentArgb: Int,
    bodyFace: Typeface,
    labelFace: Typeface,
) : View(context) {
    /** A row was tapped: read that passage. */
    var onOpen: ((CrossReferences.Row) -> Unit)? = null
    /** A row's clip button was tapped: pick that passage up as a clipping. */
    var onClip: ((CrossReferences.Row) -> Unit)? = null
    /** The slip finished sliding back in and can be removed. */
    var onGone: (() -> Unit)? = null

    private val d = resources.displayMetrics.density
    private val dark = BibleBinding.dark(paperArgb)
    private val labelPaint = TextPaint(Paint.ANTI_ALIAS_FLAG).apply { typeface = labelFace; textSize = 15.5f * d; color = inkArgb }
    private val previewPaint = TextPaint(Paint.ANTI_ALIAS_FLAG).apply { typeface = bodyFace; textSize = 14.5f * d; color = inkArgb; alpha = 0xC8 }
    private val notePaint = TextPaint(Paint.ANTI_ALIAS_FLAG).apply { typeface = Typeface.create(bodyFace, Typeface.ITALIC); textSize = 13.5f * d; color = inkArgb; alpha = 0x90 }
    private val smallPaint = TextPaint(Paint.ANTI_ALIAS_FLAG).apply { typeface = Ui.font(context); textSize = 12f * d; color = inkArgb; alpha = 0x99 }
    private val paper = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = paperArgb }
    private val shadow = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = if (dark) 0x99000000.toInt() else 0x47301E0C; maskFilter = BlurMaskFilter(7f * d, BlurMaskFilter.Blur.NORMAL)
    }
    private val edge = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.STROKE; strokeWidth = 1f * d; color = if (dark) 0x30FFFFFF else 0x22000000 }
    private val rule = Paint(Paint.ANTI_ALIAS_FLAG).apply { strokeWidth = 1f * d; color = (inkArgb and 0x00FFFFFF) or 0x1A000000 }
    private val clipIcon = IconDrawable(IconDrawable.Icon.CLIP, (24f * d).toInt(), ink = (inkArgb and 0x00FFFFFF) or 0xC8000000.toInt())
    private val pressedPaint = Paint().apply { color = (accentArgb and 0x00FFFFFF) or 0x1E000000 }

    private var title = ""
    private var note: String? = null
    private var source: String? = null
    private var empty = ""
    private var loadRows: ((Int, Int) -> List<CrossReferences.Row>)? = null
    private var total = 0
    private var first = 0
    private var rows: List<CrossReferences.Row> = emptyList()
    private var anchor = RectF()
    private var pointX = 0f

    // Geometry worked out in layoutSlip(), in this view's pixels.
    private val slip = RectF()
    private var below = true
    private var perPage = 4
    private val rowH get() = 66f * d
    private val headH get() = 34f * d
    private val footH get() = 40f * d
    private val tabH get() = 11f * d
    /** The clip button's width, from the slip's edge; it is as tall as its row (at least 48 dp each way). */
    private val clipW get() = 60f * d
    private val path = Path()
    private val previews = HashMap<Int, StaticLayout>()

    /**
     * Shows [total] references under [title], pointing at [anchor] (view pixels), tab at [x].
     * [rows] gives so many of them from the first asked for. [source] names who supplies them, and
     * [empty] is what the slip says when there are none and no [note] says why.
     */
    fun show(title: String, total: Int, anchor: RectF, x: Float, note: String?, source: String?, empty: String, rows: (Int, Int) -> List<CrossReferences.Row>) {
        this.title = title; this.total = total; this.anchor = RectF(anchor); this.pointX = x; this.note = note
        this.source = source; this.empty = empty; loadRows = rows
        first = 0
        if (width > 0) { layoutSlip(); load() } else post { layoutSlip(); load(); invalidate() }
        slide(true)
    }

    private fun load() {
        rows = if (total > 0) loadRows?.invoke(first, perPage).orEmpty() else emptyList()
        previews.clear()
        invalidate()
    }

    private fun layoutSlip() {
        val margin = 12f * d
        val w = min(440f * d, width - 2 * margin)
        val spaceBelow = height - anchor.bottom - margin - tabH
        val spaceAbove = anchor.top - margin - tabH - topClear // keep clear of the top controls
        val fixed = headH + footH
        val want = max(1, total)
        below = spaceBelow >= fixed + rowH * min(3, want) || spaceBelow >= spaceAbove
        val room = (if (below) spaceBelow else spaceAbove) - fixed
        perPage = (room / rowH).toInt().coerceIn(1, 8)
        val shown = min(perPage, max(1, total))
        val hasMore = total > perPage
        val h = headH + rowH * shown + (if (hasMore || note != null) footH else 10f * d)
        val left = (pointX - w * 0.35f).coerceIn(margin, width - margin - w)
        val top = if (below) anchor.bottom + tabH else anchor.top - tabH - h
        slip.set(left, top, left + w, top + h)
        buildPath()
    }

    /** Paper with slightly uneven cut sides and a tab reaching to the verse's line. */
    private fun buildPath() {
        path.reset()
        val r = slip
        val tx = pointX.coerceIn(r.left + 24f * d, r.right - 24f * d)
        val tw = 13f * d
        val j = d * 0.6f
        if (below) {
            path.moveTo(r.left, r.top + j)
            path.lineTo(tx - tw, r.top); path.lineTo(tx - tw * 0.35f, r.top - tabH); path.lineTo(tx + tw * 0.35f, r.top - tabH); path.lineTo(tx + tw, r.top)
            path.lineTo(r.right, r.top - j); path.lineTo(r.right + j, r.centerY()); path.lineTo(r.right, r.bottom)
            path.lineTo(r.centerX(), r.bottom + j); path.lineTo(r.left, r.bottom); path.lineTo(r.left - j, r.centerY())
        } else {
            path.moveTo(r.left, r.top)
            path.lineTo(r.centerX(), r.top - j); path.lineTo(r.right, r.top); path.lineTo(r.right + j, r.centerY()); path.lineTo(r.right, r.bottom + j)
            path.lineTo(tx + tw, r.bottom); path.lineTo(tx + tw * 0.35f, r.bottom + tabH); path.lineTo(tx - tw * 0.35f, r.bottom + tabH); path.lineTo(tx - tw, r.bottom)
            path.lineTo(r.left, r.bottom - j); path.lineTo(r.left - j, r.centerY())
        }
        path.close()
    }

    // ---- Sliding out of, and back into, the verse's line (XREF-10) ----

    private var progress = 0f
    private var anim: ValueAnimator? = null
    private var closing = false

    private fun slide(out: Boolean) {
        anim?.cancel()
        if (!ValueAnimator.areAnimatorsEnabled()) { progress = if (out) 1f else 0f; invalidate(); if (!out) onGone?.invoke(); return }
        anim = ValueAnimator.ofFloat(progress, if (out) 1f else 0f).apply {
            duration = if (out) 240L else 180L
            interpolator = DecelerateInterpolator(1.5f)
            addUpdateListener { progress = it.animatedValue as Float; invalidate() }
            if (!out) addListener(object : AnimatorListenerAdapter() { override fun onAnimationEnd(a: Animator) { onGone?.invoke() } })
            start()
        }
    }

    /** Slides the slip back into its verse, then [onGone]. */
    fun dismiss() { if (closing) return; closing = true; slide(false) }
    val isClosing get() = closing

    override fun onSizeChanged(w: Int, h: Int, ow: Int, oh: Int) { if (loadRows != null) { layoutSlip(); load() } }

    override fun onDraw(canvas: Canvas) {
        if (slip.isEmpty || progress <= 0f) return
        canvas.save()
        // Only what has come out from under the verse's line shows: clip at the line, slide away from it.
        val travel = slip.height() + tabH
        if (below) { canvas.clipRect(0f, anchor.bottom, width.toFloat(), height.toFloat()); canvas.translate(0f, -(1 - progress) * travel) }
        else { canvas.clipRect(0f, 0f, width.toFloat(), anchor.top); canvas.translate(0f, (1 - progress) * travel) }
        canvas.save(); canvas.translate(0f, 2.5f * d); canvas.drawPath(path, shadow); canvas.restore()
        canvas.drawPath(path, paper)
        canvas.drawPath(path, edge)
        val pad = 16f * d
        val x = slip.left + pad
        val textW = (slip.width() - 2 * pad).toInt()
        // Header: which verse these come from.
        canvas.drawText(ellipsize(title, smallPaint, textW), x, slip.top + headH * 0.68f, smallPaint)
        var y = slip.top + headH
        if (rows.isEmpty()) {
            val msg = note ?: empty
            val l = staticLayout(msg, previewPaint, textW, 3)
            canvas.save(); canvas.translate(x, y + 10f * d); l.draw(canvas); canvas.restore()
        }
        for ((i, row) in rows.withIndex()) {
            val rowW = if (row.omitted) textW else (slip.right - clipW - x).toInt()
            if (i == pressed) {
                if (pressedClip) canvas.drawRect(slip.right - clipW, y, slip.right - 4f * d, y + rowH, pressedPaint)
                else canvas.drawRect(slip.left + 4f * d, y, slip.right - clipW, y + rowH, pressedPaint)
            }
            canvas.drawLine(x, y, slip.right - pad, y, rule)
            labelPaint.alpha = if (row.omitted) 0x80 else 0xFF
            canvas.drawText(ellipsize(row.label, labelPaint, rowW), x, y + 22f * d, labelPaint)
            if (row.omitted) {
                // XREF-08: listed, never clippable.
                canvas.drawText(ellipsize(if (row.missing) "not in this Bible" else "not in the ${abbrev} main text", notePaint, textW), x, y + 44f * d, notePaint)
            } else {
                val more = if (row.moreVerses > 0) "  +${row.moreVerses} verse${if (row.moreVerses == 1) "" else "s"}" else ""
                val l = previews.getOrPut(i) { staticLayout(row.preview + more, previewPaint, rowW, 2, lineSpacing = 0.92f) }
                canvas.save(); canvas.translate(x, y + 27f * d); l.draw(canvas); canvas.restore()
                val s = clipIcon.intrinsicWidth
                val cx = (slip.right - clipW / 2 - s / 2f).toInt(); val cy = (y + (rowH - s) / 2f).toInt()
                clipIcon.setBounds(cx, cy, cx + s, cy + s); clipIcon.draw(canvas)
            }
            y += rowH
        }
        // Footer: access to more (XREF-02), and the provider.
        if (total > perPage || note != null && rows.isNotEmpty()) {
            canvas.drawLine(x, y, slip.right - pad, y, rule)
            val shownTo = min(total, first + perPage)
            val label = when {
                total <= perPage -> ""
                shownTo < total -> "More  ·  ${shownTo} of ${total}"
                else -> "Back to the first"
            }
            labelPaint.alpha = 0xFF
            canvas.drawText(label, x, y + footH * 0.64f, labelPaint)
            var right = slip.right - pad
            source?.let { right -= smallPaint.measureText(it); canvas.drawText(it, right, y + footH * 0.64f, smallPaint); right -= 12f * d }
            // The note takes what is left between them.
            val noteX = if (label.isEmpty()) x else x + labelPaint.measureText(label) + 12f * d
            note?.takeIf { rows.isNotEmpty() && right > noteX }?.let { canvas.drawText(ellipsize(it, smallPaint, (right - noteX).toInt()), noteX, y + footH * 0.64f, smallPaint) }
        }
        canvas.restore()
    }

    /** Screen y above which the top controls sit: a slip opening upwards stops below it. */
    var topClear = 0f

    /** The Bible's abbreviation for omitted-verse rows ("ESV"). */
    var abbrev = "ESV"

    private fun ellipsize(s: String, p: TextPaint, w: Int) = TextUtils.ellipsize(s, p, w.toFloat(), TextUtils.TruncateAt.END).toString()

    private fun staticLayout(s: String, p: TextPaint, w: Int, lines: Int, lineSpacing: Float = 1f): StaticLayout =
        StaticLayout.Builder.obtain(s, 0, s.length, p, w.coerceAtLeast(1)).setMaxLines(lines).setEllipsize(TextUtils.TruncateAt.END)
            .setAlignment(Layout.Alignment.ALIGN_NORMAL).setLineSpacing(0f, lineSpacing).setIncludePad(false).build()

    // ---- Touch ----

    private var pressed = -1
    /** The press is on the row's clip button, not on the row itself. */
    private var pressedClip = false
    private var downIn = false

    override fun onTouchEvent(e: MotionEvent): Boolean {
        if (closing) return true
        when (e.actionMasked) {
            MotionEvent.ACTION_DOWN -> {
                downIn = slip.contains(e.x, e.y) || (e.y in anchor.top..anchor.bottom && e.x in slip.left..slip.right)
                pressed = rowAt(e.y).takeIf { downIn && it in rows.indices && !rows[it].omitted } ?: -1
                pressedClip = onClipButton(e.x)
                invalidate()
            }
            MotionEvent.ACTION_MOVE -> if (pressed >= 0 && (rowAt(e.y) != pressed || onClipButton(e.x) != pressedClip)) { pressed = -1; invalidate() }
            MotionEvent.ACTION_UP -> {
                val i = rowAt(e.y)
                if (!downIn || !slip.contains(e.x, e.y)) { if (!downIn) dismiss() }
                else if (i in rows.indices && i == pressed) { val row = rows[i]; pressed = -1; (if (pressedClip) onClip else onOpen)?.invoke(row) }
                else if (e.y > slip.top + headH + rowH * rows.size && total > perPage) {
                    // XREF-02: access to more, a page at a time, wrapping back to the start.
                    first = if (first + perPage >= total) 0 else first + perPage
                    load()
                }
                pressed = -1; invalidate()
            }
            MotionEvent.ACTION_CANCEL -> { pressed = -1; invalidate() }
        }
        return true
    }

    private fun rowAt(y: Float): Int = if (y < slip.top + headH) -1 else ((y - slip.top - headH) / rowH).toInt()

    private fun onClipButton(x: Float) = x >= slip.right - clipW

    /** Rows on screen (tests). */
    val shownRows: List<CrossReferences.Row> get() = rows
    /** The slip's rectangle in this view (tests). */
    val slipBounds: RectF get() = RectF(slip)
    val opensBelow get() = below
    /** The next page of rows, as the "more" row does (tests). False when there is no more. */
    fun nextPage(): Boolean { if (first + perPage >= total) return false; first += perPage; load(); return true }
    /** The row at [i] and its clip button, in this view (tests). */
    fun rowBounds(i: Int) = RectF(slip.left, slip.top + headH + i * rowH, slip.right - clipW, slip.top + headH + (i + 1) * rowH)
    fun clipBounds(i: Int) = rowBounds(i).let { RectF(it.right, it.top, slip.right, it.bottom) }
}
