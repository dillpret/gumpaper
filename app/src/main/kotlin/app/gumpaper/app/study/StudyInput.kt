package app.gumpaper.app.study

import android.os.SystemClock
import android.view.MotionEvent
import android.view.VelocityTracker
import android.view.View
import androidx.ink.authoring.InProgressStrokeId
import androidx.ink.authoring.InProgressStrokesFinishedListener
import androidx.ink.authoring.InProgressStrokesView
import androidx.ink.strokes.Stroke
import androidx.input.motionprediction.MotionEventPredictor
import app.gumpaper.core.Id
import app.gumpaper.core.MmRect
import app.gumpaper.core.edit.Edit
import app.gumpaper.core.edit.Op
import app.gumpaper.core.ink.EraseSession
import app.gumpaper.core.ink.Placement2D
import app.gumpaper.core.ink.Region
import app.gumpaper.core.ink.StrokeSplitter
import app.gumpaper.core.ink.SurfacePlacement
import app.gumpaper.core.ink.SurfaceStack
import app.gumpaper.core.model.BrushStyle
import app.gumpaper.core.model.Mark
import app.gumpaper.ink.Brushes
import app.gumpaper.ink.Strokes
import app.gumpaper.store.Document
import kotlin.math.abs
import kotlin.math.hypot

/**
 * Input roles on the study page (CTRL-03, WU-09, WU-10): the stylus writes or erases and never
 * pans; one finger pans, two fingers pan and zoom; fingers are ignored while the stylus is near
 * or just lifted (palm rejection). Live ink is Jetpack Ink's wet layer; a finished stroke stays
 * wet until the tiles beneath show it, so nothing flashes.
 */
