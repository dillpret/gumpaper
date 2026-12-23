package app.gumpaper.app.surface

import android.view.HapticFeedbackConstants
import android.view.MotionEvent
import android.view.View
import app.gumpaper.core.Id
import app.gumpaper.core.MmSize
import app.gumpaper.core.model.Placed
import app.gumpaper.core.model.PlacedObject
import app.gumpaper.core.model.ScriptureClip
import app.gumpaper.core.model.SurfaceKind
import app.gumpaper.core.model.TapeShape
import kotlin.math.abs
import kotlin.math.hypot

/**
 * One way to handle everything laid on paper by finger, wherever it lies (owner 2026-12-21: Bible
 * page, margin and notebook clippings behave the same, so a fix to one fixes all; photos,
 * stickers, notes and scraps are [Placed] too, so they behave the same again). A finger held
 * on a clipping takes hold of it like every held thing (UX-15): a loose (untaped) one lifts and
 * follows the finger once it really moves (OBJECT-09): one finger drags it, two also pinch to
 * scale and twist to turn it about their centre, with a gentle snap to square. Let go without
 * dragging and its menu opens ([onHeld]); a finger may wobble [HOLD_DRIFT_DP] first. Holding the
 * same spot again soon after takes the clipping beneath instead, so stacked ones can be reached. The selected clipping's grip scales it.
 *
 * An unfinished clipping (CLIP-14, PASTE-03) needs no hold: it follows the finger at once, its grip
 * always shows and rewraps its text (CLIP-04, PASTE-02), and a tap opens its menu. Let go, and
 * [onDropped] says where.
 *
 * Each view that shows clippings is a [Host]: it finds the clipping under a finger, maps between
 * its view pixels and the clipping's parent millimetres, and draws the carried clipping raised
 * ([Host.held]) and the selected one's grip. The view's own input calls [gripDown] when a finger
 * lands, [hold] when a finger has stayed still for the long-press time, and routes every event to
 * [touch] while [carrying].
 */
class ClipGestures(val host: Host) {
    interface Host {
        val view: View
        /** Screen pixels per millimetre of the clippings' parent (the view's zoom). */
        val pxPerMm: Float
        /** How far the paper is turned in the view (a book's spine lies on its side while it is lettered). */
        val turnDeg: Float get() = 0f
        /** The topmost clipping under view point ([x], [y]), or null. */
        fun clipAt(x: Float, y: Float): Placed?
        /** Every clipping under view point ([x], [y]), topmost first (OBJECT-09: holding again reaches the one beneath). */
        fun clipsAt(x: Float, y: Float): List<Placed> = listOfNotNull(clipAt(x, y))
        /** A live clipping shown in this view, by id. */
        fun clipById(id: Id): Placed?
        /** Whether [c] is held to its paper and stays put under a finger (OBJECT-12). */
        fun fixed(c: Placed): Boolean = c.taped
        /** View point to [c]'s parent's millimetres (where c.xMm, c.yMm are). */
        fun toParent(c: Placed, x: Float, y: Float): Pair<Double, Double>
        /** [c]'s parent's millimetres to view pixels. */
        fun toView(c: Placed, xMm: Double, yMm: Double): Pair<Float, Float>
        /** A finger rests on [c] and may be about to lift it: whatever it needs is made ready. */
        fun ready(c: Placed) = Unit
        /** The clipping being carried (drawn raised at its moving place) or null. */
        var held: Placed?
        /** The clipping whose grip shows (its menu is open), or null. */
        var selected: Id?
        /** The clippings here that are not finished yet: their grips always show (CLIP-14, PASTE-03). */
        val loose: List<ScriptureClip> get() = emptyList()
    }

