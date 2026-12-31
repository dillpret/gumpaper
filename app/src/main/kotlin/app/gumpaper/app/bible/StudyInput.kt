package app.gumpaper.app.bible

import android.graphics.Matrix
import android.graphics.Path
import android.graphics.RectF
import android.view.MotionEvent
import androidx.ink.authoring.InProgressStrokesView
import app.gumpaper.app.surface.PaperTouch
import app.gumpaper.app.surface.Pen
import app.gumpaper.app.surface.TouchRule
import app.gumpaper.app.surface.WriteTarget
import app.gumpaper.core.Id
import app.gumpaper.core.MmRect
import app.gumpaper.core.edit.Op
import app.gumpaper.core.ink.Placement2D
import app.gumpaper.core.ink.Region
import app.gumpaper.core.ink.SurfacePlacement
import app.gumpaper.core.ink.SurfaceStack
import app.gumpaper.core.model.Annotation
import app.gumpaper.core.model.BrushStyle
import app.gumpaper.core.model.Mark
import app.gumpaper.core.model.Surface
import app.gumpaper.core.model.SurfaceKind
import app.gumpaper.core.notes.NoteFocus
import app.gumpaper.ink.Brushes
import app.gumpaper.store.Document

/**
 * The pen and fingers on the study page (WU-09, WU-10): [PaperTouch] as in a notebook, and what only
 * the Bible has. The magic margin lies beside the page and takes the fingers and ink that land on
 * it; marks join notes; and verses, note labels and backlinks answer a finger.
 */
