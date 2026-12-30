package app.gumpaper.app.create

import android.annotation.SuppressLint
import android.content.Context
import android.graphics.BlurMaskFilter
import android.graphics.Canvas
import android.graphics.Paint
import android.graphics.Path
import android.graphics.RectF
import android.text.StaticLayout
import android.text.TextPaint
import android.view.HapticFeedbackConstants
import android.view.MotionEvent
import android.view.View
import android.view.ViewConfiguration
import app.gumpaper.app.surface.CoverPeek
import app.gumpaper.app.surface.Fingers
import app.gumpaper.app.surface.StillScene
import app.gumpaper.app.surface.TouchRule
import app.gumpaper.app.ui.Ui
import kotlin.math.max
import kotlin.math.min
import kotlin.math.roundToInt

/**
 * The live sample beside a binding workshop's options (CREATE-04), for Bibles and notebooks alike:
 * the whole of it shrunk to fit or at actual size, moved with one finger and zoomed with two, a pen
 * that writes on it, a hint at the bottom, and the finished book closed in the corner. What the
 * sample is, and how big, is up to the kind of book. Lengths are millimetres from its top left corner.
 */
@SuppressLint("ViewConstructor")
abstract class SamplePane(context: Context) : View(context) {
    /** The book as it lies closed in the bag, and what it is called there. */
    protected class Closed(val name: String, val cover: Int, val material: String, val pageEdges: String, val edge: Int, val widthMm: Float, val heightMm: Float)

    protected abstract val closed: Closed
    /** How far the sample reaches. */
    protected abstract fun reach(): Pair<Float, Float>
    /** The scale, in pixels per millimetre, that shows the whole sample in [w] by [h] pixels. */
    protected abstract fun whole(w: Float, h: Float): Float
    protected abstract fun drawSample(c: Canvas, left: Float, top: Float, s: Float)
    protected abstract fun hint(): String?
    protected abstract val inkArgb: Int
    /** A line above the sample, or null. */
    protected open fun remark(): String? = null
    /** The pages there are to turn to by name, and the one shown, when the book is read a page at a time. */
    open val places: List<String> get() = emptyList()
    var page = 0
        private set
    /** What is written on: test writing stays on the page it was written on. */
    private val leaf: String get() = places.getOrElse(page) { "" }
    /** Turns to page [i] of [places]. */
    fun turnTo(i: Int) { page = i.coerceIn(0, places.lastIndex.coerceAtLeast(0)); toTop() }

    /** Something about how the sample shows has changed. */
    var onShown: () -> Unit = {}

    val actualPxPerMm: Float get() = resources.displayMetrics.xdpi / 25.4f
    /** Shrunk to fit, rather than at a scale of its own. */
    var wholeShown = true
        private set
    /** While a slider is dragged the scale holds still, so the page doesn't jitter. */
    var holdScale = false
        set(v) { field = v; if (!v) invalidate() }
    /** Pixels per millimetre, and what lies at the sample area's top left corner. */
    var pxPerMm = 0f
        private set
    private var panX = 0f
    private var panY = 0f

