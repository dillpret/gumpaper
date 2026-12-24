package app.gumpaper.app.surface

import android.annotation.SuppressLint
import android.content.Context
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Paint
import android.os.SystemClock
import android.view.HapticFeedbackConstants
import android.view.MotionEvent
import android.view.MotionEvent.PointerCoords
import android.view.MotionEvent.PointerProperties
import android.view.View
import app.gumpaper.app.Ui
import app.gumpaper.core.MmRect
import app.gumpaper.core.cache.CacheBudget
import app.gumpaper.core.input.PalmRule
import app.gumpaper.core.input.RuledLine
import app.gumpaper.core.input.Straightedge
import app.gumpaper.core.model.Finish
import app.gumpaper.core.model.RulerMaterial
import app.gumpaper.core.model.RulerStyle
import app.gumpaper.ink.Gleam
import app.gumpaper.ink.Light
import app.gumpaper.ink.Shine
import app.gumpaper.ink.ShineArt
import app.gumpaper.ink.Strokes
import kotlin.math.abs
import kotlin.math.atan2
import kotlin.math.min
import kotlin.math.roundToInt

/**
 * The ruler out over the paper (Section 5.12). It lies on the screen, at life size like the
 * eraser, and never belongs to a page: nothing here is stored, exported or drawn into a tile.
 *
 * It takes no touches itself. The view that does hands every event to [touch] first: a finger that
 * lands on the ruler holds it, and a pen's own points are moved onto the ruled line on their way to
 * the paper, so every tool that draws is held straight without knowing of the ruler (RULER-03).
 * All other touches reach the paper as they were, so fingers pan and zoom beside it (RULER-04).
 */
@SuppressLint("ViewConstructor")
class RulerOverlay(context: Context) : View(context) {
    /** Whether the tool in hand draws, so the ruler holds it: tweezers and lettering go where they like. */
    var rules: () -> Boolean = { true }
    /** Half the width of the line the tool in hand draws at a point, in pixels: drawn clear of the ruler, not under it. */
    var clearance: (Float, Float) -> Float = { _, _ -> 0f }
    /** Whether a finger draws too, as it does on the bag until a stylus has been used. */
    var fingersDraw: () -> Boolean = { false }
    /** Whether a pen that lands on the ruler itself draws along its nearer edge. RULER-03 says it draws where it landed. */
    var fromEdge = false

    /** The ruler that is out, or null when it is put away. */
    var style: RulerStyle? = null
        private set
    /** Where it lies. */
    var edge: Straightedge? = null
        private set
    /** Goes with the hovering pen; false once a finger has set it down (RULER-01). */
    var following = true
        private set

    /** Pixels a millimetre at life size. */
    private val k = context.resources.displayMetrics.xdpi / 25.4f
    private val half = Ui.dp(context, 8f)

    /** Brings out a ruler looking like [s]: level, and with the pen until it is set down. One already out only changes its looks. */
    fun bringOut(s: RulerStyle) {
        if (s == style) return
        val was = edge.takeIf { style != null }
        style = s; picture = null; shade = null; shine = null
        val l = RulerArt.lengthMm(s) * k; val w = RulerArt.W * k
        if (was != null) edge = was.copy(length = l)
        else {
            following = true; angleSeen = false
            edge = pen?.let { (x, y) -> middle(l, w).following(x, y, clearance(x, y)) } ?: middle(l, w)
        }
        visibility = VISIBLE; invalidate()
    }

    /** Where it waits for a pen that isn't near. */
    private fun middle(l: Float, w: Float) = Straightedge(width / 2f, height * 0.45f, 0f, l, w)

    /** Back in the bag: strokes begun from now on are free (RULER-04). */
    fun putAway() { style = null; edge = null; grip = null; picture = null; shade = null; shine = null; litAt = null; visibility = INVISIBLE }

    // ---- The pen ----

    /** Where the pen hovers, while it is near. */
    private var pen: Pair<Float, Float>? = null
    private var lastPenAt = Long.MIN_VALUE / 2
    /** The line the stroke under the pen is held to, until it lifts. */
    var line: RuledLine? = null
        private set

    private fun isStylus(e: MotionEvent, i: Int) = e.getToolType(i).let { it == MotionEvent.TOOL_TYPE_STYLUS || it == MotionEvent.TOOL_TYPE_ERASER }

    /** A pen near the glass: the ruler comes along unless it is held or set down. */
    fun hover(e: MotionEvent) {
        if (!isStylus(e, 0)) return
        lastPenAt = SystemClock.uptimeMillis()
        pen = if (e.actionMasked == MotionEvent.ACTION_HOVER_EXIT) null else e.x to e.y
        if (pen != null) follow(e.x, e.y)
    }

    private fun follow(x: Float, y: Float) {
        val at = edge ?: return
        if (!following || grip != null) return
        edge = at.following(x, y, clearance(x, y)); invalidate()
    }

