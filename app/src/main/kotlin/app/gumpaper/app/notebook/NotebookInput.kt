package app.gumpaper.app.notebook

import android.os.SystemClock
import android.view.MotionEvent
import android.view.VelocityTracker
import android.view.View
import androidx.ink.authoring.InProgressStrokesView
import app.gumpaper.app.surface.PenWriter
import app.gumpaper.app.surface.WriteTarget
import app.gumpaper.core.Id
import app.gumpaper.core.MmRect
import app.gumpaper.core.edit.Op
import app.gumpaper.core.ink.Placement2D
import app.gumpaper.core.ink.Region
import app.gumpaper.core.ink.SurfacePlacement
import app.gumpaper.core.ink.SurfaceStack
import app.gumpaper.core.model.BrushStyle
import app.gumpaper.core.model.Mark
import app.gumpaper.core.model.ScriptureClip
import app.gumpaper.core.model.Surface
import app.gumpaper.store.Document
import kotlin.math.abs
import kotlin.math.hypot

/**
 * Input roles in a notebook, the same as on the Bible (CTRL-03): the stylus writes or erases
 * through the shared [PenWriter], one finger pans, two pan and zoom, and fingers are ignored
 * while the pen is near (CTRL-04). A stroke may run from one page across the gap onto the next
 * (each part belongs to its page, ADR 0006); writing on the waiting blank page stores it in the
 * same undo step (NOTE-05).
 */
