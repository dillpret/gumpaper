package app.gumpaper.app.surface

import android.graphics.Matrix
import android.view.MotionEvent
import android.view.View
import androidx.ink.authoring.InProgressStrokeId
import androidx.ink.authoring.InProgressStrokesFinishedListener
import androidx.ink.authoring.InProgressStrokesView
import androidx.ink.strokes.Stroke
import androidx.input.motionprediction.MotionEventPredictor
import app.gumpaper.core.Id
import app.gumpaper.core.edit.Edit
import app.gumpaper.core.edit.Op
import app.gumpaper.core.ink.EraseSession
import app.gumpaper.core.ink.StrokeSplitter
import app.gumpaper.core.ink.SurfaceStack
import app.gumpaper.core.model.BrushStyle
import app.gumpaper.core.model.Mark
import app.gumpaper.ink.Brushes
import app.gumpaper.ink.Strokes
import app.gumpaper.store.Document

/**
 * Where a stylus stroke goes: one writable surface on screen (a Bible page, a margin section,
 * later a notebook page or something on the bag). Everything else about writing and erasing is
 * the same for every target and lives in [PenWriter] (owner 2026-12-20: "fixing pen behaviour
 * on one should fix them all").
 */
abstract class WriteTarget {
    /** The surface the ink is stored on. */
    abstract val surface: Id
    /** Where its wet and fresh ink draw. */
    abstract val live: LiveInk
    /** Screen pixels per surface millimetre, for the eraser's size. */
    abstract val pxPerMm: Float
    /** Ink-view pixels to surface millimetres (Ink's wet-stroke transform). */
    abstract fun viewToSurface(): Matrix
    /** Where ink may go on the surface, for splitting strokes and erasing. */
    abstract fun stack(): SurfaceStack

    fun toSurface(vx: Float, vy: Float): Pair<Double, Double> {
        val p = floatArrayOf(vx, vy); viewToSurface().mapPoints(p); return p[0].toDouble() to p[1].toDouble()
    }

    /** The mark a new stroke makes, and any ops that go before it in the same step (a new note). */
    open fun newMark(action: Id, styleId: Id, style: BrushStyle): Pair<Mark, List<Op>> = Mark(Id.new(), action, styleId) to emptyList()

    /** The pen moved while writing, at ink-view point ([vx], [vy]) (the margin grows a section). */
    open fun moved(vx: Float, vy: Float) {}
    /** A stroke or erase was committed. */
    open fun edited() {}
    /** Shows or hides (null) the eraser circle at an ink-view point. */
    abstract fun eraserCursor(at: Triple<Float, Float, Float>?)
}

/**
 * The one stylus pipeline for every writing surface (CTRL-03, WU-09, WU-10): Jetpack Ink's wet
 * layer with motion prediction for live strokes, surface-drawn wet ink for tints and pencil
 * ([WetInk]), splitting at surface edges, commit as one undoable step, and the hand-off that
 * keeps a finished stroke wet until its dry ink draws in the same frame. Erasing sweeps live and
 * commits on lift. Main thread only.
 */