class StudyInput(
    private val view: StudyView,
    private val ipv: InProgressStrokesView,
    private val doc: Document,
    private val workspace: Id,
) : View.OnTouchListener, InProgressStrokesFinishedListener {

    enum class Tool { PEN, ERASER }

    var tool = Tool.PEN
    /** The pen's brush and its stored style id. */
    var pen: Pair<BrushStyle, Id>? = null
    /** Eraser radius in screen pixels (the prototype's fine eraser). */
    var eraserRadiusPx = 9f
    var onEdited: (() -> Unit)? = null
    /** The magic margin right of the divider; gestures that start there go to it. */
    var margin: MarginView? = null
    /** Screen x (in this view) where the margin starts. */
    var marginLeft = Float.MAX_VALUE
    /** A finger tap on a note label in the Bible (MARGIN-12). */
    var onLabelTap: ((Id) -> Unit)? = null

    /**
     * A finger held still on the Bible (owner, 2026-12-19): given the view point, shows what a
     * footnote marker or cross-reference letter there stands for and returns true, or false when
     * no marker is there.
     */
    var onHold: ((Float, Float) -> Boolean)? = null
    private var held = false
    private val hold = Runnable {
        if (mode == Mode.PAN && !tapMoved && fingerIds.size <= 1 && onHold?.invoke(tapX, tapY) == true) {
            held = true
            view.performHapticFeedback(android.view.HapticFeedbackConstants.LONG_PRESS)
        }
    }
    /** Screen x span of the divider: touches there pass through to it. */
    var dividerSpan: ClosedFloatingPointRange<Float>? = null
    private var inMargin = false
    private var tapX = 0f; private var tapY = 0f; private var tapMoved = false

    /** Writing in a margin section focuses its note (ANNO-13); the depth grows the section live (MARGIN-09). */
    var onSectionWriting: ((MarginView.Section, Double?) -> Unit)? = null
    private val strokeSection = HashMap<InProgressStrokeId, MarginView.Section>()
    private var penSection: MarginView.Section? = null

    /** Which note new marks join (Section 6). */
    var notes: app.gumpaper.core.notes.NoteFocus? = null

    private enum class Mode { NONE, INK, ERASE, PAN, IGNORE, MARGIN_INK, MARGIN_ERASE }
    private var mode = Mode.NONE
    private var penPointer = -1
    private var strokeId: InProgressStrokeId? = null
    private val strokeStyle = HashMap<InProgressStrokeId, Pair<BrushStyle, Id>>()
    /** Finished strokes' page-drawn wet ink (WetInk), dropped when their dry ink draws. */
    private val wetOf = HashMap<InProgressStrokeId, WetInk>()
    private val predictor = MotionEventPredictor.newInstance(ipv)
    private var lastStylusAt = 0L

    // Finger pan and zoom.
    private var fingerIds = IntArray(0)
    private var lastCx = 0f; private var lastCy = 0f; private var lastSpan = 0f
    private var velocity: VelocityTracker? = null

    // Erasing. Mark id -> style id of ink the eraser has seen (pieces keep their mark).
    private val markStyles = HashMap<Id, Id>()
    private var erase: EraseSession? = null
    private var lastEx = 0.0; private var lastEy = 0.0


    init {
        ipv.addFinishedStrokesListener(this)
    }

    private fun isStylus(e: MotionEvent, i: Int) = e.getToolType(i).let { it == MotionEvent.TOOL_TYPE_STYLUS || it == MotionEvent.TOOL_TYPE_ERASER }

    override fun onTouch(v: View, e: MotionEvent): Boolean {
        if (e.actionMasked == MotionEvent.ACTION_DOWN && dividerSpan?.contains(e.x) == true) return false
        if (e.actionMasked == MotionEvent.ACTION_DOWN) inMargin = margin != null && e.x >= marginLeft && e.x < marginRight
        if (inMargin) {
            if (mode == Mode.MARGIN_INK || mode == Mode.MARGIN_ERASE || (e.actionMasked == MotionEvent.ACTION_DOWN && isStylus(e, 0))) return marginPen(v, e)
            if (mode == Mode.IGNORE && penPointer >= 0) return true
            e.offsetLocation(-marginLeft, 0f)
            try { margin!!.touch(e) } finally { e.offsetLocation(marginLeft, 0f) }
            return true
        }
        if (mode == Mode.INK || mode == Mode.ERASE || (mode == Mode.IGNORE && penPointer >= 0)) return pen(v, e)
        if (e.actionMasked == MotionEvent.ACTION_DOWN && isStylus(e, 0)) return pen(v, e)
        // The Bible panel sits right of the margin for left-handed use (CTRL-02): fingers work in its coordinates.
        val bx = view.left.toFloat()
        if (bx == 0f) return finger(e)
        e.offsetLocation(-bx, 0f)
        try { return finger(e) } finally { e.offsetLocation(bx, 0f) }
    }

    /** Right edge of the margin panel in ink-view pixels (the screen edge for right-handed use). */
    var marginRight = Float.MAX_VALUE

    // ---- Stylus in the magic margin ----

    private fun marginPen(v: View, e: MotionEvent): Boolean {
        val m = margin ?: return true
        lastStylusAt = SystemClock.uptimeMillis()
        when (e.actionMasked) {
            MotionEvent.ACTION_DOWN -> {
                v.requestUnbufferedDispatch(e)
                penPointer = e.getPointerId(0)
                val sec = m.writableAt(e.x - marginLeft, e.y)
                val p = pen
                val erasing = tool == Tool.ERASER || e.getToolType(0) == MotionEvent.TOOL_TYPE_ERASER
                if (sec == null || (p == null && !erasing)) { mode = Mode.IGNORE; return true }
                if (erasing) {
                    // Erasing in a section works on the section's own surface only.
                    mode = Mode.MARGIN_ERASE
                    m.clearFresh()
                    penSection = sec
                    val area = MmRect(0.0, 0.0, 100_000.0, 100_000.0)
                    val stack = SurfaceStack(listOf(SurfaceStack.Layer(SurfacePlacement(sec.note.section, Placement2D.at(0.0, 0.0), Region.rect(area)))))
                    erase = EraseSession(stack, (eraserRadiusPx / m.pxPerMm).toDouble(),
                        { s, r -> doc.inkIn(s, r, withPreview = false).map { markStyles[it.portion.mark] = it.style; it.portion } },
                        { Brushes.reachMm(view.style(markStyles.getValue(it.mark))) }, Id::new)
                    val (x, y) = sectionPoint(m, sec, e.x, e.y); lastEx = x; lastEy = y
                    marginSweep(m, sec, e.x, e.y)
                    return true
                }
                mode = Mode.MARGIN_INK
                penSection = sec
                onSectionWriting?.invoke(sec, null)
                predictor.record(e)
                p!! // not erasing, so the pen is set (checked above)
                // Tints and pencil are drawn by the margin inside the section, under its ink, with grain.
                val byPage = WetInk.drawnByPage(p.first)
                val id = ipv.startStroke(e, penPointer, if (byPage) Brushes.invisible(p.first) else Brushes.brush(p.first), m.viewToSection(sec, marginLeft), android.graphics.Matrix())
                strokeId = id; strokeStyle[id] = p; strokeSection[id] = sec
                if (byPage) { m.startWet(sec, p.first); marginWetTo(m, e) }
            }
            MotionEvent.ACTION_MOVE -> if (mode == Mode.MARGIN_ERASE) {
                val sec = penSection ?: return true
                val idx = e.findPointerIndex(penPointer).coerceAtLeast(0)
                for (h in 0 until e.historySize) marginSweep(m, sec, e.getHistoricalX(idx, h), e.getHistoricalY(idx, h))
                marginSweep(m, sec, e.getX(idx), e.getY(idx))
            } else {
                predictor.record(e)
                val pred = predictor.predict()
                try { ipv.addToStroke(e, penPointer, strokeId!!, pred) } finally { pred?.recycle() }
                if (m.wet != null) marginWetTo(m, e)
                penSection?.let { sec ->
                    val idx = e.findPointerIndex(penPointer).coerceAtLeast(0)
                    val depth = m.scrollY + e.getY(idx) / m.pxPerMm - sec.originY
                    onSectionWriting?.invoke(sec, depth)
                }
            }
            MotionEvent.ACTION_UP, MotionEvent.ACTION_CANCEL -> {
                val canceled = e.actionMasked == MotionEvent.ACTION_CANCEL || (e.flags and MotionEvent.FLAG_CANCELED) != 0
                if (mode == Mode.MARGIN_ERASE) {
                    val op = erase?.finish()
                    erase = null; m.eraser = null; m.invalidate()
                    if (op != null && !canceled) { doc.perform(Edit(Id.new(), workspace, listOf(op))); doc.clearPreview(redraw = false); onEdited?.invoke() }
                    else doc.clearPreview(redraw = true)
                } else {
                    strokeId?.let { if (canceled) { ipv.cancelStroke(it, e); strokeStyle.remove(it); strokeSection.remove(it); m.endWet() } else { if (m.wet != null) { marginWetTo(m, e); m.releaseWet()?.let { w -> wetOf[it] = w } }; ipv.finishStroke(e, penPointer, it) } }
                }
                mode = Mode.NONE; penPointer = -1; strokeId = null; penSection = null
            }
        }
        return true
    }

    private fun sectionPoint(m: MarginView, sec: MarginView.Section, x: Float, y: Float): Pair<Double, Double> =
        (m.ox + (x - marginLeft) / m.pxPerMm - sec.originX) to (m.scrollY + y / m.pxPerMm - sec.originY)

    private fun marginSweep(m: MarginView, sec: MarginView.Section, sx: Float, sy: Float) {
        val session = erase ?: return
        val (x, y) = sectionPoint(m, sec, sx, sy)
        if (session.sweep(lastEx, lastEy, x, y)) doc.showPreview(session.removedSoFar, session.addedSoFar) { markStyles.getValue(it.mark) }
        lastEx = x; lastEy = y
        m.eraser = Triple(sx - marginLeft, sy, eraserRadiusPx)
        m.invalidate()
    }

    /** Commits a stroke written in a section to the section's own surface (MARGIN-10). */
    private fun commitToSection(id: InProgressStrokeId, stroke: Stroke, p: Pair<BrushStyle, Id>, sec: MarginView.Section) {
        val input = Strokes.committedInput(stroke.inputs) { x, y -> x.toDouble() to y.toDouble() }
        val mark = Mark(Id.new(), Id.new(), p.second)
        // Nothing crosses the ruled line or the vertical rule: the writable area starts at the origin.
        val area = MmRect(0.0, 0.0, 100_000.0, 100_000.0)
        val stack = SurfaceStack(listOf(SurfaceStack.Layer(SurfacePlacement(sec.note.section, Placement2D.at(0.0, 0.0), Region.rect(area)))))
        val portions = StrokeSplitter.split(stack, input, mark.id, Brushes.reachMm(p.first), Id::new)
        val wetNow = wetOf.remove(id)
        if (portions.isEmpty()) { ipv.removeFinishedStrokes(setOf(id)); margin?.dropWet(wetNow); return }
        doc.perform(Edit(mark.action, workspace, listOf(Op.AddMark(mark, portions))))
        onEdited?.invoke()
        // The margin draws the new ink itself until its section is rebuilt with it (the rebuild
        // waits a moment, and the ink used to blink out in between, owner 2026-12-19); the wet
        // stroke goes in the same frame the dry ink first draws.
        val m = margin
        if (m == null) { ipv.removeFinishedStrokes(setOf(id)); return }
        m.addFresh(sec.note.id, portions.map { it to p.first })
        m.dropWet(wetNow)
        m.postOnAnimation { ipv.removeFinishedStrokes(setOf(id)) }
    }

    // ---- Stylus ----

    private fun pen(v: View, e: MotionEvent): Boolean {
        lastStylusAt = SystemClock.uptimeMillis()
        when (e.actionMasked) {
            MotionEvent.ACTION_DOWN -> {
                v.requestUnbufferedDispatch(e)
                view.stopFling()
                penPointer = e.getPointerId(0)
                val erasing = tool == Tool.ERASER || e.getToolType(0) == MotionEvent.TOOL_TYPE_ERASER ||
                    (e.buttonState and MotionEvent.BUTTON_STYLUS_PRIMARY) != 0
                val surface = view.surface
                val p = pen
                if (surface == null || (!erasing && p == null)) { mode = Mode.IGNORE; return true }
                if (erasing) {
                    mode = Mode.ERASE
                    view.clearFresh()
                    // The eraser is a fixed size on screen, like a real one held over the page.
                    erase = EraseSession(stack(), (eraserRadiusPx / view.pxPerMm).toDouble(), { s, r -> doc.inkIn(s, r, withPreview = false).map { markStyles[it.portion.mark] = it.style; it.portion } },
                        { Brushes.reachMm(view.style(markStyles.getValue(it.mark))) }, Id::new)
                    val (x, y) = view.toSurface(e.x - view.left, e.y); lastEx = x; lastEy = y
                    sweepTo(e.x - view.left, e.y)
                } else {
                    mode = Mode.INK
                    predictor.record(e)
                    // Tints sit under the text even while wet, and pencil shows its grain: the page
                    // draws them itself (W1, WetInk); Ink's wet layer only records the stroke.
                    val byPage = WetInk.drawnByPage(p!!.first)
                    val id = ipv.startStroke(e, penPointer, if (byPage) Brushes.invisible(p.first) else Brushes.brush(p.first), view.screenToSurface().apply { preTranslate(-view.left.toFloat(), 0f) }, android.graphics.Matrix())
                    strokeId = id; strokeStyle[id] = p
                    if (byPage) { view.startWet(p.first); wetTo(e) }
                }
            }
            MotionEvent.ACTION_MOVE -> when (mode) {
                Mode.INK -> {
                    predictor.record(e)
                    val pred = predictor.predict()
                    try { ipv.addToStroke(e, penPointer, strokeId!!, pred) } finally { pred?.recycle() }
                    if (view.wet != null) wetTo(e)
                }
                Mode.ERASE -> {
                    val idx = e.findPointerIndex(penPointer).coerceAtLeast(0)
                    for (h in 0 until e.historySize) sweepTo(e.getHistoricalX(idx, h) - view.left, e.getHistoricalY(idx, h))
                    sweepTo(e.getX(idx) - view.left, e.getY(idx))
                }
                else -> {}
            }
            MotionEvent.ACTION_UP, MotionEvent.ACTION_CANCEL -> {
                val canceled = e.actionMasked == MotionEvent.ACTION_CANCEL || (e.flags and MotionEvent.FLAG_CANCELED) != 0
                when (mode) {
                    Mode.INK -> strokeId?.let { if (canceled) { ipv.cancelStroke(it, e); strokeStyle.remove(it); view.endWet() } else { if (view.wet != null) { wetTo(e); view.releaseWet()?.let { w -> wetOf[it] = w } }; ipv.finishStroke(e, penPointer, it) } }
                    Mode.ERASE -> {
                        val op = erase?.finish()
                        erase = null
                        view.eraser = null; view.invalidate()
                        if (op != null && !canceled) {
                            doc.perform(Edit(Id.new(), workspace, listOf(op)))
                            doc.clearPreview(redraw = false)
                            onEdited?.invoke()
                        } else doc.clearPreview(redraw = true)
                    }
                    else -> {}
                }
                mode = Mode.NONE; penPointer = -1; strokeId = null
            }
        }
        return true
    }

    /** Erases as the pen moves: the page shows the result during the stroke, not after it. */
    private fun sweepTo(sx: Float, sy: Float) {
        val session = erase ?: return
        val (x, y) = view.toSurface(sx, sy)
        val t0 = System.nanoTime()
        val changed = session.sweep(lastEx, lastEy, x, y)
        lastEx = x; lastEy = y
        if (changed) doc.showPreview(session.removedSoFar, session.addedSoFar) { markStyles.getValue(it.mark) }
        val ms = (System.nanoTime() - t0) / 1e6
        view.stats.lastSweepMs = ms; view.stats.maxSweepMs = maxOf(view.stats.maxSweepMs, ms)
        view.eraser = Triple(sx, sy, eraserRadiusPx)
        view.invalidate()
    }


    /** The writable page: the whole bound scroll (the printed text is never erased, it is not ink). */
    private fun stack(): SurfaceStack {
        val l = view.layout!!
        // Only the part of the page in the Bible panel: a stroke never runs on under the margin.
        val page = MmRect(0.0, 0.0, minOf(l.widthMm, view.ox + view.width / view.pxPerMm), l.heightMm)
        // ENG-15: a shaped surface takes ink only inside its outline (bound scrolls are rectangles).
        return SurfaceStack(listOf(SurfaceStack.Layer(SurfacePlacement(view.surface!!, Placement2D.at(0.0, 0.0), Region.rect(page) and view.outline?.let(Region::outline)))))
    }

    /** Adds the pen's positions (with the batched history) to the page's wet stroke. */
    private fun wetTo(e: MotionEvent) {
        val idx = e.findPointerIndex(penPointer).coerceAtLeast(0)
        for (h in 0 until e.historySize) view.addWet(e.getHistoricalX(idx, h) - view.left, e.getHistoricalY(idx, h), e.getHistoricalPressure(idx, h), e.getHistoricalEventTime(h))
        view.addWet(e.getX(idx) - view.left, e.getY(idx), e.getPressure(idx), e.eventTime)
    }

    /** Adds the pen's positions to the margin section's wet stroke. */
    private fun marginWetTo(m: MarginView, e: MotionEvent) {
        val idx = e.findPointerIndex(penPointer).coerceAtLeast(0)
        for (h in 0 until e.historySize) m.addWet(e.getHistoricalX(idx, h) - marginLeft, e.getHistoricalY(idx, h), e.getHistoricalPressure(idx, h), e.getHistoricalEventTime(h))
        m.addWet(e.getX(idx) - marginLeft, e.getY(idx), e.getPressure(idx), e.eventTime)
    }

    override fun onStrokesFinished(strokes: Map<InProgressStrokeId, Stroke>) {
        for ((id, stroke) in strokes) {
            val sec = strokeSection.remove(id)
            if (sec != null) { strokeStyle.remove(id)?.let { commitToSection(id, stroke, it, sec) } ?: run { ipv.removeFinishedStrokes(setOf(id)); margin?.dropWet(wetOf.remove(id)) }; continue }
            val p = strokeStyle.remove(id)
            val wetNow = wetOf.remove(id)
            if (p == null || view.surface == null) { ipv.removeFinishedStrokes(setOf(id)); view.dropWet(wetNow); continue }
            val t0 = System.nanoTime()
            val input = Strokes.committedInput(stroke.inputs) { x, y -> x.toDouble() to y.toDouble() }
            val action = Id.new()
            // ANNO-05, ANNO-11: the mark joins the focused note, or creates the armed one.
            val target = notes?.targetForNewMark() ?: app.gumpaper.core.notes.NoteFocus.Target.Standalone
            val newNote = if (target == app.gumpaper.core.notes.NoteFocus.Target.CreateNote) newNote(Brushes.argb(p.first)) else null
            val noteId = newNote?.first?.id ?: (target as? app.gumpaper.core.notes.NoteFocus.Target.Join)?.note
            val mark = Mark(Id.new(), action, p.second, annotation = noteId)
            val portions = StrokeSplitter.split(stack(), input, mark.id, Brushes.reachMm(p.first), Id::new)
            if (portions.isEmpty()) { ipv.removeFinishedStrokes(setOf(id)); view.dropWet(wetNow); continue }
            val ops = listOfNotNull(newNote?.let { (a, sec) -> Op.AddAnnotation(a, sec) }, Op.AddMark(mark, portions))
            doc.perform(Edit(action, workspace, ops))
            view.stats.lastCommitMs = (System.nanoTime() - t0) / 1e6
            // The wet stroke stays until the dry ink is ready to draw in its place, in the same
            // frame (a gap of even one frame made highlighters and wax blink as they dried).
            view.addFresh(portions.map { it to p.first }) {
                ipv.removeFinishedStrokes(setOf(id))
                view.dropWet(wetNow)
                view.stats.lastHandOffMs = (System.nanoTime() - t0) / 1e6
            }
            onEdited?.invoke()
        }
    }

    /** A new note on the scroll on screen with its (still empty) margin section, coloured like the tool (LABEL-02). */
    private fun newNote(argb: Int): Pair<app.gumpaper.core.model.Annotation, app.gumpaper.core.model.Surface> {
        val now = System.currentTimeMillis()
        val scroll = view.surface!!
        val section = app.gumpaper.core.model.Surface(Id.new(now), workspace, app.gumpaper.core.model.SurfaceKind.MARGIN_SECTION,
            parent = scroll, orderKey = "", size = null, createdAt = now, modifiedAt = now)
        return app.gumpaper.core.model.Annotation(Id.new(now), workspace, scroll, section.id, null, argb or 0xFF000000.toInt(), now) to section
    }

    // ---- Fingers ----

    private fun finger(e: MotionEvent): Boolean {
        val now = SystemClock.uptimeMillis()
        val action = e.actionMasked
        // CTRL-04: a contact while the pen hovers or just lifted, or one wider than a fingertip, is a palm.
        if (action == MotionEvent.ACTION_DOWN && app.gumpaper.core.input.PalmRule.isPalm(now, lastStylusAt, penHovering && now - lastStylusAt < 3_000, contactMm(e, 0))) { mode = Mode.IGNORE; return true }
        if (mode == Mode.IGNORE) {
            if (action == MotionEvent.ACTION_UP || action == MotionEvent.ACTION_CANCEL) mode = Mode.NONE
            return true
        }
        when (action) {
            MotionEvent.ACTION_DOWN -> {
                view.stopFling()
                tapX = e.x; tapY = e.y; tapMoved = false; held = false
                view.removeCallbacks(hold)
                view.postDelayed(hold, android.view.ViewConfiguration.getLongPressTimeout().toLong())
                velocity?.recycle(); velocity = VelocityTracker.obtain()
                mode = Mode.PAN
                baseline(e, -1)
            }
            MotionEvent.ACTION_POINTER_DOWN -> {
                if (isStylus(e, e.actionIndex)) return true
                baseline(e, -1)
                view.gestureLevel = app.gumpaper.core.tiles.TileGrid.levelFor(view.pxPerMm.toDouble())
            }
            MotionEvent.ACTION_POINTER_UP -> baseline(e, e.actionIndex)
            MotionEvent.ACTION_MOVE -> if (mode == Mode.PAN) {
                if (abs(e.x - tapX) + abs(e.y - tapY) > TAP_SLOP || e.pointerCount > 1) { tapMoved = true; view.removeCallbacks(hold) }
                // A held marker's slip is showing: the page stays put under it.
                if (held) return true
                velocity?.addMovement(e)
                val (cx, cy, span) = centroid(e, -1)
                view.panBy(cx - lastCx, cy - lastCy)
                if (fingerIds.size >= 2 && lastSpan > 0f && span > 0f) view.zoomBy(span / lastSpan, cx, cy)
                lastCx = cx; lastCy = cy; lastSpan = span
            }
            MotionEvent.ACTION_UP, MotionEvent.ACTION_CANCEL -> {
                view.removeCallbacks(hold)
                if (held) { held = false; mode = Mode.NONE; velocity?.recycle(); velocity = null; return true }
                if (mode == Mode.PAN && action == MotionEvent.ACTION_UP && !tapMoved) {
                    if (view.onLabel(e.x, e.y)) {
                        view.tapLabel(e.x, e.y)?.let { note -> onLabelTap?.invoke(note) }
                        mode = Mode.NONE; velocity?.recycle(); velocity = null; return true
                    }
                    view.spreadY = null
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
            MotionEvent.ACTION_HOVER_ENTER, MotionEvent.ACTION_HOVER_MOVE -> { penHovering = true; lastStylusAt = SystemClock.uptimeMillis() }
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

    private companion object { const val TAP_SLOP = 18f }
}
