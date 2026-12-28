package app.gumpaper.app.notebook

import android.graphics.Path
import android.view.MotionEvent
import androidx.ink.authoring.InProgressStrokesView
import app.gumpaper.app.surface.Fingers
import app.gumpaper.app.surface.PaperTouch
import app.gumpaper.app.surface.Pen
import app.gumpaper.app.surface.WriteTarget
import app.gumpaper.core.Id
import app.gumpaper.core.MmRect
import app.gumpaper.core.edit.Op
import app.gumpaper.core.ink.Placement2D
import app.gumpaper.core.ink.Region
import app.gumpaper.core.ink.SurfacePlacement
import app.gumpaper.core.ink.SurfaceStack
import app.gumpaper.core.model.Heading
import app.gumpaper.core.model.InkPortion
import app.gumpaper.core.model.Mark
import app.gumpaper.core.model.Surface
import app.gumpaper.store.Document
import kotlin.math.hypot

/**
 * The pen and fingers in a notebook: [PaperTouch] as on the Bible, and what only a notebook has. A
 * stroke may run from one page across the gap onto the next (each part belongs to its page, ADR
 * 0006); writing on the waiting blank page stores it in the same undo step (NOTE-05); and headings
 * are drawn with the stencil and held to be moved (NOTE-07).
 */
class NotebookInput(
    private val view: NotebookView,
    ipv: InProgressStrokesView,
    doc: Document,
    workspace: Id,
) : PaperTouch(view, ipv, doc, workspace) {
    /** The eraser's radius on screen, asked each time: it has one size everywhere, and it can change while a notebook is open (BAG-11). */
    var eraserRadiusPx: () -> Float = { 9f }
    override val eraserPx get() = eraserRadiusPx()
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

    /** Tape and lettering begin on the page itself; ink also goes on what hangs off it (OBJECT-27). */
    override fun targetAt(e: MotionEvent, laying: Boolean): WriteTarget? =
        (if (laying) view.pageAt(e.x, e.y)?.first else view.writableAt(e.x, e.y))?.let { PageTarget(it) }

    // ---- Heading stencil (NOTE-07) ----

    private var stencilPage = -1
    private var stencilX = 0.0; private var stencilY = 0.0

    override val ownTool get() = stencilLevel != null

    override fun ownDown(e: MotionEvent): Boolean {
        val (page, x, y) = view.pageAt(e.x, e.y) ?: return false
        stencilPage = page; stencilX = x; stencilY = y
        view.draft = page to MmRect(x, y, x, y)
        return true
    }

    override fun ownMove(e: MotionEvent) { view.draft = stencilPage to stencilRect(e) }

    override fun ownUp(e: MotionEvent, done: Boolean) {
        if (done) {
            var r = stencilRect(e)
            // A tap places an area of the level's usual size, its top-left at the pen.
            if (r.width < 4.0 && r.height < 3.0) { val (w, h) = DEFAULT_SIZES[(stencilLevel ?: 1) - 1]; r = MmRect(stencilX, stencilY, stencilX + w, stencilY + h) }
            onStencil?.invoke(stencilPage, clampToPage(stencilPage, r))
        }
        view.draft = null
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

    // ---- Holding a heading with a finger or the tweezers (NOTE-07, OBJECT-06, OBJECT-16) ----

    /** The heading held and its page. */
    private var holding: Pair<Int, Heading>? = null
    private var downX = 0f; private var downY = 0f
    private var holdMoved = false
    private var grabX = 0.0; private var grabY = 0.0
    private var holdSpan = 0f
    private var holdW = 0.0; private var holdH = 0.0
    private val fingers = Fingers { true }

    /** The heading at ([x], [y]) and its page. What lies over it is held instead (WU-23). */
    private fun headingUnder(x: Float, y: Float): Pair<Int, Heading>? = if (view.lyingAt(x, y).isNotEmpty()) null
        else view.pageAt(x, y)?.let { (i, px, py) -> view.headingAt(i, px, py)?.let { i to it } }

    override fun canHold(x: Float, y: Float) = view.lyingAt(x, y).isNotEmpty() || headingUnder(x, y) != null

    override fun holdPaper(x: Float, y: Float, byPen: Boolean): Boolean {
        val (i, h) = headingUnder(x, y) ?: return false
        holding = i to h; holdMoved = false
        downX = x; downY = y
        val m = view.screenToPage(i); val p = floatArrayOf(x, y); m.mapPoints(p)
        grabX = p[0] - h.xMm; grabY = p[1] - h.yMm
        holdW = h.widthMm; holdH = h.heightMm; holdSpan = 0f
        view.hold(h)
        return true
    }

    override fun held(e: MotionEvent) {
        val (i, h) = holding ?: return
        when (e.actionMasked) {
            MotionEvent.ACTION_POINTER_DOWN -> { fingers.track(e); resizeFrom(fingers.span) }
            MotionEvent.ACTION_POINTER_UP -> resizeFrom(0f)
            MotionEvent.ACTION_MOVE -> dragHeading(e, i, h)
            MotionEvent.ACTION_UP, MotionEvent.ACTION_CANCEL -> dropHeading(h, done = e.actionMasked == MotionEvent.ACTION_UP)
        }
    }

    /** Two fingers [span] apart begin to size it from what it is now; 0 with one. */
    private fun resizeFrom(span: Float) { holdSpan = span; view.heldRect?.let { holdW = it.width; holdH = it.height } }

    private fun dragHeading(e: MotionEvent, i: Int, h: Heading) {
        // Fingers wobble while held: only a real drag moves it, so letting go opens the menu.
        if (hypot(e.x - downX, e.y - downY) > HOLD_DRIFT_DP * view.resources.displayMetrics.density) holdMoved = true
        if (!holdMoved && e.pointerCount < 2) return
        val m = view.screenToPage(i); val p = floatArrayOf(e.x, e.y); m.mapPoints(p)
        // Two fingers resize it (the first keeps moving it).
        var w = holdW; var hh = holdH
        if (e.pointerCount >= 2 && holdSpan > 0f) { fingers.track(e); val k = fingers.span / holdSpan; w = holdW * k; hh = holdH * k; holdMoved = true }
        val x = p[0] - grabX * (w / h.widthMm); val y = p[1] - grabY * (hh / h.heightMm)
        view.moveHeld(clampToPage(i, MmRect(x, y, x + w, y + hh)))
    }

    private fun dropHeading(h: Heading, done: Boolean) {
        val r = view.heldRect
        holding = null
        if (done && holdMoved && r != null) onHeadingMoved?.invoke(h, r) ?: view.drop(null)
        else { view.drop(null); if (done) onHeadingMenu?.invoke(h, downX, downY) }
    }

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
        override fun edited() { this@NotebookInput.edited() }
        override fun eraserCursor(at: Triple<Float, Float, Float>?) { view.eraser = at; view.invalidate() }
    }

    companion object {
        /** Usual sizes of H1 to H3 areas placed by a tap, in millimetres. */
        private val DEFAULT_SIZES = listOf(90.0 to 16.0, 70.0 to 12.0, 50.0 to 9.0)
        /** After a hold, how far a finger may wander before it counts as a drag (shared with the page overview). */
        const val HOLD_DRIFT_DP = PageOverview.HOLD_DRIFT_DP
    }
}