    /** A clipping held and let go without dragging, at view ([x], [y]): its menu. */
    var onHeld: ((Placed, Float, Float) -> Unit)? = null
    /** Tapped with the tweezers rather than held: true when that opened it (lettering is typed in, LETTER-03). */
    var onPenTap: ((Placed) -> Boolean)? = null
    /** A carried clipping started to move: its menu goes. */
    var onDragStart: (() -> Unit)? = null
    /** A carried or resized clipping was let go at [to] (same id, in its old parent's millimetres). */
    var onDropped: ((from: Placed, to: Placed) -> Unit)? = null
    /** Sets lettering to a new wrap width, for its side handles (LETTER-03): the same piece, rewrapped. */
    var rewrap: ((PlacedObject, widthMm: Double) -> PlacedObject)? = null
    /** The left handle is the one being dragged, so the right edge stays put. */
    private var byLeft = false

    /** LIFT: a loose clipping held, ready to drag; PRESS: one held down by tape, waiting to be let go; RESIZE: its grip; TURN: the tweezers' corner handle. */
    private enum class Mode { NONE, LIFT, PRESS, RESIZE, TURN }
    private var mode = Mode.NONE
    /** A clipping is being carried or resized: send every finger event to [touch]. */
    val carrying: Boolean get() = mode != Mode.NONE

    private var from: Placed? = null
    private var now: Placed? = null
    private var dragStarted = false
    private var downX = 0f; private var downY = 0f
    private var lastCx = 0f; private var lastCy = 0f; private var lastSpan = 0f
    private var lastAngle = 0.0
    private var fingers = 0
    private val density get() = host.view.resources.displayMetrics.density

    /** Whether a finger held at ([x], [y]) would take hold of a clipping (the press ripple shows). */
    fun canHold(x: Float, y: Float): Boolean = host.clipAt(x, y) != null

    /** A finger has begun to rest at ([x], [y]), well before the hold that lifts what is there. */
    fun resting(x: Float, y: Float) { host.clipAt(x, y)?.let(host::ready) }

    /** The unfinished clipping on top at view ([x], [y]), or null. */
    fun looseAt(x: Float, y: Float): ScriptureClip? = if (host.loose.isEmpty()) null else (host.clipAt(x, y) as? ScriptureClip)?.takeIf { it.unfinished }

    /**
     * A finger landed on an unfinished clipping: it is taken at once, with no long press. One that
     * fills most of the view is left alone, so a finger there still scrolls along it.
     */
    fun grabLoose(x: Float, y: Float): Boolean {
        val c = looseAt(x, y) ?: return false
        if (host.fixed(c) || c.visible.height * c.scale * host.pxPerMm > host.view.height * MOST_OF_VIEW) return false
        grab(c, x, y)
        return true
    }

    /** A finger tapped at ([x], [y]) without taking hold: on an unfinished clipping its menu opens (true). */
    fun tapLoose(x: Float, y: Float): Boolean { onHeld?.invoke(looseAt(x, y) ?: return false, x, y); return true }

    /** Everything whose grip shows. */
    private fun gripped(): List<Placed> = (listOfNotNull(host.selected?.let(host::clipById)) + host.loose).distinctBy { it.id }

    /** Where the selected or unfinished clipping's grip is in view pixels (its right edge, half way down), or null. */
    fun gripAt(): Pair<Float, Float>? {
        return grips(gripped().firstOrNull() ?: return null).first()
    }

    private fun grips(c: Placed): List<Pair<Float, Float>> = gripsIn(c, host.view.height) { x, y -> host.toView(c, x, y) }

    /** A finger landed at ([x], [y]): on a grip that shows it starts resizing (true). */
    fun gripDown(x: Float, y: Float): Boolean = gripped().any { gripDown(it, x, y) }

    private fun gripDown(c: Placed, x: Float, y: Float): Boolean {
        val near = grips(c).map { (gx, gy) -> hypot(x - gx, y - gy) }
        val at = near.indices.minByOrNull { near[it] } ?: return false
        if (near[at] >= density * GRIP_REACH_DP) return false
        byLeft = at == 1
        from = c; now = c; dragStarted = false; mode = Mode.RESIZE
        downX = x; downY = y; lastCx = x; lastCy = y; lastSpan = 0f; fingers = 1
        onDragStart?.invoke()
        return true
    }

    private var lastHoldId: Id? = null
    private var lastHoldAt = 0L
    private var lastHoldX = 0f; private var lastHoldY = 0f

