package app.gumpaper.app.surface

import android.graphics.Matrix
import android.graphics.Path
import android.os.SystemClock
import android.view.MotionEvent
import android.view.View
import androidx.ink.authoring.InProgressStrokeId
import androidx.ink.authoring.InProgressStrokesFinishedListener
import androidx.ink.authoring.InProgressStrokesView
import androidx.ink.strokes.Stroke
import androidx.input.motionprediction.MotionEventPredictor
import app.gumpaper.core.Id
import app.gumpaper.core.MmRect
import app.gumpaper.core.debug.Watch
import app.gumpaper.core.debug.What
import app.gumpaper.core.edit.Edit
import app.gumpaper.core.edit.Op
import app.gumpaper.core.ink.EraseSession
import app.gumpaper.core.ink.StrokeInput
import app.gumpaper.core.ink.StrokeSplitter
import app.gumpaper.core.ink.SurfaceStack
import app.gumpaper.core.model.BrushStyle
import app.gumpaper.core.model.InkPortion
import app.gumpaper.core.model.Mark
import app.gumpaper.ink.Brushes
import app.gumpaper.ink.Strokes
import app.gumpaper.store.Document

/** An ink tool in hand: its look, the id that look is stored under, and the Keepsake it is, if it is one (TAG-04). */
class Pen(val style: BrushStyle, val styleId: Id, val keepsake: Id? = null)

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
    abstract fun stack(erasing: Boolean = false): SurfaceStack

    fun toSurface(vx: Float, vy: Float): Pair<Double, Double> {
        val p = floatArrayOf(vx, vy); viewToSurface().mapPoints(p); return p[0].toDouble() to p[1].toDouble()
    }

    /**
     * False when the surface draws every wet stroke itself instead of Jetpack Ink's wet layer
     * (the bag, which has no ink view over it): the stroke is committed from the surface's own
     * wet points.
     */
    open val wetLayer: Boolean get() = true

    /** Set when the target keeps its ink itself instead of in the document (the bag's [LabelInk]). */
    open val own: OwnInk? get() = null

    /** The mark a new stroke makes, and any ops that go before it in the same step (a new note). */
    open fun newMark(action: Id, pen: Pen): Pair<Mark, List<Op>> = Mark(Id.new(), action, pen.styleId, keepsake = pen.keepsake) to emptyList()

    /**
     * Where just-committed [portions] draw as fresh ink: by default where they are stored. A
     * surface drawn by another's tiles (a notebook heading, drawn by its page) maps them there.
     */
    open fun freshOn(portions: List<InkPortion>): List<InkPortion> = portions

    /** Ink in [s] as it shows on [on], the paper or something lying there (CREATE-14). */
    open fun shown(on: Id, s: BrushStyle): BrushStyle = s
    /** What takes the ink at ink-view point ([vx], [vy]): the paper or the topmost thing on it. */
    open fun under(vx: Float, vy: Float): Id = surface

    /** The paper itself, in its own millimetres: a strip of tape ends at its edge. */
    open val paper: MmRect get() = MmRect(-1e9, -1e9, 1e9, 1e9)

    /** Any ops that go before something laid on this surface in the same step (the waiting blank page is kept). */
    open fun before(): List<Op> = emptyList()

    /** The pen moved while writing, at ink-view point ([vx], [vy]) (the margin grows a section). */
    open fun moved(vx: Float, vy: Float) {}
    /** A stroke or erase was committed. */
    open fun edited() {}
    /** Shows or hides (null) the eraser circle at an ink-view point. */
    abstract fun eraserCursor(at: Triple<Float, Float, Float>?)

    /**
     * Where on the ink view a stroke on this target can leave ink, or null for anywhere. Jetpack
     * Ink's wet layer hides the stroke outside it, so wet ink never shows where the dry ink would
     * be cut off (owner 2026-12-20: ink drawn into the dead space by a clipping showed, then vanished).
     */
    open fun wetArea(): Path? = null
}

/**
 * Ink a target stores itself (bag ink), written and erased through the same [PenWriter] steps as
 * document ink: the same wet drawing, the same [EraseSession] cutting strokes, the same commit
 * on lift. Only where the result is kept differs.
 */