class PenWriter(
    private val ipv: InProgressStrokesView,
    private val doc: Document,
    private val workspace: Id,
    /** A stored brush style by id (for the eraser's reach and dry ink). */
    private val styleOf: (Id) -> BrushStyle,
) : InProgressStrokesFinishedListener {

    private class Live(val target: WriteTarget, val style: BrushStyle, val styleId: Id) { var wet: WetInk? = null }

    private val strokes = HashMap<InProgressStrokeId, Live>()
    private val predictor = MotionEventPredictor.newInstance(ipv)
    private var pointer = -1
    private var stroke: InProgressStrokeId? = null
    private var target: WriteTarget? = null

    // Erasing. Mark id -> style id of ink the eraser has seen (pieces keep their mark).
    private val markStyles = HashMap<Id, Id>()
    private var erase: EraseSession? = null
    private var lastEx = 0.0; private var lastEy = 0.0
    private var eraserPx = 9f

    /** Erase sweep cost, for the debug overlay. */
    var lastSweepMs = 0.0; private set
    var maxSweepMs = 0.0; private set
    var lastCommitMs = 0.0; private set
    var lastHandOffMs = 0.0; private set

    init { ipv.addFinishedStrokesListener(this) }

    val writing get() = stroke != null
    val erasing get() = erase != null

    /** A stylus touched [t]: writes with [pen] (style and its stored id) or erases with a circle of [eraserRadiusPx]. */
    fun down(v: View, e: MotionEvent, t: WriteTarget, pen: Pair<BrushStyle, Id>?, eraser: Boolean, eraserRadiusPx: Float): Boolean {
        v.requestUnbufferedDispatch(e)
        pointer = e.getPointerId(0)
        target = t
        if (eraser) {
            eraserPx = eraserRadiusPx
            t.live.clearFresh()
            // The eraser is a fixed size on screen, like a real one held over the page.
            erase = EraseSession(t.stack(), (eraserRadiusPx / t.pxPerMm).toDouble(),
                { s, r -> doc.inkIn(s, r, withPreview = false).map { markStyles[it.portion.mark] = it.style; it.portion } },
                { Brushes.reachMm(styleOf(markStyles.getValue(it.mark))) }, Id::new)
            val (x, y) = t.toSurface(e.x, e.y); lastEx = x; lastEy = y
            sweep(e.x, e.y)
            return true
        }
        val p = pen ?: return false
        predictor.record(e)
        // Tints sit under the print even while wet, and pencil shows its grain: the surface draws
        // them itself (W1, WetInk); Ink's wet layer only records the stroke.
        val byPage = WetInk.drawnByPage(p.first)
        val id = ipv.startStroke(e, pointer, if (byPage) Brushes.invisible(p.first) else Brushes.brush(p.first), t.viewToSurface(), Matrix())
        stroke = id
        val live = Live(t, p.first, p.second)
        strokes[id] = live
        if (byPage) { t.live.startWet(t.surface, p.first); wetTo(t, e) }
        return true
    }

    fun move(e: MotionEvent) {
        val t = target ?: return
        val idx = e.findPointerIndex(pointer).coerceAtLeast(0)
        if (erase != null) {
            for (h in 0 until e.historySize) sweep(e.getHistoricalX(idx, h), e.getHistoricalY(idx, h))
            sweep(e.getX(idx), e.getY(idx))
            return
        }
        val id = stroke ?: return
        predictor.record(e)
        val pred = predictor.predict()
        try { ipv.addToStroke(e, pointer, id, pred) } finally { pred?.recycle() }
        if (t.live.wet != null) wetTo(t, e)
        t.moved(e.getX(idx), e.getY(idx))
    }

    fun up(e: MotionEvent) {
        val t = target
        val canceled = e.actionMasked == MotionEvent.ACTION_CANCEL || (e.flags and MotionEvent.FLAG_CANCELED) != 0
        val session = erase
        if (session != null && t != null) {
            val op = session.finish()
            erase = null
            t.eraserCursor(null)
            if (op != null && !canceled) {
                doc.perform(Edit(Id.new(), workspace, listOf(op)))
                doc.clearPreview(redraw = false)
                t.edited()
            } else doc.clearPreview(redraw = true)
        }
        val id = stroke
        if (id != null && t != null) {
            if (canceled) { ipv.cancelStroke(id, e); strokes.remove(id); t.live.endWet() }
            else {
                if (t.live.wet != null) { wetTo(t, e); strokes[id]?.wet = t.live.releaseWet() }
                ipv.finishStroke(e, pointer, id)
            }
        }
        pointer = -1; stroke = null; target = null
    }

    /** Erases as the pen moves: the surface shows the result during the stroke, not after it. */
    private fun sweep(vx: Float, vy: Float) {
        val t = target ?: return
        val session = erase ?: return
        val (x, y) = t.toSurface(vx, vy)
        val t0 = System.nanoTime()
        val changed = session.sweep(lastEx, lastEy, x, y)
        lastEx = x; lastEy = y
        if (changed) doc.showPreview(session.removedSoFar, session.addedSoFar) { markStyles.getValue(it.mark) }
        lastSweepMs = (System.nanoTime() - t0) / 1e6; maxSweepMs = maxOf(maxSweepMs, lastSweepMs)
        t.eraserCursor(Triple(vx, vy, eraserPx))
    }

    /** Adds the pen's positions (with the batched history) to the surface's wet stroke. */
    private fun wetTo(t: WriteTarget, e: MotionEvent) {
        val idx = e.findPointerIndex(pointer).coerceAtLeast(0)
        val m = t.viewToSurface()
        val p = FloatArray(2)
        fun add(x: Float, y: Float, pressure: Float, time: Long) { p[0] = x; p[1] = y; m.mapPoints(p); t.live.addWet(p[0], p[1], pressure, time) }
        for (h in 0 until e.historySize) add(e.getHistoricalX(idx, h), e.getHistoricalY(idx, h), e.getHistoricalPressure(idx, h), e.getHistoricalEventTime(h))
        add(e.getX(idx), e.getY(idx), e.getPressure(idx), e.eventTime)
    }

    override fun onStrokesFinished(strokes: Map<InProgressStrokeId, Stroke>) {
        for ((id, s) in strokes) {
            val live = this.strokes.remove(id)
            if (live == null) { ipv.removeFinishedStrokes(setOf(id)); continue }
            val t = live.target
            val t0 = System.nanoTime()
            val input = Strokes.committedInput(s.inputs) { x, y -> x.toDouble() to y.toDouble() }
            val action = Id.new()
            val (mark, before) = t.newMark(action, live.styleId, live.style)
            val portions = StrokeSplitter.split(t.stack(), input, mark.id, Brushes.reachMm(live.style), Id::new)
            if (portions.isEmpty()) { ipv.removeFinishedStrokes(setOf(id)); t.live.dropWet(live.wet); continue }
            doc.perform(Edit(action, workspace, before + Op.AddMark(mark, portions)))
            lastCommitMs = (System.nanoTime() - t0) / 1e6
            t.edited()
            // The wet stroke stays until the dry ink is ready to draw in its place, in the same
            // frame (a gap of even one frame made highlighters and wax blink as they dried).
            t.live.addFresh(portions.map { it to live.style }) {
                ipv.removeFinishedStrokes(setOf(id))
                t.live.dropWet(live.wet)
                lastHandOffMs = (System.nanoTime() - t0) / 1e6
            }
        }
    }
}