    /**
     * A finger stayed still at ([x], [y]) for the long-press time: the clipping there is taken
     * hold of (a loose one lifts). Its menu opens when the finger lets go without dragging.
     * Returns the clipping, or null when there is none.
     */
    fun hold(x: Float, y: Float): Placed? {
        val under = host.clipsAt(x, y)
        if (under.isEmpty()) return null
        // OBJECT-09: holding the same spot again soon after reaches the clipping beneath.
        val t = android.os.SystemClock.uptimeMillis()
        val again = t - lastHoldAt < CYCLE_MS && hypot(x - lastHoldX, y - lastHoldY) < density * CYCLE_REACH_DP
        val prev = if (again) under.indexOfFirst { it.id == lastHoldId } else -1
        val c = if (prev >= 0) under[(prev + 1) % under.size] else under.first()
        lastHoldId = c.id; lastHoldAt = t; lastHoldX = x; lastHoldY = y
        host.view.performHapticFeedback(HapticFeedbackConstants.LONG_PRESS)
        from = c; now = c; dragStarted = false
        downX = x; downY = y; lastCx = x; lastCy = y; lastSpan = 0f; fingers = 1
        val fixed = host.fixed(c)
        mode = if (fixed) Mode.PRESS else Mode.LIFT
        host.held = if (fixed) null else c
        return c
    }

    /**
     * Takes [p] straight into the fingers at ([x], [y]) with no long press: something still being
     * placed follows, pinches and twists from the first touch (OBJECT-09, NAV-11). Follow with [touch].
     */
    fun grab(p: Placed, x: Float, y: Float) {
        from = p; now = p; dragStarted = false; mode = Mode.LIFT
        downX = x; downY = y; lastCx = x; lastCy = y; lastSpan = 0f; fingers = 1
        host.held = p
    }

    /**
     * A finger landed at ([x], [y]) on [p], something still being placed: it moves at once, with
     * no long press (NAV-11). False when the finger is beside it.
     */
    fun grabPending(p: Placed?, x: Float, y: Float): Boolean {
        p ?: return false
        val (px, py) = host.toParent(p, x, y)
        val l = p.placement.toLocal(px, py)
        // Generous, so a small sticker can be pinched with two whole fingers.
        if (!p.holds(l.x, l.y, (GRAB_DP * density / host.pxPerMm / p.scale).toDouble())) return false
        grab(p, x, y)
        return true
    }

    /** The stylus is the one carrying (with the tweezers in hand), so its points count. */
    private var byPen = false

    /**
     * The tweezers landed at ([x], [y]) (OBJECT-06): what lies there is taken at once, with no
     * long press, and then moves, or opens its menu, exactly as under a finger. The handles of
     * [pending] or the selected thing size it and turn it, since a pen cannot pinch. False on bare
     * paper. Follow with [touch].
     */
    fun penDown(pending: Placed?, x: Float, y: Float): Boolean {
        byPen = true
        val shown = pending ?: host.selected?.let(host::clipById)?.takeIf { !host.fixed(it) }
        if (shown != null) {
            val t = turnOn(shown, host.pxPerMm / density); val (tx, ty) = host.toView(shown, t.x, t.y)
            if (hypot(x - tx, y - ty) < density * GRIP_REACH_DP) {
                from = shown; now = shown; dragStarted = false; mode = Mode.TURN
                downX = x; downY = y; lastCx = x; lastCy = y; lastSpan = 0f; fingers = 1
                onDragStart?.invoke()
                return true
            }
        }
        if (pending != null) return grabPending(pending, x, y).also { if (!it) byPen = false }
        if (gripDown(x, y) || hold(x, y) != null) return true
        byPen = false
        return false
    }

