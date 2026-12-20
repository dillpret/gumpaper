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

    private enum class Mode { NONE, PEN, PAN, IGNORE }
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
                return SurfaceStack(listOf(SurfaceStack.Layer(SurfacePlacement(surface, Placement2D.at(0.0, 0.0), Region.rect(r)))))
            }
            // This page and its neighbours, placed relative to this page (its millimetres are the stroke's).
            val y0 = view.pageY(index)
            val waiting = materialize(surface).isNotEmpty()
            val near = listOf(index - 1, index, index + 1).filter { it in view.pages.indices }
                // A stroke never stores the waiting page unless it starts on it.
                .filter { i -> i == index || materialize(view.pages[i].id).isEmpty() || waiting }
            return SurfaceStack(near.map { i ->
                val p = view.pages[i]
                val size = p.size ?: return@map null
                SurfaceStack.Layer(SurfacePlacement(p.id, Placement2D.at(0.0, view.pageY(i) - y0), Region.rect(MmRect(0.0, 0.0, size.width, size.height))))
            }.filterNotNull())
        }
        override fun newMark(action: Id, styleId: Id, style: BrushStyle): Pair<Mark, List<Op>> = Mark(Id.new(), action, styleId) to materialize(surface)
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
        when (action) {
            MotionEvent.ACTION_DOWN -> {
                view.stopFling()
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
                velocity?.addMovement(e)
                val (cx, cy, span) = centroid(e, -1)
                view.panBy(cx - lastCx, cy - lastCy)
                if (fingers >= 2 && lastSpan > 0f && span > 0f) view.zoomBy(span / lastSpan, cx, cy)
                lastCx = cx; lastCy = cy; lastSpan = span
            }
            MotionEvent.ACTION_UP, MotionEvent.ACTION_CANCEL -> {
                if (mode == Mode.PAN && action == MotionEvent.ACTION_UP && fingers <= 1) {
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

}