    /** Every touch goes through here on its way to [paper]. */
    fun touch(v: View, e: MotionEvent, paper: OnTouchListener): Boolean {
        if (e.actionMasked == MotionEvent.ACTION_DOWN) {
            grip = null; line = null
            if (style != null && visibility == VISIBLE) {
                val grabbed = !isStylus(e, 0) && takes(e)
                if (grabbed) hold(e, -1)
                else if (isStylus(e, 0) || fingersDraw()) { if (rules()) { follow(e.x, e.y); line = edge?.line(e.x, e.y, clearance(e.x, e.y), fromEdge) } }
            }
        }
        if (isStylus(e, 0)) lastPenAt = SystemClock.uptimeMillis()
        if (grip != null) { held(e); return true }
        val l = line ?: return paper.onTouch(v, e)
        val straight = along(e, l)
        try { return paper.onTouch(v, straight) } finally {
            straight.recycle()
            if (e.actionMasked == MotionEvent.ACTION_UP || e.actionMasked == MotionEvent.ACTION_CANCEL) line = null
        }
    }

    /** [e] with its pen points moved to the nearest place on [l], and everything else about them kept. */
    private fun along(e: MotionEvent, l: RuledLine): MotionEvent {
        val n = e.pointerCount
        val who = Array(n) { PointerProperties().also { p -> e.getPointerProperties(it, p) } }
        // A finger that draws is ruled only while it is alone: with a second it is pinching.
        fun held(at: Array<PointerCoords>) = at.also { for (i in 0 until n) if (isStylus(e, i) || n == 1) { val s = l.along(at[i].x, at[i].y); at[i].x = l.xAt(s); at[i].y = l.yAt(s) } }
        fun past(h: Int) = held(Array(n) { PointerCoords().also { p -> e.getHistoricalPointerCoords(it, h, p) } })
        val now = held(Array(n) { PointerCoords().also { p -> e.getPointerCoords(it, p) } })
        val older = e.historySize
        return MotionEvent.obtain(e.downTime, if (older > 0) e.getHistoricalEventTime(0) else e.eventTime, e.action, n, who, if (older > 0) past(0) else now,
            e.metaState, e.buttonState, e.xPrecision, e.yPrecision, e.deviceId, e.edgeFlags, e.source, e.flags).also { out ->
            for (h in 1 until older) out.addBatch(e.getHistoricalEventTime(h), past(h), e.metaState)
            if (older > 0) out.addBatch(e.eventTime, now, e.metaState)
        }
    }

    // ---- Fingers ----

    /** How the ruler lay when the fingers now on it came down, and their middle and angle then. */
    private class Grip(val from: Straightedge, val x: Float, val y: Float, var lastDeg: Float?, var turned: Float = 0f)
    private var grip: Grip? = null
    private var angleSeen = false
    private val hideAngle = Runnable { angleSeen = false; invalidate() }

    /** A fingertip on the ruler takes hold of it; a palm resting there does not (CTRL-04). */
    private fun takes(e: MotionEvent): Boolean {
        val at = edge ?: return false
        if (!at.contains(e.x, e.y, half)) return false
        val now = SystemClock.uptimeMillis()
        return !PalmRule.isPalm(now, lastPenAt, pen != null && now - lastPenAt < 3_000, e.touchMajor / k.toDouble())
    }

    private fun hold(e: MotionEvent, leaving: Int) {
        val at = edge ?: return
        following = false
        val (x, y, deg) = fingers(e, leaving)
        grip = Grip(at, x, y, deg)
        removeCallbacks(hideAngle); if (deg != null) angleSeen = true else if (angleSeen) postDelayed(hideAngle, ANGLE_MS)
        invalidate()
    }

    private fun held(e: MotionEvent) {
        val g = grip ?: return
        when (e.actionMasked) {
            MotionEvent.ACTION_POINTER_DOWN -> hold(e, -1)
            MotionEvent.ACTION_POINTER_UP -> { turnTo(e); hold(e, e.actionIndex) }
            MotionEvent.ACTION_MOVE -> turnTo(e)
            MotionEvent.ACTION_UP, MotionEvent.ACTION_CANCEL -> {
                if (e.actionMasked == MotionEvent.ACTION_UP) turnTo(e)
                grip = null
                edge = edge?.within(width.toFloat(), height.toFloat())
                if (g.lastDeg != null) angleSeen = true
                if (angleSeen) postDelayed(hideAngle, ANGLE_MS)
                invalidate()
            }
        }
    }

    /** RULER-02: one finger slides it; two also turn it about the point between them, which catches slightly at level and upright. */
    private fun turnTo(e: MotionEvent) {
        val g = grip ?: return
        val (x, y, deg) = fingers(e, -1)
        val was = g.lastDeg
        if (deg != null && was != null) { g.turned += Straightedge.norm(deg - was); g.lastDeg = deg }
        val to = Straightedge.snapped(Straightedge.norm(g.from.deg + g.turned))
        val next = g.from.moved(x - g.x, y - g.y).turned(to, x, y)
        if (Straightedge.isSquare(to) && edge?.let { Straightedge.isSquare(it.deg) } == false) performHapticFeedback(HapticFeedbackConstants.CLOCK_TICK)
        edge = next; invalidate()
    }

