package app.gumpaper.app.study

import android.graphics.Matrix
import android.graphics.Path
import android.graphics.RectF
import android.os.SystemClock
import android.view.HapticFeedbackConstants
import android.view.MotionEvent
import android.view.VelocityTracker
import android.view.View
import androidx.ink.authoring.InProgressStrokesView
import app.gumpaper.app.Ui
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
import app.gumpaper.core.model.Annotation
import app.gumpaper.core.model.Mark
import app.gumpaper.core.model.Surface
import app.gumpaper.core.model.SurfaceKind
import app.gumpaper.core.notes.NoteFocus
import app.gumpaper.core.tiles.TileGrid
import app.gumpaper.ink.Brushes
import app.gumpaper.store.Document
import kotlin.math.abs
import kotlin.math.hypot

/**
 * Input roles on the study page (CTRL-03, WU-09, WU-10): the stylus writes or erases and never
 * pans; one finger pans, two fingers pan and zoom; fingers are ignored while the stylus is near
 * or just lifted (palm rejection). The stylus goes through [PenWriter], the same pipeline for the
 * page, its margin sections and (later) the bag: only the target differs.
 */
class StudyInput(
    private val view: StudyView,
    private val ipv: InProgressStrokesView,
    private val doc: Document,
    private val workspace: Id,
) : View.OnTouchListener {

    enum class Tool { PEN, ERASER }

    var tool = Tool.PEN
    /** The pen's brush and its stored style id. */
    var pen: Pen? = null
    /** Eraser radius in screen pixels (the prototype's fine eraser). */
    var eraserRadiusPx = 9f
    var onEdited: (() -> Unit)? = null
    /** One finger has begun to pan the paper (CTRL-05). */
    var onFingerDrag: (() -> Unit)? = null
    /** The magic margin right of the divider; gestures that start there go to it. */
    var margin: MarginView? = null
    /** Screen x (in this view) where the margin starts. */
    var marginLeft = Float.MAX_VALUE
    /** A finger tap on a note label in the Bible (MARGIN-12). */
    var onLabelTap: ((Id) -> Unit)? = null
    /** CLIP-08: a backlink tapped: go to its clipping. */
    var onBacklinkTap: ((Id) -> Unit)? = null

    /**
     * A finger held still on the Bible (owner, 2026-12-19): given the view point, shows what a
     * footnote marker or cross-reference letter there stands for and returns true, or false when
     * no marker is there.
     */
    var onHold: ((Float, Float) -> Boolean)? = null
    /**
     * XREF-01: whether a finger held at a view point would open something (a verse, a marker or a
     * clipping), so the ripple shows only where a long-press means something.
     */
    var canHold: ((Float, Float) -> Boolean)? = null
    /**
     * XREF-05: a pending clipping is waiting to be laid down. A finger tap on study paper calls
     * this with the point (Bible-panel coordinates, or margin coordinates when [inMargin]) and
     * places it when it returns true; the tap then does nothing else.
     */
    var placing: ((x: Float, y: Float, inMargin: Boolean) -> Boolean)? = null
    /** Lays down something new still being placed (the pen landing). */
    var onPlace: (() -> Unit)? = null
    private var held = false

    /** Holding, carrying, twisting and resizing clippings on the page: the same gestures as in the margin and notebooks. */
    val clipGestures = ClipGestures(view.clipHost)
    /**
     * The pen lands on study paper. [onLoose] when it landed on an unfinished clipping, which takes no
     * ink; anywhere else that clipping is finished first, and the stroke goes on (CLIP-14).
     */
    var onPenLands: ((onLoose: Boolean) -> Unit)? = null
    /** A finger tapped or held the page beside any unfinished clipping, whatever else the tap does. */
    var onTapElsewhere: (() -> Unit)? = null
    /** A finger tap that did nothing else on the page (closes a clipping's menu). */
    var onTap: (() -> Unit)? = null

    private val hold = Runnable {
        view.stopRipple()
        if (mode != Mode.PAN || tapMoved || fingerIds.size > 1) return@Runnable
        // A clipping lies over the verses: holding it is the clipping's (its menu; a loose one lifts).
        if (placing == null && clipGestures.hold(tapX, tapY) != null) {
            if (clipGestures.carrying) { mode = Mode.CARRY; velocity?.recycle(); velocity = null } else held = true
            return@Runnable
        }
        if (canHold?.invoke(tapX, tapY) == true) onTapElsewhere?.invoke()
        if (onHold?.invoke(tapX, tapY) == true) {
            held = true
            view.performHapticFeedback(HapticFeedbackConstants.LONG_PRESS)
        }
    }
    private val rippleStart = Runnable {
        if (mode == Mode.PAN && !tapMoved && fingerIds.size <= 1 && canHold?.invoke(tapX, tapY) == true) { view.startRipple(tapX, tapY, HOLD_MS - RIPPLE_DELAY_MS); clipGestures.resting(tapX, tapY) }
    }
    private var marginDownX = 0f; private var marginDownY = 0f; private var marginMoved = false
    /** Screen x span of the divider: touches there pass through to it. */
    var dividerSpan: ClosedFloatingPointRange<Float>? = null
    private var inMargin = false
    private var tapX = 0f; private var tapY = 0f; private var tapMoved = false

    /** Writing in a margin section focuses its note (ANNO-13); the depth grows the section live (MARGIN-09). */
    var onSectionWriting: ((MarginView.Section, Double?) -> Unit)? = null

    /** Which note new marks join (Section 6). */
    var notes: NoteFocus? = null

    /** The pen is down, writing or erasing: anything that can wait should. */
    val penBusy get() = mode == Mode.PEN

    private enum class Mode { NONE, PEN, PAN, IGNORE, CARRY, ARRANGE }
    private var mode = Mode.NONE
    private var lastStylusAt = 0L

    // Finger pan and zoom.
    private var fingerIds = IntArray(0)
    private var lastCx = 0f; private var lastCy = 0f; private var lastSpan = 0f
    private var velocity: VelocityTracker? = null

    /** The one stylus pipeline shared by the page and the margin (and the bag's Decorate mode). */
    private val writer = PenWriter(ipv, doc, workspace) { view.style(it) }

    /** Laying tape while a roll is in hand. */
    val tape = TapePull(doc, workspace)
    /** Beginning lettering while a style is in hand. */
    val letters = LetterPen()
    /** A finger tapped with a lettering style in hand: at view (x, y), in the margin or not; true when typing began there. */
    var fingerLetters: ((Float, Float, Boolean) -> Boolean)? = null
    private val slop get() = Ui.dp(view.context, 10f)

    private fun isStylus(e: MotionEvent, i: Int) = e.getToolType(i).let { it == MotionEvent.TOOL_TYPE_STYLUS || it == MotionEvent.TOOL_TYPE_ERASER }

    override fun onTouch(v: View, e: MotionEvent): Boolean {
        if (e.actionMasked == MotionEvent.ACTION_DOWN && dividerSpan?.contains(e.x) == true) return false
        if (mode == Mode.ARRANGE || (arranging && e.actionMasked == MotionEvent.ACTION_DOWN && isStylus(e, 0))) return arrange(e)
        if (mode == Mode.PEN || (mode == Mode.IGNORE && penPointer >= 0)) return stylus(v, e)
        if (e.actionMasked == MotionEvent.ACTION_DOWN && isStylus(e, 0)) return stylus(v, e)
        if (e.actionMasked == MotionEvent.ACTION_DOWN) inMargin = margin != null && e.x >= marginLeft && e.x < marginRight
        if (inMargin) {
            e.offsetLocation(-marginLeft, 0f)
            try {
                val place = placing ?: fingerLetters
                if (place != null) when (e.actionMasked) {
                    MotionEvent.ACTION_DOWN -> { marginDownX = e.x; marginDownY = e.y; marginMoved = false }
                    MotionEvent.ACTION_POINTER_DOWN -> marginMoved = true
                    MotionEvent.ACTION_MOVE -> if (abs(e.x - marginDownX) + abs(e.y - marginDownY) > TAP_SLOP) marginMoved = true
                    MotionEvent.ACTION_UP -> if (!marginMoved && !margin!!.clipGestures.carrying && place(e.x, e.y, true)) {
                        // Laid down: the margin sees a cancelled gesture, not a tap (no focus change).
                        e.action = MotionEvent.ACTION_CANCEL; margin!!.touch(e); return true
                    }
                }
                margin!!.touch(e)
            } finally { e.offsetLocation(marginLeft, 0f) }
            return true
        }
        // The Bible panel sits right of the margin for left-handed use (CTRL-02): fingers work in its coordinates.
        val bx = view.left.toFloat()
        if (bx == 0f) return finger(e)
        e.offsetLocation(-bx, 0f)
        try { return finger(e) } finally { e.offsetLocation(bx, 0f) }
    }

    /** Right edge of the margin panel in ink-view pixels (the screen edge for right-handed use). */
    var marginRight = Float.MAX_VALUE

    private var penPointer = -1

    // ---- The tweezers (OBJECT-06) ----

    /** The tweezers are in hand: the stylus takes hold of things at once and leaves no ink. */
    var arranging = false
    private var tweezing: ClipGestures? = null
    private var tweezeX = 0f

    private fun arrange(e: MotionEvent): Boolean {
        lastStylusAt = SystemClock.uptimeMillis()
        val m = margin
        if (e.actionMasked == MotionEvent.ACTION_DOWN) {
            view.stopFling()
            penPointer = e.getPointerId(0)
            val over = m != null && e.x >= marginLeft && e.x < marginRight
            tweezing = if (over) m!!.clipGestures else clipGestures
            tweezeX = if (over) marginLeft else view.left.toFloat()
        }
        val g = tweezing ?: return true
        e.offsetLocation(-tweezeX, 0f)
        try {
            if (e.actionMasked == MotionEvent.ACTION_DOWN) {
                val here = if (g === clipGestures) view.layer else m!!.layer
                if (g.penDown(here.pending, e.x, e.y)) mode = Mode.ARRANGE
                else {
                    onTapElsewhere?.invoke()
                    // Bare paper: lays down or brings over what is being placed, or lets go of what is selected.
                    if (placing?.invoke(e.x, e.y, here !== view.layer) != true) onTap?.invoke()
                    mode = Mode.IGNORE
                }
            } else {
                g.touch(e)
                if (!g.carrying) { mode = Mode.NONE; penPointer = -1 }
            }
        } finally { e.offsetLocation(tweezeX, 0f) }
        return true
    }

    // ---- Stylus: one pipeline, two kinds of target ----

    private fun stylus(v: View, e: MotionEvent): Boolean {
        lastStylusAt = SystemClock.uptimeMillis()
        when (e.actionMasked) {
            MotionEvent.ACTION_DOWN -> {
                view.stopFling()
                penPointer = e.getPointerId(0)
                // The pen lands while something new is still being placed: it is laid down first.
                if (view.layer.pending != null || margin?.layer?.pending != null) { onPlace?.invoke(); mode = Mode.IGNORE; return true }
                val erasing = tool == Tool.ERASER || e.getToolType(0) == MotionEvent.TOOL_TYPE_ERASER ||
                    (e.buttonState and MotionEvent.BUTTON_STYLUS_PRIMARY) != 0
                val m = margin
                val inMarginPen = m != null && e.x >= marginLeft && e.x < marginRight
                val loose = (if (inMarginPen) m!!.clipGestures.looseAt(e.x - marginLeft, e.y) else clipGestures.looseAt(e.x - view.left, e.y)) != null
                onPenLands?.invoke(loose)
                if (loose) { mode = Mode.IGNORE; return true }
                val t: WriteTarget? = if (inMarginPen) {
                    // Ruled lines and the clipping take no ink; only a section's writing area does.
                    m!!.writableAt(e.x - marginLeft, e.y)?.let { SectionTarget(m, it) }
                } else if (view.surface != null && view.layout != null) PageTarget(e.x, e.y) else null
                if (t != null && !erasing && tape.roll != null) {
                    onTap?.invoke()
                    tape.down(t, if (t is SectionTarget) t.m.layer else view.layer, e.x, e.y); mode = Mode.PEN
                    (t as? SectionTarget)?.let { onSectionWriting?.invoke(it.sec, null) }
                    return true
                }
                if (t != null && !erasing && letters.style != null) { onTap?.invoke(); letters.down(t, if (t is SectionTarget) t.m.layer else view.layer, e.x, e.y); mode = Mode.PEN; return true }
                if (t == null || !writer.down(v, e, t, pen, erasing, eraserRadiusPx)) { mode = Mode.IGNORE; return true }
                mode = Mode.PEN
                if (!erasing) (t as? SectionTarget)?.let { onSectionWriting?.invoke(it.sec, null) }
            }
            MotionEvent.ACTION_MOVE -> if (mode == Mode.PEN) { if (tape.pulling) tape.move(view, e.x, e.y) else if (letters.busy) letters.move(e.x, e.y, slop) else writer.move(e) }
            MotionEvent.ACTION_UP, MotionEvent.ACTION_CANCEL -> {
                if (mode == Mode.PEN) { if (tape.pulling) tape.up(view, e.x, e.y, lay = e.actionMasked == MotionEvent.ACTION_UP) else if (letters.busy) letters.up(e.x, e.y, slop, begin = e.actionMasked == MotionEvent.ACTION_UP) else writer.up(e) }
                mode = Mode.NONE; penPointer = -1
            }
        }
        return true
    }

    /** The bound scroll in the Bible panel: the whole page, but never under the margin. */
    private inner class PageTarget(downX: Float, downY: Float) : WriteTarget() {
        override val surface = view.surface!!
        /** The stroke starts on something lying there: it is that thing's own ink, not a note's (OBJECT-01). */
        private val onClip = view.toSurface(downX - view.left, downY).let { (x, y) -> view.layer.covers(surface, x, y) }
        override val live get() = view.live
        override val pxPerMm get() = view.pxPerMm
        override fun viewToSurface() = view.screenToSurface().apply { preTranslate(-view.left.toFloat(), 0f) }
        override fun stack(erasing: Boolean): SurfaceStack {
            val l = view.layout!!
            val page = MmRect(0.0, 0.0, l.widthMm, l.heightMm)
            // Only what is in the Bible panel, on the page or hanging off it: a stroke never runs on under the margin.
            val panel = Region.rect(MmRect(view.ox, -1e9, view.ox + view.width / view.pxPerMm, 1e9))
            // ENG-15: a shaped surface takes ink only inside its outline (bound scrolls are rectangles).
            return SurfaceStack(view.layer.stack(surface, erasing = erasing) + SurfaceStack.Layer(SurfacePlacement(surface, Placement2D.at(0.0, 0.0), Region.rect(page) and view.outline?.let(Region::outline))), within = panel)
        }
        override val paper get() = view.layout!!.let { MmRect(0.0, 0.0, it.widthMm, it.heightMm) }
        override fun newMark(action: Id, pen: Pen): Pair<Mark, List<Op>> {
            if (onClip) return Mark(Id.new(), action, pen.styleId, keepsake = pen.keepsake) to emptyList()
            // ANNO-05, ANNO-11: the mark joins the focused note, or creates the armed one.
            val target = notes?.targetForNewMark() ?: NoteFocus.Target.Standalone
            val newNote = if (target == NoteFocus.Target.CreateNote) newNote(Brushes.argb(pen.style)) else null
            val noteId = newNote?.first?.id ?: (target as? NoteFocus.Target.Join)?.note
            return Mark(Id.new(), action, pen.styleId, annotation = noteId, keepsake = pen.keepsake) to listOfNotNull(newNote?.let { (a, sec) -> Op.AddAnnotation(a, sec) })
        }
        override fun edited() { statsFromWriter(); onEdited?.invoke() }
        override fun eraserCursor(at: Triple<Float, Float, Float>?) { view.eraser = at?.let { Triple(it.first - view.left, it.second, it.third) }; statsFromWriter(); view.invalidate() }
        // The page and what hangs off it within the Bible panel, as stack() allows: wet ink never shows over the margin.
        override fun wetArea(): Path {
            val l = view.layout!!
            val inv = Matrix().also { viewToSurface().invert(it) }
            val r = RectF(0f, 0f, l.widthMm.toFloat(), l.heightMm.toFloat()).also { inv.mapRect(it) }
            val panel = RectF(view.left.toFloat(), view.top.toFloat(), view.right.toFloat(), view.bottom.toFloat())
            if (!r.intersect(panel)) r.setEmpty()
            val over = Path().also { view.layer.addHanging(it, surface, view.pxPerMm) }
            return Path().apply {
                addRect(r, Path.Direction.CW)
                if (!over.isEmpty) { over.offset(panel.left, panel.top); op(over, Path.Op.UNION); op(Path().apply { addRect(panel, Path.Direction.CW) }, Path.Op.INTERSECT) }
            }
        }
    }

    /** A margin section's writing area, on the section's own surface (MARGIN-10). */
    private inner class SectionTarget(val m: MarginView, val sec: MarginView.Section) : WriteTarget() {
        override val surface = sec.note.section
        override val live get() = m.live
        override val pxPerMm get() = m.pxPerMm
        override fun viewToSurface() = m.viewToSection(sec, marginLeft)
        override val paper get() = MmRect(0.0, 0.0, m.widthFrom(sec, 0.0), 1e9)
        // Nothing crosses the ruled line or the vertical rule: the writable area starts at the origin.
        override fun stack(erasing: Boolean) = SurfaceStack(m.layer.stack(surface, erasing = erasing) + SurfaceStack.Layer(SurfacePlacement(surface, Placement2D.at(0.0, 0.0), Region.rect(MmRect(0.0, 0.0, 100_000.0, 100_000.0)))))
        // Writing deeper grows the section live (MARGIN-09).
        override fun moved(vx: Float, vy: Float) { onSectionWriting?.invoke(sec, m.scrollY + vy / m.pxPerMm - sec.originY) }
        override fun edited() { statsFromWriter(); onEdited?.invoke() }
        override fun eraserCursor(at: Triple<Float, Float, Float>?) { m.eraser = at?.let { Triple(it.first - marginLeft, it.second, it.third) }; m.invalidate() }
        // The writing area right of the vertical rule, or under the clipping when it sits above
        // (the section grows downwards while writing, so the bottom stays open).
        override fun wetArea() = Path().apply {
            addRect(marginLeft + maxOf(0f, m.screenX(sec.originX)), maxOf(0f, m.screenY(sec.originY)), minOf(marginRight, marginLeft + m.width), 1e6f, Path.Direction.CW)
        }
    }

    private fun statsFromWriter() {
        view.stats.lastCommitMs = writer.lastCommitMs; view.stats.lastHandOffMs = writer.lastHandOffMs
        view.stats.lastSweepMs = writer.lastSweepMs; view.stats.maxSweepMs = writer.maxSweepMs
    }

    /** A new note on the scroll on screen with its (still empty) margin section, coloured like the tool (LABEL-02). */
    private fun newNote(argb: Int): Pair<Annotation, Surface> {
        val now = System.currentTimeMillis()
        val scroll = view.surface!!
        val section = Surface(Id.new(now), workspace, SurfaceKind.MARGIN_SECTION,
            parent = scroll, orderKey = "", size = null, createdAt = now, modifiedAt = now)
        return Annotation(Id.new(now), workspace, scroll, section.id, null, argb or 0xFF000000.toInt(), now) to section
    }

    // ---- Fingers ----

    private fun finger(e: MotionEvent): Boolean {
        val now = SystemClock.uptimeMillis()
        val action = e.actionMasked
        // CTRL-04: a contact while the pen hovers or just lifted, or one wider than a fingertip, is a palm.
        if (action == MotionEvent.ACTION_DOWN && PalmRule.isPalm(now, lastStylusAt, penHovering && now - lastStylusAt < 3_000, contactMm(e, 0))) { mode = Mode.IGNORE; return true }
        if (mode == Mode.IGNORE) {
            if (action == MotionEvent.ACTION_UP || action == MotionEvent.ACTION_CANCEL) mode = Mode.NONE
            return true
        }
        if (mode == Mode.CARRY) {
            clipGestures.touch(e)
            if (!clipGestures.carrying) mode = Mode.NONE
            return true
        }
        // The selected clipping's grip resizes it (CLIP-04).
        if (action == MotionEvent.ACTION_DOWN && placing == null && clipGestures.gripDown(e.x, e.y)) { view.stopFling(); mode = Mode.CARRY; return true }
        // Something new still being placed moves at once, with no long press (NAV-11).
        if (action == MotionEvent.ACTION_DOWN && (clipGestures.grabPending(view.layer.pending, e.x, e.y) || (placing == null && clipGestures.grabLoose(e.x, e.y)))) { view.stopFling(); mode = Mode.CARRY; return true }
        when (action) {
            MotionEvent.ACTION_DOWN -> {
                view.stopFling()
                tapX = e.x; tapY = e.y; tapMoved = false; held = false
                view.removeCallbacks(hold); view.removeCallbacks(rippleStart)
                // XREF-01: about half a second, with a ripple from a moment in.
                view.postDelayed(hold, HOLD_MS)
                view.postDelayed(rippleStart, RIPPLE_DELAY_MS)
                velocity?.recycle(); velocity = VelocityTracker.obtain()
                mode = Mode.PAN
                baseline(e, -1)
            }
            MotionEvent.ACTION_POINTER_DOWN -> {
                view.removeCallbacks(hold); view.removeCallbacks(rippleStart); view.stopRipple()
                if (isStylus(e, e.actionIndex)) return true
                baseline(e, -1)
                view.gestureLevel = TileGrid.levelFor(view.pxPerMm.toDouble())
            }
            MotionEvent.ACTION_POINTER_UP -> baseline(e, e.actionIndex)
            MotionEvent.ACTION_MOVE -> if (mode == Mode.PAN) {
                if (!tapMoved && !held && e.pointerCount == 1 && abs(e.x - tapX) + abs(e.y - tapY) > TAP_SLOP) onFingerDrag?.invoke()
                if (abs(e.x - tapX) + abs(e.y - tapY) > TAP_SLOP || e.pointerCount > 1) { tapMoved = true; view.removeCallbacks(hold); view.removeCallbacks(rippleStart); view.stopRipple() }
                // A held marker's slip is showing: the page stays put under it.
                if (held) return true
                velocity?.addMovement(e)
                val (cx, cy, span) = centroid(e, -1)
                view.panBy(cx - lastCx, cy - lastCy)
                if (fingerIds.size >= 2 && lastSpan > 0f && span > 0f) view.zoomBy(span / lastSpan, cx, cy)
                lastCx = cx; lastCy = cy; lastSpan = span
            }
            MotionEvent.ACTION_UP, MotionEvent.ACTION_CANCEL -> {
                view.removeCallbacks(hold); view.removeCallbacks(rippleStart); view.stopRipple()
                if (held) { held = false; mode = Mode.NONE; velocity?.recycle(); velocity = null; return true }
                if (mode == Mode.PAN && action == MotionEvent.ACTION_UP && !tapMoved && placing == null) {
                    if (clipGestures.tapLoose(e.x, e.y)) { mode = Mode.NONE; velocity?.recycle(); velocity = null; return true }
                    onTapElsewhere?.invoke()
                }
                if (mode == Mode.PAN && action == MotionEvent.ACTION_UP && !tapMoved && (placing ?: fingerLetters)?.invoke(e.x, e.y, false) == true) {
                    mode = Mode.NONE; velocity?.recycle(); velocity = null; return true
                }
                if (mode == Mode.PAN && action == MotionEvent.ACTION_UP && !tapMoved) {
                    view.backlinkAt(e.x, e.y)?.let { clip ->
                        onBacklinkTap?.invoke(clip)
                        mode = Mode.NONE; velocity?.recycle(); velocity = null; return true
                    }
                    if (view.onLabel(e.x, e.y)) {
                        view.tapLabel(e.x, e.y)?.let { note -> onLabelTap?.invoke(note) }
                        mode = Mode.NONE; velocity?.recycle(); velocity = null; return true
                    }
                    view.spreadY = null
                    onTap?.invoke()
                }
                if (mode == Mode.PAN && action == MotionEvent.ACTION_UP && fingerIds.size <= 1) {
                    velocity?.let { it.addMovement(e); it.computeCurrentVelocity(1000); view.fling(it.xVelocity, it.yVelocity) }
                }
                velocity?.recycle(); velocity = null
                mode = Mode.NONE
                // Let go of the pinch's tile level a moment later, so a quick re-pinch keeps its tiles.
                if (view.gestureLevel != null) view.postDelayed({ if (mode != Mode.PAN) { view.gestureLevel = null; view.invalidate() } }, 150)
            }
        }
        return true
    }

    private fun baseline(e: MotionEvent, leaving: Int) {
        val (cx, cy, span) = centroid(e, leaving)
        lastCx = cx; lastCy = cy; lastSpan = span
    }

    /** Centre and spread of the finger pointers, leaving out [leaving] (a pointer going up). */
    private fun centroid(e: MotionEvent, leaving: Int): Triple<Float, Float, Float> {
        var sx = 0f; var sy = 0f; var n = 0
        val ids = ArrayList<Int>()
        for (i in 0 until e.pointerCount) if (i != leaving && !isStylus(e, i)) { sx += e.getX(i); sy += e.getY(i); n++; ids += e.getPointerId(i) }
        fingerIds = ids.toIntArray()
        if (n == 0) return Triple(lastCx, lastCy, 0f)
        val cx = sx / n; val cy = sy / n
        var span = 0f
        if (n >= 2) for (i in 0 until e.pointerCount) if (i != leaving && !isStylus(e, i)) span += hypot(e.getX(i) - cx, e.getY(i) - cy)
        return Triple(cx, cy, if (n >= 2) span / n else 0f)
    }

    /** True while the stylus hovers over the screen (CTRL-04). */
    private var penHovering = false

    /** Hover events from the ink view: the pen near the glass counts as pen activity. */
    fun onHover(e: MotionEvent): Boolean {
        if (!isStylus(e, 0)) return false
        when (e.actionMasked) {
            MotionEvent.ACTION_HOVER_ENTER, MotionEvent.ACTION_HOVER_MOVE -> {
                penHovering = true; lastStylusAt = SystemClock.uptimeMillis()
                // CTRL-04: the pen coming near turns a finger already resting there into a palm.
                if (mode == Mode.PAN && !held) { view.removeCallbacks(hold); view.removeCallbacks(rippleStart); view.stopRipple() }
            }
            MotionEvent.ACTION_HOVER_EXIT -> { penHovering = false; lastStylusAt = SystemClock.uptimeMillis() }
        }
        return false
    }

    /** The contact's long axis in millimetres (0 when the screen doesn't report it). */
    private fun contactMm(e: MotionEvent, i: Int): Double {
        val major = e.getTouchMajor(i)
        if (major <= 0f) return 0.0
        return major / (view.resources.displayMetrics.xdpi / 25.4)
    }

    private companion object {
        const val TAP_SLOP = 18f
        /** XREF-01: "about half a second", the same for markers, verses and clippings. */
        const val HOLD_MS = 500L
        const val RIPPLE_DELAY_MS = 110L
    }
}
