package app.gumpaper.app.bag

import android.animation.Animator
import android.animation.AnimatorListenerAdapter
import android.animation.ValueAnimator
import android.graphics.Canvas
import android.graphics.DashPathEffect
import android.graphics.LinearGradient
import android.graphics.Paint
import android.graphics.Path
import android.graphics.RectF
import android.graphics.Shader
import android.view.View
import app.gumpaper.app.letters.StyleSample
import app.gumpaper.app.surface.MovingPart
import app.gumpaper.app.ui.Shade
import app.gumpaper.core.Id
import app.gumpaper.core.bag.Arrange
import app.gumpaper.core.bag.BagContents
import app.gumpaper.core.bag.BagInk
import app.gumpaper.core.bag.LabelInk
import app.gumpaper.core.bag.Laid
import app.gumpaper.core.model.ContainerKind
import app.gumpaper.core.model.Divider
import app.gumpaper.core.model.LetterStyle
import app.gumpaper.core.model.Sheet
import app.gumpaper.core.model.ToolType
import app.gumpaper.text.decor.Decor

/**
 * Draws one divider face of the open bag with its tab row and the items on it, in millimetres
 * (the caller scales the canvas), and finds what is under a point. Pouches and pen rolls are
 * stitched to the face; one of them can be open in place at a time (BAG-05, BAG-16), showing its
 * contents in a row. Shared by the workshop and the
 * study bag so both show the same object (BAG-01, BAG-03).
 */
class BagFace(internal val art: BagArt, private val inkArt: BagInkArt? = art.inkArt()) {
    private val styleOf get() = art.styleOf
    private val tools get() = art.tools
    /** Screen pixels per face millimetre, set by the view before drawing (the ink renderer's detail level). */
    var pxPerMm = 4f
    /** What is shown lying on the face instead of what is stored, while it is being changed. */
    var things: Decor? = null
    /** The line still under the pen, on [liveOwner]. */
    private var live: LiveLine? = null
    /** The wearer's ink while a stroke or rub-out is under way (converted to object ink, or part rubbed out). */
    private var liveBase: LabelInk? = null
    private var liveOwner: Id? = null
    /** Where the line under the pen is in the scene, so that each point redraws only it. */
    val moving = MovingPart("line")
    private var liveDecor: Decor? = null

    /** What [owner] shows now: its working copy while the pen is on it, else [label]. */
    fun shown(owner: Id?, label: LabelInk): LabelInk = if (owner != null && owner == liveOwner) liveBase ?: label else label

    /** What is laid on [owner] now: its working copy while the eraser is on it, else what is [laid] there. */
    fun shown(owner: Id, laid: Laid?): Decor = liveDecor?.takeIf { owner == liveOwner } ?: art.decor.decor(owner, laid)

    /**
     * Draws [on]'s own [ink] and then [decor] lying over it (LETTER-04). The line under the pen
     * runs over things, which take it when the pen lifts, but beneath bare letters.
     */
    fun drawWorn(canvas: Canvas, on: DecorArt.Worn, ink: LabelInk, decor: Decor) {
        val over = live?.takeIf { liveOwner == on.id && DecorArt.takesInk(decor) }
        if (over == null) drawInk(canvas, on.id, ink) else drawBase(canvas, ink)
        art.decor.draw(canvas, on, decor, pxPerMm)
        if (over != null) drawWithLine(canvas, LabelInk.BLANK, over)
    }

    /** Whether a working copy of [owner]'s ink is in the scene already, with [line] under the pen or not, so that a new one only redraws [moving]. */
    fun working(owner: Id, line: Boolean) = moving.placed && owner == liveOwner && liveDecor == null && line == (live != null)

    /** Ink without the line under the pen. */
    fun drawBase(canvas: Canvas, ink: LabelInk) { if (ink.hasInk) inkArt?.draw(canvas, ink, pxPerMm) ?: ink.strokes.forEach { LabelArt.stroke(canvas, it) } }

    /** [setWorking], and whether what is recorded of the scene still stands with only the line drawn again. */
    fun showWorking(owner: Id?, base: LabelInk?, line: LiveLine?, decor: Decor?): Boolean {
        val same = owner != null && decor == null && working(owner, line != null)
        setWorking(owner, base, line, decor); if (same) moving.again()
        return same
    }

    /** Starts showing a working copy of [owner]'s ink; [line] is the one being drawn, if any. */
    fun setWorking(owner: Id?, base: LabelInk?, line: LiveLine?, decor: Decor? = null) {
        liveOwner = owner; liveBase = base; liveDecor = decor; live = line.takeIf { owner != null }; if (owner == null) { moving.release(); inkArt?.release() }
    }

    /** Ink written on the bag, at 1:1 in the canvas's millimetres (owner, 2026-12-19). */
    fun drawInk(canvas: Canvas, owner: Id, label: LabelInk) = live.let { line -> when {
        owner != liveOwner -> drawBase(canvas, label)
        line != null -> drawWithLine(canvas, liveBase ?: label, line)
        // While it is rubbed out, what is left of it.
        label.hasInk -> moving.place(canvas) { c -> inkArt?.drawRubbed(c, liveBase ?: label, pxPerMm) }
    } }

    /** [ink] with [line] among it: a highlighter goes beneath what is written there already. Only the line is drawn again as it goes on. */
    private fun drawWithLine(canvas: Canvas, ink: LabelInk, line: LiveLine) {
        inkArt?.drawAround(canvas, ink, pxPerMm, line.style) { at -> moving.place(at) { c -> live?.let { inkArt.drawLine(c, it, pxPerMm) } } }
    }

    companion object {
        const val FACE_W = 250.0
        const val FACE_H = 150.0
        const val TAB_W = 28.0
        const val TAB_H = 11.0
        const val ADD_TAB_X = 0.98f
        const val ROLL_PITCH = 14f
        const val POUCH_PITCH = 17f
        /** Containers keep this far inside the face's edge, in millimetres. */
        const val EDGE = 4f
        /** How opaque the tool in hand is in its home spot. */
        const val GHOST_ALPHA = 80
        /** How much is left to see of a divider that is out on the desk. */
        private const val GONE_ALPHA = 70
        /** Pockets: where the front panel starts below the tools' tops, and how tall it is. */
        const val POCKET_LIP = 34f
        const val POCKET_H = 102f
        /** How far a pocket's tools come up at a tap, and how far apart they then stand. */
        const val POCKET_RAISE = 14f
        private const val POCKET_SPREAD = 23f
        /** An open pouch: where its front lip starts below its top. */
        const val POUCH_LIP = 66f
        /** A loop: its band's top and bottom below the held tool's top, and its width. */
        const val LOOP_BAND_TOP = 40f
        private const val STICKER_ROW = 27f
        /** How large a page corner is to a fingertip. */
        internal const val LEAF_MM = 13f
        const val LOOP_BAND_BOTTOM = 50f
        const val LOOP_W = 20f
        /** The sticker book: closed, and open at a pair of pages with stickers in rows. */
        const val BOOK_W = 50f; const val BOOK_H = 62f
        const val SPREAD_W = 158f; const val SPREAD_H = 118f
        const val BOOK_COLS = 3; const val BOOK_ROWS = 4
        const val PER_SPREAD = 2 * BOOK_COLS * BOOK_ROWS
        /** The tape ring: closed, a stack of rolls on a strap; open, rows of rolls hung side by side. */
        const val RING_W = 38f; const val RING_H = 84f
        const val ROLL_CELL = 34f; const val ROLL_ROW = 33f
        const val RING_SCALE = 1.32f
        const val RING_COLS = 5; const val RING_ROWS = 4
        /** The type case: shut, a small drawer; open, a tray with a compartment for each lettering style. */
        const val CASE_W = 58f; const val CASE_H = 40f
        const val CASE_CELL = 26f; const val CASE_ROW = 29f; const val CASE_RIM = 5f
        const val CASE_COLS = 5; const val CASE_ROWS = 4
    }