    /** The middle of the fingers, and with two the angle of the line between them. */
    private fun fingers(e: MotionEvent, leaving: Int): Triple<Float, Float, Float?> {
        val on = (0 until e.pointerCount).filter { it != leaving }.take(2)
        val a = on[0]; val b = on.getOrNull(1) ?: return Triple(e.getX(a), e.getY(a), null)
        return Triple((e.getX(a) + e.getX(b)) / 2, (e.getY(a) + e.getY(b)) / 2, Math.toDegrees(atan2((e.getY(b) - e.getY(a)).toDouble(), (e.getX(b) - e.getX(a)).toDouble())).toFloat())
    }

    // ---- Its looks ----

    private var picture: Bitmap? = null
    private var shade: Bitmap? = null
    private val blit = Paint(Paint.ANTI_ALIAS_FLAG or Paint.FILTER_BITMAP_FLAG)
    private val shadow = Paint(Paint.ANTI_ALIAS_FLAG or Paint.FILTER_BITMAP_FLAG)
    private val pill = Paint(Paint.ANTI_ALIAS_FLAG)
    private val words = Paint(Paint.ANTI_ALIAS_FLAG).apply { textAlign = Paint.Align.CENTER; textSize = Ui.dp(context, 15f); typeface = Ui.font(context) }

    // Away, it is only invisible: it must know how large the screen is when it comes out.
    /** A finished ruler's light (FINISH-03), and where it lay when last lit. */
    private val light = Light()
    private val gleam = Gleam.orNull()
    private val shines by lazy { ShineArt(Strokes.MeshCache(CacheBudget(1))) }
    private var shine: Shine? = null
    private var litAt: Straightedge? = null

    init { visibility = INVISIBLE; importantForAccessibility = IMPORTANT_FOR_ACCESSIBILITY_NO }

    override fun onSizeChanged(w: Int, h: Int, ow: Int, oh: Int) {
        edge = edge?.let { if (ow == 0 && following && pen == null) middle(it.length, it.width) else it.within(w.toFloat(), h.toFloat()) }
    }

    override fun onDraw(canvas: Canvas) {
        val s = style ?: return; val at = edge ?: return
        // Never wider than a texture may be, on the sharpest screens too.
        val l = RulerArt.lengthMm(s); val pk = min(k, MAX_PX / l)
        val b = picture ?: RulerArt.picture(s, pk).also { picture = it }
        val sk = pk / 3; val sh = shade ?: RulerArt.shadow(s, sk).also { shade = it }
        // Lifted off the paper while it is held, its shadow reaches further.
        val up = if (grip != null) 1.7f else 0.8f
        canvas.save(); canvas.translate(at.x + up * 0.6f * k, at.y + up * k); canvas.rotate(at.deg)
        canvas.scale(k / sk, k / sk)
        shadow.color = if (s.material == RulerMaterial.ACRYLIC) 0x30000000 else 0x66000000
        canvas.drawBitmap(sh, (-l / 2 - RulerArt.SHADOW_MM) * sk, -RulerArt.SHADOW_MM * sk, shadow)
        canvas.restore()
        canvas.save(); canvas.translate(at.x, at.y); canvas.rotate(at.deg); canvas.scale(k / pk, k / pk)
        canvas.drawBitmap(b, -l / 2 * pk, 0f, blit)
        if (gleam != null && s.finish != Finish.MATTE) {
            // Its light turns as it is slid and turned itself: it lies on the screen, not on the page.
            litAt?.let { was -> light.moved((at.x - was.x).toDouble() + Straightedge.norm(at.deg - was.deg) * k * 0.6, (at.y - was.y).toDouble()) }
            litAt = at
            val sh = shine ?: RulerArt.shine(s, pk, shines)!!.also { shine = it }
            gleam.draw(canvas, sh, b, MmRect(0.0, 0.0, l.toDouble(), RulerArt.W.toDouble()), pk, l / 2.0, 0.0, light)
        }
        canvas.restore()
        if (angleSeen) drawAngle(canvas, at)
    }

    /** Its angle from level, in the middle of the ruler, while it is being turned. */
    private fun drawAngle(canvas: Canvas, at: Straightedge) {
        val lean = abs(at.deg % 180f).let { if (it > 90f) 180f - it else it }
        val text = "${lean.roundToInt()}°"
        val w = words.measureText("90°") / 2 + Ui.dp(context, 10f); val h = Ui.dp(context, 14f)
        val x = at.midX.coerceIn(w, width - w); val y = at.midY.coerceIn(h, height - h)
        pill.color = Ui.CARD; canvas.drawRoundRect(x - w, y - h, x + w, y + h, h, h, pill)
        words.color = Ui.INK; canvas.drawText(text, x, y + words.textSize * 0.35f, words)
    }

    private companion object {
        const val MAX_PX = 4000f
        const val ANGLE_MS = 700L
    }
}