class StudyInput(
    private val view: StudyView,
    ipv: InProgressStrokesView,
    doc: Document,
    private val workspace: Id,
) : PaperTouch(view, ipv, doc, workspace) {

    enum class Tool { PEN, ERASER }

    var tool: Tool
        get() = if (erasing) Tool.ERASER else Tool.PEN
        set(v) { erasing = v == Tool.ERASER }
    /** Eraser radius in screen pixels (the prototype's fine eraser). */
    var eraserRadiusPx = 9f
    override val eraserPx get() = eraserRadiusPx

    // ---- The margin and the divider ----

    /** The magic margin right of the divider; gestures that start there go to it. */
    var margin: MarginView? = null
    /** Screen x (in this view) where the margin starts. */
    var marginLeft = Float.MAX_VALUE
    /** Right edge of the margin panel in ink-view pixels (the screen edge for right-handed use). */
    var marginRight = Float.MAX_VALUE
    /** Screen x span of the divider: touches there pass through to it. */
    var dividerSpan: ClosedFloatingPointRange<Float>? = null
    /** Writing in a margin section focuses its note (ANNO-13); the depth grows the section live (MARGIN-09). */
    var onSectionWriting: ((MarginView.Section, Double?) -> Unit)? = null
    /** Which note new marks join (Section 6). */
    var notes: NoteFocus? = null

    override fun passes(e: MotionEvent) = dividerSpan?.contains(e.x) == true

    /** The margin, when it lies under ink-view point [x]. */
    private fun marginAt(x: Float): MarginView? = margin?.takeIf { x >= marginLeft && x < marginRight }
    override fun sideAt(x: Float): Side = marginAt(x)?.let(::marginSide) ?: super.sideAt(x)
    private fun marginSide(m: MarginView) = Side(m.clipGestures, m.layer, marginLeft, inMargin = true)
    override val pending: Boolean get() = super.pending || margin?.layer?.pending != null

    /** The gesture under way began in the margin. */
    private var fingersOn: MarginView? = null
    private var downX = 0f; private var downY = 0f; private var moved = false

    override fun fingers(e: MotionEvent) {
        // A palm on the margin moves nothing either (CTRL-04): [finger] leaves its whole gesture out.
        if (e.actionMasked == MotionEvent.ACTION_DOWN) fingersOn = if (isPalm(e)) null else marginAt(e.x)
        else crossed(fingersOn?.let(::marginSide) ?: super.sideAt(e.x), e, pen = false)?.let { fingersOn = if (it.inMargin) margin else null }
        val m = fingersOn
        // The Bible panel sits right of the margin for left-handed use (CTRL-02): fingers work in its coordinates.
        val left = if (m != null) marginLeft else view.left.toFloat()
        if (left == 0f && m == null) { finger(e); return }
        e.offsetLocation(-left, 0f)
        try { if (m != null) marginFinger(m, e) else finger(e) } finally { e.offsetLocation(left, 0f) }
    }

    /**
     * Something still being placed is carried over the divider: lays it in the hand on the other
     * side, given the finger's place on the side it leaves and on the one it comes to. False when
     * there is nowhere for it there.
     */
    var onCross: ((fromX: Float, toX: Float, y: Float, inMargin: Boolean) -> Boolean)? = null

    override fun crossed(from: Side, e: MotionEvent, pen: Boolean): Side? {
        if (e.actionMasked != MotionEvent.ACTION_MOVE || e.pointerCount != 1 || passes(e)) return null
        if (from.layer.pending == null || !from.gestures.carrying) return null
        val to = sideAt(e.x)
        if (to.inMargin == from.inMargin) return null
        // It follows this far first, so it is held on the other side just where it was held on this one.
        e.offsetLocation(-from.left, 0f); from.gestures.touch(e); e.offsetLocation(from.left, 0f)
        if (onCross?.invoke(e.x - from.left, e.x - to.left, e.y, to.inMargin) != true) return null
        if (from.inMargin) from.gestures.cancel() else cancelLift()
        to.gestures.carryOn(to.layer.pending ?: return null, e.x - to.left, e.y, pen)
        if (!pen && !to.inMargin) carriedHere()
        return to
    }

    override fun cancelHold() { super.cancelHold(); margin?.cancelHold() }

    private fun marginFinger(m: MarginView, e: MotionEvent) {
        when (e.actionMasked) {
            MotionEvent.ACTION_DOWN -> { downX = e.x; downY = e.y; moved = false }
            MotionEvent.ACTION_POINTER_DOWN -> moved = true
            MotionEvent.ACTION_MOVE -> if (TouchRule.moved(m.context, downX, downY, e.x, e.y)) moved = true
            // Laid down: the margin sees a cancelled gesture, not a tap (no focus change).
            MotionEvent.ACTION_UP -> if (!moved && !m.clipGestures.carrying && (placing ?: fingerLetters)?.invoke(e.x, e.y, true) == true) e.action = MotionEvent.ACTION_CANCEL
        }
        m.touch(e)
    }

    // ---- What a finger finds on the page ----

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
    /** XREF-01: whether a finger held at a view point would open something (a verse, a marker or a clipping). */
    var canHold: ((Float, Float) -> Boolean)? = null

    override fun canHold(x: Float, y: Float) = canHold?.invoke(x, y) == true
    override fun holdPaper(x: Float, y: Float, byPen: Boolean) = !byPen && onHold?.invoke(x, y) == true

    override fun tapPaper(x: Float, y: Float): Boolean {
        view.backlinkAt(x, y)?.let { onBacklinkTap?.invoke(it); return true }
        if (view.onLabel(x, y)) { view.tapLabel(x, y)?.let { onLabelTap?.invoke(it) }; return true }
        view.spreadY = null
        return false
    }

    // ---- Where the pen writes ----

    override fun targetAt(e: MotionEvent, laying: Boolean): WriteTarget? {
        // Ruled lines and the clipping take no ink; only a section's writing area does.
        marginAt(e.x)?.let { m -> return m.writableAt(e.x - marginLeft, e.y)?.let { SectionTarget(m, it) } }
        return if (view.surface != null && view.layout != null) PageTarget(e.x, e.y) else null
    }

    override fun began(t: WriteTarget) { (t as? SectionTarget)?.let { onSectionWriting?.invoke(it.sec, null) } }

    /** The bound scroll in the Bible panel: the whole page, but never under the margin. */
    private inner class PageTarget(downX: Float, downY: Float) : WriteTarget() {
        override val surface = view.surface!!
        /** The stroke starts on something lying there: it is that thing's own ink, not a note's (OBJECT-01). */
        private val onClip = view.toSurface(downX - view.left, downY).let { (x, y) -> view.layer.covers(surface, x, y) }
        override fun shown(on: Id, s: BrushStyle) = view.shown(on, s)
        override fun under(vx: Float, vy: Float) = toSurface(vx, vy).let { (x, y) -> view.layer.topAt(surface, x, y) } ?: surface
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
        override fun edited() { this@StudyInput.edited() }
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
        override fun shown(on: Id, s: BrushStyle) = view.shown(on, s, m.layer)
        override fun under(vx: Float, vy: Float) = toSurface(vx, vy).let { (x, y) -> m.layer.topAt(surface, x, y) } ?: surface
        override val paper get() = MmRect(0.0, 0.0, m.widthFrom(sec, 0.0), 1e9)
        // Nothing crosses the ruled line or the vertical rule: the writable area starts at the origin.
        override fun stack(erasing: Boolean) = SurfaceStack(m.layer.stack(surface, erasing = erasing) + SurfaceStack.Layer(SurfacePlacement(surface, Placement2D.at(0.0, 0.0), Region.rect(MmRect(0.0, 0.0, 100_000.0, 100_000.0)))))
        // Writing deeper grows the section live (MARGIN-09).
        override fun moved(vx: Float, vy: Float) { onSectionWriting?.invoke(sec, m.scrollY + vy / m.pxPerMm - sec.originY) }
        override fun edited() { this@StudyInput.edited() }
        override fun eraserCursor(at: Triple<Float, Float, Float>?) { m.eraser = at?.let { Triple(it.first - marginLeft, it.second, it.third) }; m.invalidate() }
        // The writing area right of the vertical rule, or under the clipping when it sits above
        // (the section grows downwards while writing, so the bottom stays open).
        override fun wetArea() = Path().apply {
            addRect(marginLeft + maxOf(0f, m.screenX(sec.originX)), maxOf(0f, m.screenY(sec.originY)), minOf(marginRight, marginLeft + m.width), 1e6f, Path.Direction.CW)
        }
    }

    /** A new note on the scroll on screen with its (still empty) margin section, coloured like the tool (LABEL-02). */
    private fun newNote(argb: Int): Pair<Annotation, Surface> {
        val now = System.currentTimeMillis()
        val scroll = view.surface!!
        val section = Surface(Id.new(now), workspace, SurfaceKind.MARGIN_SECTION,
            parent = scroll, orderKey = "", size = null, createdAt = now, modifiedAt = now)
        return Annotation(Id.new(now), workspace, scroll, section.id, null, argb or 0xFF000000.toInt(), now) to section
    }
}
