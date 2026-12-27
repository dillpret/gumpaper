package app.gumpaper.app.notebook

import android.graphics.Path
import android.os.SystemClock
import android.view.HapticFeedbackConstants
import android.view.MotionEvent
import android.view.VelocityTracker
import android.view.View
import android.view.ViewConfiguration
import androidx.ink.authoring.InProgressStrokesView
import app.gumpaper.app.surface.ClipGestures
import app.gumpaper.app.surface.LetterPen
import app.gumpaper.app.surface.Pen
import app.gumpaper.app.surface.PenWriter
import app.gumpaper.app.surface.TapePull
import app.gumpaper.app.surface.WriteTarget
import app.gumpaper.core.Id
import app.gumpaper.core.MmRect
import app.gumpaper.core.edit.Op
import app.gumpaper.core.ink.Placement2D
import app.gumpaper.core.ink.Region
import app.gumpaper.core.ink.SurfacePlacement
import app.gumpaper.core.ink.SurfaceStack
import app.gumpaper.core.input.PalmRule
import app.gumpaper.core.model.Heading
import app.gumpaper.core.model.InkPortion
import app.gumpaper.core.model.Mark
import app.gumpaper.core.model.Surface
import app.gumpaper.core.tiles.TileGrid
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
    var pen: Pen? = null
    /** The eraser's radius on screen, asked each time: it has one size everywhere, and it can change while a notebook is open (BAG-11). */
    var eraserRadiusPx: () -> Float = { 9f }
    var onEdited: (() -> Unit)? = null
    /** One finger has begun to pan the paper (CTRL-05). */
    var onFingerDrag: (() -> Unit)? = null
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
    /** Laying tape while a roll is in hand. */
    val tape = TapePull(doc, workspace)
    /** Beginning lettering while a style is in hand. */
    val letters = LetterPen()
    /** A finger tapped with a lettering style in hand; true when typing began there. */
    var fingerLetters: ((Float, Float) -> Boolean)? = null

    // ---- Scripture clippings (WU-23) ----

    /** Holding, carrying, twisting and resizing clippings: the same gestures as on the Bible and margin. */
    val clipGestures = ClipGestures(view.clipHost)
    /** The pen lands, on an unfinished clipping (which takes no ink) or elsewhere (which finishes it first, CLIP-14, PASTE-03). */
    var onPenLands: ((onLoose: Boolean) -> Unit)? = null
    /** A finger tapped or held the page beside any unfinished clipping, whatever else the tap does. */
    var onTapElsewhere: (() -> Unit)? = null
    /** A finger tap that did nothing else (closes a clipping's menu). */
    var onTap: ((Float, Float) -> Unit)? = null
    /** A pending clipping waits to be laid down: a finger tap places it (true when placed). */
    var placing: ((Float, Float) -> Boolean)? = null
    /** No clipping is held or resized. */
    val idle: Boolean get() = !clipGestures.carrying

    /** Lays down what is being placed (a tap beside it, or the pen landing). */
    var onPlace: (() -> Unit)? = null

    private var tapX = 0f; private var tapY = 0f; private var tapMoved = false

    private val clipHold = Runnable {
        view.stopRipple()
        if (mode != Mode.PAN || tapMoved || fingers > 1) return@Runnable
        clipGestures.hold(tapX, tapY) ?: return@Runnable
        velocity?.recycle(); velocity = null
        // OBJECT-09: a loose clipping is picked up and follows the finger, pinch and twist.
        mode = if (clipGestures.carrying) Mode.LIFT else Mode.IGNORE
    }
    private val rippleStart = Runnable {
        if (mode == Mode.PAN && !tapMoved && fingers <= 1 && (view.lyingAt(tapX, tapY).isNotEmpty() || holdCandidate != null)) { view.startRipple(tapX, tapY, HOLD_MS - RIPPLE_DELAY_MS); clipGestures.resting(tapX, tapY) }
    }
    private fun cancelHold() { view.removeCallbacks(clipHold); view.removeCallbacks(rippleStart); view.stopRipple() }

    private enum class Mode { NONE, PEN, PAN, IGNORE, STENCIL, HOLD, LIFT, RESIZE, ARRANGE }
    private var mode = Mode.NONE
    private var lastStylusAt = 0L
    private var penHovering = false
    private var fingers = 0
    private var lastCx = 0f; private var lastCy = 0f; private var lastSpan = 0f
    private var velocity: VelocityTracker? = null

    private fun isStylus(e: MotionEvent, i: Int) = e.getToolType(i).let { it == MotionEvent.TOOL_TYPE_STYLUS || it == MotionEvent.TOOL_TYPE_ERASER }

    override fun onTouch(v: View, e: MotionEvent): Boolean {
        if (mode == Mode.ARRANGE || (arranging && e.actionMasked == MotionEvent.ACTION_DOWN && isStylus(e, 0))) return arrange(e)
        if (mode == Mode.STENCIL || (e.actionMasked == MotionEvent.ACTION_DOWN && isStylus(e, 0) && stencilLevel != null)) return stencil(e)
        if (mode == Mode.PEN || (e.actionMasked == MotionEvent.ACTION_DOWN && isStylus(e, 0))) return stylus(v, e)
        if (mode == Mode.IGNORE && penDown) return stylus(v, e)
        return finger(e)
    }

    private var penDown = false

    /** The tweezers are in hand: the stylus takes hold of things at once and leaves no ink (OBJECT-06). */
    var arranging = false

    private fun arrange(e: MotionEvent): Boolean {
        lastStylusAt = SystemClock.uptimeMillis()
        if (e.actionMasked != MotionEvent.ACTION_DOWN) {
            clipGestures.touch(e)
            if (!clipGestures.carrying) { mode = Mode.NONE; penDown = false }
            return true
        }
        view.stopFling(); cancelHold(); penDown = true
        if (clipGestures.penDown(view.pending, e.x, e.y)) { mode = Mode.ARRANGE; return true }
        if (view.pending != null) { onPlace?.invoke(); mode = Mode.IGNORE; return true }
        onTapElsewhere?.invoke()
        onTap?.invoke(e.x, e.y)
        // A heading is taken the same way (NOTE-07).
        holdCandidate = view.pageAt(e.x, e.y)?.let { (i, x, y) -> view.headingAt(i, x, y)?.let { i to it } }
        if (holdCandidate != null) { downX = e.x; downY = e.y; mode = Mode.PAN; longPress.run() } else mode = Mode.IGNORE
        return true
    }

    /** The pen landed: tells the screen, and whether it landed on an unfinished clipping. */
    private fun landsOnLoose(e: MotionEvent): Boolean { val on = clipGestures.looseAt(e.x, e.y) != null; onPenLands?.invoke(on); return on }

    private fun stylus(v: View, e: MotionEvent): Boolean {
        lastStylusAt = SystemClock.uptimeMillis()
        when (e.actionMasked) {
            MotionEvent.ACTION_DOWN -> {
                view.stopFling()
                penDown = true
                val rubbing = erasing || e.getToolType(0) == MotionEvent.TOOL_TYPE_ERASER || (e.buttonState and MotionEvent.BUTTON_STYLUS_PRIMARY) != 0
                cancelHold()
                // The pen lands while something is still being placed: it is laid down first.
                if (view.pending != null) { onPlace?.invoke(); mode = Mode.IGNORE; return true }
                if (landsOnLoose(e)) { mode = Mode.IGNORE; return true }
                // Tape and lettering begin on the page itself; ink also goes on what hangs off it (OBJECT-27).
                val laying = !rubbing && (tape.roll != null || letters.style != null)
                val t = (if (laying) view.pageAt(e.x, e.y)?.first else view.writableAt(e.x, e.y))?.let { PageTarget(it) }
                if (t != null && !rubbing && tape.roll != null) { onTap?.invoke(e.x, e.y); tape.down(t, view.layer, e.x, e.y); mode = Mode.PEN; return true }
                if (t != null && !rubbing && letters.style != null) { onTap?.invoke(e.x, e.y); letters.down(t, view.layer, e.x, e.y); mode = Mode.PEN; return true }
                if (t == null || !writer.down(v, e, t, pen, rubbing, eraserRadiusPx())) { mode = Mode.IGNORE; return true }
                mode = Mode.PEN
            }
            MotionEvent.ACTION_MOVE -> if (mode == Mode.PEN) { if (tape.pulling) tape.move(view, e.x, e.y) else if (letters.busy) letters.move(e.x, e.y, slop) else writer.move(e) }
            MotionEvent.ACTION_UP, MotionEvent.ACTION_CANCEL -> {
                if (mode == Mode.PEN) { if (tape.pulling) tape.up(view, e.x, e.y, lay = e.actionMasked == MotionEvent.ACTION_UP) else if (letters.busy) letters.up(e.x, e.y, slop, begin = e.actionMasked == MotionEvent.ACTION_UP) else writer.up(e) }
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
                if (landsOnLoose(e)) { mode = Mode.IGNORE; penDown = true; return true }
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
        onTapElsewhere?.invoke()
        mode = Mode.HOLD; holdMoved = false
        view.stopFling()
        val m = view.screenToPage(i); val p = floatArrayOf(downX, downY); m.mapPoints(p)
        grabX = p[0] - h.xMm; grabY = p[1] - h.yMm
        holdW = h.widthMm; holdH = h.heightMm; holdSpan = 0f
        view.performHapticFeedback(HapticFeedbackConstants.LONG_PRESS)
        view.hold(h)
    }

    private fun hold(e: MotionEvent): Boolean {
        val (i, h) = holdCandidate ?: return true
        when (e.actionMasked) {
            MotionEvent.ACTION_POINTER_DOWN -> { holdSpan = spanOf(e, -1); holdW = view.heldRect?.width ?: holdW; holdH = view.heldRect?.height ?: holdH }
            MotionEvent.ACTION_POINTER_UP -> { holdSpan = 0f; holdW = view.heldRect?.width ?: holdW; holdH = view.heldRect?.height ?: holdH }
            MotionEvent.ACTION_MOVE -> {
                val idx = 0
                // Fingers wobble while held: only a real drag moves it, so letting go opens the menu.
                if (!holdMoved && Math.hypot((e.getX(idx) - downX).toDouble(), (e.getY(idx) - downY).toDouble()) > HOLD_DRIFT_DP * view.resources.displayMetrics.density) holdMoved = true
                if (!holdMoved && e.pointerCount < 2) return true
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

    private val slop get() = ViewConfiguration.get(view.context).scaledTouchSlop.toFloat()

    /** Page [index] of the view; strokes split onto the pages beside it where they cross the gap. */
    private inner class PageTarget(val index: Int) : WriteTarget() {
        private val page = view.pages[index]
        override val surface: Id = page.id
        override val live get() = view.live
        override val pxPerMm get() = view.pxPerMm
        override fun viewToSurface() = view.screenToPage(index)
        override fun stack(erasing: Boolean): SurfaceStack {
            if (!view.paged) {
                val b = view.binding
                val r = MmRect(if (b.widthMm == null) -1e9 else 0.0, if (b.heightMm == null) -1e9 else 0.0, b.widthMm ?: 1e9, b.heightMm ?: 1e9)
                return SurfaceStack(view.layer.stack(surface, erasing = erasing) + headingLayers(index, 0.0) + SurfaceStack.Layer(SurfacePlacement(surface, Placement2D.at(0.0, 0.0), Region.rect(r))))
            }
            // This page and its neighbours, placed relative to this page (its millimetres are the stroke's).
            val y0 = view.pageY(index)
            val near = near()
            val pagesLayers = near.mapNotNull { i ->
                val p = view.pages[i]
                val size = p.size ?: return@mapNotNull null
                SurfaceStack.Layer(SurfacePlacement(p.id, Placement2D.at(0.0, view.pageY(i) - y0), Region.rect(MmRect(0.0, 0.0, size.width, size.height))))
            }
            // Clippings lie on top of every page and heading (topmost first), then headings, then the pages.
            // What hangs off one of them lies over all that is on the others (OBJECT-27).
            return SurfaceStack(near.flatMap { i -> view.layer.hangingStack(view.pages[i].id, view.pageY(i) - y0, erasing) } + near.flatMap { i -> view.layer.stack(view.pages[i].id, view.pageY(i) - y0, erasing) } + near.flatMap { i -> headingLayers(i, view.pageY(i) - y0) } + pagesLayers)
        }
        /** This page and those beside it that a stroke begun here may run onto. */
        private fun near(): List<Int> {
            val waiting = materialize(surface).isNotEmpty()
            return listOf(index - 1, index, index + 1).filter { it in view.pages.indices }
                // A stroke never stores the waiting page unless it starts on it.
                .filter { i -> i == index || materialize(view.pages[i].id).isEmpty() || waiting }
        }
        // The pages and what hangs off them: ink over the desk is not kept, so it never shows wet either.
        override fun wetArea(): Path? {
            if (view.binding.widthMm == null && view.binding.heightMm == null) return null
            val near = if (view.paged) near() else listOf(index)
            return Path().apply {
                for (i in near) addRect(view.pageBox(i), Path.Direction.CW)
                for (i in near) view.layer.addHanging(this, view.pages[i].id, view.pxPerMm)
            }
        }
        override val paper get() = view.binding.let { b -> MmRect(if (b.widthMm == null) -1e9 else 0.0, if (b.heightMm == null) -1e9 else 0.0, b.widthMm ?: 1e9, b.heightMm ?: 1e9) }
        override fun before() = materialize(surface)
        override fun newMark(action: Id, pen: Pen): Pair<Mark, List<Op>> = Mark(Id.new(), action, pen.styleId, keepsake = pen.keepsake) to materialize(surface)

        /** Writing inside a heading belongs to it (NOTE-06, OBJECT-01); newest on top. */
        private fun headingLayers(i: Int, dy: Double): List<SurfaceStack.Layer> {
            val held = view.held?.id
            return view.headingsOn(view.pages[i].id).filter { it.id != held }.reversed().map { h ->
                SurfaceStack.Layer(SurfacePlacement(h.id, Placement2D.at(h.xMm, dy + h.yMm), Region.rect(MmRect(0.0, 0.0, h.widthMm, h.heightMm))))
            }
        }

        override fun freshOn(portions: List<InkPortion>) = portions.map { p ->
            view.heading(p.surface)?.let { NotebookView.onPage(p, it) } ?: p
        }
        override fun edited() { onEdited?.invoke() }
        override fun eraserCursor(at: Triple<Float, Float, Float>?) { view.eraser = at; view.invalidate() }
    }

    // ---- Fingers ----

    private fun finger(e: MotionEvent): Boolean {
        val now = SystemClock.uptimeMillis()
        val action = e.actionMasked
        if (action == MotionEvent.ACTION_DOWN && PalmRule.isPalm(now, lastStylusAt, penHovering && now - lastStylusAt < 3_000, contactMm(e))) { mode = Mode.IGNORE; return true }
        if (mode == Mode.IGNORE) {
            if (action == MotionEvent.ACTION_UP || action == MotionEvent.ACTION_CANCEL) mode = Mode.NONE
            return true
        }
        if (mode == Mode.LIFT || mode == Mode.RESIZE) {
            clipGestures.touch(e)
            if (!clipGestures.carrying) mode = Mode.NONE
            return true
        }
        if (mode == Mode.HOLD) return hold(e)
        when (action) {
            MotionEvent.ACTION_DOWN -> {
                downX = e.x; downY = e.y
                // A clipping lies over headings: holding it is the clipping's (WU-23).
                holdCandidate = if (view.lyingAt(e.x, e.y).isNotEmpty()) null else view.pageAt(e.x, e.y)?.let { (i, x, y) -> view.headingAt(i, x, y)?.let { i to it } }
                if (holdCandidate != null) view.postDelayed(longPress, HOLD_MS)
            }
            MotionEvent.ACTION_POINTER_DOWN, MotionEvent.ACTION_UP, MotionEvent.ACTION_CANCEL -> view.removeCallbacks(longPress)
            MotionEvent.ACTION_MOVE -> if (abs(e.x - downX) > slop || abs(e.y - downY) > slop) view.removeCallbacks(longPress)
        }
        when (action) {
            MotionEvent.ACTION_DOWN -> {
                view.stopFling()
                tapX = e.x; tapY = e.y; tapMoved = false
                // The selected clipping's grip resizes it (CLIP-04).
                if (clipGestures.gripDown(e.x, e.y)) { mode = Mode.RESIZE; return true }
                if (clipGestures.grabPending(view.pending, e.x, e.y) || (placing == null && clipGestures.grabLoose(e.x, e.y))) { view.removeCallbacks(longPress); mode = Mode.LIFT; return true }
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
                view.gestureLevel = TileGrid.levelFor(view.pxPerMm.toDouble())
            }
            MotionEvent.ACTION_POINTER_UP -> baseline(e, e.actionIndex)
            MotionEvent.ACTION_MOVE -> if (mode == Mode.PAN) {
                if (!tapMoved && abs(e.x - tapX) + abs(e.y - tapY) > TAP_SLOP_DP * view.resources.displayMetrics.density) { tapMoved = true; cancelHold(); onFingerDrag?.invoke() }
                velocity?.addMovement(e)
                val (cx, cy, span) = centroid(e, -1)
                view.panBy(cx - lastCx, cy - lastCy)
                if (fingers >= 2 && lastSpan > 0f && span > 0f) view.zoomBy(span / lastSpan, cx, cy)
                lastCx = cx; lastCy = cy; lastSpan = span
            }
            MotionEvent.ACTION_UP, MotionEvent.ACTION_CANCEL -> {
                cancelHold()
                val tapped = mode == Mode.PAN && action == MotionEvent.ACTION_UP && !tapMoved
                val onLoose = tapped && placing == null && clipGestures.tapLoose(e.x, e.y)
                if (tapped && !onLoose && placing == null) onTapElsewhere?.invoke()
                if (onLoose) { /* its menu opened */ }
                else if (tapped && placing?.invoke(e.x, e.y) == true) { /* laid down */ }
                else if (tapped && view.pending != null) onPlace?.invoke()
                else if (tapped && fingerLetters?.invoke(e.x, e.y) == true) { /* typing began */ }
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

    /** The notebook closed. */
    fun release() = writer.release()

    /** Drops a lift without laying anything down (the notebook closed). */
    fun cancelLift() { clipGestures.cancel(); if (mode == Mode.LIFT || mode == Mode.RESIZE) mode = Mode.IGNORE; cancelHold() }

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
        /** After a hold, how far a finger may wander before it counts as a drag (shared with the page overview). */
        const val HOLD_DRIFT_DP = PageOverview.HOLD_DRIFT_DP
        const val RIPPLE_DELAY_MS = 110L
        const val TAP_SLOP_DP = 10f
    }

    private fun contactMm(e: MotionEvent): Double {
        val major = e.getTouchMajor(0)
        if (major <= 0f) return 0.0
        return major / (view.resources.displayMetrics.xdpi / 25.4)
    }

}