interface OwnInk {
    fun eraser(radiusMm: Double): EraseSession
    /** Shows the erase so far while the pen is down. */
    fun previewErase(removed: Collection<InkPortion>, added: Collection<InkPortion>)
    /** The eraser lifted: [op] is what it changed, or null when nothing (or cancelled). */
    fun commitErase(op: Op.ReplacePortions?)
    /** A finished stroke, in the surface's millimetres. */
    fun commitStroke(input: StrokeInput, pen: Pen)
}

/**
 * The one stylus pipeline for every writing surface (CTRL-03, WU-09, WU-10): Jetpack Ink's wet
 * layer with motion prediction for live strokes, surface-drawn wet ink for tints and pencil
 * ([WetInk]), splitting at surface edges, commit as one undoable step, and the hand-off that
 * keeps a finished stroke wet until its dry ink draws in the same frame. Erasing sweeps live and
 * commits on lift. Main thread only.
 */
class PenWriter(
    /** Ink's wet layer over the surfaces, or null where there is none (the bag: targets draw every stroke). */
    private val ipv: InProgressStrokesView?,
    /** Where document ink is kept, or null when every target keeps its own ([OwnInk]). */
    private val doc: Document?,
    private val workspace: Id?,
    /** A stored brush style by id (for the eraser's reach and dry ink). */
    private val styleOf: (Id) -> BrushStyle,
) : InProgressStrokesFinishedListener {

    private class Live(val target: WriteTarget, val pen: Pen, val shown: BrushStyle) { var wet: WetInk? = null }

    private val strokes = HashMap<InProgressStrokeId, Live>()
    // Where there is no ink view (the bag) it is made for the view the pen first touches.
    private var predictor = ipv?.let { MotionEventPredictor.newInstance(it) }
    /** Calms the line under the pen (TOOL-10); the eraser goes exactly where the pen does. */
    private val steady = SteadyPen()
    private var pointer = -1
    private var stroke: InProgressStrokeId? = null
    private var target: WriteTarget? = null

    // Erasing. Mark id -> style id of ink the eraser has seen (pieces keep their mark).
    private val markStyles = HashMap<Id, Id>()
    private var erase: EraseSession? = null
    private var lastEx = 0.0; private var lastEy = 0.0
    private var eraserPx = 9f
    /** Rubbing out shows about once a frame, however often the pen reports. */
    private var rubbedAt = 0L
    private var rubView: View? = null
    private val showRubbed = Runnable { rubWaiting = false; showErase() }
    private var rubWaiting = false

    /** Erase sweep cost, for the debug overlay. */
    var lastSweepMs = 0.0; private set
    var maxSweepMs = 0.0; private set
    var lastCommitMs = 0.0; private set
    var lastHandOffMs = 0.0; private set

    init { ipv?.addFinishedStrokesListener(this) }

    /** A stroke the surface draws and commits itself ([WriteTarget.wetLayer] false). */
    private var selfDrawn: Live? = null

    val writing get() = stroke != null || selfDrawn != null
    val erasing get() = erase != null

    /** A stylus touched [t]: writes with [pen] or erases with a circle of [eraserRadiusPx]. */
    fun down(v: View, e: MotionEvent, t: WriteTarget, pen: Pen?, eraser: Boolean, eraserRadiusPx: Float): Boolean {
        v.requestUnbufferedDispatch(e)
        pointer = e.getPointerId(0)
        target = t
        if (eraser) {
            eraserPx = eraserRadiusPx
            rubView = v; rubbedAt = 0L
            // The eraser is a fixed size on screen, like a real one held over the page.
            val radiusMm = (eraserRadiusPx / t.pxPerMm).toDouble()
            erase = t.own?.eraser(radiusMm) ?: EraseSession(t.stack(erasing = true), radiusMm,
                { s, r -> doc!!.inkIn(s, r, withPreview = false).map { markStyles[it.portion.mark] = it.style; it.portion } },
                { Brushes.reachMm(styleOf(markStyles.getValue(it.mark))) }, Id::new)
            val (x, y) = t.toSurface(e.x, e.y); lastEx = x; lastEy = y
            sweep(e.x, e.y); showErase()
            return true
        }
        val p = pen ?: return false
        steady.down(v, e, p.style.smoothing)
        val shown = t.shown(t.under(e.x, e.y), p.style)
        if (!t.wetLayer || ipv == null) {
            // The surface draws the whole stroke itself and it is committed from those points.
            selfDrawn = Live(t, p, shown)
            t.live.startWet(t.surface, shown); wetTo(t, e)
            (predictor ?: MotionEventPredictor.newInstance(v).also { predictor = it }).record(e)
            return true
        }
        predictor?.record(e)
        // Tints sit under the print even while wet, and pencil shows its grain: the surface draws
        // them itself (W1, WetInk); Ink's wet layer only records the stroke.
        val byPage = WetInk.drawnByPage(p.style)
        ipv.maskPath = t.wetArea()?.let { a ->
            Path().apply {
                fillType = Path.FillType.EVEN_ODD
                addRect(-1e6f, -1e6f, 1e6f, 1e6f, Path.Direction.CW)
                addPath(a)
            }
        }
        val id = ipv.startStroke(e, pointer, if (byPage) Brushes.invisible(p.style) else Brushes.brush(shown), t.viewToSurface(), Matrix())
        stroke = id
        val live = Live(t, p, shown)
        strokes[id] = live
        if (byPage) { t.live.startWet(t.surface, shown); wetTo(t, e) }
        return true
    }

    fun move(e: MotionEvent) {
        val t = target ?: return
        val idx = e.findPointerIndex(pointer).coerceAtLeast(0)
        if (erase != null) {
            for (h in 0 until e.historySize) sweep(e.getHistoricalX(idx, h), e.getHistoricalY(idx, h))
            sweep(e.getX(idx), e.getY(idx))
            if (SystemClock.uptimeMillis() - rubbedAt >= RUB_MS) showErase()
            else if (!rubWaiting) { rubWaiting = true; rubView?.postOnAnimation(showRubbed) }
            return
        }
        steady.move(e, pointer) { write(t, it) }
    }

    /** Takes the line on to where [e], calmed, has the pen. */
    private fun write(t: WriteTarget, e: MotionEvent) {
        val idx = e.findPointerIndex(pointer).coerceAtLeast(0)
        if (selfDrawn != null) {
            wetTo(t, e)
            predictor?.record(e)
            ahead()?.let { p -> try { aheadTo(t, p) } finally { p.recycle() } }
            t.moved(e.getX(idx), e.getY(idx))
            return
        }
        val id = stroke ?: return
        predictor?.record(e)
        val pred = ahead()
        try {
            ipv!!.addToStroke(e, pointer, id, pred)
            if (t.live.wet != null) { wetTo(t, e); if (pred != null) aheadTo(t, pred) }
        } finally { pred?.recycle() }
        t.moved(e.getX(idx), e.getY(idx))
    }

    /** Where the pen is expected to be when the frame shows, reaching the nib and not only the calmed line's end. */
    private fun ahead(): MotionEvent? = predictor?.predict()?.also { it.offsetLocation(steady.leadX, steady.leadY) }

    fun up(e: MotionEvent) {
        val t = target
        val canceled = e.actionMasked == MotionEvent.ACTION_CANCEL || (e.flags and MotionEvent.FLAG_CANCELED) != 0
        if (writing && t != null && !canceled) steady.up(e, pointer, { write(t, it) }, { lift(it, canceled = false) }) else lift(e, canceled)
    }

    private fun lift(e: MotionEvent, canceled: Boolean) {
        val t = target
        val session = erase
        if (session != null && t != null) liftEraser(session, t, e, canceled)
        selfDrawn?.let { selfDrawn = null; liftSelfDrawn(it, e, canceled) }
        val id = stroke
        if (id != null && t != null) liftInk(id, t, e, canceled)
        pointer = -1; stroke = null; target = null
    }

    private fun liftEraser(session: EraseSession, t: WriteTarget, e: MotionEvent, canceled: Boolean) {
        // The lift's own position is the end of the sweep (the last stretch was left unerased).
        if (!canceled) e.findPointerIndex(pointer).coerceAtLeast(0).let { sweep(e.getX(it), e.getY(it)) }
        showErase()
        val op = session.finish()
        endErase()
        t.eraserCursor(null)
        val keeper = t.own
        if (keeper != null) { keeper.commitErase(op?.takeIf { !canceled }); if (op != null && !canceled) t.edited() }
        else if (op != null && !canceled) {
            doc!!.keepRubbed(Edit(Id.new(), workspace!!, listOf(op)))
            t.edited()
        } else doc!!.dropRubbed()
    }

    private fun liftSelfDrawn(o: Live, e: MotionEvent, canceled: Boolean) {
        if (canceled) { o.target.live.endWet(); return }
        wetTo(o.target, e)
        val w = o.target.live.releaseWet()
        if (w != null && !w.isEmpty) commit(o, w.input(), w)
        else o.target.live.dropWet(w)
    }

    private fun liftInk(id: InProgressStrokeId, t: WriteTarget, e: MotionEvent, canceled: Boolean) {
        if (canceled) { ipv!!.cancelStroke(id, e); strokes.remove(id); t.live.endWet(); return }
        if (t.live.wet != null) { wetTo(t, e); strokes[id]?.wet = t.live.releaseWet() }
        ipv!!.finishStroke(e, pointer, id)
    }

    /** Erases as the pen moves: the surface shows the result during the stroke, not after it ([showErase]). */
    private fun sweep(vx: Float, vy: Float) {
        val t = target ?: return
        val session = erase ?: return
        val (x, y) = t.toSurface(vx, vy)
        val t0 = System.nanoTime()
        session.sweep(lastEx, lastEy, x, y)
        lastEx = x; lastEy = y
        Watch.took(What.ERASE_SWEEP, System.nanoTime() - t0)
        lastSweepMs = (System.nanoTime() - t0) / 1e6; maxSweepMs = maxOf(maxSweepMs, lastSweepMs)
        t.eraserCursor(Triple(vx, vy, eraserPx))
    }

    /** Shows what the eraser has done since the last time. */
    private fun showErase() {
        val t = target ?: return
        val session = erase ?: return
        rubbedAt = SystemClock.uptimeMillis()
        val change = session.changes() ?: return
        val keeper = t.own
        if (keeper != null) { keeper.previewErase(session.removedSoFar, session.addedSoFar); return }
        t.live.rub((change.removed + change.dropped).mapTo(HashSet()) { it.id }, t.freshOn(change.added).map { it to t.shown(it.surface, styleOf(markStyles.getValue(it.mark))) })
        doc!!.rub(change) { markStyles.getValue(it.mark) }
    }

    private fun endErase() { erase = null; rubView?.removeCallbacks(showRubbed); rubWaiting = false; rubView = null }

    /** Adds the pen's positions (with the batched history) to the surface's wet stroke. */
    private fun wetTo(t: WriteTarget, e: MotionEvent) {
        val idx = e.findPointerIndex(pointer).coerceAtLeast(0)
        val m = t.viewToSurface()
        val p = FloatArray(2)
        fun add(x: Float, y: Float, pressure: Float, time: Long) { p[0] = x; p[1] = y; m.mapPoints(p); t.live.addWet(p[0], p[1], pressure, time) }
        for (h in 0 until e.historySize) add(e.getHistoricalX(idx, h), e.getHistoricalY(idx, h), e.getHistoricalPressure(idx, h), e.getHistoricalEventTime(h))
        add(e.getX(idx), e.getY(idx), e.getPressure(idx), e.eventTime)
    }

    /**
     * Adds where the pen is predicted to be by the time the frame shows, as Ink's own wet layer
     * does, so highlighters, pencil and textured pens keep as close to the nib as plain pens. Only drawn.
     */
    private fun aheadTo(t: WriteTarget, e: MotionEvent) {
        val idx = e.findPointerIndex(pointer)
        if (idx < 0) return
        val m = t.viewToSurface()
        val p = FloatArray(2)
        fun add(x: Float, y: Float, pressure: Float, time: Long) { p[0] = x; p[1] = y; m.mapPoints(p); t.live.addPredicted(p[0], p[1], pressure, time) }
        for (h in 0 until e.historySize) add(e.getHistoricalX(idx, h), e.getHistoricalY(idx, h), e.getHistoricalPressure(idx, h), e.getHistoricalEventTime(h))
        add(e.getX(idx), e.getY(idx), e.getPressure(idx), e.eventTime)
    }

    /** Drops the stroke or erase under the pen without keeping it (a pen tap meant as a tap). */
    fun cancel() {
        val t = target
        erase?.let { endErase(); t?.eraserCursor(null); val k = t?.own; if (k != null) k.commitErase(null) else doc!!.dropRubbed() }
        selfDrawn?.let { selfDrawn = null; it.target.live.endWet() }
        pointer = -1; target = null
    }

    /**
     * Ink's wet layer is done with [strokes]. The surface draws them itself from this same frame on,
     * inside the area that takes ink: Ink's own finished strokes are not masked, so ink drawn into the
     * dead space beside a clipping flashed there as it dried (owner 2026-12-23).
     *
     * The Bible's writer and an open notebook's both listen to the one ink view. A stroke begun by
     * the other is left alone: taking it away blanked it until its dry ink was ready, so writing
     * flashed, most of all when quick strokes were handed over together (owner 2026-12-23).
     */
    override fun onStrokesFinished(strokes: Map<InProgressStrokeId, Stroke>) {
        val mine = strokes.mapNotNull { (id, s) -> this.strokes.remove(id)?.let { Triple(id, s, it) } }
        if (mine.isNotEmpty()) ipv?.removeFinishedStrokes(mine.mapTo(HashSet()) { it.first })
        for ((_, s, live) in mine) {
            val t = live.target
            val input = Strokes.committedInput(s.inputs) { x, y -> x.toDouble() to y.toDouble() }
            val wet = live.wet ?: WetInk.finished(t.surface, live.shown, input, s).also { w ->
                w.clip = t.wetArea()?.apply { transform(t.viewToSurface()) }
                t.live.holdWet(w)
            }
            commit(live, input, wet)
        }
        if (released) stopListening()
    }

    private var released = false

    /** Its surfaces have closed: it lets go of the ink view once strokes still on their way are kept. */
    fun release() { released = true; stopListening() }

    // Posted: the ink view may be going through its listeners right now.
    private fun stopListening() { if (strokes.isEmpty()) ipv?.post { ipv.removeFinishedStrokesListener(this) } }

    /**
     * Keeps a finished stroke: split at the target's edges and stored as one undoable step, or
     * handed to the target's own store. The [wet] stroke stays until the dry ink is ready to draw
     * in its place, in the same frame (a gap of even one frame made highlighters and wax blink as
     * they dried).
     */
    private fun commit(live: Live, input: StrokeInput, wet: WetInk?) {
        val t = live.target
        val t0 = System.nanoTime()
        fun done() = t.live.dropWet(wet)
        val keeper = t.own
        if (keeper != null) {
            keeper.commitStroke(input, live.pen)
            Watch.took(What.STROKE_KEPT, System.nanoTime() - t0)
            lastCommitMs = (System.nanoTime() - t0) / 1e6
            t.edited(); done(); return
        }
        val action = Id.new()
        val (mark, before) = t.newMark(action, live.pen)
        val portions = StrokeSplitter.split(t.stack(), input, mark.id, Brushes.reachMm(live.pen.style), Id::new)
        if (portions.isEmpty()) { done(); return }
        doc!!.perform(Edit(action, workspace!!, before + Op.AddMark(mark, portions)))
        Watch.took(What.STROKE_KEPT, System.nanoTime() - t0)
        lastCommitMs = (System.nanoTime() - t0) / 1e6
        t.edited()
        t.live.addFresh(t.freshOn(portions).map { it to t.shown(it.surface, live.pen.style) }) {
            done()
            Watch.took(What.STROKE_DRIED, System.nanoTime() - t0)
            lastHandOffMs = (System.nanoTime() - t0) / 1e6
        }
    }

    private companion object {
        /** The least time between showing two bits of rubbing out, in milliseconds. */
        const val RUB_MS = 8L
    }
}
