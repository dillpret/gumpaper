package app.gumpaper.app.bag

import android.animation.ValueAnimator
import android.content.Context
import android.graphics.Canvas
import android.graphics.DashPathEffect
import android.graphics.Paint
import android.graphics.RectF
import android.view.MotionEvent
import android.view.View
import android.view.animation.DecelerateInterpolator
import app.gumpaper.app.Ui
import app.gumpaper.core.Id
import app.gumpaper.core.bag.BagContents
import app.gumpaper.core.model.BrushStyle
import kotlin.math.min

/**
 * The satchel just visible off the non-writing-hand edge in study (BAG-01, BAG-06): the quick-slot
 * items poke out of its front pocket in order and can be picked without opening it; tapping the
 * satchel itself opens the bag. The chosen tool pokes out a little further.
 */
class SatchelView(
    context: Context,
    private val contents: () -> BagContents,
    private val styleOf: (Id) -> BrushStyle?,
    private val onPick: (BagContents.Item) -> Unit,
    private val onOpen: () -> Unit,
) : View(context) {
    var chosen: Id? = null
        set(v) { if (field != v) { field = v; invalidate() } }

    private val leather = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = 0xFF7A5232.toInt() }
    private val pocket = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = 0xFF8C6240.toInt() }
    private val weave = Paint(Paint.ANTI_ALIAS_FLAG).apply { strokeWidth = Ui.dp(context, 0.7f) }

    /** BAG-17: the satchel's material and colour, chosen in the bag workshop. */
    var look: app.gumpaper.core.bag.SatchelLook = app.gumpaper.core.bag.SatchelLook()
        set(v) {
            field = v
            leather.color = v.argb
            pocket.color = ToolArt.mix(v.argb, 0xFFFFFFFF.toInt(), 0.1f)
            invalidate()
        }

    /** The material's surface over [rect]: canvas weave, felt fibres, or leather left smooth. */
    private fun texture(canvas: Canvas, rect: RectF) {
        canvas.save(); canvas.clipRect(rect)
        when (look.material) {
            app.gumpaper.core.bag.SatchelLook.Material.CANVAS -> {
                weave.color = 0x1E000000
                val step = Ui.dp(context, 3f)
                var x = rect.left; while (x < rect.right) { canvas.drawLine(x, rect.top, x, rect.bottom, weave); x += step }
                weave.color = 0x16FFFFFF
                var y = rect.top; while (y < rect.bottom) { canvas.drawLine(rect.left, y, rect.right, y, weave); y += step }
            }
            app.gumpaper.core.bag.SatchelLook.Material.FELT -> {
                val rnd = java.util.Random(7)
                weave.color = 0x22FFFFFF
                repeat(((rect.width() * rect.height()) / (Ui.dp(context, 3f) * Ui.dp(context, 3f))).toInt().coerceAtMost(4000)) {
                    val x = rect.left + rnd.nextFloat() * rect.width(); val y = rect.top + rnd.nextFloat() * rect.height()
                    val a = rnd.nextFloat() * 6.28f; val l = Ui.dp(context, 1.6f)
                    weave.color = if (it % 2 == 0) 0x22FFFFFF else 0x1A000000
                    canvas.drawLine(x, y, x + Math.cos(a.toDouble()).toFloat() * l, y + Math.sin(a.toDouble()).toFloat() * l, weave)
                }
            }
            else -> {}
        }
        canvas.restore()
    }
    private val stitch = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.STROKE; color = 0x99F3E3C8.toInt(); strokeWidth = Ui.dp(context, 1.2f); pathEffect = DashPathEffect(floatArrayOf(Ui.dp(context, 4f), Ui.dp(context, 3f)), 0f) }
    private val shadow = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = 0x40000000 }
    private val r = RectF()
    private val row = Ui.dp(context, 56f)
    private val body = Ui.dp(context, 46f)
    private val poke = Ui.dp(context, 64f)

    private fun slots() = contents().quickSlots

    override fun onMeasure(widthMeasureSpec: Int, heightMeasureSpec: Int) {
        val n = slots().size.coerceAtLeast(2)
        setMeasuredDimension((body + poke + Ui.dp(context, 16f)).toInt(), (n * row + Ui.dp(context, 40f)).toInt())
    }

    override fun onDraw(canvas: Canvas) {
        val items = slots()
        // Tools first, so the pocket's lip covers their lower ends.
        items.forEachIndexed { i, it ->
            val cy = Ui.dp(context, 20f) + row * i + row / 2
            val out = if (it.stationery.id == chosen) Ui.dp(context, 14f) else 0f
            val s = ToolArt.size(it.stationery.tool)
            val k = row * 0.62f / s.widthMm.coerceAtLeast(9f)
            canvas.save()
            // Lying on its side, tip pointing into the page; the rest is hidden in the pocket.
            val tipX = body + poke - Ui.dp(context, 10f) + out
            canvas.translate(tipX - s.lengthMm * k, cy)
            canvas.scale(k, k); canvas.rotate(-90f)
            ToolArt.draw(canvas, it.stationery.tool, it.stationery.style?.let(styleOf))
            canvas.restore()
        }
        r.set(-Ui.dp(context, 20f) + 3f, 6f, body + 3f, height.toFloat() - 2f); canvas.drawRoundRect(r, Ui.dp(context, 14f), Ui.dp(context, 14f), shadow)
        r.set(-Ui.dp(context, 20f), 4f, body, height.toFloat() - 6f); canvas.drawRoundRect(r, Ui.dp(context, 14f), Ui.dp(context, 14f), leather)
        texture(canvas, r)
        r.set(-Ui.dp(context, 20f), Ui.dp(context, 14f), body - Ui.dp(context, 6f), height.toFloat() - Ui.dp(context, 14f))
        canvas.drawRoundRect(r, Ui.dp(context, 10f), Ui.dp(context, 10f), pocket)
        texture(canvas, r)
        r.inset(Ui.dp(context, 4f), Ui.dp(context, 4f)); canvas.drawRoundRect(r, Ui.dp(context, 8f), Ui.dp(context, 8f), stitch)
        // BAG-17: the bag's handwritten name, written down the flap's visible edge.
        val label = contents().let { it.label(it.bag) }
        if (!label.isEmpty) {
            val w = body - Ui.dp(context, 16f)
            val len = min(w * 3f, height * 0.42f)
            val cx = Ui.dp(context, 2f) + w / 2; val cy = height - Ui.dp(context, 24f) - len / 2
            canvas.save()
            // Left-handed, the whole satchel is mirrored; the writing never is.
            if (scaleX < 0) canvas.scale(-1f, 1f, cx, cy)
            canvas.rotate(-90f, cx, cy)
            LabelArt.draw(canvas, label, RectF(cx - len / 2, cy - w / 2, cx + len / 2, cy + w / 2))
            canvas.restore()
        }
    }

    override fun onTouchEvent(e: MotionEvent): Boolean {
        if (e.actionMasked != MotionEvent.ACTION_UP) return true
        val items = slots()
        if (e.x > body) {
            val i = ((e.y - Ui.dp(context, 20f)) / row).toInt()
            items.getOrNull(i)?.let { onPick(it); return true }
        }
        onOpen()
        return true
    }
}

