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
import app.gumpaper.core.model.Heading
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
    /** Set while the heading stencil is in hand: the stylus draws heading areas of this level (NOTE-07). */
    var stencilLevel: Int? = null
    /** A heading area was drawn on page [Int] at the rect (page millimetres). */
    var onStencil: ((Int, MmRect) -> Unit)? = null
    /** A held heading was let go at a new place or size. */
    var onHeadingMoved: ((Heading, MmRect) -> Unit)? = null
    /** A heading was pressed and held without moving: its menu (level, delete) at screen x, y. */
    var onHeadingMenu: ((Heading, Float, Float) -> Unit)? = null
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

    private val clipHold = Runnable {
        view.stopRipple()
        if (mode != Mode.PAN || tapMoved || fingers > 1) return@Runnable
        val (i, c) = view.clipAt(tapX, tapY) ?: return@Runnable
        view.performHapticFeedback(android.view.HapticFeedbackConstants.LONG_PRESS)
        onClipHeld?.invoke(i, c, tapX, tapY)
        if (!c.taped) {
            // OBJECT-09: a loose clipping is picked up and follows the finger, pinch and twist.
            liftFrom = c; lifted = c; dragStarted = false
            view.heldClip = c
            mode = Mode.LIFT
            velocity?.recycle(); velocity = null
        } else mode = Mode.IGNORE
    }
    private val rippleStart = Runnable {
        if (mode == Mode.PAN && !tapMoved && fingers <= 1 && view.clipAt(tapX, tapY) != null) view.startRipple(tapX, tapY, HOLD_MS - RIPPLE_DELAY_MS)
    }
    private fun cancelHold() { view.removeCallbacks(clipHold); view.removeCallbacks(rippleStart); view.stopRipple() }

    private enum class Mode { NONE, PEN, PAN, IGNORE, STENCIL, HOLD, LIFT, RESIZE }
    private var mode = Mode.NONE
    private var lastStylusAt = 0L
    private var penHovering = false
    private var fingers = 0
    private var lastCx = 0f; private var lastCy = 0f; private var lastSpan = 0f
    private var velocity: VelocityTracker? = null

    private fun isStylus(e: MotionEvent, i: Int) = e.getToolType(i).let { it == MotionEvent.TOOL_TYPE_STYLUS || it == MotionEvent.TOOL_TYPE_ERASER }

    override fun onTouch(v: View, e: MotionEvent): Boolean {
        if (mode == Mode.STENCIL || (e.actionMasked == MotionEvent.ACTION_DOWN && isStylus(e, 0) && stencilLevel != null)) return stencil(e)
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

    // ---- Heading stencil (NOTE-07) ----

    private var stencilPage = -1
    private var stencilX = 0.0; private var stencilY = 0.0

    private fun stencil(e: MotionEvent): Boolean {
        lastStylusAt = SystemClock.uptimeMillis()
        when (e.actionMasked) {
            MotionEvent.ACTION_DOWN -> {
                view.stopFling()
                val at = view.pageAt(e.x, e.y) ?: run { mode = Mode.IGNORE; penDown = true; return true }
                mode = Mode.STENCIL; penDown = true
                stencilPage = at.first; stencilX = at.second; stencilY = at.third
                view.draft = stencilPage to MmRect(stencilX, stencilY, stencilX, stencilY)
            }
            MotionEvent.ACTION_MOVE -> if (mode == Mode.STENCIL) view.draft = stencilPage to stencilRect(e)
            MotionEvent.ACTION_UP, MotionEvent.ACTION_CANCEL -> {
                if (mode == Mode.STENCIL && e.actionMasked == MotionEvent.ACTION_UP) {
                    var r = stencilRect(e)
                    // A tap places an area of the level's usual size, its top-left at the pen.
                    if (r.width < 4.0 && r.height < 3.0) { val (w, h) = DEFAULT_SIZES[(stencilLevel ?: 1) - 1]; r = MmRect(stencilX, stencilY, stencilX + w, stencilY + h) }
                    onStencil?.invoke(stencilPage, clampToPage(stencilPage, r))
                }
                view.draft = null
                mode = Mode.NONE; penDown = false
            }
        }
        return true
    }

    private fun stencilRect(e: MotionEvent): MmRect {
        val m = view.screenToPage(stencilPage); val p = floatArrayOf(e.x, e.y); m.mapPoints(p)
        val x = p[0].toDouble(); val y = p[1].toDouble()
        return MmRect(minOf(x, stencilX), minOf(y, stencilY), maxOf(x, stencilX), maxOf(y, stencilY))
    }

    /** Keeps an area on its page (a continuous canvas has no edges to keep to where it is endless). */
    private fun clampToPage(i: Int, r: MmRect): MmRect {
        val size = view.pages.getOrNull(i)?.size ?: return r
        val w = minOf(r.width, size.width); val h = minOf(r.height, size.height)
        val x = r.minX.coerceIn(0.0, size.width - w); val y = r.minY.coerceIn(0.0, size.height - h)
        return MmRect(x, y, x + w, y + h)
    }

    // ---- Holding a heading with a finger (NOTE-07, OBJECT-06, OBJECT-16) ----

    private var holdCandidate: Pair<Int, Heading>? = null
    private var downX = 0f; private var downY = 0f
    private var holdMoved = false
    private var grabX = 0.0; private var grabY = 0.0
    private var holdSpan = 0f
    private var holdW = 0.0; private var holdH = 0.0
    private val longPress = Runnable {
        val (i, h) = holdCandidate ?: return@Runnable
        if (mode != Mode.PAN) return@Runnable
        mode = Mode.HOLD; holdMoved = false
        view.stopFling()
        val m = view.screenToPage(i); val p = floatArrayOf(downX, downY); m.mapPoints(p)
        grabX = p[0] - h.xMm; grabY = p[1] - h.yMm
        holdW = h.widthMm; holdH = h.heightMm; holdSpan = 0f
        view.performHapticFeedback(android.view.HapticFeedbackConstants.LONG_PRESS)
        view.hold(h)
    }

    private fun hold(e: MotionEvent): Boolean {
        val (i, h) = holdCandidate ?: return true
        when (e.actionMasked) {
            MotionEvent.ACTION_POINTER_DOWN -> { holdSpan = spanOf(e, -1); holdW = view.heldRect?.width ?: holdW; holdH = view.heldRect?.height ?: holdH }
            MotionEvent.ACTION_POINTER_UP -> { holdSpan = 0f; holdW = view.heldRect?.width ?: holdW; holdH = view.heldRect?.height ?: holdH }
            MotionEvent.ACTION_MOVE -> {
                val idx = 0
                if (abs(e.getX(idx) - downX) > slop || abs(e.getY(idx) - downY) > slop) holdMoved = true
                val m = view.screenToPage(i); val p = floatArrayOf(e.getX(idx), e.getY(idx)); m.mapPoints(p)
                // Two fingers resize it (the first keeps moving it).
                var w = holdW; var hh = holdH
                if (e.pointerCount >= 2 && holdSpan > 0f) { val k = spanOf(e, -1) / holdSpan; w = holdW * k; hh = holdH * k; holdMoved = true }
                val x = p[0] - grabX * (w / h.widthMm); val y = p[1] - grabY * (hh / h.heightMm)
                view.moveHeld(clampToPage(i, MmRect(x, y, x + w, y + hh)))
            }
            MotionEvent.ACTION_UP, MotionEvent.ACTION_CANCEL -> {
                val r = view.heldRect
                mode = Mode.NONE; holdCandidate = null
                if (e.actionMasked == MotionEvent.ACTION_UP && holdMoved && r != null) onHeadingMoved?.invoke(h, r) ?: view.drop(null)
                else { view.drop(null); if (e.actionMasked == MotionEvent.ACTION_UP) onHeadingMenu?.invoke(h, downX, downY) }
            }
        }
        return true
    }

    private fun spanOf(e: MotionEvent, leaving: Int): Float {
        var sx = 0f; var sy = 0f; var n = 0
        for (i in 0 until e.pointerCount) if (i != leaving && !isStylus(e, i)) { sx += e.getX(i); sy += e.getY(i); n++ }
        if (n < 2) return 0f
        val cx = sx / n; val cy = sy / n
        var span = 0f
        for (i in 0 until e.pointerCount) if (i != leaving && !isStylus(e, i)) span += hypot(e.getX(i) - cx, e.getY(i) - cy)
        return span / n
    }

    private val slop get() = android.view.ViewConfiguration.get(view.context).scaledTouchSlop.toFloat()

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
                return SurfaceStack(clipLayers(surface, 0.0) + headingLayers(index, 0.0) + SurfaceStack.Layer(SurfacePlacement(surface, Placement2D.at(0.0, 0.0), Region.rect(r))))
            }
            // This page and its neighbours, placed relative to this page (its millimetres are the stroke's).
            val y0 = view.pageY(index)
            val waiting = materialize(surface).isNotEmpty()
            val near = listOf(index - 1, index, index + 1).filter { it in view.pages.indices }
                // A stroke never stores the waiting page unless it starts on it.
                .filter { i -> i == index || materialize(view.pages[i].id).isEmpty() || waiting }
            val pagesLayers = near.mapNotNull { i ->
                val p = view.pages[i]
                val size = p.size ?: return@mapNotNull null
                SurfaceStack.Layer(SurfacePlacement(p.id, Placement2D.at(0.0, view.pageY(i) - y0), Region.rect(MmRect(0.0, 0.0, size.width, size.height))))
            }
            // Clippings lie on top of every page and heading (topmost first), then headings, then the pages.
            return SurfaceStack(near.flatMap { i -> clipLayers(view.pages[i].id, view.pageY(i) - y0) } + near.flatMap { i -> headingLayers(i, view.pageY(i) - y0) } + pagesLayers)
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
        /** Writing inside a heading belongs to it (NOTE-06, OBJECT-01); newest on top. */
        private fun headingLayers(i: Int, dy: Double): List<SurfaceStack.Layer> {
            val held = view.held?.id
            return view.headingsOn(view.pages[i].id).filter { it.id != held }.reversed().map { h ->
                SurfaceStack.Layer(SurfacePlacement(h.id, Placement2D.at(h.xMm, dy + h.yMm), Region.rect(MmRect(0.0, 0.0, h.widthMm, h.heightMm))))
            }
        }

        override fun freshOn(portions: List<app.gumpaper.core.model.InkPortion>) = portions.map { p ->
            view.heading(p.surface)?.let { NotebookView.onPage(p, it) } ?: p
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
        if (mode == Mode.HOLD) return hold(e)
        when (action) {
            MotionEvent.ACTION_DOWN -> {
                downX = e.x; downY = e.y
                // A clipping lies over headings: holding it is the clipping's (WU-23).
                holdCandidate = if (view.clipAt(e.x, e.y) != null) null else view.pageAt(e.x, e.y)?.let { (i, x, y) -> view.headingAt(i, x, y)?.let { i to it } }
                if (holdCandidate != null) view.postDelayed(longPress, android.view.ViewConfiguration.getLongPressTimeout().toLong())
            }
            MotionEvent.ACTION_POINTER_DOWN, MotionEvent.ACTION_UP, MotionEvent.ACTION_CANCEL -> view.removeCallbacks(longPress)
            MotionEvent.ACTION_MOVE -> if (abs(e.x - downX) > slop || abs(e.y - downY) > slop) view.removeCallbacks(longPress)
        }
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
                view.postDelayed(clipHold, HOLD_MS)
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
                lifted = next; view.heldClip = next
            }
            MotionEvent.ACTION_UP, MotionEvent.ACTION_CANCEL -> {
                val from = liftFrom!!
                lifted = null; liftFrom = null; view.heldClip = null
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
    fun cancelLift() { lifted = null; liftFrom = null; view.heldClip = null; if (mode == Mode.LIFT || mode == Mode.RESIZE) mode = Mode.IGNORE; cancelHold() }

    fun onHover(e: MotionEvent): Boolean {
        if (!isStylus(e, 0)) return false
        when (e.actionMasked) {
            MotionEvent.ACTION_HOVER_ENTER, MotionEvent.ACTION_HOVER_MOVE -> { penHovering = true; lastStylusAt = SystemClock.uptimeMillis() }
            MotionEvent.ACTION_HOVER_EXIT -> { penHovering = false; lastStylusAt = SystemClock.uptimeMillis() }
        }
        return false
    }

    companion object {
        /** Usual sizes of H1 to H3 areas placed by a tap, in millimetres. */
        private val DEFAULT_SIZES = listOf(90.0 to 16.0, 70.0 to 12.0, 50.0 to 9.0)
        const val HOLD_MS = 500L
        const val RIPPLE_DELAY_MS = 110L
        const val TAP_SLOP_DP = 10f
        const val MIN_SCALE = 0.4f
        const val MAX_SCALE = 3f
        const val MIN_WIDTH_MM = 30.0
        const val MAX_WIDTH_MM = 400.0
        const val SNAP_DEG = 3f
    }

    private fun contactMm(e: MotionEvent): Double {
        val major = e.getTouchMajor(0)
        if (major <= 0f) return 0.0
        return major / (view.resources.displayMetrics.xdpi / 25.4)
    }

}