    private val bagPaint = Paint(Paint.ANTI_ALIAS_FLAG)
    private val stitch = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.STROKE; color = 0x99F5E9D4.toInt(); pathEffect = DashPathEffect(floatArrayOf(2.2f, 1.6f), 0f); strokeWidth = 0.45f }
    private val shadow = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = 0x33000000 }
    private val r = RectF()

    /**
     * The tool in hand, and a ruler lying out, drawn faded in their home spots (owner, 2026-12-20):
     * the spot is still their place in the bag, but the tool itself is out being used.
     */
    var ghosts: Set<Id> = emptySet()

    /** This is one divider out on the desk (BAG-22): no other tabs, and outlines for the tools and books that stayed in the bag. */
    var alone = false
    /** The divider or book that is out on the desk: its place here is faint. */
    var lifted: Id? = null
    private val outlines = Outlines()

    private inline fun faded(canvas: Canvas, id: Id?, draw: () -> Unit) {
        if (id != null && id in ghosts) { canvas.saveLayerAlpha(null, GHOST_ALPHA); draw(); canvas.restore() } else draw()
    }

    /** How many places a Keepsake was used, up to [KeepsakeArt.PEEKING]: its pocket's prints peek out (TAG-05). */
    var prints: (Id) -> Int = { 0 }

    /** The tool a clipping pocket belongs to, also while it is out in a quick slot. */
    private fun keepsakeTool(contents: BagContents, pocket: Id): ToolType = contents.keepsake(pocket)?.stationery?.tool ?: contents.trashedOrLiveIn(pocket).firstOrNull()?.stationery?.tool ?: ToolType.PEN

    /** A tab being dragged sideways: its divider and where it is now, drawn there until it lands. */
    var tabOverride: Pair<Id, Float>? = null
    /** A tab something is being dragged onto: drawn lifted and ringed so the drop target is clear. */
    var hoverTab: Id? = null
    private val ring = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.STROKE; strokeWidth = 1.4f; color = 0xFFFFF3D6.toInt() }

    private fun tx(d: Divider): Float = tabOverride?.takeIf { it.first == d.id }?.second ?: d.tabX

    fun draw(canvas: Canvas, contents: BagContents, divider: Id?, skip: Id? = null, addTab: Boolean = false, open: Id? = null, books: List<BagBook> = emptyList()) {
        labelOf = contents::label
        val dividers = contents.liveDividers
        val cur = dividers.firstOrNull { it.id == divider }
        // Tabs: the others behind, the current one joined to its face (BAG-03).
        if (!alone) for (d in dividers) if (d.id != divider) {
            val lift = if (d.id == hoverTab) 3f else 0f
            canvas.save(); canvas.translate(0f, -lift)
            tab(canvas, tx(d), d.argb, d.icon, false, contents.label(d.id), d.id)
            if (lift > 0f) { val x = (FACE_W - TAB_W).toFloat() * tx(d); r.set(x - 1f, -TAB_H.toFloat() - 1f, x + TAB_W.toFloat() + 1f, 3f); canvas.drawRoundRect(r, 4f, 4f, ring) }
            canvas.restore()
        }
        if (addTab) tab(canvas, ADD_TAB_X, 0xFF9C8A70.toInt(), "+", false, LabelInk.EMPTY)
        val gone = cur != null && cur.id == lifted
        if (gone) canvas.saveLayerAlpha(null, GONE_ALPHA)
        cloth(canvas, contents, cur)
        if (gone) canvas.restore()
        if (cur != null) outlines.on(cur.argb)
        if (divider == null) return
        // Books lie on the backing, closed containers over them and loose tools over those, so nothing
        // small is lost under a book; the open container lies over everything (owner, 2026-12-23).
        for (b in books) if (b.id != skip) { if (alone || b.id == lifted) outlines.book(canvas, b) else faded(canvas, b.id) { b.draw(canvas, this) } }
        for (h in contents.containersOn(divider)) if (h.container.id != open && h.container.id != skip && h.container.id != animating) { if (gone) emptied(canvas, contents, h, skip) else drawContainer(canvas, contents, h, false, skip) }
        for (it in contents.itemsOn(divider)) {
            if (it.stationery.id == skip) continue
            faded(canvas, it.stationery.id) {
                drawItem(canvas, it.stationery.tool, it.stationery.style, it.place.xMm.toFloat(), it.place.yMm.toFloat(), it.place.rotDeg, false, contents.label(it.stationery.id), it.stationery.id)
            }
        }
        drawOpened(canvas, contents, divider, open, skip)
    }

    /** Divider [cur], or bare leather: its shadow, its cloth with what is written and laid on it, and its tab. */
    private fun cloth(canvas: Canvas, contents: BagContents, cur: Divider?) {
        r.set(1.2f, 1.6f, FACE_W.toFloat() + 1.2f, FACE_H.toFloat() + 1.6f); canvas.drawRoundRect(r, 6f, 6f, shadow)
        backing(canvas, cur?.argb ?: 0xFF7A5C3E.toInt())
        if (cur == null) return
        // Ink written on the divider's own face, under everything held on it.
        canvas.save(); r.set(0f, 0f, FACE_W.toFloat(), FACE_H.toFloat()); canvas.clipRect(r)
        val owner = BagInk.faceOf(cur.id); val ink = shown(owner, contents.label(owner))
        val on = DecorArt.Worn(owner, FACE_W.toFloat(), FACE_H.toFloat(), 6f, cur.argb, DecorArt.stampOf(ink)) { c -> backing(c, cur.argb); drawBase(c, ink) }
        drawWorn(canvas, on, ink, things ?: shown(owner, contents.decorOn(owner)))
        canvas.restore()
        tab(canvas, tx(cur), cur.argb, cur.icon, true, contents.label(cur.id), cur.id)
    }

    /** A holder that went out onto the desk with its divider: it is faint, but the tools that stood in it are still here to take. */
    private fun emptied(canvas: Canvas, contents: BagContents, h: BagContents.Holder, skip: Id?) {
        canvas.saveLayerAlpha(null, 2 * GONE_ALPHA); drawContainer(canvas, contents, h, false, skip); canvas.restore()
        if (h.container.kind == ContainerKind.POCKET || h.container.kind == ContainerKind.LOOP) drawInside(canvas, h, bounds(contents, h, false, cb), contents.itemsIn(h.container.id), skip)
    }

    /** The open holder, and one that is opening or closing: over everything else, or with nothing under them (BAG-21). */
    fun drawOpened(canvas: Canvas, contents: BagContents, divider: Id?, open: Id?, skip: Id? = null) {
        labelOf = contents::label
        for (h in holdersOn(contents, divider, open)) when (h.id) {
            skip -> Unit
            animating -> drawOpening(canvas, contents, h, openness, skip)
            open -> { drawContainer(canvas, contents, h, true, skip); if (editPills && h.container.kind.opens) pill.draw(canvas, editPillRect(contents, h, RectF())) }
        }
    }

    /** The holders that show with [open] open: those on [divider], and over them one out of a quick slot (BAG-21), which needs no divider. */
    fun holdersOn(contents: BagContents, divider: Id?, open: Id?): List<BagContents.Holder> =
        divider?.let(contents::containersOn).orEmpty() + listOfNotNull(open, animating).distinct().filter(contents::inQuickSlot).mapNotNull(contents::container)

    /** A divider's own cloth, stitched round its edge. */
    private fun backing(canvas: Canvas, argb: Int) {
        bagPaint.color = argb
        r.set(0f, 0f, FACE_W.toFloat(), FACE_H.toFloat()); canvas.drawRoundRect(r, 6f, 6f, bagPaint)
        r.inset(3f, 3f); canvas.drawRoundRect(r, 4f, 4f, stitch)
    }

    private val from = RectF(); private val to = RectF(); private val mid = RectF()

    /**
     * A container part way open: the open one revealed from the closed outline outward while the
     * closed one fades, so it unrolls or unzips in place instead of popping (owner, 2026-12-19).
     */
    private fun drawOpening(canvas: Canvas, contents: BagContents, h: BagContents.Holder, t: Float, skip: Id?) {
        bounds(contents, h, false, from); bounds(contents, h, true, to)
        // Out of a quick slot it comes down from under the flap, where a small one of it goes on hanging.
        val slotted = contents.inQuickSlot(h.id)
        if (slotted) from.set(from.centerX() - HolderOnFlap.WIDE / 2, to.top, from.centerX() + HolderOnFlap.WIDE / 2, to.top)
        val e = 1f - (1f - t) * (1f - t) * (1f - t)
        mid.set(from.left + (to.left - from.left) * e, from.top + (to.top - from.top) * e, from.right + (to.right - from.right) * e, from.bottom + (to.bottom - from.bottom) * e)
        if (h.container.kind == ContainerKind.POCKET) { drawContainer(canvas, contents, h, true, skip, RectF(mid), e); return }
        canvas.save(); canvas.clipRect(mid.left - 1f, mid.top - 1f, mid.right + 2f, mid.bottom + 2f)
        canvas.saveLayerAlpha(null, (255 * (t * 1.5f).coerceAtMost(1f)).toInt())
        drawContainer(canvas, contents, h, true, skip)
        canvas.restore(); canvas.restore()
        if (t < 1f && !slotted) { canvas.saveLayerAlpha(null, (255 * (1f - t) * (1f - t)).toInt()); drawContainer(canvas, contents, h, false, skip); canvas.restore() }
    }

    /** Closed and open sizes, in millimetres. An open pouch is never narrower than the closed one. */
    private fun closedSize(contents: BagContents, h: BagContents.Holder) = when (h.container.kind) {
        ContainerKind.PEN_ROLL -> 26f to 96f
        ContainerKind.POUCH -> 74f to 36f
        ContainerKind.STICKER_BOOK -> BOOK_W to BOOK_H
        ContainerKind.TAPE_RING -> RING_W to RING_H
        ContainerKind.KEEPSAKE -> KeepsakeArt.size(keepsakeTool(contents, h.container.id))
        ContainerKind.TYPE_CASE -> CASE_W to CASE_H
        // A pocket widens with what it holds.
        ContainerKind.POCKET -> pocketWidth(contents.itemsIn(h.container.id).size, POUCH_PITCH) to POCKET_H
        // A loop is as wide as the tool it holds, plus a little to wrap round it (owner, 2026-12-20).
        ContainerKind.LOOP -> (contents.itemsIn(h.container.id).firstOrNull()?.let { ToolSize.of(it.stationery.tool).widthMm + 6f } ?: LOOP_W).coerceAtLeast(14f) to 100f
    }

    /** A pocket's width with its [n] tools [pitch] apart, closer when there are too many for the face. */
    private fun pocketWidth(n: Int, pitch: Float) = (16f + maxOf(n, 2) * pitch).coerceAtMost(FACE_W.toFloat() - 2 * EDGE)

    private fun openSize(contents: BagContents, h: BagContents.Holder): Pair<Float, Float> {
        val n = contents.itemsIn(h.container.id).size
        return when (h.container.kind) {
            ContainerKind.PEN_ROLL -> (16f + maxOf(n, 3) * ROLL_PITCH) to 112f
            ContainerKind.POUCH -> maxOf(closedSize(contents, h).first, 16f + maxOf(n, 3) * POUCH_PITCH) to 112f
            ContainerKind.LOOP, ContainerKind.KEEPSAKE -> closedSize(contents, h)
            ContainerKind.POCKET -> pocketWidth(n, POCKET_SPREAD) to POCKET_H + POCKET_RAISE
            ContainerKind.STICKER_BOOK -> SPREAD_W to SPREAD_H
            ContainerKind.TYPE_CASE -> { val cols = caseCols(n); (2 * CASE_RIM + cols * caseCell(cols)) to (2 * CASE_RIM + maxOf(1, (n + cols - 1) / cols) * CASE_ROW) }
            ContainerKind.TAPE_RING -> { val cols = ringCols(n); (14f + cols * rollCell(cols)) to (13f + maxOf(1, (n + cols - 1) / cols) * ROLL_ROW) }
        }
    }

    /** How many rolls hang side by side on an open ring holding [n], and how far apart: closer once there are very many. */
    private fun ringCols(n: Int) = if (n <= 3) 3 else maxOf(minOf(n, RING_COLS), (n + RING_ROWS - 1) / RING_ROWS)
    private fun rollCell(cols: Int) = minOf(ROLL_CELL, (FACE_W.toFloat() - 2 * EDGE - 14f) / cols)
    private var ringHolds = 0
    /** The same for the compartments of a type case. */
    private fun caseCols(n: Int) = maxOf(CASE_COLS, (n + CASE_ROWS - 1) / CASE_ROWS)
    private fun caseCell(cols: Int) = minOf(CASE_CELL, (FACE_W.toFloat() - 2 * EDGE - 2 * CASE_RIM) / cols)

    /**
     * A container's outline in face millimetres. Its place is where it sits closed; opening grows
     * it from there, rightward and downward if there is room, otherwise back from its far edge, so
     * opening and closing never move where the closed one sits (owner, 2026-12-19: a pouch on the
     * far right jumped when it closed).
     */
    fun bounds(contents: BagContents, h: BagContents.Holder, open: Boolean, out: RectF = RectF()): RectF {
        val (cw, ch) = closedSize(contents, h)
        val slot = if (h.id in contents.quickSlotIds) contents.onFlap.indexOfFirst { it.id == h.id } else -1
        if (slot >= 0) return if (open) underFlap(slot, openSize(contents, h), out) else out.apply { val x = CoverFlap.slotX(slot); set(x - cw / 2, WorkshopView.HINGE - ch / 2, x + cw / 2, WorkshopView.HINGE + ch / 2) }
        val cx = h.place.xMm.toFloat().coerceIn(EDGE, FACE_W.toFloat() - EDGE - cw)
        val cy = h.place.yMm.toFloat().coerceIn(EDGE, FACE_H.toFloat() - EDGE - ch)
        if (!open || !h.container.kind.opens) return out.apply { set(cx, cy, cx + cw, cy + ch) }
        val (ow, oh) = openSize(contents, h)
        // A pocket is sewn on: only its tools move, up and out to both sides as far as there is room.
        if (h.container.kind == ContainerKind.POCKET) return out.apply { left = (cx + (cw - ow) / 2).coerceIn(EDGE, FACE_W.toFloat() - EDGE - ow); set(left, maxOf(EDGE, cy - POCKET_RAISE), left + ow, cy + ch) }
        var x = if (cx + ow <= FACE_W - EDGE) cx else cx + cw - ow
        var y = if (cy + oh <= FACE_H - EDGE) cy else cy + ch - oh
        x = x.coerceIn(EDGE, (FACE_W.toFloat() - EDGE - ow).coerceAtLeast(EDGE))
        y = y.coerceIn(EDGE, (FACE_H.toFloat() - EDGE - oh).coerceAtLeast(EDGE))
        return out.apply { set(x, y, x + ow, y + oh) }
    }

    /** Where a holder out of quick slot [slot] lies open: just under the flap, below its slot as far as there is room. */
    private fun underFlap(slot: Int, size: Pair<Float, Float>, out: RectF): RectF {
        val (w, h) = size
        val x = (CoverFlap.slotX(slot) - w / 2).coerceIn(EDGE, (FACE_W.toFloat() - EDGE - w).coerceAtLeast(EDGE))
        return out.apply { set(x, 2 * EDGE, x + w, 2 * EDGE + h) }
    }

    /**
     * The place to store for an open container dropped with its open outline's top-left at
     * ([left], [top]): it keeps the edge it grew from, so it opens again exactly there.
     */
    fun placeForOpenAt(contents: BagContents, h: BagContents.Holder, left: Float, top: Float): Pair<Double, Double> {
        if (!h.container.kind.opens) return left.toDouble() to top.toDouble()
        val (cw, ch) = closedSize(contents, h); val (ow, oh) = openSize(contents, h)
        val l = left.coerceIn(EDGE, (FACE_W.toFloat() - EDGE - ow).coerceAtLeast(EDGE))
        val t = top.coerceIn(EDGE, (FACE_H.toFloat() - EDGE - oh).coerceAtLeast(EDGE))
        // Out of a quick slot, it opens again from its corner.
        if (contents.inQuickSlot(h.id)) return l.toDouble() to t.toDouble()
        val now = bounds(contents, h, true, RectF()); val closed = bounds(contents, h, false, RectF())
        if (h.container.kind == ContainerKind.POCKET) return (left + closed.left - now.left).toDouble() to (top + closed.top - now.top).toDouble()
        // Grown back from the right (or bottom) edge: keep the closed one under that edge.
        val x = if (now.left < closed.left - 0.5f) l + ow - cw else l
        val y = if (now.top < closed.top - 0.5f) t + oh - ch else t
        return x.toDouble() to y.toDouble()
    }

    /** The container opening or closing right now, and how open it is (0 closed, 1 open). */
    var animating: Id? = null
        private set
    var openness = 1f
        private set
    private var anim: ValueAnimator? = null

    /** Plays [id] opening or closing in [view] over a quarter second; instant with animations off (ACC-01). */
    fun animate(view: View, id: Id, opening: Boolean) {
        anim?.cancel(); anim = null
        if (!ValueAnimator.areAnimatorsEnabled()) { animating = null; view.invalidate(); return }
        animating = id; openness = if (opening) 0f else 1f
        anim = ValueAnimator.ofFloat(openness, if (opening) 1f else 0f).apply {
            duration = 240
            addUpdateListener { openness = it.animatedValue as Float; view.invalidate() }
            addListener(object : AnimatorListenerAdapter() {
                override fun onAnimationEnd(a: Animator) { if (anim === a) { animating = null; anim = null; view.invalidate() } }
            })
            start()
        }
    }

    /** Where the [i]th item of an open container stands: its centre x and top y. */
    private fun slot(h: BagContents.Holder, b: RectF, i: Int): Pair<Float, Float> {
        if (h.container.kind == ContainerKind.STICKER_BOOK) {
            val on = i % PER_SPREAD; val page = on / (BOOK_COLS * BOOK_ROWS); val at = on % (BOOK_COLS * BOOK_ROWS)
            val pw = b.width() / 2; val cw = (pw - 14f) / BOOK_COLS
            return (b.left + page * pw + 7f + cw * (at % BOOK_COLS + 0.5f)) to (b.top + 6f + (at / BOOK_COLS) * STICKER_ROW)
        }
        if (h.container.kind == ContainerKind.TAPE_RING) {
            val cols = ringCols(ringHolds); val col = i % cols; val cell = rollCell(cols)
            // The cord sags a little in the middle, and the rolls hang along it.
            val t = (col + 0.5f) / cols * 2 - 1
            return (b.left + 7f + cell * (col + 0.5f)) to (b.top + 5f + (i / cols) * ROLL_ROW + 2.6f * (1 - t * t))
        }
        if (h.container.kind == ContainerKind.TYPE_CASE) {
            val cols = caseCols(ringHolds); val cell = caseCell(cols)
            return (b.left + CASE_RIM + cell * (i % cols + 0.5f)) to (b.top + CASE_RIM + (i / cols) * CASE_ROW + (CASE_ROW - ToolSize.of(ToolType.LETTERING).lengthMm) / 2)
        }
        if (h.container.kind == ContainerKind.LOOP) return b.centerX() to b.top
        if (h.container.kind == ContainerKind.POCKET) return (b.left + 8f + pocketPitch(b, ringHolds) * (i + 0.5f)) to (b.top + 1f)
        val pitch = if (h.container.kind == ContainerKind.PEN_ROLL) ROLL_PITCH else POUCH_PITCH
        return (b.left + 8f + pitch * i + pitch / 2) to (b.top + 5f)
    }

    private fun pocketPitch(b: RectF, n: Int) = (b.width() - 16f) / maxOf(n, 2)

    /** Which pair of pages each sticker book lies open at (BAG-16: leafed through), the same wherever the bag is shown. */
    private val spreads get() = art.leafedTo
    internal fun spreadCount(contents: BagContents, book: Id) = (contents.itemsIn(book).size + PER_SPREAD - 1).coerceAtLeast(PER_SPREAD) / PER_SPREAD
    fun spreadOf(contents: BagContents, book: Id): Int = (spreads[book] ?: 0).coerceIn(0, spreadCount(contents, book) - 1)

    /** Turns to the pages that hold [item]. */
    fun showInBook(contents: BagContents, book: Id, item: Id) { contents.itemsIn(book).indexOfFirst { it.stationery.id == item }.takeIf { it >= 0 }?.let { spreads[book] = it / PER_SPREAD } }

    /** Leafs the open sticker book when ([mx], [my]) is on one of its lower page corners. */
    fun leafAt(contents: BagContents, divider: Id?, open: Id?, mx: Float, my: Float): Boolean {
        val h = holdersOn(contents, divider, open).firstOrNull { it.container.id == open && it.container.kind == ContainerKind.STICKER_BOOK } ?: return false
        val b = bounds(contents, h, true, cb)
        if (my < b.bottom - LEAF_MM || my > b.bottom) return false
        val now = spreadOf(contents, h.container.id)
        val to = if (mx in b.right - LEAF_MM..b.right) now + 1 else if (mx in b.left..b.left + LEAF_MM) now - 1 else return false
        if (to !in 0 until spreadCount(contents, h.container.id)) return false
        spreads[h.container.id] = to
        return true
    }

    /**
     * Rolls of tape on a leather strap (BAG-16): closed, they are stacked so each shows its edge;
     * open, they hang side by side along cords on the strap's own leather.
     */
    private fun drawTapeRing(canvas: Canvas, contents: BagContents, h: BagContents.Holder, b: RectF, open: Boolean, inside: List<BagContents.Item>, skip: Id?) {
        ringHolds = inside.size
        if (open) {
            canvas.drawRoundRect(b, 5f, 5f, bagPaint)
            r.set(b.left + 2f, b.top + 2f, b.right - 2f, b.bottom - 2f); canvas.drawRoundRect(r, 3.6f, 3.6f, stitch)
            val cols = ringCols(inside.size); val rows = maxOf(1, (inside.size + cols - 1) / cols)
            cord.color = Shade.mix(h.container.argb, 0xFFFFFFFF.toInt(), 0.45f); cord.strokeWidth = 1.1f
            for (row in 0 until rows) {
                val y = b.top + 15f + row * ROLL_ROW
                leafPath.reset(); leafPath.moveTo(b.left + 4f, y); leafPath.quadTo(b.centerX(), y + 6f, b.right - 4f, y)
                canvas.drawPath(leafPath, cord)
                for (x in floatArrayOf(b.left + 4f, b.right - 4f)) { page.color = 0xFFD9B45A.toInt(); canvas.drawCircle(x, y, 1.5f, page); page.color = 0xFF8D6C28.toInt(); canvas.drawCircle(x, y, 0.6f, page) }
            }
            if (inside.isEmpty()) { stitchDark.color = 0x66F5E9D4; for (i in 0 until cols) { val (x, y) = slot(h, b, i); r.set(x - 12f, y + 4f, x + 12f, y + 22f); canvas.drawOval(r, stitchDark) } }
            inside.forEachIndexed { i, it ->
                if (it.stationery.id == skip) return@forEachIndexed
                val (x, y) = slot(h, b, i)
                standing(canvas, it, x, y, 0.5f, 0.8f)
            }
            return
        }
        // The strap goes down through the rolls; its brass ring shows above them.
        val cx = b.centerX()
        cord.color = 0xFFB98F3C.toInt(); cord.strokeWidth = 1.7f; canvas.drawCircle(cx, b.top + 7f, 5.6f, cord)
        cord.color = 0xFFF1D68A.toInt(); cord.strokeWidth = 0.5f; canvas.drawArc(cx - 5.9f, b.top + 1.1f, cx + 5.3f, b.top + 12.3f, 170f, 110f, false, cord)
        r.set(cx - 4f, b.top + 9.5f, cx + 4f, b.bottom - 1f); canvas.drawRoundRect(r, 3f, 3f, bagPaint)
        r.set(cx - 2.8f, b.top + 11f, cx + 2.8f, b.bottom - 2.4f); canvas.drawRoundRect(r, 2f, 2f, stitch)
        val rolls = inside.mapNotNull { it.stationery.style?.let(styleOf) as? Sheet }
        val room = RING_H - 20f - 2 * ToolArt.ROLL_RY
        var tall = 0f; val shown = rolls.takeWhile { s -> tall += ToolArt.rollHeight(s) * RING_SCALE + 0.5f; tall <= room / 1f }
        var y = b.bottom - 4f - ToolArt.ROLL_RY * RING_SCALE
        // From the bottom up, so each sits on the one below it.
        for (s in shown.asReversed()) {
            y -= ToolArt.rollHeight(s) * RING_SCALE + 0.5f
            canvas.save(); canvas.translate(cx, y); canvas.scale(RING_SCALE, RING_SCALE); tools.drawRollBody(canvas, s); canvas.restore()
        }
        // The strap comes up out of the top roll.
        if (shown.isNotEmpty()) { r.set(cx - 4f, b.top + 9.5f, cx + 4f, y + 1.5f); if (r.bottom > r.top) { canvas.drawRoundRect(r, 2f, 2f, bagPaint); r.inset(1.2f, 1.2f); canvas.drawRoundRect(r, 1.4f, 1.4f, stitch) } }
    }

    /**
     * A printer's type case (BAG-16, LETTER-02): shut, a wooden drawer whose brass label shows its
     * first style; open, a tray of compartments, each with a proof of one style.
     */
    private fun drawTypeCase(canvas: Canvas, h: BagContents.Holder, b: RectF, open: Boolean, inside: List<BagContents.Item>, skip: Id?) {
        ringHolds = inside.size
        val wood = h.container.argb; val lit = Shade.mix(wood, 0xFFFFFFFF.toInt(), 0.22f)
        canvas.drawRoundRect(b, 2.4f, 2.4f, bagPaint)
        // Grain, along the length of the wood.
        canvas.save(); leafPath.reset(); leafPath.addRoundRect(b, 2.4f, 2.4f, Path.Direction.CW); canvas.clipPath(leafPath)
        for (i in 0 until (b.height() / 2.3f).toInt()) {
            val y = b.top + 1.2f + i * 2.3f; cord.color = ((if (i % 3 == 0) 0xFFFFFF else 0x2A1608) or 0x1C000000); cord.strokeWidth = 0.35f + (i * 7 % 5) * 0.12f
            leafPath.reset(); leafPath.moveTo(b.left, y); leafPath.cubicTo(b.left + b.width() * 0.3f, y + (i % 4 - 1.5f) * 0.9f, b.left + b.width() * 0.7f, y - (i % 3 - 1f), b.right, y + 0.4f); canvas.drawPath(leafPath, cord)
        }
        canvas.restore()
        cord.color = (lit and 0xFFFFFF) or 0x99000000.toInt(); cord.strokeWidth = 0.4f; canvas.drawLine(b.left + 2.4f, b.top + 0.4f, b.right - 2.4f, b.top + 0.4f, cord)
        if (!open) {
            // The drawer's front, a hair's gap round it, with a label holder over a cup pull.
            cord.color = darker.color; cord.strokeWidth = 0.6f; r.set(b.left + 2.6f, b.top + 2.6f, b.right - 2.6f, b.bottom - 2.6f); canvas.drawRoundRect(r, 1.4f, 1.4f, cord)
            val cx = b.centerX()
            page.color = 0xFFB98F3C.toInt(); r.set(cx - 14f, b.top + 5.5f, cx + 14f, b.top + 24f); canvas.drawRoundRect(r, 1.4f, 1.4f, page)
            val first = inside.firstOrNull()?.stationery?.style?.let(styleOf) as? LetterStyle
            page.color = first?.let(StyleSample::paperFor) ?: 0xFFF6F0E2.toInt(); r.inset(1.5f, 1.5f); canvas.drawRoundRect(r, 0.6f, 0.6f, page)
            if (first != null) { canvas.save(); canvas.clipRect(r); canvas.translate(cx, r.top - 3.6f); tools.draw(canvas, ToolType.LETTERING, first); canvas.restore() }
            leafPath.reset(); leafPath.moveTo(cx - 8f, b.top + 27.5f); leafPath.lineTo(cx + 8f, b.top + 27.5f); leafPath.quadTo(cx + 7.4f, b.top + 34f, cx, b.top + 34f); leafPath.quadTo(cx - 7.4f, b.top + 34f, cx - 8f, b.top + 27.5f); leafPath.close()
            canvas.save(); canvas.translate(0.5f, 0.9f); canvas.drawPath(leafPath, shadow); canvas.restore()
            page.color = 0xFFC9A24B.toInt(); canvas.drawPath(leafPath, page)
            cord.color = 0xFFF1D68A.toInt(); cord.strokeWidth = 0.5f; canvas.drawLine(cx - 7f, b.top + 28.2f, cx + 7f, b.top + 28.2f, cord)
            return
        }
        r.set(b.left + CASE_RIM - 1.6f, b.top + CASE_RIM - 1.6f, b.right - CASE_RIM + 1.6f, b.bottom - CASE_RIM + 1.6f); canvas.drawRect(r, darker)
        val cols = caseCols(inside.size); val cell = caseCell(cols); val rows = maxOf(1, (inside.size + cols - 1) / cols)
        for (row in 0 until rows) for (col in 0 until cols) {
            // Each compartment is a shallow well, darkest under its upper left walls.
            val x = b.left + CASE_RIM + col * cell; val y = b.top + CASE_RIM + row * CASE_ROW
            r.set(x + 0.5f, y + 0.5f, x + cell - 0.5f, y + CASE_ROW - 0.5f); page.color = Shade.mix(wood, 0xFF000000.toInt(), 0.42f); canvas.drawRect(r, page)
            page.color = Shade.mix(wood, 0xFF000000.toInt(), 0.3f); r.set(x + 1.5f, y + 2f, x + cell - 0.5f, y + CASE_ROW - 0.5f); canvas.drawRect(r, page)
            page.color = lit; r.set(x + 0.5f, y + CASE_ROW - 0.9f, x + cell - 0.1f, y + CASE_ROW - 0.4f); canvas.drawRect(r, page)
        }
        val s = minOf(1f, (cell - 2f) / ToolSize.of(ToolType.LETTERING).widthMm)
        inside.forEachIndexed { i, it ->
            if (it.stationery.id == skip) return@forEachIndexed
            val (x, y) = slot(h, b, i)
            standing(canvas, it, x, y, 0.4f, 0.7f, s)
        }
    }

    private val cord = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.STROKE; strokeCap = Paint.Cap.ROUND }

    /** The covers, and when open the pages with their stickers and turned-up corners. */
    private fun drawStickerBook(canvas: Canvas, contents: BagContents, h: BagContents.Holder, b: RectF, open: Boolean, inside: List<BagContents.Item>, skip: Id?) {
        val c = h.container
        if (!open) {
            canvas.drawRoundRect(b, 2.6f, 2.6f, bagPaint)
            // The spine, and a stitched border.
            r.set(b.left, b.top, b.left + 6f, b.bottom); canvas.drawRoundRect(r, 2.6f, 2.6f, darker)
            r.set(b.left + 8.5f, b.top + 2.5f, b.right - 2.5f, b.bottom - 2.5f); canvas.drawRoundRect(r, 1.6f, 1.6f, stitch)
            // The first few stickers show through a window in the cover, so the book says what it holds.
            canvas.save(); canvas.translate(b.left + 28f, b.top + 10f)
            r.set(-15f, 0f, 15f, 40f); page.color = 0xFFFBF7EC.toInt(); canvas.drawRoundRect(r, 2f, 2f, page)
            canvas.clipRect(r)
            for ((i, at) in listOf(floatArrayOf(-6.5f, 3f, -9f), floatArrayOf(6.5f, 11f, 8f), floatArrayOf(-5f, 21f, 5f)).withIndex()) inside.getOrNull(i)?.let {
                canvas.save(); canvas.translate(at[0], at[1]); canvas.rotate(at[2]); canvas.scale(0.68f, 0.68f)
                tools.draw(canvas, it.stationery.tool, it.stationery.style?.let(styleOf)); canvas.restore()
            }
            canvas.restore()
            return
        }
        canvas.drawRoundRect(b, 3f, 3f, bagPaint)
        val mid = b.centerX()
        val now = spreadOf(contents, c.id); val all = spreadCount(contents, c.id)
        for (side in 0..1) {
            val l = if (side == 0) b.left + 2.2f else mid; val rt = if (side == 0) mid else b.right - 2.2f
            // A few pages' edges under the top one.
            for (e in 2 downTo 1) { page.color = Shade.mix(0xFFF8F3E7.toInt(), 0xFF000000.toInt(), 0.05f * e); r.set(l - (if (side == 0) e * 0.5f else 0f), b.top + 2.2f + e * 0.3f, rt + (if (side == 1) e * 0.5f else 0f), b.bottom - 2.2f + e * 0.3f); canvas.drawRoundRect(r, 1.4f, 1.4f, page) }
            page.color = 0xFFF8F3E7.toInt(); r.set(l, b.top + 2.2f, rt, b.bottom - 2.2f); canvas.drawRoundRect(r, 1.4f, 1.4f, page)
        }
        page.shader = LinearGradient(mid - 9f, 0f, mid + 9f, 0f, intArrayOf(0, 0x2A3A2A1A, 0), null, Shader.TileMode.CLAMP)
        canvas.drawRect(mid - 9f, b.top + 2.2f, mid + 9f, b.bottom - 2.2f, page); page.shader = null
        if (inside.isEmpty()) hollow(canvas, b)
        inside.forEachIndexed { i, it ->
            if (i / PER_SPREAD != now || it.stationery.id == skip) return@forEachIndexed
            val (x, y) = slot(h, b, i)
            standing(canvas, it, x, y, 0.25f, 0.4f)
        }
        if (now < all - 1) corner.draw(canvas, b.right - 2.2f, b.bottom - 2.2f, -1f)
        if (now > 0) corner.draw(canvas, b.left + 2.2f, b.bottom - 2.2f, 1f)
    }

    /** Dotted places waiting for stickers, on the first page of an empty book. */
    private fun hollow(canvas: Canvas, b: RectF) {
        stitchDark.color = 0x55806A50
        for (i in 0 until 4) { val cw = (b.width() / 2 - 14f) / BOOK_COLS; val x = b.left + 7f + cw * (i % BOOK_COLS + 0.5f); val y = b.top + 8f + (i / BOOK_COLS) * STICKER_ROW; r.set(x - 8f, y, x + 8f, y + 18f); canvas.drawRoundRect(r, 3f, 3f, stitchDark) }
    }

    private val page = Paint(Paint.ANTI_ALIAS_FLAG)
    private val leafPath = Path()
    private val corner = PageCorner()

    private val cb = RectF()
    private val darker = Paint(Paint.ANTI_ALIAS_FLAG)

    private fun drawContainer(canvas: Canvas, contents: BagContents, h: BagContents.Holder, open: Boolean, skip: Id?, b: RectF = bounds(contents, h, open, cb), out: Float = if (open) 1f else 0f) {
        val c = h.container
        val inside = contents.itemsIn(c.id)
        bagPaint.color = c.argb
        darker.color = Shade.mix(c.argb, 0xFF000000.toInt(), 0.22f)
        if (!c.kind.alwaysOpen && !(c.kind == ContainerKind.TAPE_RING && !open)) { r.set(b.left + 0.8f, b.top + 1.2f, b.right + 0.8f, b.bottom + 1.2f); canvas.drawRoundRect(r, 3f, 3f, shadow) }
        when (c.kind) {
            ContainerKind.STICKER_BOOK -> drawStickerBook(canvas, contents, h, b, open, inside, skip)
            ContainerKind.TAPE_RING -> drawTapeRing(canvas, contents, h, b, open, inside, skip)
            ContainerKind.KEEPSAKE -> {
                val it = contents.keepsake(c.id)
                KeepsakeArt.draw(canvas, b, c.argb, keepsakeTool(contents, c.id), prints(c.id), write = { p -> written(p, contents, c.id) }, drawTool = it?.let { { ->
                    // Out in a quick slot, it leaves a faint picture of itself behind.
                    val out = alone || inside.isEmpty() || it.stationery.id == skip || it.stationery.id in ghosts
                    if (out) canvas.saveLayerAlpha(null, GHOST_ALPHA)
                    val st = it.stationery.style?.let(styleOf)
                    if (!out) tools.drawShadow(canvas, it.stationery.tool, st, 0.6f, 0.9f)
                    tools.draw(canvas, it.stationery.tool, st)
                    labelOf?.invoke(it.stationery.id)?.let { l -> nameTape(canvas, it.stationery.tool, it.stationery.id, l) }
                    KeepsakeArt.ribbon(canvas, it.stationery.tool)
                    if (out) canvas.restore()
                } })
            }
            ContainerKind.TYPE_CASE -> drawTypeCase(canvas, h, b, open, inside, skip)
            ContainerKind.PEN_ROLL -> if (!open) {
                // Rolled up and tied: a fat leather bundle with the pens' ends peeking out of the top.
                inside.take(4).forEachIndexed { i, it ->
                    canvas.save(); canvas.translate(b.left + 6f + i * 4.5f, b.top - 6f); canvas.scale(0.55f, 0.55f)
                    tools.draw(canvas, it.stationery.tool, it.stationery.style?.let(styleOf)); canvas.restore()
                }
                canvas.drawRoundRect(b, 8f, 8f, bagPaint)
                r.set(b.left + 3f, b.top + 3f, b.right - 3f, b.bottom - 3f); canvas.drawRoundRect(r, 6f, 6f, stitch)
                r.set(b.left - 1f, b.centerY() - 3f, b.right + 1f, b.centerY() + 3f); canvas.drawRect(r, darker)
            } else {
                // Unrolled flat: a row of stitched loops holding one tool each.
                canvas.drawRoundRect(b, 4f, 4f, bagPaint)
                r.set(b.left + 2.5f, b.top + 2.5f, b.right - 2.5f, b.bottom - 2.5f); canvas.drawRoundRect(r, 3f, 3f, stitch)
                drawInside(canvas, h, b, inside, skip)
                r.set(b.left + 4f, b.top + 58f, b.right - 4f, b.top + 76f); canvas.drawRoundRect(r, 2f, 2f, darker)
                var x = b.left + 8f
                while (x <= b.right - 8f) { canvas.drawLine(x, b.top + 58f, x, b.top + 76f, stitch); x += ROLL_PITCH }
            }
            ContainerKind.POCKET -> drawPocket(canvas, contents, h, b, out, inside, skip)
            ContainerKind.LOOP -> {
                // One elastic loop: the tool passes through it, the band across its barrel.
                drawInside(canvas, h, b, inside, skip)
                r.set(b.left, b.top + LOOP_BAND_TOP, b.right, b.top + LOOP_BAND_BOTTOM)
                canvas.drawRoundRect(RectF(r).apply { offset(0.5f, 0.9f) }, 2.5f, 2.5f, shadow)
                canvas.drawRoundRect(r, 2.5f, 2.5f, bagPaint)
                // Stitched ends where the band is sewn to the face.
                r.set(b.left + 1f, b.top + LOOP_BAND_TOP + 1.2f, b.left + 4f, b.top + LOOP_BAND_BOTTOM - 1.2f); canvas.drawRect(r, darker)
                r.set(b.right - 4f, b.top + LOOP_BAND_TOP + 1.2f, b.right - 1f, b.top + LOOP_BAND_BOTTOM - 1.2f); canvas.drawRect(r, darker)
                canvas.drawLine(b.left + 4.5f, b.top + LOOP_BAND_TOP + 2f, b.right - 4.5f, b.top + LOOP_BAND_TOP + 2f, stitch)
                canvas.drawLine(b.left + 4.5f, b.top + LOOP_BAND_BOTTOM - 2f, b.right - 4.5f, b.top + LOOP_BAND_BOTTOM - 2f, stitch)
            }
            ContainerKind.POUCH -> drawPouch(canvas, contents, h, b, open, inside, skip)
        }
    }

    /** A zipped pouch, or unzipped with its tools lying in it. */
    private fun drawPouch(canvas: Canvas, contents: BagContents, h: BagContents.Holder, b: RectF, open: Boolean, inside: List<BagContents.Item>, skip: Id?) {
        val c = h.container
        if (!open) {
        canvas.drawRoundRect(b, 7f, 7f, bagPaint)
        canvas.drawLine(b.left + 6f, b.top + 7f, b.right - 6f, b.top + 7f, zip)
        r.set(b.right - 14f, b.top + 4f, b.right - 9f, b.top + 14f); canvas.drawRoundRect(r, 1.5f, 1.5f, darker)
        r.set(b.left + 3f, b.top + 11f, b.right - 3f, b.bottom - 3f); canvas.drawRoundRect(r, 5f, 5f, stitch)
        writtenFront(canvas, contents, h, false)
    } else {
        // Unzipped: the tools lie over the front lip, so their tips show too (owner, 2026-12-30).
        darker.color = Shade.mix(c.argb, 0xFF000000.toInt(), 0.35f)
        canvas.drawRoundRect(b, 7f, 7f, darker)
        if (c.material != "mesh") {
            r.set(b.left, b.top + POUCH_LIP, b.right, b.bottom); canvas.drawRoundRect(r, 7f, 7f, bagPaint)
            canvas.drawLine(b.left + 6f, b.top + 68f, b.right - 6f, b.top + 68f, zip)
            r.set(b.left + 3f, b.top + 72f, b.right - 3f, b.bottom - 3f); canvas.drawRoundRect(r, 5f, 5f, stitch)
        } else {
            meshPaint.color = (c.argb and 0x00FFFFFF) or 0x66000000
            r.set(b.left, b.top + POUCH_LIP, b.right, b.bottom); canvas.drawRoundRect(r, 7f, 7f, meshPaint)
        }
        writtenFront(canvas, contents, h, true)
        drawInside(canvas, h, b, inside, skip, lying = true)
        }
    }

    /**
     * A patch pocket: the tools stand in it, the front panel over their lower parts. [out] is how far they
     * have come up out of it: then they lie spread in front of the panel, tips and all, within [b].
     */
    private fun drawPocket(canvas: Canvas, contents: BagContents, h: BagContents.Holder, b: RectF, out: Float, inside: List<BagContents.Item>, skip: Id?) {
        val p = bounds(contents, h, false, RectF()).apply { top += POCKET_LIP }
        r.set(p); canvas.drawRoundRect(r.apply { offset(0.8f, 1.2f) }, 6f, 6f, shadow)
        if (out < 1f) drawInside(canvas, h, b, inside, skip)
        canvas.drawRoundRect(p, 6f, 6f, bagPaint)
        // A folded hem along the open top, and stitching round the sewn sides.
        r.set(p.left, p.top, p.right, p.top + 6f); canvas.drawRoundRect(r, 3f, 3f, darker)
        r.set(p.left + 2.5f, p.top + 8f, p.right - 2.5f, p.bottom - 2.5f); canvas.drawRoundRect(r, 4f, 4f, stitch)
        canvas.drawLine(p.left + 3f, p.top + 3f, p.right - 3f, p.top + 3f, stitch)
        writtenFront(canvas, contents, h, false)
        if (out <= 0f) return
        if (out < 1f) canvas.saveLayerAlpha(null, (255 * out).toInt())
        drawInside(canvas, h, b, inside, skip, lying = true)
        if (out < 1f) canvas.restore()
    }

    /**
     * The front of a holder that can be written on (BAG-19; owner, 2026-12-23: clipping pockets need
     * labels), in face millimetres: a clipping pocket's envelope, a pocket's panel and a pouch, whose
     * writing shows on its lip while it is open. Null for the rest.
     */
    fun front(contents: BagContents, h: BagContents.Holder, open: Boolean): RectF? {
        val b = bounds(contents, h, open && h.container.kind != ContainerKind.POCKET)
        return when (h.container.kind) {
            ContainerKind.KEEPSAKE -> KeepsakeArt.front(b)
            ContainerKind.POCKET -> b.apply { top += POCKET_LIP }
            ContainerKind.POUCH -> if (open) b.apply { top += POUCH_LIP } else b
            else -> null
        }
    }

    private fun writtenFront(canvas: Canvas, contents: BagContents, h: BagContents.Holder, open: Boolean) {
        val f = front(contents, h, open) ?: return
        canvas.save(); canvas.clipRect(f); canvas.translate(f.left, f.top); written(canvas, contents, h.container.id); canvas.restore()
    }
    /** What is written on holder [id], with the line under the pen. */
    private fun written(canvas: Canvas, contents: BagContents, id: Id) = drawInk(canvas, id, shown(id, contents.label(id)))

    /**
     * Shows a small edit pill on an open pouch or roll (owner, 2026-12-20): in the workshop its
     * menu lives there, so a tap on the holder itself only opens or closes it.
     */
    var editPills = false

    /** The edit pill on open holder [h], in face millimetres: a tag stitched over its top right corner. */
    fun editPillRect(contents: BagContents, h: BagContents.Holder, out: RectF = RectF()): RectF {
        val b = bounds(contents, h, true, out)
        return out.apply { set(b.right - 19f, b.top - 4f, b.right - 3f, b.top + 6f) }
    }

    /** Whether ([mx], [my]) is on the open holder's edit pill (with a little slack for a finger). */
    fun onEditPill(contents: BagContents, divider: Id?, open: Id?, mx: Float, my: Float): Boolean {
        if (!editPills) return false
        val h = holdersOn(contents, divider, open).firstOrNull { it.container.id == open && it.container.kind.opens } ?: return false
        val p = editPillRect(contents, h, RectF())
        return mx in p.left - 2f..p.right + 2f && my in p.top - 2f..p.bottom + 2f
    }

    private val pill = EditPill()

    private val stitchDark = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.STROKE; strokeWidth = 0.4f; pathEffect = DashPathEffect(floatArrayOf(1.4f, 1.0f), 0f) }

    private val zip = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.STROKE; color = 0xCCD8C9A8.toInt(); strokeWidth = 1.4f; pathEffect = DashPathEffect(floatArrayOf(0.9f, 0.7f), 0f) }
    private val meshPaint = Paint(Paint.ANTI_ALIAS_FLAG)

    private var labelOf: ((Id) -> LabelInk)? = null

    private fun drawInside(canvas: Canvas, h: BagContents.Holder, b: RectF, inside: List<BagContents.Item>, skip: Id?, lying: Boolean = false) {
        ringHolds = inside.size
        inside.forEachIndexed { i, it ->
            if (it.stationery.id == skip) return@forEachIndexed
            val (x, y) = slot(h, b, i)
            standing(canvas, it, x, y, if (lying) 0.8f else 0f, if (lying) 1.2f else 0f, named = true)
        }
    }

    /** Tool [it] in its place in a holder, casting its shadow as far as it lies above it. */
    private fun standing(canvas: Canvas, it: BagContents.Item, x: Float, y: Float, dx: Float, dy: Float, scale: Float = 1f, named: Boolean = false) = faded(canvas, it.stationery.id) {
        canvas.save(); canvas.translate(x, y); canvas.scale(scale, scale)
        tool(canvas, it.stationery.tool, it.stationery.style, dx, dy)
        if (named) labelOf?.invoke(it.stationery.id)?.let { l -> nameTape(canvas, it.stationery.tool, it.stationery.id, l) }
        canvas.restore()
    }

    private fun tool(canvas: Canvas, tool: ToolType, style: Id?, dx: Float, dy: Float) {
        if (alone) { outlines.tool(canvas, tool); return }
        val st = style?.let(styleOf)
        if (dx != 0f || dy != 0f) tools.drawShadow(canvas, tool, st, dx, dy)
        tools.draw(canvas, tool, st)
    }

    /** Draws a container lifted off the face with its top-left at ([left], [top]), while it is dragged. */
    fun drawLifted(canvas: Canvas, contents: BagContents, h: BagContents.Holder, open: Boolean, left: Float, top: Float) {
        val b = bounds(contents, h, open, RectF())
        canvas.save(); canvas.translate(left - b.left, top - b.top - 2.5f)
        drawContainer(canvas, contents, h, open, null)
        canvas.restore()
    }

    /** [h] shut, filling [b]. */
    fun drawShut(canvas: Canvas, contents: BagContents, h: BagContents.Holder, b: RectF) = drawContainer(canvas, contents, h, false, null, b)

    /** The container under the point, the open one first. */
    fun containerAt(contents: BagContents, divider: Id?, open: Id?, mx: Float, my: Float): BagContents.Holder? {
        val hs = holdersOn(contents, divider, open)
        hs.firstOrNull { it.container.id == open }?.let { if (bounds(contents, it, true, cb).contains(mx, my)) return it }
        return hs.lastOrNull { it.container.id != open && bounds(contents, it, false, cb).contains(mx, my) && !(it.container.kind == ContainerKind.LOOP && !onLoop(contents, it, mx, my)) }
    }

    /** A loop is only its band, or the tool it holds; the space round an empty loop is the face. */
    private fun onLoop(contents: BagContents, h: BagContents.Holder, mx: Float, my: Float): Boolean {
        val b = bounds(contents, h, false, cb)
        if (contents.itemsIn(h.container.id).isNotEmpty()) return b.contains(mx, my)
        return mx in b.left - 2f..b.right + 2f && my in b.top + LOOP_BAND_TOP - 8f..b.top + LOOP_BAND_BOTTOM + 8f
    }

    /** The holder whose tools show right now: the open one, and every pocket and loop. */
    fun showsContents(h: BagContents.Holder, open: Id?) = h.container.id == open || h.container.kind.alwaysOpen

    /** The item standing in an open container, a pocket or a loop under the point. */
    fun itemInOpen(contents: BagContents, divider: Id?, open: Id?, mx: Float, my: Float): BagContents.Item? {
        val hs = holdersOn(contents, divider, open).filter { showsContents(it, open) }
        // The open one lies over everything; otherwise the last drawn is on top.
        for (h in hs.sortedBy { if (it.container.id == open) 1 else 0 }.asReversed()) {
            val b = bounds(contents, h, h.container.id == open, cb)
            if (!b.contains(mx, my)) continue
            val inside = contents.itemsIn(h.container.id)
            if (h.container.kind == ContainerKind.LOOP) return inside.firstOrNull()
            if (h.container.kind == ContainerKind.KEEPSAKE) {
                // The tool and its pocket are two things to tap (TAG-06): round the tool is the pocket.
                val it = inside.firstOrNull() ?: continue
                val (x, y) = KeepsakeArt.toolAt(b, it.stationery.tool); val s = ToolSize.of(it.stationery.tool)
                if (mx in x - s.widthMm / 2 - 2f..x + s.widthMm / 2 + 2f && my in y - 2f..y + s.lengthMm + 2f) return it
                continue
            }
            if (h.container.kind == ContainerKind.STICKER_BOOK) {
                val now = spreadOf(contents, h.container.id); val s = ToolSize.of(ToolType.STICKER)
                for (i in now * PER_SPREAD until minOf(inside.size, (now + 1) * PER_SPREAD)) {
                    val (x, y) = slot(h, b, i)
                    if (mx in x - s.widthMm / 2 - 1.5f..x + s.widthMm / 2 + 1.5f && my in y - 1f..y + s.lengthMm + 1f) return inside[i]
                }
                continue
            }
            if (h.container.kind == ContainerKind.TAPE_RING) {
                ringHolds = inside.size
                val s = ToolSize.of(ToolType.TAPE)
                for (i in inside.indices) { val (x, y) = slot(h, b, i); if (mx in x - s.widthMm / 2 - 1.5f..x + s.widthMm / 2 + 1.5f && my in y - 1f..y + s.lengthMm + 2f) return inside[i] }
                continue
            }
            if (h.container.kind == ContainerKind.TYPE_CASE) {
                val cols = caseCols(inside.size); val cell = caseCell(cols)
                val col = ((mx - b.left - CASE_RIM) / cell).toInt(); val row = ((my - b.top - CASE_RIM) / CASE_ROW).toInt()
                if (mx > b.left + CASE_RIM && my > b.top + CASE_RIM && col < cols) inside.getOrNull(row * cols + col)?.let { return it }
                continue
            }
            val pitch = if (h.container.kind == ContainerKind.PEN_ROLL) ROLL_PITCH else POUCH_PITCH
            if (mx < b.left + 8f) continue
            if (h.container.kind == ContainerKind.POCKET) { inPocket(b, inside, h.container.id == open, mx, my)?.let { return it }; continue }
            inside.getOrNull(((mx - b.left - 8f) / pitch).toInt())?.let { return it }
        }
        return null
    }

    /** The tool of a pocket there: only its top above the lip, or all of it once it has come up. The rest is the pocket. */
    private fun inPocket(b: RectF, inside: List<BagContents.Item>, up: Boolean, mx: Float, my: Float): BagContents.Item? {
        val it = inside.getOrNull(((mx - b.left - 8f) / pocketPitch(b, inside.size)).toInt()) ?: return null
        return it.takeIf { _ -> my <= b.top + if (up) ToolSize.of(it.stationery.tool).lengthMm + 3f else POCKET_LIP + 4f }
    }

    /** The holder [item] is in, if it is in one. */
    fun holderOf(contents: BagContents, item: BagContents.Item): BagContents.Holder? = item.place.container?.let(contents::container)

    /** Where the item stands in its holder, which shows it, for dragging it out; [open] is the holder that is open. */
    fun slotOf(contents: BagContents, h: BagContents.Holder, item: Id, open: Id?): Pair<Float, Float>? {
        val i = contents.itemsIn(h.container.id).indexOfFirst { it.stationery.id == item }
        if (i < 0) return null
        ringHolds = contents.itemsIn(h.container.id).size
        if (h.container.kind == ContainerKind.KEEPSAKE) return KeepsakeArt.toolAt(bounds(contents, h, true, cb), contents.itemsIn(h.container.id)[i].stationery.tool)
        return slot(h, bounds(contents, h, h.container.id == open, cb), i)
    }

    fun drawItem(canvas: Canvas, tool: ToolType, style: Id?, x: Float, y: Float, rot: Float, lifted: Boolean, label: LabelInk = LabelInk.EMPTY, owner: Id? = null) {
        canvas.save(); canvas.translate(x, y); canvas.rotate(rot)
        val s = ToolSize.of(tool)
        val lift = if (lifted) 2.5f else 0f
        // The light comes from the same corner however the tool is turned.
        val a = Math.toRadians(-rot.toDouble()); val sx = 0.8f + lift * 0.4f; val sy = 0.8f + lift
        tool(canvas, tool, style, (sx * Math.cos(a) - sy * Math.sin(a)).toFloat(), (sx * Math.sin(a) + sy * Math.cos(a)).toFloat())
        // TOOL-05: the tool's handwritten name tape, if it has one.
        nameTape(canvas, tool, owner, label)
        canvas.restore()
    }

    private fun nameTape(canvas: Canvas, tool: ToolType, owner: Id?, stored: LabelInk) {
        val label = shown(owner, stored)
        NameTape.draw(canvas, tool, label) { if (owner != null) drawInk(canvas, owner, label) else label.strokes.forEach { LabelArt.stroke(canvas, it) } }
    }

    private fun tab(canvas: Canvas, tabX: Float, argb: Int, icon: String, front: Boolean, stored: LabelInk, owner: Id? = null) {
        val label = shown(owner, stored)
        val x = (FACE_W - TAB_W).toFloat() * tabX
        r.set(x, -TAB_H.toFloat(), x + TAB_W.toFloat(), if (front) 4f else 2f)
        bagPaint.color = if (front) argb else Shade.mix(argb, 0xFF000000.toInt(), 0.18f)
        canvas.drawRoundRect(r, 3f, 3f, bagPaint)
        // BAG-02: a handwritten label when the tab has one; otherwise a drawn icon, not a word (UX-13).
        // Ink written on the tab itself, in tab millimetres (starter pictures are ink too).
        if (label.space == LabelInk.Space.OBJECT) {
            canvas.save(); canvas.clipRect(r); canvas.translate(x, -TAB_H.toFloat())
            if (owner != null) drawInk(canvas, owner, label) else label.strokes.forEach { LabelArt.stroke(canvas, it) }
            canvas.restore(); return
        }
        if (!label.isEmpty) { r.set(x + 1.5f, -TAB_H.toFloat() + 1f, x + TAB_W.toFloat() - 1.5f, 1f); LabelArt.draw(canvas, label, r); return }
        TabIcons.draw(canvas, icon, x + TAB_W.toFloat() / 2, -TAB_H.toFloat() / 2 + 0.6f, 7.5f, 0xDDFFF6E6.toInt())
    }

    /** The book of [books] a tap at ([mx], [my]) reaches: the topmost there, unless a tool or a holder lies over it. */
    fun bookAt(contents: BagContents, divider: Id?, open: Id?, books: List<BagBook>, mx: Float, my: Float): BagBook? =
        books.lastOrNull { it.contains(mx, my) }?.takeIf { itemInOpen(contents, divider, open, mx, my) == null && containerAt(contents, divider, open, mx, my) == null && itemAt(contents, divider, mx, my) == null }

    /** The item under ([mx], [my]) face millimetres, topmost first. */
    fun itemAt(contents: BagContents, divider: Id?, mx: Float, my: Float): BagContents.Item? =
        contents.itemsOn(divider ?: return null).lastOrNull {
            val s = ToolSize.of(it.stationery.tool)
            // In the tool's own millimetres, so a turned tool is hit where it is drawn.
            val (lx, ly) = Arrange.toLocal(it.place.xMm, it.place.yMm, it.place.rotDeg, mx.toDouble(), my.toDouble())
            lx >= -s.widthMm / 2 - 3 && lx <= s.widthMm / 2 + 3 && ly >= -2 && ly <= s.lengthMm + 2
        }

    /** A divider whose tab is under the point, "+" for the add tab, or null. */
    fun tabAt(contents: BagContents, mx: Float, my: Float, addTab: Boolean): Any? {
        if (my < -TAB_H - 2 || my > 2) return null
        fun hit(tabX: Float) = mx >= (FACE_W - TAB_W) * tabX && mx <= (FACE_W - TAB_W) * tabX + TAB_W
        if (addTab && hit(ADD_TAB_X)) return "+"
        return contents.liveDividers.lastOrNull { hit(it.tabX) } as Divider?
    }
}