/**
 * The open bag in study (BAG-01): pulled in over the page from the satchel's edge, showing the
 * divider it was last left on with large quick slots along its top or bottom edge. Picking only
 * (BAG-13): a drawing tool closes the bag (BAG-07); tapping outside closes it with no other
 * effect (BAG-08); the stitched tag opens the bag workshop (BAG-15).
 */
/** A bound book as it shows in the bag: its cover and page edges (CREATE-08); [open] is the one in study. */
/** A Bible as the bag shows it; [label] is the name written on its cover (BAG-17), empty if none. */
class BookCover(val book: app.gumpaper.core.model.Book, val coverArgb: Int, val pageEdges: String, val edgeArgb: Int, val open: Boolean,
    val label: app.gumpaper.core.bag.LabelInk = app.gumpaper.core.bag.LabelInk.decode(null))

class OpenBagView(
    context: Context,
    private val contents: () -> BagContents,
    private val styleOf: (Id) -> BrushStyle?,
    var divider: Id?,
    /** The pouch or pen roll left open in place (BAG-05); it stays open between visits. */
    var openContainer: Id?,
    private val onPick: (BagContents.Item) -> Unit,
    private val onDivider: (Id) -> Unit,
    private val onContainer: (Id?) -> Unit,
    private val onWorkshop: () -> Unit,
    private val onDismiss: () -> Unit,
    private val bibles: () -> List<BookCover> = { emptyList() },
    private val onBible: (app.gumpaper.core.model.Book) -> Unit = {},
    /** The quick-slot strip runs along the top edge instead of the bottom (BAG-06, chosen in the workshop). */
    private val quickTop: Boolean = false,
    /**
     * Where the satchel sits, in this view's pixels, and whether on the right edge (left-handed):
     * the bag rotates out of it so its poking-out tools become the quick slots (BAG-06).
     */
    private val satchelRect: RectF? = null,
    private val satchelRight: Boolean = false,
) : View(context) {
    private val face = BagFace(styleOf)
    private val scrim = Paint().apply { color = 0x66000000 }
    private val slotPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = 0xFF5C3D25.toInt() }
    private val slotEdge = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.STROKE; color = 0x88F3E3C8.toInt(); strokeWidth = 1.2f; pathEffect = DashPathEffect(floatArrayOf(3f, 2.5f), 0f) }
    private val tag = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = 0xFFC9A27A.toInt() }
    private val tagText = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = 0xFF4A3220.toInt(); textSize = 32f; textAlign = Paint.Align.CENTER }
    private val r = RectF()
    private var k = 1f; private var fx = 0f; private var fy = 0f
    /** 0 = still the satchel at the screen edge, 1 = open in the middle. */
    private var openness = 1f
    private var anim: ValueAnimator? = null
    private var closing = false
    private val slotRects = ArrayList<Pair<RectF, BagContents.Item>>()
    private val tagRect = RectF()

    /** Height of the quick-slot strip under the face, in face millimetres. */
    private val stripMm = 40f

    init {
        isClickable = true
        if (ValueAnimator.areAnimatorsEnabled() && satchelRect != null) {
            openness = 0f
            anim = ValueAnimator.ofFloat(0f, 1f).apply {
                duration = OPEN_MS; interpolator = android.view.animation.PathInterpolator(0.2f, 0f, 0f, 1f)
                addUpdateListener { openness = it.animatedValue as Float; invalidate() }
                start()
            }
        }
    }

    /**
     * Rotates the bag back into the satchel, then runs [done] (which removes this view). Touches
     * pass through meanwhile, so the page takes the pen at once after picking a tool.
     */
    fun close(done: () -> Unit) {
        if (closing) return
        closing = true
        anim?.cancel()
        if (!ValueAnimator.areAnimatorsEnabled() || satchelRect == null) { done(); return }
        anim = ValueAnimator.ofFloat(openness, 0f).apply {
            duration = (CLOSE_MS * openness).toLong().coerceAtLeast(1); interpolator = android.view.animation.PathInterpolator(0.4f, 0f, 0.8f, 0.6f)
            addUpdateListener { openness = it.animatedValue as Float; invalidate() }
            addListener(object : android.animation.AnimatorListenerAdapter() { override fun onAnimationEnd(a: android.animation.Animator) { done() } })
            start()
        }
    }

    private fun layoutFace() {
        val totalH = (BagFace.FACE_H + BagFace.TAB_H).toFloat() + stripMm
        k = min(width * 0.78f / BagFace.FACE_W.toFloat(), height * 0.84f / totalH)
        fx = (width - BagFace.FACE_W.toFloat() * k) / 2
        fy = (height - totalH * k) / 2 + (BagFace.TAB_H.toFloat() + if (quickTop) stripMm else 0f) * k
    }

    /** The quick strip's turn away from the paper while it is still the satchel's pocket, in degrees. */
    private fun stripTurn(): Float {
        // Bottom strip: a quarter turn clockwise brings it to the left edge; top strip: anticlockwise.
        val toLeft = if (quickTop) -90f else 90f
        return (if (satchelRight) -toLeft else toLeft) * (1 - openness)
    }

    /**
     * Moves the open bag between the satchel and the middle: the quick strip's centre travels from
     * the satchel's pocket to its open place, turning a quarter turn and growing as it comes.
     */
    private fun applyOpening(canvas: Canvas) {
        val from = satchelRect ?: return
        if (openness >= 1f) return
        val t = openness
        val stripTop = QuickStrip.top(quickTop, stripMm)
        val px = fx + BagFace.FACE_W.toFloat() / 2 * k
        val py = fy + (stripTop + stripMm / 2) * k
        val sx = if (satchelRight) from.left + from.width() * 0.35f else from.right - from.width() * 0.35f
        val sy = from.centerY()
        val s0 = (from.height() * 0.95f / (BagFace.FACE_W.toFloat() * k)).coerceIn(0.05f, 1f)
        canvas.translate((sx - px) * (1 - t), (sy - py) * (1 - t))
        canvas.rotate(stripTurn(), px, py)
        val sc = s0 + (1 - s0) * t
        canvas.scale(sc, sc, px, py)
    }

    override fun onDraw(canvas: Canvas) {
        layoutFace()
        scrim.alpha = (0x66 * openness).toInt()
        canvas.drawRect(0f, 0f, width.toFloat(), height.toFloat(), scrim)
        canvas.save()
        applyOpening(canvas)
        canvas.translate(fx, fy); canvas.scale(k, k)
        val c = contents()
        face.draw(canvas, c, divider, open = openContainer)
        bookRects.clear()
        if (divider?.let { c.divider(it) }?.icon == "book") drawBooks(canvas)
        // The stitched leather tag that opens the workshop (BAG-15), sewn to the face's corner.
        val tx = BagFace.FACE_W.toFloat() - 24f; val ty = BagFace.FACE_H.toFloat() - 20f
        r.set(tx, ty, tx + 18f, ty + 13f); canvas.drawRoundRect(r, 2f, 2f, tag); canvas.drawRoundRect(r, 2f, 2f, slotEdge)
        drawSpool(canvas, tx + 9f, ty + 6.5f)
        tagRect.set(fx + tx * k, fy + ty * k, fx + (tx + 18f) * k, fy + (ty + 13f) * k)
        // Quick slots along the owner's chosen edge (BAG-06): as many as are filled, fewer = bigger.
        slotRects.clear()
        // While turning out of the satchel, each tool keeps lying across the pocket as it did there.
        for ((sr, it) in QuickStrip.draw(canvas, c.quickSlots, styleOf, quickTop, stripMm, slotPaint, slotEdge, toolTurn = -stripTurn()))
            slotRects += RectF(fx + sr.left * k, fy + sr.top * k, fx + sr.right * k, fy + sr.bottom * k) to it
        canvas.restore()
    }

    private val bookRects = ArrayList<Pair<RectF, app.gumpaper.core.model.Book>>()

    /** Bound Bibles stand on the book divider, covers facing out; the one open in study sits a little raised. */
    private fun drawBooks(canvas: Canvas) {
        bibles().forEachIndexed { i, b ->
            val at = BookArt.spot(i, b.open)
            BookArt.draw(canvas, b, at.left, at.top)
            bookRects += RectF(fx + at.left * k, fy + at.top * k, fx + at.right * k, fy + at.bottom * k) to b.book
        }
    }

    private fun setOpen(id: Id?) { if (openContainer != id) { openContainer = id; onContainer(id) }; invalidate() }

    override fun onTouchEvent(e: MotionEvent): Boolean {
        if (closing) return false
        if (e.actionMasked != MotionEvent.ACTION_UP) return true
        layoutFace()
        slotRects.firstOrNull { it.first.contains(e.x, e.y) }?.let { onPick(it.second); return true }
        if (tagRect.contains(e.x, e.y)) { onWorkshop(); return true }
        bookRects.firstOrNull { it.first.contains(e.x, e.y) }?.let { onBible(it.second); return true }
        val mx = (e.x - fx) / k; val my = (e.y - fy) / k
        val c = contents()
        when (val t = face.tabAt(c, mx, my, addTab = false)) {
            is app.gumpaper.core.model.Divider -> { divider = t.id; onDivider(t.id); setOpen(null); return true }
        }
        face.itemInOpen(c, divider, openContainer, mx, my)?.let { onPick(it); return true }
        face.containerAt(c, divider, openContainer, mx, my)?.let { h ->
            // Tapping an open container's body closes it; a closed one opens in place.
            setOpen(if (h.container.id == openContainer) null else h.container.id); return true
        }
        face.itemAt(c, divider, mx, my)?.let { onPick(it); return true }
        val top = -BagFace.TAB_H.toFloat() - if (quickTop) stripMm else 0f
        val onBag = mx in 0f..BagFace.FACE_W.toFloat() && my in top..(BagFace.FACE_H.toFloat() + if (quickTop) 0f else stripMm)
        if (!onBag) onDismiss()
        return true
    }
}

