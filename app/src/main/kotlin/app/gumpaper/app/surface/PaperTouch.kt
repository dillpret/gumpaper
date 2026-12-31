package app.gumpaper.app.surface

import android.os.SystemClock
import android.view.HapticFeedbackConstants
import android.view.MotionEvent
import android.view.VelocityTracker
import android.view.View
import androidx.ink.authoring.InProgressStrokesView
import app.gumpaper.core.Id
import app.gumpaper.core.input.PalmRule
import app.gumpaper.store.Document

/**
 * What the pen and fingers do on an open book (CTRL-03), the Bible or a notebook, so a fix to one
 * is a fix to both. The stylus writes or erases and never pans; one finger pans, two pan and zoom;
 * a finger held still takes hold of what is there; fingers are ignored while the stylus is near or
 * just lifted (CTRL-04). Everything the stylus writes goes through the one [PenWriter].
 *
 * Each book says only what differs: where the pen may write ([targetAt]), what of its own a finger
 * can tap or hold ([tapPaper], [holdPaper]), and any tool only it has ([ownTool]).
 */
abstract class PaperTouch(
    private val paper: PaperView,
    ipv: InProgressStrokesView,
    doc: Document,
    workspace: Id,
) : View.OnTouchListener {

    // ---- What is in hand ----

    /** The pen's brush and its stored style id. */
    var pen: Pen? = null
    /** The eraser is in hand, not the pen. */
    var erasing = false
    /** The tweezers are in hand: the stylus takes hold of things at once and leaves no ink (OBJECT-06). */
    var arranging = false
    /** The eraser's radius in screen pixels now. */
    protected abstract val eraserPx: Float

    protected val writer = PenWriter(ipv, doc, workspace) { paper.style(it) }
    /** Laying tape while a roll is in hand. */
    val tape = TapePull(doc, workspace)
    /** Beginning lettering while a style is in hand. */
    val letters = LetterPen()
    /** Holding, carrying, twisting and resizing what lies on the paper. */
    val clipGestures = ClipGestures(paper.clipHost)

    // ---- What the screen is told ----

    var onEdited: (() -> Unit)? = null
    /** One finger has begun to pan the paper (CTRL-05). */
    var onFingerDrag: (() -> Unit)? = null
    /**
     * The pen lands on paper. `onLoose` when it landed on an unfinished clipping, which takes no
     * ink; anywhere else that clipping is finished first, and the stroke goes on (CLIP-14, PASTE-03).
     */
    var onPenLands: ((onLoose: Boolean) -> Unit)? = null
    /** A finger tapped or held the paper beside any unfinished clipping, whatever else the tap does. */
    var onTapElsewhere: (() -> Unit)? = null
    /** A tap that did nothing else (closes a clipping's menu). */
    var onTap: (() -> Unit)? = null
    /**
     * XREF-05: a clipping or picture waits to be laid down. A tap calls this with the point (in the
     * book's own view, or the margin's when `inMargin`) and does nothing else when it returns true.
     */
    var placing: ((x: Float, y: Float, inMargin: Boolean) -> Boolean)? = null
    /** Lays down something new still being placed (a tap beside it, or the pen landing). */
    var onPlace: (() -> Unit)? = null
    /** A finger tapped with a lettering style in hand; true when typing began there. */
    var fingerLetters: ((x: Float, y: Float, inMargin: Boolean) -> Boolean)? = null

    // ---- What each book adds ----

    /** One of the papers beside each other on screen: what lies on it, and its left edge in the ink view. */
    protected class Side(val gestures: ClipGestures, val layer: LyingLayer, val left: Float, val inMargin: Boolean)

    /** The paper at ink-view point [x]. */
    protected open fun sideAt(x: Float) = Side(clipGestures, paper.layer, paper.left.toFloat(), inMargin = false)
    /** The paper beside [from] that [e] has just carried something over to, which goes on carrying it; null when it stays on its side. */
    protected open fun crossed(from: Side, e: MotionEvent, pen: Boolean): Side? = null
    /** A finger goes on carrying what came over to this book's own paper. */
    protected fun carriedHere() { mode = Mode.CARRY }
    /** Something new is still being placed. */
    protected open val pending: Boolean get() = paper.layer.pending != null
    /** Where a stroke begun by [e] goes, or null where nothing can be written. [laying]: it is tape or lettering, not ink. */
    protected abstract fun targetAt(e: MotionEvent, laying: Boolean): WriteTarget?
    /** Ink or tape has begun on [t]. */
    protected open fun began(t: WriteTarget) = Unit

    /** A tool only this book has is in hand, and the stylus uses it instead of writing. */
    protected open val ownTool: Boolean get() = false
    /** The stylus lands with [ownTool] in hand; false when it can't be used there. */
    protected open fun ownDown(e: MotionEvent): Boolean = false
    protected open fun ownMove(e: MotionEvent) = Unit
    /** It lifts; [done] is false when the gesture was taken away. */
    protected open fun ownUp(e: MotionEvent, done: Boolean) = Unit

    /** Whether a finger held at ([x], [y]) would open or take something, so the ripple shows only there (XREF-01). */
    protected abstract fun canHold(x: Float, y: Float): Boolean
    /** Something of the paper itself is held at ([x], [y]); true when it answered, and [held] then gets the rest. */
    protected open fun holdPaper(x: Float, y: Float, byPen: Boolean): Boolean = false
    /** The rest of a gesture that [holdPaper] took. The paper stays put under it. */
    protected open fun held(e: MotionEvent) = Unit
    /** Something of the paper itself is tapped; true when it answered. */
    protected open fun tapPaper(x: Float, y: Float): Boolean = false
    /** This touch belongs to something beneath the ink view. */
    protected open fun passes(e: MotionEvent): Boolean = false
    /** A finger event in ink-view pixels, for [finger] once it is in the book's own. */
    protected open fun fingers(e: MotionEvent) = finger(e)

    // ---- One gesture at a time ----

    /**
     * PEN: writing, erasing, taping or lettering. OWN: the book's own tool. TWEEZE: the tweezers
     * carry something. PAN: fingers on the paper. CARRY: fingers on something lying there. HELD:
     * something of the paper itself is held. IGNORE: a palm, or a touch already used.
     */
    private enum class Mode { NONE, PEN, OWN, TWEEZE, PAN, CARRY, HELD, IGNORE }
    private var mode = Mode.NONE
    private var penDown = false
    private var lastPenAt = 0L
    /** The pen is down, writing or erasing: anything that can wait should. */
    val penBusy: Boolean get() = mode == Mode.PEN

    override fun onTouch(v: View, e: MotionEvent): Boolean {
        val down = e.actionMasked == MotionEvent.ACTION_DOWN
        if (down && passes(e)) return false
        val pen = down && Fingers.isPen(e, 0)
        if (mode == Mode.TWEEZE || (pen && arranging)) tweeze(e)
        else if (pen || mode == Mode.PEN || mode == Mode.OWN || (mode == Mode.IGNORE && penDown)) stylus(v, e)
        else fingers(e)
        return true
    }

    /** The pen touches down: whatever the paper was doing stops. */
    private fun penLanded() { lastPenAt = SystemClock.uptimeMillis(); paper.stopFling(); cancelHold(); penDown = true }

    // ---- The tweezers (OBJECT-06) ----

    private var tweezed: Side? = null

    private fun tweeze(e: MotionEvent) {
        val down = e.actionMasked == MotionEvent.ACTION_DOWN
        lastPenAt = SystemClock.uptimeMillis()
        if (down) { penLanded(); tweezed = sideAt(e.x) }
        else tweezed?.let { from -> crossed(from, e, pen = true)?.let { tweezed = it } }
        val side = tweezed ?: return
        e.offsetLocation(-side.left, 0f)
        try {
            if (down) tweezersLand(side, e.x, e.y)
            else { side.gestures.touch(e); if (!side.gestures.carrying) { mode = Mode.NONE; penDown = false } }
        } finally { e.offsetLocation(side.left, 0f) }
    }

    private fun tweezersLand(side: Side, x: Float, y: Float) {
        if (side.gestures.penDown(side.layer.pending, x, y)) { mode = Mode.TWEEZE; return }
        // Beside everything: lays down what is being placed, or lets go of what is selected.
        mode = Mode.IGNORE
        onTapElsewhere?.invoke()
        if (layDown(x, y, side.inMargin)) return
        onTap?.invoke()
        if (!side.inMargin && holdPaper(x, y, byPen = true)) { mode = Mode.HELD; buzz() }
    }

    /** Lays down what is waiting to be, at ([x], [y]) or where it already is. */
    private fun layDown(x: Float, y: Float, inMargin: Boolean): Boolean {
        placing?.let { return it(x, y, inMargin) }
        if (!pending) return false
        onPlace?.invoke()
        return true
    }

    // ---- The stylus ----

    private fun stylus(v: View, e: MotionEvent) {
        lastPenAt = SystemClock.uptimeMillis()
        when (e.actionMasked) {
            MotionEvent.ACTION_DOWN -> { penLanded(); mode = Mode.IGNORE; penStarts(v, e) }
            MotionEvent.ACTION_MOVE -> if (mode == Mode.PEN) penMoves(e) else if (mode == Mode.OWN) ownMove(e)
            MotionEvent.ACTION_UP, MotionEvent.ACTION_CANCEL -> {
                val done = e.actionMasked == MotionEvent.ACTION_UP
                if (mode == Mode.PEN) penLifts(e, done) else if (mode == Mode.OWN) ownUp(e, done)
                mode = Mode.NONE; penDown = false
            }
        }
    }

    private fun penStarts(v: View, e: MotionEvent) {
        // The pen lands while something new is still being placed: it is laid down first.
        if (pending) { onPlace?.invoke(); return }
        val side = sideAt(e.x)
        val loose = side.gestures.looseAt(e.x - side.left, e.y) != null
        onPenLands?.invoke(loose)
        if (loose) return
        if (ownTool) { if (ownDown(e)) mode = Mode.OWN; return }
        val rubbing = erasing || e.getToolType(0) == MotionEvent.TOOL_TYPE_ERASER || (e.buttonState and MotionEvent.BUTTON_STYLUS_PRIMARY) != 0
        val laying = !rubbing && (tape.roll != null || letters.style != null)
        val t = targetAt(e, laying) ?: return
        if (laying) {
            onTap?.invoke()
            if (tape.roll == null) { letters.down(t, side.layer, e.x, e.y); mode = Mode.PEN; return }
            tape.down(t, side.layer, e.x, e.y)
        } else if (!writer.down(v, e, t, pen, rubbing, eraserPx)) return
        mode = Mode.PEN
        if (!rubbing) began(t)
    }

    private fun penMoves(e: MotionEvent) {
        if (tape.pulling) tape.move(paper, e.x, e.y)
        else if (letters.busy) letters.move(e.x, e.y, TouchRule.slop(paper.context))
        else writer.move(e)
    }

    private fun penLifts(e: MotionEvent, done: Boolean) {
        if (tape.pulling) tape.up(paper, e.x, e.y, lay = done)
        else if (letters.busy) letters.up(e.x, e.y, TouchRule.slop(paper.context), begin = done)
        else writer.up(e)
    }

    /** A target's stroke or erase was stored. */
    protected fun edited() { statsFromWriter(); onEdited?.invoke() }

    protected fun statsFromWriter() {
        val s = paper.stats
        s.lastCommitMs = writer.lastCommitMs; s.lastHandOffMs = writer.lastHandOffMs
        s.lastSweepMs = writer.lastSweepMs; s.maxSweepMs = writer.maxSweepMs
    }

    // ---- Fingers: pan, pinch, tap and hold ----

    private val touching = Fingers()
    private var velocity: VelocityTracker? = null
    private var tapX = 0f; private var tapY = 0f; private var tapMoved = false

    /** A finger event in the book's own pixels. */
    protected fun finger(e: MotionEvent) {
        val action = e.actionMasked
        val over = action == MotionEvent.ACTION_UP || action == MotionEvent.ACTION_CANCEL
        if (action == MotionEvent.ACTION_DOWN) {
            if (isPalm(e)) { mode = Mode.IGNORE; return }
            if (mode == Mode.IGNORE) mode = Mode.NONE
        }
        when (mode) {
            Mode.IGNORE -> if (over) mode = Mode.NONE
            Mode.CARRY -> { clipGestures.touch(e); if (!clipGestures.carrying) mode = Mode.NONE }
            Mode.HELD -> { if (over) { mode = Mode.NONE; penDown = false }; held(e) }
            else -> when (action) {
                MotionEvent.ACTION_DOWN -> fingerLands(e)
                MotionEvent.ACTION_POINTER_DOWN -> if (mode == Mode.PAN) another(e)
                MotionEvent.ACTION_POINTER_UP -> touching.track(e, leaving = e.actionIndex)
                MotionEvent.ACTION_MOVE -> if (mode == Mode.PAN) drag(e)
                MotionEvent.ACTION_UP, MotionEvent.ACTION_CANCEL -> fingerLifts(e, done = action == MotionEvent.ACTION_UP)
            }
        }
    }

    private fun fingerLands(e: MotionEvent) {
        paper.stopFling(); cancelHold()
        tapX = e.x; tapY = e.y; tapMoved = false
        if (takes(e.x, e.y)) { mode = Mode.CARRY; return }
        velocity?.recycle(); velocity = VelocityTracker.obtain()
        mode = Mode.PAN
        touching.track(e)
        paper.postDelayed(hold, TouchRule.HOLD_MS)
        paper.postDelayed(rippleStart, TouchRule.RIPPLE_DELAY_MS)
    }

    /** A grip (CLIP-04), something still being placed (NAV-11) or an unfinished clipping is taken at once, with no hold. */
    private fun takes(x: Float, y: Float): Boolean = (placing == null && clipGestures.gripDown(x, y)) ||
        clipGestures.grabPending(paper.layer.pending, x, y) || (placing == null && clipGestures.grabLoose(x, y))

    private fun another(e: MotionEvent) {
        cancelHold()
        if (Fingers.isPen(e, e.actionIndex)) return
        tapMoved = true
        touching.track(e)
        paper.pinchBegins()
    }

    private fun drag(e: MotionEvent) {
        if (!tapMoved && TouchRule.moved(paper.context, tapX, tapY, e.x, e.y)) { tapMoved = true; cancelHold(); onFingerDrag?.invoke() }
        velocity?.addMovement(e)
        val x = touching.x; val y = touching.y; val span = touching.span
        touching.track(e)
        val ox = paper.ox
        paper.panBy(touching.x - x, touching.y - y)
        if (touching.count == 1) paper.dragged(touching.x - x, touching.y - y, ((ox - paper.ox) * paper.pxPerMm).toFloat())
        if (span > 0f && touching.span > 0f) paper.zoomBy(touching.span / span, touching.x, touching.y)
    }

    private fun fingerLifts(e: MotionEvent, done: Boolean) {
        cancelHold()
        if (mode == Mode.PAN && done) {
            if (!tapMoved) tap(e.x, e.y)
            else if (touching.count <= 1) velocity?.let { it.addMovement(e); it.computeCurrentVelocity(1000); if (!paper.letGo(it.xVelocity)) paper.fling(it.xVelocity, it.yVelocity) }
            else paper.letGo(0f)
        } else if (!done) paper.stopFling()
        dropVelocity()
        mode = Mode.NONE
        // Let go of the pinch's tile level a moment later, so a quick re-pinch keeps its tiles.
        if (paper.gestureLevel != null) paper.postDelayed({ if (mode != Mode.PAN) paper.pinchEnds() }, PINCH_REST_MS)
    }

    private fun tap(x: Float, y: Float) {
        if (placing == null) {
            if (clipGestures.tapLoose(x, y)) return
            onTapElsewhere?.invoke()
        }
        if (layDown(x, y, inMargin = false)) return
        if (placing == null && fingerLetters?.invoke(x, y, false) == true) return
        if (!tapPaper(x, y)) onTap?.invoke()
    }

    private val hold = Runnable {
        paper.stopRipple()
        if (mode != Mode.PAN || tapMoved || touching.count > 1) return@Runnable
        // What lies over the paper is held before the paper itself: its menu, and a loose one lifts (OBJECT-09).
        if (placing == null && clipGestures.hold(tapX, tapY) != null) { mode = Mode.CARRY; dropVelocity(); return@Runnable }
        if (canHold(tapX, tapY)) onTapElsewhere?.invoke()
        if (holdPaper(tapX, tapY, byPen = false)) { mode = Mode.HELD; dropVelocity(); buzz() }
    }
    private val rippleStart = Runnable {
        if (mode == Mode.PAN && !tapMoved && touching.count <= 1 && canHold(tapX, tapY)) {
            paper.startRipple(tapX, tapY, TouchRule.HOLD_MS - TouchRule.RIPPLE_DELAY_MS); clipGestures.resting(tapX, tapY)
        }
    }

    /** Whatever a resting finger was about to hold is left alone. */
    protected open fun cancelHold() { paper.removeCallbacks(hold); paper.removeCallbacks(rippleStart); paper.stopRipple() }
    private fun dropVelocity() { velocity?.recycle(); velocity = null }
    private fun buzz() { paper.performHapticFeedback(HapticFeedbackConstants.LONG_PRESS) }

    // ---- Palms (CTRL-04) ----

    /** True while the stylus hovers over the screen. */
    private var penHovering = false

    /** A contact while the pen hovers or just lifted, or one wider than a fingertip, is a palm. */
    protected fun isPalm(e: MotionEvent): Boolean {
        val now = SystemClock.uptimeMillis()
        val wideMm = e.getTouchMajor(0) / (paper.resources.displayMetrics.xdpi / 25.4)
        return PalmRule.isPalm(now, lastPenAt, penHovering && now - lastPenAt < HOVER_MS, wideMm)
    }

    /** Hover events from the ink view: the pen near the glass counts as pen activity. */
    fun onHover(e: MotionEvent): Boolean {
        if (!Fingers.isPen(e, 0)) return false
        when (e.actionMasked) {
            MotionEvent.ACTION_HOVER_ENTER, MotionEvent.ACTION_HOVER_MOVE -> {
                penHovering = true; lastPenAt = SystemClock.uptimeMillis()
                // The pen coming near turns a finger already resting there into a palm.
                cancelHold()
            }
            MotionEvent.ACTION_HOVER_EXIT -> { penHovering = false; lastPenAt = SystemClock.uptimeMillis() }
        }
        return false
    }

    // ---- Closing ----

    /** Drops what is carried without laying it down (the book closes). */
    fun cancelLift() { clipGestures.cancel(); if (mode == Mode.CARRY) mode = Mode.IGNORE; cancelHold() }

    /** The book closed. */
    fun release() = writer.release()

    private companion object {
        /** A pen last seen hovering this long ago may have left without saying so. */
        const val HOVER_MS = 3_000L
        const val PINCH_REST_MS = 150L
    }
}