    /** [f] turned and sized about its middle, as its corner handle goes from the down point to view ([x], [y]). */
    private fun turned(f: Placed, x: Float, y: Float): Placed {
        val c = f.centre
        val (ax, ay) = host.toParent(f, downX, downY); val (bx, by) = host.toParent(f, x, y)
        val s = (f.scale * hypot(bx - c.x, by - c.y) / hypot(ax - c.x, ay - c.y).coerceAtLeast(0.1)).toFloat().coerceIn(scales(f))
        var d = Math.toDegrees(Math.atan2(by - c.y, bx - c.x) - Math.atan2(ay - c.y, ax - c.x))
        if (d > 180) d -= 360; if (d < -180) d += 360
        // Pulling straight out only sizes it; it turns once the pen clearly goes round.
        if (abs(d) < SNAP_DEG) d = 0.0
        val r = Math.toRadians(d); val k = s / f.scale
        val vx = (f.xMm - c.x) * k; val vy = (f.yMm - c.y) * k
        return f.placedAt(xMm = c.x + vx * Math.cos(r) - vy * Math.sin(r), yMm = c.y + vx * Math.sin(r) + vy * Math.cos(r), rotDeg = (f.rotDeg + d.toFloat()) % 360f, scale = s)
    }

    /** Lets go of a held clipping without moving it: its menu opens (UX-15). */
    private fun letGo(c: Placed) {
        lastHoldAt = android.os.SystemClock.uptimeMillis()
        onHeld?.invoke(c, downX, downY)
    }

