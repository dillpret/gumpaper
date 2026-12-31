package app.gumpaper.app.keepsake

import android.content.Context
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Paint
import android.graphics.RectF
import android.os.Bundle
import android.text.TextPaint
import android.text.TextUtils
import android.util.Log
import android.view.GestureDetector
import android.view.MotionEvent
import android.view.SoundEffectConstants
import android.view.View
import android.view.accessibility.AccessibilityNodeInfo
import android.widget.OverScroller
import app.gumpaper.app.ui.Ui
import app.gumpaper.core.MmRect
import app.gumpaper.core.cache.ByteCache
import app.gumpaper.core.cache.CacheBudget
import app.gumpaper.core.debug.Watch
import app.gumpaper.core.debug.What
import app.gumpaper.ink.Strokes
import app.gumpaper.ink.TileRenderer
import app.gumpaper.store.KeepsakeUses
import java.util.Collections
import java.util.concurrent.Executors
import kotlin.math.ceil
import kotlin.math.floor

/**
 * A Keepsake's clippings as instant prints laid out in rows (TAG-07): only the ones on screen, and
 * the next row either way, are drawn from their pages, on worker threads, into the shared cache
 * budget (PERF-13), so a collection of thousands costs no more memory than one of twenty.
 */
class CropGrid(
    context: Context, private val crops: Crops, budget: CacheBudget, meshes: Strokes.MeshCache,
    private val onOpen: (KeepsakeUses.Result) -> Unit,
) : View(context) {
    /** The clippings shown, in order. */
    var results: List<KeepsakeUses.Result> = emptyList()
        private set
    private var scroll = 0f
    /** How far down it is scrolled, in rows, so the place holds when the screen turns. */
    val scrollRows: Double get() = if (rowH <= 0f) restore.coerceAtLeast(0.0) else (scroll / rowH).toDouble()
    private var restore = -1.0

    private val gap = Ui.dp(context, 18f)
    private val edge = Ui.dp(context, 11f)
    private val foot = Ui.dp(context, 58f)
    private var columns = 1
    private var cardW = 0f; private var cardH = 0f; private var rowH = 0f
    private var photoW = 0; private var photoH = 0

    private val prints = ByteCache<String, Bitmap>(budget, { it.allocationByteCount.toLong() })
    private val captions = HashMap<String, Crops.Caption>()
    private val workers = Executors.newFixedThreadPool(WORKERS) { r -> Ui.worker("gumpaper-clippings", r) }
    private val renderers = ThreadLocal.withInitial { TileRenderer(meshes) }
    private val drawing = HashSet<String>()
    private var wanted: List<Int> = emptyList()
    private var released = false
    /** How long each print took to draw, in milliseconds (the speed check). */
    internal val timings = Collections.synchronizedList(ArrayList<Double>())

    init {
        isClickable = true; isFocusable = true
        contentDescription = "Clippings"
    }

    /** Shows [list], back at [rows] down when given, else at the top. */
    fun show(list: List<KeepsakeUses.Result>, rows: Double? = null) {
        results = list; restore = rows ?: 0.0
        scroller.forceFinished(true)
        if (width > 0) place()
        invalidate()
    }

    /** Whether everything on screen is drawn (tests, screenshots). */
    internal val settled: Boolean get() = width > 0 && visible().all { prints.peek(results[it].key) != null }
    /** The clippings on screen now (tests). */
    internal val onScreen: List<KeepsakeUses.Result> get() = visible().map { results[it] }
    /** The piece of paper [r]'s picture shows, in millimetres (tests). */
    internal fun shownOf(r: KeepsakeUses.Result): MmRect = crops.shown(r, photoW.toDouble() / photoH)
    internal fun captionOf(r: KeepsakeUses.Result): String? = captions[r.key]?.title

    override fun onSizeChanged(w: Int, h: Int, ow: Int, oh: Int) { if (ow > 0 && restore < 0) restore = scrollRows * columns; layoutCards(); if (ow > 0) restore /= columns; place() }

    private fun layoutCards() {
        columns = floor((width - gap) / (Ui.dp(context, CARD_DP) + gap)).toInt().coerceIn(1, 5)
        cardW = (width - gap * (columns + 1)) / columns
        val w = (cardW - 2 * edge).toInt().coerceAtLeast(1)
        if (w != photoW) { prints.removeIf { true }; photoW = w; photoH = (w / ASPECT).toInt().coerceAtLeast(1) }
        cardH = edge + photoH + foot; rowH = cardH + gap
    }

    private fun place() { if (rowH <= 0f) layoutCards(); if (restore >= 0) { scroll = (restore * rowH).toFloat(); restore = -1.0 }; clamp() }

    private val most: Float get() = (ceil(results.size / columns.toFloat()) * rowH + gap - height).coerceAtLeast(0f)
    private fun clamp() { scroll = scroll.coerceIn(0f, most) }

    private fun rows(from: Float, to: Float): IntRange {
        if (results.isEmpty() || rowH <= 0f) return IntRange.EMPTY
        val a = (floor((from - gap) / rowH).toInt().coerceAtLeast(0) * columns).coerceAtMost(results.size)
        return a until ((floor(to / rowH).toInt() + 1) * columns).coerceIn(a, results.size)
    }
    private fun visible() = rows(scroll, scroll + height)

    private val scroller = OverScroller(context)
    private var down = true

    override fun computeScroll() {
        if (!scroller.computeScrollOffset()) return
        down = scroller.currY >= scroll; scroll = scroller.currY.toFloat(); clamp(); postInvalidateOnAnimation()
    }

    private val gestures = GestureDetector(context, object : GestureDetector.SimpleOnGestureListener() {
        override fun onDown(e: MotionEvent): Boolean { stopped = !scroller.isFinished; scroller.forceFinished(true); pressed = if (stopped) -1 else at(e.x, e.y); invalidate(); return true }
        override fun onScroll(a: MotionEvent?, e: MotionEvent, dx: Float, dy: Float): Boolean { pressed = -1; down = dy >= 0; scroll += dy; clamp(); invalidate(); return true }
        override fun onFling(a: MotionEvent?, e: MotionEvent, vx: Float, vy: Float): Boolean {
            scroller.fling(0, scroll.toInt(), 0, -vy.toInt(), 0, 0, 0, most.toInt()); postInvalidateOnAnimation(); return true
        }
        override fun onSingleTapUp(e: MotionEvent): Boolean {
            // A touch that catches a fling only stops it.
            if (!stopped) results.getOrNull(at(e.x, e.y))?.let { playSoundEffect(SoundEffectConstants.CLICK); onOpen(it) }
            return true
        }
    }).apply { setIsLongpressEnabled(false) }
    private var stopped = false
    private var pressed = -1

    override fun onTouchEvent(e: MotionEvent): Boolean {
        gestures.onTouchEvent(e)
        if (e.actionMasked == MotionEvent.ACTION_UP || e.actionMasked == MotionEvent.ACTION_CANCEL) { pressed = -1; invalidate() }
        return true
    }

    override fun onGenericMotionEvent(e: MotionEvent): Boolean {
        if (e.actionMasked != MotionEvent.ACTION_SCROLL) return super.onGenericMotionEvent(e)
        scroll -= e.getAxisValue(MotionEvent.AXIS_VSCROLL) * Ui.dp(context, 64f); clamp(); invalidate(); return true
    }

    /** Which clipping is under view point ([x], [y]), or -1. */
    private fun at(x: Float, y: Float): Int {
        val row = floor((y + scroll - gap) / rowH).toInt(); val col = floor((x - gap) / (cardW + gap)).toInt()
        if (row < 0 || col !in 0 until columns || y + scroll - gap - row * rowH > cardH || x - gap - col * (cardW + gap) > cardW) return -1
        return (row * columns + col).takeIf { it in results.indices } ?: -1
    }

    /** Where clipping [i] is on screen (tests). */
    internal fun cardAt(i: Int) = RectF(gap + (i % columns) * (cardW + gap), gap + (i / columns) * rowH - scroll, gap + (i % columns) * (cardW + gap) + cardW, gap + (i / columns) * rowH - scroll + cardH)

    private val shadow = Paint(Paint.ANTI_ALIAS_FLAG)
    private val card = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = 0xFFFFFDF7.toInt() }
    private val blank = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = 0xFFEFE8DA.toInt() }
    private val picture = Paint(Paint.FILTER_BITMAP_FLAG or Paint.ANTI_ALIAS_FLAG)
    private val rim = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.STROKE; color = 0x1F3A2A1A; strokeWidth = Ui.dp(context, 1f) }
    // The prints are paper: dark writing in the dark theme too.
    private val title = TextPaint(Paint.ANTI_ALIAS_FLAG).apply { typeface = Ui.font(context); color = 0xFF3F3A4C.toInt(); textSize = Ui.dp(context, 15f) }
    private val sub = TextPaint(Paint.ANTI_ALIAS_FLAG).apply { typeface = Ui.font(context); color = 0xFF6E6878.toInt(); textSize = Ui.dp(context, 12f) }
    private val r = RectF()

    override fun onDraw(canvas: Canvas) {
        if (rowH <= 0f || results.isEmpty()) return
        val seen = visible()
        for (i in seen) drawCard(canvas, i)
        // What is on screen first, then the row it is heading for, then the one behind.
        val after = rows(scroll + height, scroll + height + rowH); val before = rows(scroll - rowH, scroll)
        wanted = (seen + (if (down) after + before else before + after)).distinct()
        pump()
    }

    private fun drawCard(canvas: Canvas, i: Int) {
        val res = results[i]; val at = cardAt(i)
        canvas.save()
        // Laid down by hand: each a little askew, always the same way.
        canvas.rotate(((res.key.hashCode() ushr 3) % 100) / 100f * 1.6f - 0.8f, at.centerX(), at.centerY())
        if (i == pressed) canvas.scale(0.985f, 0.985f, at.centerX(), at.centerY())
        val d = Ui.dp(context, 1f); val round = 3 * d
        for (n in 3 downTo 1) { shadow.color = 0x12462D14; r.set(at.left - n * d * 0.4f + d, at.top + d, at.right + n * d + d, at.bottom + n * 1.4f * d); canvas.drawRoundRect(r, round + n * d, round + n * d, shadow) }
        canvas.drawRoundRect(at, round, round, card)
        r.set(at.left + edge, at.top + edge, at.left + edge + photoW, at.top + edge + photoH)
        val b = prints[res.key]
        if (b != null) canvas.drawBitmap(b, null, r, picture) else canvas.drawRect(r, blank)
        canvas.drawRect(r, rim)
        captions[res.key]?.let { c ->
            val room = photoW.toFloat(); val x = at.left + edge + d
            val alone = c.where.isEmpty()
            canvas.drawText(fit(c.title, title, room), x, r.bottom + (if (alone) 33 else 24) * d, title)
            if (!alone) canvas.drawText(fit(c.where, sub, room), x, r.bottom + 42 * d, sub)
        }
        canvas.restore()
    }

    private fun fit(s: String, p: TextPaint, room: Float) = TextUtils.ellipsize(s, p, room, TextUtils.TruncateAt.END).toString()

    /** Hands the workers the next clippings that are still wanted; one scrolled past is never drawn. */
    private fun pump() {
        if (released) return
        for (i in wanted) {
            if (drawing.size >= WORKERS) return
            val res = results.getOrNull(i) ?: continue
            if (res.key in drawing || res.key in failed || prints.peek(res.key) != null) continue
            drawing += res.key
            val w = photoW; val h = photoH
            workers.execute {
                val t0 = System.nanoTime()
                val made = runCatching { crops.caption(res) to crops.draw(res, w, h, renderers.get()!!) }
                Watch.took(What.CLIPPING_DRAWN, System.nanoTime() - t0)
                timings += (System.nanoTime() - t0) / 1e6
                post {
                    drawing -= res.key
                    if (released) return@post
                    made.onSuccess { (c, b) -> captions[res.key] = c; if (w == photoW) prints.put(res.key, b) }
                        .onFailure { failed += res.key; Log.w("GumPaper", "a clipping could not be drawn", it) }
                    if (isAttachedToWindow) invalidate()
                    pump()
                }
            }
        }
    }
    private val failed = HashSet<String>()

    override fun onInitializeAccessibilityNodeInfo(info: AccessibilityNodeInfo) {
        super.onInitializeAccessibilityNodeInfo(info)
        info.isScrollable = most > 0
        info.text = visible().mapNotNull { captions[results[it].key]?.title }.joinToString(", ")
        if (scroll < most) info.addAction(AccessibilityNodeInfo.AccessibilityAction.ACTION_SCROLL_FORWARD)
        if (scroll > 0) info.addAction(AccessibilityNodeInfo.AccessibilityAction.ACTION_SCROLL_BACKWARD)
    }

    override fun performAccessibilityAction(action: Int, args: Bundle?): Boolean {
        val by = when (action) { AccessibilityNodeInfo.ACTION_SCROLL_FORWARD -> height * 0.8f; AccessibilityNodeInfo.ACTION_SCROLL_BACKWARD -> -height * 0.8f; else -> return super.performAccessibilityAction(action, args) }
        scroll += by; clamp(); invalidate(); return true
    }

    /** Flings at [pxPerSecond] (the speed check). */
    internal fun fling(pxPerSecond: Int) { scroller.fling(0, scroll.toInt(), 0, pxPerSecond, 0, 0, 0, most.toInt()); postInvalidateOnAnimation() }
    internal val flinging get() = !scroller.isFinished

    /** Drops every picture: nothing of a collection is kept once it closes (TAG-07). */
    fun release() { released = true; workers.shutdownNow(); prints.removeIf { true }; captions.clear() }

    private companion object {
        /** A card is about this wide, so three stand across a tablet on its side. */
        const val CARD_DP = 330f
        const val ASPECT = 1.45f
        const val WORKERS = 2
    }
}