class NotebookInput(
    private val view: NotebookView,
    ipv: InProgressStrokesView,
    doc: Document,
    workspace: Id,
) : View.OnTouchListener {
    var erasing = false
    var pen: Pair<BrushStyle, Id>? = null
    var eraserRadiusPx = 9f
    var onEdited: (() -> Unit)? = null
    /** The ops that store page [Surface] if it is the waiting blank page (else none). */
    var materialize: (Id) -> List<Op> = { emptyList() }

    private val writer = PenWriter(ipv, doc, workspace) { view.style(it) }

    // ---- Scripture clippings (WU-23) ----

    /** The live clippings on a page (set by the notebook mode). */
    var clipsOn: (Id) -> List<ScriptureClip> = { emptyList() }
    /** A finger held on a clipping (page index, the clipping, screen point): its menu, and lifting it when loose. */
    var onClipHeld: ((Int, ScriptureClip, Float, Float) -> Unit)? = null
    /** A held clipping started to move: its menu goes. */
    var onClipDragStart: (() -> Unit)? = null
    /** A held or resized clipping was let go at [to] (same id; maybe another page). */
    var onClipDropped: ((from: ScriptureClip, to: ScriptureClip) -> Unit)? = null
    /** A finger tap that did nothing else (closes a clipping's menu). */
    var onTap: ((Float, Float) -> Unit)? = null
    /** A pending clipping waits to be laid down: a finger tap places it (true when placed). */
    var placing: ((Float, Float) -> Boolean)? = null
    /** The pen touched a loose (untaped) clipping: it takes no ink until taped (CLIP-05). */
    var onLooseClip: ((ScriptureClip) -> Unit)? = null
    /** Whether clipping [c] has handwriting (then resizing scales instead of rewrapping, CLIP-07). */
    var hasInk: (ScriptureClip) -> Boolean = { false }

    /** No clipping is held or resized. */
    val idle: Boolean get() = mode != Mode.LIFT && mode != Mode.RESIZE

    private var tapX = 0f; private var tapY = 0f; private var tapMoved = false
    private var liftFrom: ScriptureClip? = null
    private var lifted: ScriptureClip? = null
    private var dragStarted = false
    private var lastAngle = 0.0

    private val hold = Runnable {
        view.stopRipple()
        if (mode != Mode.PAN || tapMoved || fingers > 1) return@Runnable
        val (i, c) = view.clipAt(tapX, tapY) ?: return@Runnable
        view.performHapticFeedback(android.view.HapticFeedbackConstants.LONG_PRESS)
        onClipHeld?.invoke(i, c, tapX, tapY)
        if (!c.taped) {
            // OBJECT-09: a loose clipping is picked up and follows the finger, pinch and twist.
            liftFrom = c; lifted = c; dragStarted = false
            view.held = c
            mode = Mode.LIFT
            velocity?.recycle(); velocity = null
        } else mode = Mode.IGNORE
    }
    private val rippleStart = Runnable {
        if (mode == Mode.PAN && !tapMoved && fingers <= 1 && view.clipAt(tapX, tapY) != null) view.startRipple(tapX, tapY, HOLD_MS - RIPPLE_DELAY_MS)
    }
    private fun cancelHold() { view.removeCallbacks(hold); view.removeCallbacks(rippleStart); view.stopRipple() }

    private enum class Mode { NONE, PEN, PAN, IGNORE, LIFT, RESIZE }
    private var mode = Mode.NONE
    private var lastStylusAt = 0L
    private var penHovering = false
    private var fingers = 0
    private var lastCx = 0f; private var lastCy = 0f; private var lastSpan = 0f
    private var velocity: VelocityTracker? = null

    private fun isStylus(e: MotionEvent, i: Int) = e.getToolType(i).let { it == MotionEvent.TOOL_TYPE_STYLUS || it == MotionEvent.TOOL_TYPE_ERASER }

    override fun onTouch(v: View, e: MotionEvent): Boolean {
        if (mode == Mode.PEN || (e.actionMasked == MotionEvent.ACTION_DOWN && isStylus(e, 0))) return stylus(v, e)
        if (mode == Mode.IGNORE && penDown) return stylus(v, e)
        return finger(e)
    }

    private var penDown = false

    private fun stylus(v: View, e: MotionEvent): Boolean {
        lastStylusAt = SystemClock.uptimeMillis()
        when (e.actionMasked) {
            MotionEvent.ACTION_DOWN -> {
                view.stopFling()
                penDown = true
                val rubbing = erasing || e.getToolType(0) == MotionEvent.TOOL_TYPE_ERASER || (e.buttonState and MotionEvent.BUTTON_STYLUS_PRIMARY) != 0
                cancelHold()
                view.clipAt(e.x, e.y)?.second?.takeIf { !it.taped && !rubbing }?.let { onLooseClip?.invoke(it) }
                val at = view.pageAt(e.x, e.y)
                val t = at?.let { PageTarget(it.first) }
                if (t == null || !writer.down(v, e, t, pen, rubbing, eraserRadiusPx)) { mode = Mode.IGNORE; return true }
                mode = Mode.PEN
            }
            MotionEvent.ACTION_MOVE -> if (mode == Mode.PEN) writer.move(e)
            MotionEvent.ACTION_UP, MotionEvent.ACTION_CANCEL -> {
                if (mode == Mode.PEN) writer.up(e)
                mode = Mode.NONE; penDown = false
            }
        }
        return true
    }

    /** Page [index] of the view; strokes split onto the pages beside it where they cross the gap. */
    private inner class PageTarget(val index: Int) : WriteTarget() {
        private val page = view.pages[index]
        override val surface: Id = page.id
        override val live get() = view.live
        override val pxPerMm get() = view.pxPerMm
        override fun viewToSurface() = view.screenToPage(index)
        override fun stack(): SurfaceStack {
            if (!view.paged) {
                val b = view.binding
                val r = MmRect(if (b.widthMm == null) -1e9 else 0.0, if (b.heightMm == null) -1e9 else 0.0, b.widthMm ?: 1e9, b.heightMm ?: 1e9)
                return SurfaceStack(clipLayers(surface, 0.0) + SurfaceStack.Layer(SurfacePlacement(surface, Placement2D.at(0.0, 0.0), Region.rect(r))))
            }
            // This page and its neighbours, placed relative to this page (its millimetres are the stroke's).
            val y0 = view.pageY(index)
            val waiting = materialize(surface).isNotEmpty()
            val near = listOf(index - 1, index, index + 1).filter { it in view.pages.indices }
                // A stroke never stores the waiting page unless it starts on it.
                .filter { i -> i == index || materialize(view.pages[i].id).isEmpty() || waiting }
            // Clippings lie on top of every page (topmost first), then the pages.
            val clips = near.flatMap { i -> clipLayers(view.pages[i].id, view.pageY(i) - y0) }
            return SurfaceStack(clips + near.map { i ->
                val p = view.pages[i]
                val size = p.size ?: return@map null
                SurfaceStack.Layer(SurfacePlacement(p.id, Placement2D.at(0.0, view.pageY(i) - y0), Region.rect(MmRect(0.0, 0.0, size.width, size.height))))
            }.filterNotNull())
        }
        override fun newMark(action: Id, styleId: Id, style: BrushStyle): Pair<Mark, List<Op>> = Mark(Id.new(), action, styleId) to materialize(surface)

        /**
         * The clippings on [page], placed [dy] below this page's top, topmost first. A taped
         * clipping takes ink (CLIP-05) and the ink is its own (OBJECT-01), so it moves and scales
         * with it; a loose one covers the paper and takes none.
         */
        private fun clipLayers(page: Id, dy: Double): List<SurfaceStack.Layer> = clipsOn(page).asReversed().map { c ->
            val rect = Region.rect(MmRect(0.0, 0.0, c.widthMm, c.heightMm))
            val placed = SurfacePlacement(c.id, Placement2D(c.xMm, c.yMm + dy, c.rotDeg.toDouble(), c.scale.toDouble()), if (c.taped) rect else Region { _, _ -> false })
            SurfaceStack.Layer(placed, covers = rect)
        }
        override fun edited() { onEdited?.invoke() }
        override fun eraserCursor(at: Triple<Float, Float, Float>?) { view.eraser = at; view.invalidate() }
    }

    // ---- Fingers ----

    private fun finger(e: MotionEvent): Boolean {
        val now = SystemClock.uptimeMillis()
        val action = e.actionMasked
        if (action == MotionEvent.ACTION_DOWN && app.gumpaper.core.input.PalmRule.isPalm(now, lastStylusAt, penHovering && now - lastStylusAt < 3_000, contactMm(e))) { mode = Mode.IGNORE; return true }
        if (mode == Mode.IGNORE) {
            if (action == MotionEvent.ACTION_UP || action == MotionEvent.ACTION_CANCEL) mode = Mode.NONE
            return true
        }
        if (mode == Mode.LIFT || mode == Mode.RESIZE) return carry(e)
        when (action) {
            MotionEvent.ACTION_DOWN -> {
                view.stopFling()
                tapX = e.x; tapY = e.y; tapMoved = false
                // The selected clipping's grip resizes it (CLIP-04).
                val grip = view.gripAt()
                val sel = view.selected?.let { id -> view.pages.indices.asSequence().flatMap { clipsOn(view.pages[it].id).asSequence() }.firstOrNull { it.id == id } }
                if (grip != null && sel != null && hypot(e.x - grip.first, e.y - grip.second) < view.resources.displayMetrics.density * 26f) {
                    liftFrom = sel; lifted = sel; dragStarted = false; mode = Mode.RESIZE
                    onClipDragStart?.invoke()
                    return true
                }
                velocity?.recycle(); velocity = VelocityTracker.obtain()
                mode = Mode.PAN
                baseline(e, -1)
                cancelHold()
                view.postDelayed(hold, HOLD_MS)
                view.postDelayed(rippleStart, RIPPLE_DELAY_MS)
            }
            MotionEvent.ACTION_POINTER_DOWN -> {
                if (isStylus(e, e.actionIndex)) return true
                tapMoved = true; cancelHold()
                baseline(e, -1)
                view.gestureLevel = app.gumpaper.core.tiles.TileGrid.levelFor(view.pxPerMm.toDouble())
            }
            MotionEvent.ACTION_POINTER_UP -> baseline(e, e.actionIndex)
            MotionEvent.ACTION_MOVE -> if (mode == Mode.PAN) {
                if (!tapMoved && abs(e.x - tapX) + abs(e.y - tapY) > TAP_SLOP_DP * view.resources.displayMetrics.density) { tapMoved = true; cancelHold() }
                velocity?.addMovement(e)
                val (cx, cy, span) = centroid(e, -1)
                view.panBy(cx - lastCx, cy - lastCy)
                if (fingers >= 2 && lastSpan > 0f && span > 0f) view.zoomBy(span / lastSpan, cx, cy)
                lastCx = cx; lastCy = cy; lastSpan = span
            }
            MotionEvent.ACTION_UP, MotionEvent.ACTION_CANCEL -> {
                cancelHold()
                val tapped = mode == Mode.PAN && action == MotionEvent.ACTION_UP && !tapMoved
                if (tapped && placing?.invoke(e.x, e.y) == true) { /* laid down */ }
                else if (tapped) onTap?.invoke(e.x, e.y)
                else if (mode == Mode.PAN && action == MotionEvent.ACTION_UP && fingers <= 1) {
                    velocity?.let { it.addMovement(e); it.computeCurrentVelocity(1000); view.fling(it.xVelocity, it.yVelocity) }
                }
                velocity?.recycle(); velocity = null
                mode = Mode.NONE
                if (view.gestureLevel != null) view.postDelayed({ if (mode != Mode.PAN) { view.gestureLevel = null; view.invalidate() } }, 150)
            }
        }
        return true
    }

    /**
     * A held clipping follows the fingers (OBJECT-09): one finger drags it, two also pinch to
     * scale and twist to turn it about their centre. The grip (RESIZE) changes its width, so its
     * text rewraps (CLIP-04), or scales it once it has ink (CLIP-07). Let go: it is laid down.
     */
    private fun carry(e: MotionEvent): Boolean {
        val c = lifted ?: run { mode = Mode.NONE; return true }
        val k = view.pxPerMm.toDouble()
        when (e.actionMasked) {
            MotionEvent.ACTION_DOWN -> baseline(e, -1)
            MotionEvent.ACTION_POINTER_DOWN, MotionEvent.ACTION_POINTER_UP -> {
                val leaving = if (e.actionMasked == MotionEvent.ACTION_POINTER_UP) e.actionIndex else -1
                baseline(e, leaving); lastAngle = angle(e, leaving)
            }
            MotionEvent.ACTION_MOVE -> {
                val (cx, cy, span) = centroid(e, -1)
                if (!dragStarted && abs(cx - tapX) + abs(cy - tapY) > TAP_SLOP_DP * view.resources.displayMetrics.density) { dragStarted = true; onClipDragStart?.invoke() }
                if (!dragStarted && fingers < 2) return true
                if (!dragStarted) { dragStarted = true; onClipDragStart?.invoke() }
                var next = c
                if (mode == Mode.RESIZE) {
                    // The finger's place in the clipping's own millimetres sets its new width.
                    val i = view.indexOf(c.parent).coerceAtLeast(0)
                    val px = view.ox + cx / k - view.pageX; val py = view.oy + cy / k - view.pageY(i)
                    val local = liftFrom!!.placement.toLocal(px, py)
                    val from = liftFrom!!
                    next = if (hasInk(from)) {
                        val s = (from.scale * local.x / from.widthMm).toFloat().coerceIn(MIN_SCALE, MAX_SCALE)
                        from.copy(scale = s)
                    } else {
                        val w = (Math.round(local.x / 2.0) * 2.0).coerceIn(MIN_WIDTH_MM, MAX_WIDTH_MM)
                        from.copy(surface = from.surface.copy(size = app.gumpaper.core.MmSize(w, from.heightMm)))
                    }
                } else {
                    val dx = (cx - lastCx) / k; val dy = (cy - lastCy) / k
                    next = next.copy(xMm = next.xMm + dx, yMm = next.yMm + dy)
                    if (fingers >= 2 && lastSpan > 0f && span > 0f) {
                        val a = angle(e, -1)
                        var dA = Math.toDegrees(a - lastAngle)
                        if (dA > 180) dA -= 360; if (dA < -180) dA += 360
                        val s0 = next.scale
                        val s = (s0 * span / lastSpan).coerceIn(MIN_SCALE, MAX_SCALE)
                        val f = s / s0
                        // About the fingers' centre, in the clipping's page millimetres.
                        val i = view.indexOf(next.parent).coerceAtLeast(0)
                        val pcx = view.ox + cx / k - view.pageX; val pcy = view.oy + cy / k - view.pageY(i)
                        val r = Math.toRadians(dA)
                        val vx = (next.xMm - pcx) * f; val vy = (next.yMm - pcy) * f
                        next = next.copy(
                            xMm = pcx + vx * Math.cos(r) - vy * Math.sin(r), yMm = pcy + vx * Math.sin(r) + vy * Math.cos(r),
                            rotDeg = ((next.rotDeg + dA.toFloat()) % 360f), scale = s,
                        )
                        lastAngle = a
                    }
                    lastCx = cx; lastCy = cy; lastSpan = span
                }
                lifted = next; view.held = next
            }
            MotionEvent.ACTION_UP, MotionEvent.ACTION_CANCEL -> {
                val from = liftFrom!!
                lifted = null; liftFrom = null; view.held = null
                mode = Mode.NONE
                if (dragStarted && e.actionMasked == MotionEvent.ACTION_UP) onClipDropped?.invoke(from, gentleSnap(c))
            }
        }
        return true
    }

    /** OBJECT-09 (owner 2026-12-20, bag items): a turn within a few degrees of square snaps square. */
    private fun gentleSnap(c: ScriptureClip): ScriptureClip {
        val r = ((c.rotDeg % 360f) + 360f) % 360f
        val nearest = Math.round(r / 90f) * 90f
        return if (abs(r - nearest) < SNAP_DEG) c.copy(rotDeg = (nearest % 360f).let { if (it > 180f) it - 360f else it }) else c
    }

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

    /** Drops a lift without laying anything down (the notebook closed). */
    fun cancelLift() { lifted = null; liftFrom = null; view.held = null; if (mode == Mode.LIFT || mode == Mode.RESIZE) mode = Mode.IGNORE; cancelHold() }

    fun onHover(e: MotionEvent): Boolean {
        if (!isStylus(e, 0)) return false
        when (e.actionMasked) {
            MotionEvent.ACTION_HOVER_ENTER, MotionEvent.ACTION_HOVER_MOVE -> { penHovering = true; lastStylusAt = SystemClock.uptimeMillis() }
            MotionEvent.ACTION_HOVER_EXIT -> { penHovering = false; lastStylusAt = SystemClock.uptimeMillis() }
        }
        return false
    }

    private fun contactMm(e: MotionEvent): Double {
        val major = e.getTouchMajor(0)
        if (major <= 0f) return 0.0
        return major / (view.resources.displayMetrics.xdpi / 25.4)
    }


    companion object {
        const val HOLD_MS = 500L
        const val RIPPLE_DELAY_MS = 110L
        const val TAP_SLOP_DP = 10f
        const val MIN_SCALE = 0.4f
        const val MAX_SCALE = 3f
        const val MIN_WIDTH_MM = 30.0
        const val MAX_WIDTH_MM = 400.0
        const val SNAP_DEG = 3f
    }
}