    /** Finger events while [carrying], in the host view's pixels. */
    fun touch(e: MotionEvent): Boolean {
        val c = now ?: run { mode = Mode.NONE; return true }
        val k = host.pxPerMm.toDouble()
        when (e.actionMasked) {
            MotionEvent.ACTION_DOWN -> baseline(e, -1)
            MotionEvent.ACTION_POINTER_DOWN, MotionEvent.ACTION_POINTER_UP -> {
                val leaving = if (e.actionMasked == MotionEvent.ACTION_POINTER_UP) e.actionIndex else -1
                baseline(e, leaving); lastAngle = angle(e, leaving)
            }
            MotionEvent.ACTION_MOVE -> {
                val (cx, cy, span) = centroid(e, -1)
                // A taped clipping stays put; only letting go matters.
                if (mode == Mode.PRESS) return true
                // Fingers wobble while holding: only a real move drags it (UX-15). The grip moves at once.
                val reach = (if (mode == Mode.RESIZE || mode == Mode.TURN || byPen) TAP_SLOP_DP else HOLD_DRIFT_DP) * density
                if (!dragStarted && hypot(cx - downX, cy - downY) > reach) { dragStarted = true; onDragStart?.invoke() }
                if (!dragStarted && fingers < 2) return true
                if (!dragStarted) { dragStarted = true; onDragStart?.invoke() }
                var next = c
                if (mode == Mode.TURN) next = turned(from!!, cx, cy)
                else if (mode == Mode.RESIZE) {
                    // The finger's place in the clipping's own millimetres sets its new width.
                    val f = from!!
                    val (px, py) = host.toParent(f, cx, cy)
                    val local = f.placement.toLocal(px, py)
                    // More tape comes off the roll, or some is cut away; it never stretches.
                    next = if (f is PlacedObject && f.surface.kind == SurfaceKind.LETTERING) {
                        // Whole millimetres, so its words are only set again when it can matter.
                        val w = Math.round((if (byLeft) f.widthMm - local.x else local.x)).toDouble().coerceIn(MIN_LETTER_MM, MAX_WIDTH_MM)
                        if (w == Math.round(c.widthMm).toDouble()) c else (rewrap?.invoke(f, w) ?: f).let { n ->
                            if (!byLeft) n else f.placement.toView(f.widthMm - n.widthMm, 0.0).let { p -> n.placedAt(xMm = p.x, yMm = p.y) }
                        }
                    }
                    else if (f is PlacedObject && f.surface.kind == SurfaceKind.TAPE) TapeShape.lengthened(f, local.x)
                    else if (f is ScriptureClip && f.unfinished)
                        f.sized(MmSize((Math.round((local.x - (f.visible.maxX - f.widthMm)) / 2.0) * 2.0).coerceIn(MIN_WIDTH_MM, MAX_WIDTH_MM), f.heightMm))
                    else {
                        // Scales about the top left of what shows, so that corner stays put.
                        val b = f.visible
                        val s = (f.scale * ((local.x - b.minX) / b.width).coerceAtLeast(0.01)).toFloat().coerceIn(scales(f))
                        val keep = f.placement.toView(b.minX, b.minY)
                        val moved = f.placedAt(xMm = 0.0, yMm = 0.0, scale = s).placement.toView(b.minX, b.minY)
                        f.placedAt(xMm = keep.x - moved.x, yMm = keep.y - moved.y, scale = s)
                    }
                } else {
                    next = (-Math.toRadians(host.turnDeg.toDouble())).let { t ->
                        val dx = (cx - lastCx) / k; val dy = (cy - lastCy) / k
                        next.placedAt(xMm = next.xMm + dx * Math.cos(t) - dy * Math.sin(t), yMm = next.yMm + dx * Math.sin(t) + dy * Math.cos(t))
                    }
                    if (fingers >= 2 && lastSpan > 0f && span > 0f) {
                        val a = angle(e, -1)
                        var dA = Math.toDegrees(a - lastAngle)
                        if (dA > 180) dA -= 360; if (dA < -180) dA += 360
                        val s0 = next.scale
                        val s = (s0 * span / lastSpan).coerceIn(scales(next))
                        val ratio = s / s0
                        // About the fingers' centre, in the clipping's parent millimetres.
                        val (pcx, pcy) = host.toParent(next, cx, cy)
                        val r = Math.toRadians(dA)
                        val vx = (next.xMm - pcx) * ratio; val vy = (next.yMm - pcy) * ratio
                        next = next.placedAt(
                            xMm = pcx + vx * Math.cos(r) - vy * Math.sin(r), yMm = pcy + vx * Math.sin(r) + vy * Math.cos(r),
                            rotDeg = (next.rotDeg + dA.toFloat()) % 360f, scale = s,
                        )
                        lastAngle = a
                    }
                    lastCx = cx; lastCy = cy; lastSpan = span
                }
                now = next; host.held = next
            }
            MotionEvent.ACTION_UP, MotionEvent.ACTION_CANCEL -> {
                val f = from!!
                val wasHold = mode == Mode.LIFT || mode == Mode.PRESS
                val tapped = byPen && e.eventTime - e.downTime < TAP_MS
                now = null; from = null
                mode = Mode.NONE
                // Laid down first, then no longer drawn held: both land in the same frame, so it
                // never shows back at its old place for a frame (owner 2026-12-21: it flickered).
                if (dragStarted && e.actionMasked == MotionEvent.ACTION_UP) onDropped?.invoke(f, gentleSnap(c))
                host.held = null
                // The tweezers keep hold: the handles stay for the next move.
                if (byPen && dragStarted && host.clipById(f.id)?.let(host::fixed) != true) host.selected = f.id
                byPen = false
                host.view.invalidate()
                if (wasHold && !dragStarted && e.actionMasked == MotionEvent.ACTION_UP && !(tapped && onPenTap?.invoke(f) == true)) letGo(f)
            }
        }
        return true
    }

    /** Drops a carry without laying anything down (the view is closing). */
    fun cancel() { now = null; from = null; host.held = null; mode = Mode.NONE; byPen = false }

    private fun angle(e: MotionEvent, leaving: Int): Double {
        val idx = (0 until e.pointerCount).filter { it != leaving && !isStylus(e, it) }
        if (idx.size < 2) return lastAngle
        return Math.atan2((e.getY(idx[1]) - e.getY(idx[0])).toDouble(), (e.getX(idx[1]) - e.getX(idx[0])).toDouble())
    }

    private fun baseline(e: MotionEvent, leaving: Int) { val (cx, cy, span) = centroid(e, leaving); lastCx = cx; lastCy = cy; lastSpan = span }