    protected val pad = Ui.dp(context, 24f)
    /** Room above the sample for the controls, the closed book and a line of words. */
    protected val above get() = Ui.dp(context, if (narrow) 190f else 160f)
    /** The tablet held upright leaves too little width for the closed book beside the controls: it lies under them. */
    private val narrow get() = width < Ui.dp(context, 620f)
    /** Where the way to turn pages goes, under the line of words. */
    val stepperTop get() = Ui.dp(context, if (narrow) 130f else 100f)
    /** Room at its right edge for what sticks out there. */
    protected open val beside = 0f
    protected val caption = TextPaint(Paint.ANTI_ALIAS_FLAG).apply { typeface = Ui.font(context); textSize = Ui.dp(context, 13f) }
    protected val fill = Paint(Paint.ANTI_ALIAS_FLAG)
    protected val line = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.STROKE }
    private val closedScene = StillScene("closed book", picture = false)
    private val soft = BlurMaskFilter(Ui.dp(context, 5f), BlurMaskFilter.Blur.NORMAL)
    protected val r = RectF()

    // ---- Size and place ----

    private fun left() = resting() - panX * pxPerMm
    /** Where the sample's left edge rests: one narrower than its room lies in the middle. */
    private fun resting() = pad + ((room().first - reach().first * pxPerMm) / 2).coerceAtLeast(0f)
    private fun top() = above - panY * pxPerMm
    /** A point of the view, on the sample. */
    protected fun toSample(x: Float, y: Float): Pair<Float, Float> = (x - left()) / pxPerMm to (y - top()) / pxPerMm
    protected fun toView(xMm: Float, yMm: Float): Pair<Float, Float> = left() + xMm * pxPerMm to top() + yMm * pxPerMm

    fun showWhole() { wholeShown = true; panX = 0f; panY = 0f; invalidate() }
    fun showActualSize() { wholeShown = false; pxPerMm = actualPxPerMm; panX = 0f; panY = 0f; invalidate() }

    /** Back to the top: another page, or the page has another size. */
    fun toTop() { panX = 0f; panY = 0f; invalidate() }

    private fun room() = (width - 2 * pad - beside).coerceAtLeast(1f) to (height - above - 2 * pad).coerceAtLeast(1f)

    private fun fit() {
        val (w, h) = room()
        if (wholeShown && (!holdScale || pxPerMm <= 0f)) pxPerMm = min(actualPxPerMm, whole(w, h)).coerceAtLeast(actualPxPerMm * 0.1f)
        val (rw, rh) = reach()
        panX = panX.coerceIn(0f, (rw - w / pxPerMm).coerceAtLeast(0f))
        // The end can come up to the middle, clear of the hint.
        panY = panY.coerceIn(0f, (rh - h / 2 / pxPerMm).coerceAtLeast(0f).coerceAtMost(max(0f, rh - h / pxPerMm) + h / 2 / pxPerMm))
    }

    /** What the size button says: how big the sample is now, and what a press does. */
    fun sizeInWords(): String {
        val share = if (pxPerMm > 0f) pxPerMm / actualPxPerMm else 0f
        val now = if (share in 0.985f..1.015f) "Actual size" else "${(share * 100).roundToInt()}% of actual size"
        return if (wholeShown) (if (share >= 0.985f) "Actual size" else "Shrunk to fit · show actual size") else "$now · show the whole page"
    }

    // ---- Test writing, never saved (CREATE-04) ----

    private class Stroke(val leaf: String, val path: Path)
    private val strokes = ArrayList<Stroke>()
    private val live = TestLine(this)
    private val ink = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.STROKE; strokeCap = Paint.Cap.ROUND; strokeJoin = Paint.Join.ROUND; strokeWidth = 0.5f }
    val written: Boolean get() = strokes.isNotEmpty()
    protected val writing: Boolean get() = written || live.path != null
    fun wipe() { strokes.clear(); live.up(); invalidate() }

    open fun release() = Unit

    // ---- Drawing ----

    override fun onSizeChanged(w: Int, h: Int, ow: Int, oh: Int) { super.onSizeChanged(w, h, ow, oh); invalidate() }

    override fun onDraw(canvas: Canvas) {
        canvas.drawColor(Ui.DESK)
        if (width == 0) return
        fit()
        val s = pxPerMm; val left = left(); val top = top()
        drawSample(canvas, left, top, s)
        canvas.save(); canvas.translate(left, top); canvas.scale(s, s)
        val (rw, rh) = reach()
        canvas.clipRect(0f, 0f, rw, rh)
        ink.color = inkArgb
        for (st in strokes) if (st.leaf == leaf) canvas.drawPath(st.path, ink)
        live.draw(canvas, ink)
        canvas.restore()
        remark()?.let { caption.color = Ui.INK; caption.alpha = 200; say(canvas, it, pad, if (narrow) Ui.dp(context, 68f) else Ui.dp(context, 78f), closedLeft - pad - Ui.dp(context, 12f)) }
        drawClosed(canvas)
        hint()?.let { plate(canvas, it, pad, false) }
        drawOver(canvas)
        onShown()
    }

    /** What lies over everything else. */
    protected open fun drawOver(c: Canvas) = Unit

    private val closedSize get() = Ui.dp(context, if (narrow) 84f else 104f)
    /** Where the closed book begins, from the left. */
    private val closedLeft get() = width - pad - closed.let { it.widthMm / max(it.widthMm, it.heightMm) } * closedSize

    /** [text] at ([x], [y]), on more lines where it is wider than [w]. */
    private fun say(c: Canvas, text: String, x: Float, y: Float, w: Float) {
        val l = StaticLayout.Builder.obtain(text, 0, text.length, caption, w.toInt().coerceAtLeast(1)).build()
        c.save(); c.translate(x, y); l.draw(c); c.restore()
    }

    /** The book as it sits closed in the bag: cover, material and page edges at a glance, on a soft shadow (F14). */
    private fun drawClosed(c: Canvas) {
        val b = closed
        val k = closedSize / max(b.widthMm, b.heightMm)
        val w = b.widthMm * k; val h = b.heightMm * k
        val x = width - pad - w; val y = Ui.dp(context, if (narrow) 70f else 14f)
        fill.color = 0x386B4A2A; fill.maskFilter = soft
        r.set(x + Ui.dp(context, 3f), y + Ui.dp(context, 5f), x + w + Ui.dp(context, 2f), y + h + Ui.dp(context, 4f)); c.drawRoundRect(r, w * 0.06f, w * 0.06f, fill)
        fill.maskFilter = null
        val edge = CoverPeek.edge(b.pageEdges, b.edge)
        c.save(); c.translate(x, y)
        closedScene.draw(c, w.toInt() + 1, h.toInt() + 1, listOf(b.cover, b.material, edge, w, h)) { BindSample.closedBook(it, 0f, 0f, w, h, b.cover, b.material, edge) }
        c.restore()
        if (narrow) return
        caption.color = Ui.INK; caption.alpha = 150
        c.drawText(b.name, x - caption.measureText(b.name) - Ui.dp(context, 12f), Ui.dp(context, 112f), caption)
    }

    /** Words on a small desk-coloured card at the bottom, so they stay readable over the page. */
    protected fun plate(canvas: Canvas, text: String, x: Float, alignEnd: Boolean) {
        val p = Ui.dp(context, 8f)
        val w = min(caption.measureText(text) + 1f, width - 2 * pad - 2 * p)
        val lines = StaticLayout.Builder.obtain(text, 0, text.length, caption, w.toInt().coerceAtLeast(1)).build()
        val left = if (alignEnd) x - w - 2 * p else x
        val top = height - pad - lines.height
        // Opaque: at actual size the hint sits over scripture, which showed through before.
        fill.color = Ui.CARD; fill.alpha = 255
        r.set(left, top - p, left + w + 2 * p, top + lines.height + p)
        canvas.drawRoundRect(r, p, p, fill)
        line.color = Ui.palette.line; line.strokeWidth = Ui.dp(context, 1f); canvas.drawRoundRect(r, p, p, line)
        caption.color = Ui.INK; caption.alpha = 200
        canvas.save(); canvas.translate(left + p, top); lines.draw(canvas); canvas.restore()
    }

    // ---- Touch: a pen writes, one finger moves, two zoom ----

    private val fingers = Fingers()
    private var downX = 0f; private var downY = 0f
    private var lastX = 0f; private var lastY = 0f; private var lastSpan = 0f
    private var moved = false
    private var grabbed = false
    private val hold = Runnable { if (!moved) { val (x, y) = toSample(downX, downY); if (holdAt(x, y)) performHapticFeedback(HapticFeedbackConstants.LONG_PRESS) } }

    /** A finger is held on the sample, in millimetres. True when something was there. */
    protected open fun holdAt(xMm: Float, yMm: Float): Boolean = false
    /** Anything touches the sample. */
    protected open fun touched() = Unit
    /** Whether a finger landing at a point of the view takes hold of something there; it is then [pulled]. */
    protected open fun grabs(x: Float, y: Float): Boolean = false
    protected open fun pulled(byMm: Float) = Unit

    @SuppressLint("ClickableViewAccessibility") // Nothing on it is pressed: every choice is a control beside it.
    override fun onTouchEvent(e: MotionEvent): Boolean {
        when (e.actionMasked) {
            MotionEvent.ACTION_DOWN -> down(e)
            MotionEvent.ACTION_MOVE -> move(e)
            MotionEvent.ACTION_POINTER_DOWN -> { stopHolding(); moved = true; from(e) }
            MotionEvent.ACTION_POINTER_UP -> from(e, e.actionIndex)
            MotionEvent.ACTION_UP, MotionEvent.ACTION_CANCEL -> {
                stopHolding()
                val drawn = live.up()
                if (drawn != null && e.actionMasked == MotionEvent.ACTION_UP) strokes += Stroke(leaf, drawn)
                if (grabbed) { grabbed = false; holdScale = false }
                invalidate()
            }
        }
        return true
    }

    private fun stopHolding() { removeCallbacks(hold) }

    /** Moving goes on from where the fingers of [e] are now. */
    private fun from(e: MotionEvent, leaving: Int = -1) { fingers.track(e, leaving); lastX = fingers.x; lastY = fingers.y; lastSpan = fingers.span }

    private fun down(e: MotionEvent) {
        touched()
        parent?.requestDisallowInterceptTouchEvent(true)
        downX = e.x; downY = e.y; moved = false
        if (e.getToolType(0) == MotionEvent.TOOL_TYPE_STYLUS) { live.down(e, ::toSample); return }
        from(e)
        if (grabs(e.x, e.y)) { grabbed = true; holdScale = true } else postDelayed(hold, ViewConfiguration.getLongPressTimeout().toLong())
    }

    private fun move(e: MotionEvent) {
        if (live.path != null) { live.move(e, ::toSample); return }
        if (grabbed) { pulled((e.x - lastX) / pxPerMm); lastX = e.x; return }
        fingers.track(e)
        if (fingers.count == 0) return
        if (!moved && !TouchRule.moved(context, downX, downY, fingers.x, fingers.y)) return
        moved = true; stopHolding()
        val (x, y) = toSample(lastX, lastY)
        if (fingers.span > 0f && lastSpan > 0f) zoomBy(fingers.span / lastSpan)
        // What was under the fingers stays under them.
        panX = x - (fingers.x - resting()) / pxPerMm; panY = y - (fingers.y - above) / pxPerMm
        lastX = fingers.x; lastY = fingers.y; lastSpan = fingers.span
        invalidate()
    }

    private fun zoomBy(k: Float) {
        val (w, h) = room()
        wholeShown = false
        pxPerMm = (pxPerMm * k).coerceIn(min(whole(w, h), actualPxPerMm) * 0.6f, actualPxPerMm * MOST)
    }

    private companion object {
        /** The closest it zooms, in actual sizes: as close as the reader does. */
        const val MOST = 6f
    }
}