private const val OPEN_MS = 300L
private const val CLOSE_MS = 220L

/**
 * The band of quick slots along one edge of the open bag (BAG-06): below the face, or above its
 * tabs. Shared by the study bag (large, for picking) and the workshop (slim, tap to move it).
 */
object QuickStrip {
    /** Top of a strip [heightMm] tall, in face millimetres. */
    fun top(atTop: Boolean, heightMm: Float) =
        if (atTop) -BagFace.TAB_H.toFloat() - heightMm + 1f else BagFace.FACE_H.toFloat() + 3f

    /** Draws the band and its slots in face millimetres; returns each slot's rectangle there. */
    fun draw(canvas: Canvas, slots: List<BagContents.Item>, styleOf: (Id) -> BrushStyle?, atTop: Boolean, heightMm: Float, band: Paint, edge: Paint, toolTurn: Float = 0f): List<Pair<RectF, BagContents.Item>> {
        val sy = top(atTop, heightMm)
        canvas.drawRoundRect(RectF(0f, sy, BagFace.FACE_W.toFloat(), sy + heightMm - 4f), 5f, 5f, band)
        if (slots.isEmpty()) return emptyList()
        val out = ArrayList<Pair<RectF, BagContents.Item>>()
        val w = BagFace.FACE_W.toFloat() / slots.size
        val pad = heightMm * 0.05f
        slots.forEachIndexed { i, it ->
            val sr = RectF(i * w + 2f, sy + pad, (i + 1) * w - 2f, sy + heightMm - 4f - pad)
            canvas.drawRoundRect(sr, 4f, 4f, edge)
            val s = ToolArt.size(it.stationery.tool)
            val scale = min((sr.width() - 6f) / s.lengthMm, (sr.height() - pad * 3) / s.widthMm)
            canvas.save()
            canvas.translate(sr.centerX(), sr.centerY())
            if (toolTurn != 0f) canvas.rotate(toolTurn)
            canvas.translate(-s.lengthMm * scale / 2, 0f)
            canvas.scale(scale, scale); canvas.rotate(-90f)
            ToolArt.draw(canvas, it.stationery.tool, it.stationery.style?.let(styleOf))
            canvas.restore()
            out += sr to it
        }
        return out
    }
}