    private fun centroid(e: MotionEvent, leaving: Int): Triple<Float, Float, Float> {
        var sx = 0f; var sy = 0f; var n = 0
        for (i in 0 until e.pointerCount) if (i != leaving && !isStylus(e, i)) { sx += e.getX(i); sy += e.getY(i); n++ }
        fingers = n
        if (n == 0) return Triple(lastCx, lastCy, 0f)
        val cx = sx / n; val cy = sy / n
        var span = 0f
        if (n >= 2) for (i in 0 until e.pointerCount) if (i != leaving && !isStylus(e, i)) span += hypot(e.getX(i) - cx, e.getY(i) - cy)
        return Triple(cx, cy, if (n >= 2) span / n else 0f)
    }

    private fun isStylus(e: MotionEvent, i: Int) = !byPen && e.getToolType(i).let { it == MotionEvent.TOOL_TYPE_STYLUS || it == MotionEvent.TOOL_TYPE_ERASER }

    companion object {
        const val TAP_SLOP_DP = 10f
        /** After a hold, how far a finger may wander before it drags (UX-15; same as pages and headings). */
        const val HOLD_DRIFT_DP = 18f
        /** How far beside something still being placed a finger still takes it. */
        const val GRAB_DP = 28f
        /** An unfinished clipping taller than this share of the view is scrolled along, not taken at a touch. */
        const val MOST_OF_VIEW = 0.85f
        /** Holding again within this time and reach takes the clipping beneath (OBJECT-09). */
        const val CYCLE_MS = 4_000L
        const val CYCLE_REACH_DP = 24f
        const val GRIP_REACH_DP = 26f
        /** The tweezers held longer than this open the menu, as a finger does. */
        const val TAP_MS = 400L
        const val MIN_SCALE = 0.4f
        const val MAX_SCALE = 3f
        const val MIN_WIDTH_MM = 30.0
        const val MIN_LETTER_MM = 8.0
        /** The longest side of a picture or sticker scaled as small as it goes. */
        const val MIN_SIDE_MM = 6.0
        const val MAX_WIDTH_MM = 400.0
        const val SNAP_DEG = 3f

        /** OBJECT-09 (owner 2026-12-20, bag items): a turn within a few degrees of square snaps square. */
        fun gentleSnap(c: Placed): Placed {
            val r = ((c.rotDeg % 360f) + 360f) % 360f
            val nearest = Math.round(r / 90f) * 90f
            return if (abs(r - nearest) < SNAP_DEG) c.placedAt(rotDeg = (nearest % 360f).let { if (it > 180f) it - 360f else it }) else c
        }

        /** Where [p]'s grip sits on its parent: its right edge, half way down. */
        fun gripOn(p: Placed): app.gumpaper.core.MmPoint = p.visible.let { p.placement.toView(it.maxX, (it.minY + it.maxY) / 2) }

        /** Every grip of [p]: lettering has one on each side, the right one first (LETTER-03). */
        fun gripsOn(p: Placed): List<app.gumpaper.core.MmPoint> = if (p.surface.kind != SurfaceKind.LETTERING) listOf(gripOn(p))
            else listOf(gripOn(p), p.visible.let { p.placement.toView(it.minX, (it.minY + it.maxY) / 2) })

        /**
         * Every grip of [p] in the pixels of a view [height] high: half way down as much of its side as
         * is on screen, so something metres long can be taken by its side wherever it is scrolled to.
         */
        fun gripsIn(p: Placed, height: Int, toView: (Double, Double) -> Pair<Float, Float>?): List<Pair<Float, Float>> = gripsOn(p).mapIndexedNotNull { i, g ->
            val b = p.visible; val x = if (i == 0) b.maxX else b.minX
            val t = p.placement.toView(x, b.minY); val f = p.placement.toView(x, b.maxY)
            val (tx, ty) = toView(t.x, t.y) ?: return@mapIndexedNotNull null; val (fx, fy) = toView(f.x, f.y) ?: return@mapIndexedNotNull null
            val from = minOf(ty, fy); val to = maxOf(ty, fy)
            val seenFrom = maxOf(from, 0f); val seenTo = minOf(to, height.toFloat())
            if (to - from < height || seenTo <= seenFrom) return@mapIndexedNotNull toView(g.x, g.y)
            val share = ((seenFrom + seenTo) / 2 - ty) / (fy - ty)
            tx + (fx - tx) * share to ty + (fy - ty) * share
        }

        /** Where the tweezers' handle sits: its bottom right corner, or past it on a thing so flat that it would lie on the grip. */
        fun turnOn(p: Placed, dpPerMm: Float): app.gumpaper.core.MmPoint = p.visible.let {
            val below = (APART_DP / dpPerMm / p.scale - it.height / 2).coerceAtLeast(0.0)
            p.placement.toView(it.maxX, it.maxY + below)
        }
        /** How far apart the middles of the two handles are at least. */
        private const val APART_DP = 34.0

        /** The tweezers' corner handle: a round arrow, centred at view ([x], [y]). */
        fun drawTurn(canvas: android.graphics.Canvas, x: Float, y: Float, context: android.content.Context, paint: android.graphics.Paint) {
            val r = app.gumpaper.app.Ui.dp(context, 14f)
            paint.color = 0x33000000; canvas.drawCircle(x + 1f, y + 2f, r, paint)
            paint.color = app.gumpaper.app.Ui.palette.pill or 0xFF000000.toInt(); canvas.drawCircle(x, y, r, paint)
            paint.color = app.gumpaper.app.Ui.INK
            val a = r * 0.46f
            paint.style = android.graphics.Paint.Style.STROKE; paint.strokeWidth = 2.4f
            canvas.drawArc(x - a, y - a, x + a, y + a, -60f, 285f, false, paint)
            paint.style = android.graphics.Paint.Style.FILL
            // The arrowhead at the arc's open end.
            val hx = x + a * 0.5f; val hy = y - a * 0.87f; val h = r * 0.34f
            canvas.drawPath(android.graphics.Path().apply { moveTo(hx - h, hy - h * 0.9f); lineTo(hx + h * 0.5f, hy); lineTo(hx - h * 0.5f, hy + h); close() }, paint)
        }

        /** How small and large [p] may be scaled: words stay readable, a picture stays findable and on the page. */
        fun scales(p: Placed): ClosedFloatingPointRange<Float> {
            if (p is ScriptureClip) return MIN_SCALE..MAX_SCALE
            val b = p.visible; val side = maxOf(b.width, b.height).coerceAtLeast(1.0)
            return (MIN_SIDE_MM / side).toFloat().coerceAtMost(1f)..(MAX_WIDTH_MM / side).toFloat().coerceAtLeast(1f)
        }

        /** Its four corners in its parent's millimetres (it may be turned and scaled). */
        fun corners(c: Placed): List<Pair<Double, Double>> = c.corners.map { it.x to it.y }

        /** Whether parent point ([x], [y]) lies on [c] (within [slopMm]), turned and scaled as it lies. */
        fun contains(c: Placed, x: Double, y: Double, slopMm: Double = 0.0): Boolean = c.placement.toLocal(x, y).let { c.holds(it.x, it.y, slopMm) }

        /** The selected clipping's grip: a small folded tab at its right edge, centred at view ([x], [y]). */
        fun drawGrip(canvas: android.graphics.Canvas, x: Float, y: Float, context: android.content.Context, paint: android.graphics.Paint) {
            val r = app.gumpaper.app.Ui.dp(context, 14f)
            paint.color = 0x33000000; canvas.drawCircle(x + 1f, y + 2f, r, paint)
            paint.color = app.gumpaper.app.Ui.palette.pill or 0xFF000000.toInt(); canvas.drawCircle(x, y, r, paint)
            paint.color = app.gumpaper.app.Ui.INK
            val a = r * 0.45f
            canvas.drawRect(x - a, y - 1.2f, x + a, y + 1.2f, paint)
            canvas.drawRect(x - a, y - a * 0.6f, x - a + 2.4f, y + a * 0.6f, paint)
            canvas.drawRect(x + a - 2.4f, y - a * 0.6f, x + a, y + a * 0.6f, paint)
        }
    }
}
