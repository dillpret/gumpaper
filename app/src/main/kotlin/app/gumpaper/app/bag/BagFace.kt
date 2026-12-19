package app.gumpaper.app.bag

import android.graphics.Canvas
import android.graphics.DashPathEffect
import android.graphics.Paint
import android.graphics.RectF
import app.gumpaper.core.Id
import app.gumpaper.core.bag.BagContents
import app.gumpaper.core.bag.LabelInk
import app.gumpaper.core.model.BrushStyle
import app.gumpaper.core.model.ContainerKind
import app.gumpaper.core.model.Divider
import app.gumpaper.core.model.ToolType

/**
 * Draws one divider face of the open bag with its tab row and the items on it, in millimetres
 * (the caller scales the canvas), and finds what is under a point. Pouches and pen rolls are
 * stitched to the face; one of them can be open in place at a time (BAG-05, BAG-16), showing its
 * contents in a row. Shared by the workshop and the
 * study bag so both show the same object (BAG-01, BAG-03).
 */
class BagFace(private val styleOf: (Id) -> BrushStyle?) {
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
    }

    private val bagPaint = Paint(Paint.ANTI_ALIAS_FLAG)
    private val stitch = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.STROKE; color = 0x99F5E9D4.toInt(); pathEffect = DashPathEffect(floatArrayOf(2.2f, 1.6f), 0f); strokeWidth = 0.45f }
    private val shadow = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = 0x33000000 }
    private val r = RectF()

    /** A tab being dragged sideways: its divider and where it is now, drawn there until it lands. */
    var tabOverride: Pair<Id, Float>? = null
    /** A tab something is being dragged onto: drawn lifted and ringed so the drop target is clear. */
    var hoverTab: Id? = null
    private val ring = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.STROKE; strokeWidth = 1.4f; color = 0xFFFFF3D6.toInt() }

    private fun tx(d: Divider): Float = tabOverride?.takeIf { it.first == d.id }?.second ?: d.tabX

    fun draw(canvas: Canvas, contents: BagContents, divider: Id?, skip: Id? = null, addTab: Boolean = false, open: Id? = null) {
        labelOf = contents::label
        val dividers = contents.liveDividers
        val cur = dividers.firstOrNull { it.id == divider }
        // Tabs: the others behind, the current one joined to its face (BAG-03).
        for (d in dividers) if (d.id != divider) {
            val lift = if (d.id == hoverTab) 3f else 0f
            canvas.save(); canvas.translate(0f, -lift)
            tab(canvas, tx(d), d.argb, d.icon, false, contents.label(d.id))
            if (lift > 0f) { val x = (FACE_W - TAB_W).toFloat() * tx(d); r.set(x - 1f, -TAB_H.toFloat() - 1f, x + TAB_W.toFloat() + 1f, 3f); canvas.drawRoundRect(r, 4f, 4f, ring) }
            canvas.restore()
        }
        if (addTab) tab(canvas, ADD_TAB_X, 0xFF9C8A70.toInt(), "+", false, LabelInk.EMPTY)
        r.set(1.2f, 1.6f, FACE_W.toFloat() + 1.2f, FACE_H.toFloat() + 1.6f); canvas.drawRoundRect(r, 6f, 6f, shadow)
        bagPaint.color = cur?.argb ?: 0xFF7A5C3E.toInt()
        r.set(0f, 0f, FACE_W.toFloat(), FACE_H.toFloat()); canvas.drawRoundRect(r, 6f, 6f, bagPaint)
        r.inset(3f, 3f); canvas.drawRoundRect(r, 4f, 4f, stitch)
        if (cur != null) tab(canvas, tx(cur), cur.argb, cur.icon, true, contents.label(cur.id))
        if (divider == null) return
        // Closed containers sit on the backing under loose tools; the open one lies over everything.
        val holders = contents.containersOn(divider)
        for (h in holders) if (h.container.id != open && h.container.id != skip && h.container.id != animating) drawContainer(canvas, contents, h, false, skip)
        for (it in contents.itemsOn(divider)) {
            if (it.stationery.id == skip) continue
            drawItem(canvas, it.stationery.tool, it.stationery.style, it.place.xMm.toFloat(), it.place.yMm.toFloat(), it.place.rotDeg, false, contents.label(it.stationery.id))
        }
        holders.firstOrNull { it.container.id == open && it.container.id != skip && it.container.id != animating }?.let { drawContainer(canvas, contents, it, true, skip) }
        holders.firstOrNull { it.container.id == animating && it.container.id != skip }?.let { drawOpening(canvas, contents, it, openness, skip) }
    }

    private val from = RectF(); private val to = RectF(); private val mid = RectF()

    /**
     * A container part way open: the open one revealed from the closed outline outward while the
     * closed one fades, so it unrolls or unzips in place instead of popping (owner, 2026-12-19).
     */
    private fun drawOpening(canvas: Canvas, contents: BagContents, h: BagContents.Holder, t: Float, skip: Id?) {
        bounds(contents, h, false, from); bounds(contents, h, true, to)
        val e = 1f - (1f - t) * (1f - t) * (1f - t)
        mid.set(from.left + (to.left - from.left) * e, from.top + (to.top - from.top) * e, from.right + (to.right - from.right) * e, from.bottom + (to.bottom - from.bottom) * e)
        canvas.save(); canvas.clipRect(mid.left - 1f, mid.top - 1f, mid.right + 2f, mid.bottom + 2f)
        canvas.saveLayerAlpha(null, (255 * (t * 1.5f).coerceAtMost(1f)).toInt())
        drawContainer(canvas, contents, h, true, skip)
        canvas.restore(); canvas.restore()
        if (t < 1f) { canvas.saveLayerAlpha(null, (255 * (1f - t) * (1f - t)).toInt()); drawContainer(canvas, contents, h, false, skip); canvas.restore() }
    }

    /** Closed and open sizes, in millimetres. An open pouch is never narrower than the closed one. */
    private fun closedSize(h: BagContents.Holder) = when (h.container.kind) {
        ContainerKind.PEN_ROLL -> 26f to 96f
        ContainerKind.POUCH -> 74f to 36f
    }

    private fun openSize(contents: BagContents, h: BagContents.Holder): Pair<Float, Float> {
        val n = contents.itemsIn(h.container.id).size
        return when (h.container.kind) {
            ContainerKind.PEN_ROLL -> (16f + maxOf(n, 3) * ROLL_PITCH) to 112f
            ContainerKind.POUCH -> maxOf(closedSize(h).first, 16f + maxOf(n, 3) * POUCH_PITCH) to 112f
        }
    }

    /**
     * A container's outline in face millimetres. Its place is where it sits closed; opening grows
     * it from there, rightward and downward if there is room, otherwise back from its far edge, so
     * opening and closing never move where the closed one sits (owner, 2026-12-19: a pouch on the
     * far right jumped when it closed).
     */
    fun bounds(contents: BagContents, h: BagContents.Holder, open: Boolean, out: RectF = RectF()): RectF {
        val (cw, ch) = closedSize(h)
        val cx = h.place.xMm.toFloat().coerceIn(EDGE, FACE_W.toFloat() - EDGE - cw)
        val cy = h.place.yMm.toFloat().coerceIn(EDGE, FACE_H.toFloat() - EDGE - ch)
        if (!open) return out.apply { set(cx, cy, cx + cw, cy + ch) }
        val (ow, oh) = openSize(contents, h)
        var x = if (cx + ow <= FACE_W - EDGE) cx else cx + cw - ow
        var y = if (cy + oh <= FACE_H - EDGE) cy else cy + ch - oh
        x = x.coerceIn(EDGE, (FACE_W.toFloat() - EDGE - ow).coerceAtLeast(EDGE))
        y = y.coerceIn(EDGE, (FACE_H.toFloat() - EDGE - oh).coerceAtLeast(EDGE))
        return out.apply { set(x, y, x + ow, y + oh) }
    }

    /**
     * The place to store for an open container dropped with its open outline's top-left at
     * ([left], [top]): it keeps the edge it grew from, so it opens again exactly there.
     */
    fun placeForOpenAt(contents: BagContents, h: BagContents.Holder, left: Float, top: Float): Pair<Double, Double> {
        val (cw, ch) = closedSize(h); val (ow, oh) = openSize(contents, h)
        val l = left.coerceIn(EDGE, (FACE_W.toFloat() - EDGE - ow).coerceAtLeast(EDGE))
        val t = top.coerceIn(EDGE, (FACE_H.toFloat() - EDGE - oh).coerceAtLeast(EDGE))
        val now = bounds(contents, h, true, RectF()); val closed = bounds(contents, h, false, RectF())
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
    private var anim: android.animation.ValueAnimator? = null

    /** Plays [id] opening or closing in [view] over a quarter second; instant with animations off (ACC-01). */
    fun animate(view: android.view.View, id: Id, opening: Boolean) {
        anim?.cancel(); anim = null
        if (!android.animation.ValueAnimator.areAnimatorsEnabled()) { animating = null; view.invalidate(); return }
        animating = id; openness = if (opening) 0f else 1f
        anim = android.animation.ValueAnimator.ofFloat(openness, if (opening) 1f else 0f).apply {
            duration = 240
            addUpdateListener { openness = it.animatedValue as Float; view.invalidate() }
            addListener(object : android.animation.AnimatorListenerAdapter() {
                override fun onAnimationEnd(a: android.animation.Animator) { if (anim === a) { animating = null; anim = null; view.invalidate() } }
            })
            start()
        }
    }

    /** Where the [i]th item of an open container stands: its centre x and top y. */
    private fun slot(h: BagContents.Holder, b: RectF, i: Int): Pair<Float, Float> {
        val pitch = if (h.container.kind == ContainerKind.PEN_ROLL) ROLL_PITCH else POUCH_PITCH
        return (b.left + 8f + pitch * i + pitch / 2) to (b.top + 5f)
    }

    private val cb = RectF()
    private val darker = Paint(Paint.ANTI_ALIAS_FLAG)

    private fun drawContainer(canvas: Canvas, contents: BagContents, h: BagContents.Holder, open: Boolean, skip: Id?) {
        val b = bounds(contents, h, open, cb)
        val c = h.container
        val inside = contents.itemsIn(c.id)
        bagPaint.color = c.argb
        darker.color = ToolArt.mix(c.argb, 0xFF000000.toInt(), 0.22f)
        r.set(b.left + 0.8f, b.top + 1.2f, b.right + 0.8f, b.bottom + 1.2f); canvas.drawRoundRect(r, 3f, 3f, shadow)
        when (c.kind) {
            ContainerKind.PEN_ROLL -> if (!open) {
                // Rolled up and tied: a fat leather bundle with the pens' ends peeking out of the top.
                inside.take(4).forEachIndexed { i, it ->
                    canvas.save(); canvas.translate(b.left + 6f + i * 4.5f, b.top - 6f); canvas.scale(0.55f, 0.55f)
                    ToolArt.draw(canvas, it.stationery.tool, it.stationery.style?.let(styleOf)); canvas.restore()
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
            ContainerKind.POUCH -> if (!open) {
                canvas.drawRoundRect(b, 7f, 7f, bagPaint)
                canvas.drawLine(b.left + 6f, b.top + 7f, b.right - 6f, b.top + 7f, zip)
                r.set(b.right - 14f, b.top + 4f, b.right - 9f, b.top + 14f); canvas.drawRoundRect(r, 1.5f, 1.5f, darker)
                r.set(b.left + 3f, b.top + 11f, b.right - 3f, b.bottom - 3f); canvas.drawRoundRect(r, 5f, 5f, stitch)
            } else {
                // Unzipped: the back panel with the tools standing in it, the front lip over their lower ends.
                darker.color = ToolArt.mix(c.argb, 0xFF000000.toInt(), 0.35f)
                canvas.drawRoundRect(b, 7f, 7f, darker)
                drawInside(canvas, h, b, inside, skip)
                if (c.material != "mesh") {
                    r.set(b.left, b.top + 66f, b.right, b.bottom); canvas.drawRoundRect(r, 7f, 7f, bagPaint)
                    canvas.drawLine(b.left + 6f, b.top + 68f, b.right - 6f, b.top + 68f, zip)
                    r.set(b.left + 3f, b.top + 72f, b.right - 3f, b.bottom - 3f); canvas.drawRoundRect(r, 5f, 5f, stitch)
                } else {
                    meshPaint.color = (c.argb and 0x00FFFFFF) or 0x66000000
                    r.set(b.left, b.top + 66f, b.right, b.bottom); canvas.drawRoundRect(r, 7f, 7f, meshPaint)
                }
            }
        }
    }

    private val zip = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.STROKE; color = 0xCCD8C9A8.toInt(); strokeWidth = 1.4f; pathEffect = DashPathEffect(floatArrayOf(0.9f, 0.7f), 0f) }
    private val meshPaint = Paint(Paint.ANTI_ALIAS_FLAG)

    private var labelOf: ((Id) -> LabelInk)? = null

    private fun drawInside(canvas: Canvas, h: BagContents.Holder, b: RectF, inside: List<BagContents.Item>, skip: Id?) {
        inside.forEachIndexed { i, it ->
            if (it.stationery.id == skip) return@forEachIndexed
            val (x, y) = slot(h, b, i)
            canvas.save(); canvas.translate(x, y)
            ToolArt.draw(canvas, it.stationery.tool, it.stationery.style?.let(styleOf))
            labelOf?.invoke(it.stationery.id)?.let { l -> ToolArt.size(it.stationery.tool).let { s -> LabelArt.nameTape(canvas, l, s.widthMm, s.lengthMm) } }
            canvas.restore()
        }
    }

    /** Draws a container lifted off the face with its top-left at ([left], [top]), while it is dragged. */
    fun drawLifted(canvas: Canvas, contents: BagContents, h: BagContents.Holder, open: Boolean, left: Float, top: Float) {
        val b = bounds(contents, h, open, RectF())
        canvas.save(); canvas.translate(left - b.left, top - b.top - 2.5f)
        drawContainer(canvas, contents, h, open, null)
        canvas.restore()
    }

    /** The container under the point, the open one first. */
    fun containerAt(contents: BagContents, divider: Id?, open: Id?, mx: Float, my: Float): BagContents.Holder? {
        val hs = contents.containersOn(divider ?: return null)
        hs.firstOrNull { it.container.id == open }?.let { if (bounds(contents, it, true, cb).contains(mx, my)) return it }
        return hs.lastOrNull { it.container.id != open && bounds(contents, it, false, cb).contains(mx, my) }
    }

    /** The item standing in the open container under the point. */
    fun itemInOpen(contents: BagContents, divider: Id?, open: Id?, mx: Float, my: Float): BagContents.Item? {
        val h = contents.containersOn(divider ?: return null).firstOrNull { it.container.id == open } ?: return null
        val b = bounds(contents, h, true, cb)
        if (!b.contains(mx, my)) return null
        val pitch = if (h.container.kind == ContainerKind.PEN_ROLL) ROLL_PITCH else POUCH_PITCH
        val i = ((mx - b.left - 8f) / pitch).toInt()
        if (mx < b.left + 8f) return null
        return contents.itemsIn(h.container.id).getOrNull(i)
    }

    /** Where the item stands when its container is open, for dragging it out. */
    fun slotOf(contents: BagContents, h: BagContents.Holder, item: Id): Pair<Float, Float>? {
        val i = contents.itemsIn(h.container.id).indexOfFirst { it.stationery.id == item }
        if (i < 0) return null
        return slot(h, bounds(contents, h, true, cb), i)
    }

    fun drawItem(canvas: Canvas, tool: ToolType, style: Id?, x: Float, y: Float, rot: Float, lifted: Boolean, label: LabelInk = LabelInk.EMPTY) {
        canvas.save(); canvas.translate(x, y); canvas.rotate(rot)
        val s = ToolArt.size(tool)
        val lift = if (lifted) 2.5f else 0f
        val st = style?.let(styleOf)
        ToolArt.drawShadow(canvas, tool, st, 0.8f + lift * 0.4f, 0.8f + lift)
        ToolArt.draw(canvas, tool, st)
        // TOOL-05: the tool's handwritten name tape, if it has one.
        LabelArt.nameTape(canvas, label, s.widthMm, s.lengthMm)
        canvas.restore()
    }

    private fun tab(canvas: Canvas, tabX: Float, argb: Int, icon: String, front: Boolean, label: LabelInk) {
        val x = (FACE_W - TAB_W).toFloat() * tabX
        r.set(x, -TAB_H.toFloat(), x + TAB_W.toFloat(), if (front) 4f else 2f)
        bagPaint.color = if (front) argb else ToolArt.mix(argb, 0xFF000000.toInt(), 0.18f)
        canvas.drawRoundRect(r, 3f, 3f, bagPaint)
        // BAG-02: a handwritten label when the tab has one; otherwise a drawn icon, not a word (UX-13).
        if (!label.isEmpty) { r.set(x + 1.5f, -TAB_H.toFloat() + 1f, x + TAB_W.toFloat() - 1.5f, 1f); LabelArt.draw(canvas, label, r); return }
        TabIcons.draw(canvas, icon, x + TAB_W.toFloat() / 2, -TAB_H.toFloat() / 2 + 0.6f, 7.5f, 0xDDFFF6E6.toInt())
    }

    /** The item under ([mx], [my]) face millimetres, topmost first. */
    fun itemAt(contents: BagContents, divider: Id?, mx: Float, my: Float): BagContents.Item? =
        contents.itemsOn(divider ?: return null).lastOrNull {
            val s = ToolArt.size(it.stationery.tool)
            mx >= it.place.xMm - s.widthMm / 2 - 3 && mx <= it.place.xMm + s.widthMm / 2 + 3 && my >= it.place.yMm - 2 && my <= it.place.yMm + s.lengthMm + 2
        }

    /** A divider whose tab is under the point, "+" for the add tab, or null. */
    fun tabAt(contents: BagContents, mx: Float, my: Float, addTab: Boolean): Any? {
        if (my < -TAB_H - 2 || my > 2) return null
        fun hit(tabX: Float) = mx >= (FACE_W - TAB_W) * tabX && mx <= (FACE_W - TAB_W) * tabX + TAB_W
        if (addTab && hit(ADD_TAB_X)) return "+"
        return contents.liveDividers.lastOrNull { hit(it.tabX) } as Divider?
    }
}