/**
 * A cotton reel with a needle through its thread, in millimetres around ([cx], [cy]): the
 * workshop tag's picture, instead of the word (UX-13).
 */
private fun drawSpool(canvas: android.graphics.Canvas, cx: Float, cy: Float) {
    val p = android.graphics.Paint(android.graphics.Paint.ANTI_ALIAS_FLAG)
    p.color = 0xFFD9B98A.toInt()
    canvas.drawRoundRect(cx - 4f, cy - 4.2f, cx + 4f, cy - 3f, 0.6f, 0.6f, p); canvas.drawRoundRect(cx - 4f, cy + 3f, cx + 4f, cy + 4.2f, 0.6f, 0.6f, p)
    p.color = 0xFFC75B6B.toInt(); canvas.drawRoundRect(cx - 3.2f, cy - 3f, cx + 3.2f, cy + 3f, 0.8f, 0.8f, p)
    p.color = 0x33FFFFFF; for (i in 0 until 4) canvas.drawRect(cx - 3.2f, cy - 2.4f + i * 1.5f, cx + 3.2f, cy - 2.1f + i * 1.5f, p)
    p.color = 0xFFE8E8EC.toInt(); p.strokeWidth = 0.45f; p.strokeCap = android.graphics.Paint.Cap.ROUND
    canvas.drawLine(cx - 5.5f, cy + 4.5f, cx + 5.5f, cy - 4.5f, p)
}
