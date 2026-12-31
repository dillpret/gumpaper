package app.gumpaper.app.bag

import android.animation.Animator
import android.animation.AnimatorListenerAdapter
import android.animation.ValueAnimator
import android.content.Context
import android.graphics.Canvas
import android.graphics.Paint
import android.graphics.PointF
import android.graphics.RectF
import android.view.MotionEvent
import android.view.View
import android.view.animation.PathInterpolator
import app.gumpaper.app.ui.SpokenParts
import app.gumpaper.app.ui.StatusBarInk
import app.gumpaper.app.ui.Ui
import app.gumpaper.core.Id
import app.gumpaper.core.bag.BagContents
import app.gumpaper.core.bag.BagInk
import app.gumpaper.core.bag.LabelInk
import app.gumpaper.core.bag.Laid
import app.gumpaper.core.bag.SatchelLook
import app.gumpaper.core.debug.Watch
import app.gumpaper.core.debug.What
import app.gumpaper.core.model.Book
import app.gumpaper.core.model.ContainerKind
import app.gumpaper.core.model.Divider
import kotlin.math.min

/**
 * The satchel hanging just inside the top edge in study (BAG-01, BAG-06; owner, 2026-12-20: the
 * side used horizontal space a writing app can't spare). Only the lower part of its cover flap
 * shows, with the quick-slot tools held in their loops and their tips poking out below; the tool
 * in hand pokes out further. A tool in hand that is not in a quick slot hangs just past the last
 * one, raised the same way, so there is always a sign of what is in use. Tapping a tool picks it;
 * tapping the buckle or the flap opens the bag.
 */
class SatchelView(
    context: Context,
    private val contents: () -> BagContents,
    private val art: BagArt,
    private val onPick: (BagContents.Item) -> Unit,
    private val onOpen: () -> Unit,
    /** Opens the collection of the Keepsake in hand (TAG-06). */
    private val onCollection: (Id) -> Unit = {},
    /** How many places a Keepsake was used, up to the few its pocket shows (TAG-05). */
    private val prints: (Id) -> Int = { 0 },
    /** Opens or closes the holder tapped in a quick slot (BAG-21). */
    private val onHolder: (Id) -> Unit = {},
) : View(context) {
    /** The tool in hand (pen, pencil, ... or the eraser). */
    var chosen: Id? = null
        set(v) { if (field != v) { field = v; requestLayout(); invalidate() } }

    /** The ruler lying out over the paper (RULER-01): raised like the tool in hand, beside it when it has no loop. */
    var out: Id? = null
        set(v) { if (field != v) { field = v; requestLayout(); invalidate() } }

    /** BAG-17: the satchel's material and colour, chosen in the bag workshop. */
    var look: SatchelLook = SatchelLook()
        set(v) { field = v; invalidate() }

    /** A tool that isn't in the bag but can be the one in hand: the pen lent for a cover none of the bag's pens shows up on (CREATE-11). */
    var visitor: BagContents.Item? = null

    /** The status bar's height: the flap runs up under it to the screen edge. */
    var topInset = 0
        set(v) { if (field != v) { field = v; requestLayout() } }

    /** Screen pixels per flap millimetre. */
    val k = Ui.dp(context, PX_PER_MM_DP)
    private val pad = Ui.dp(context, 6f)

    /** The quick slots shown on the closed satchel: only the filled ones, so it stays narrow. */
    private fun slots() = contents().onFlap

    /** The tool in hand when it is not in a quick slot (owner, 2026-12-20). */
    fun active(): BagContents.Item? {
        val id = chosen ?: return null
        val c = contents()
        if (c.inQuickSlot(id)) return null
        return c.items.firstOrNull { it.stationery.id == id } ?: visitor?.takeIf { it.stationery.id == id }
    }

    /** The ruler that is out when it is not in a quick slot, and where it hangs: past the tool in hand. */
    private fun ruler(): Pair<BagContents.Item, Float>? {
        val id = out ?: return null
        val c = contents(); val n = slots().size
        if (c.inQuickSlot(id)) return null
        val r = c.items.firstOrNull { it.stationery.id == id } ?: return null
        val half = ToolSize.of(r.stationery.tool).widthMm / 2
        return r to (active()?.let { CoverFlap.activeX(n, it) + ToolSize.of(it.stationery.tool).widthMm / 2 + 4f + half } ?: CoverFlap.activeX(n, r))
    }

    /** The Keepsake in hand: its clipping pocket hangs at the end, a target of its own beside the tool (TAG-06). */
    private fun keepsake(): BagContents.Item? = chosen?.let { id -> contents().items.firstOrNull { it.stationery.id == id && it.stationery.keepsake != null } }

    /** Where the tools end, in flap millimetres. */
    private fun toolsEnd(): Float {
        val n = slots().size
        val a = active()
        ruler()?.let { (r, x) -> return x + ToolSize.of(r.stationery.tool).widthMm / 2 + 3f }
        return if (a != null) CoverFlap.activeX(n, a) + ToolSize.of(a.stationery.tool).widthMm / 2 + 3f
            else (CoverFlap.slotX(n - 1) + CoverFlap.PITCH / 2 + 4f).coerceAtLeast(CoverFlap.STAR_W + 10f)
    }

    /** The little pocket's place in this view's pixels, or null with no Keepsake in hand. */
    fun pocketRect(): RectF? {
        keepsake() ?: return null
        val left = pad + toolsEnd() * k
        return RectF(left, topInset.toFloat(), left + POCKET_MM * k, height.toFloat())
    }

    /** The flap's lower edge, in this view's pixels. */
    val flapBottom get() = topInset + VISIBLE_MM * k

    /** Where the flap's start (the star end) is on screen, in this view's pixels. */
    val flapLeft get() = pad

    /** The centre x of [id]'s slot (or the active tool) in this view's pixels, if shown. */
    fun toolCentreX(id: Id): Float? {
        val i = slots().indexOfFirst { it.id == id }
        if (i >= 0) return pad + CoverFlap.slotX(i) * k
        return active()?.takeIf { it.stationery.id == id }?.let { pad + CoverFlap.activeX(slots().size, it) * k }
    }

    override fun onMeasure(widthMeasureSpec: Int, heightMeasureSpec: Int) {
        val right = toolsEnd() + if (keepsake() != null) POCKET_MM else 0f
        setMeasuredDimension((pad + right * k).toInt(), (flapBottom + (CoverFlap.POKE + CoverFlap.RAISE + 4f) * k).toInt())
    }

    /** The satchel for screen readers: the bag itself, each tool in its loop, and what is in hand. */
    internal val spoken = SpokenParts(this) {
        val items = slots(); val out = ArrayList<SpokenParts.Part>()
        fun words(i: BagContents.Item) = BagWords.tool(i, i.stationery.style?.let(art.styleOf))
        val bottom = height.toFloat()
        out += SpokenParts.Part("bag", "Bag", RectF(pad, topInset.toFloat(), pad + CoverFlap.STAR_W * k, bottom), pressLabel = "Open")
        items.forEachIndexed { i, it ->
            val x = pad + CoverFlap.slotX(i) * k; val half = CoverFlap.PITCH / 2 * k
            out += SpokenParts.Part(it.id, BagWords.slotted(it, contents(), art.styleOf), RectF(x - half, topInset.toFloat(), x + half, bottom), x to flapBottom - 4 * k, selected = it.id == chosen || it.id == this.out, pressLabel = pressing(it, this.out))
        }
        active()?.let { a ->
            val x = pad + CoverFlap.activeX(items.size, a) * k; val half = ToolSize.of(a.stationery.tool).widthMm / 2 * k + 2 * k
            out += SpokenParts.Part(a.stationery.id, words(a) + ", in your hand", RectF(x - half, topInset.toFloat(), x + half, bottom), selected = true, tappable = false)
        }
        ruler()?.let { (r, at) ->
            val x = pad + at * k; val half = ToolSize.of(r.stationery.tool).widthMm / 2 * k + 2 * k
            out += SpokenParts.Part(r.stationery.id, words(r) + ", out on the page", RectF(x - half, topInset.toFloat(), x + half, bottom), selected = true, pressLabel = "Put away")
        }
        pocketRect()?.let { r -> out += SpokenParts.Part("pocket", "Clippings made with this Keepsake", r, pressLabel = "Open") }
        out
    }

    override fun onDraw(canvas: Canvas) {
        spoken.drawn()
        canvas.save()
        canvas.translate(pad, flapBottom); canvas.scale(k, k)
        val c = contents()
        val items = slots(); val names = NameTape.Names(c::label, k, mirrored = scaleX < 0)
        CoverFlap.draw(canvas, c, look, art, names, visibleTop = -flapBottom / k, chosen = chosen, out = out, showEmpty = false)
        active()?.let { a -> CoverFlap.drawActive(canvas, a, art, names, CoverFlap.activeX(items.size, a), CoverFlap.POKE + CoverFlap.RAISE) }
        ruler()?.let { (r, x) -> CoverFlap.drawActive(canvas, r, art, names, x, CoverFlap.POKE + CoverFlap.RAISE) }
        canvas.restore()
        drawPocket(canvas, c)
    }

    private fun drawPocket(canvas: Canvas, c: BagContents) {
        val at = pocketRect() ?: return
        val it = keepsake()!!; val id = it.stationery.keepsake!!
        val (w, h) = KeepsakeArt.size(it.stationery.tool)
        val s = min((at.width() - 4 * k) / w, (at.height() - 3 * k) / h)
        canvas.save(); canvas.translate(at.centerX() - w * s / 2, at.top + 1.5f * k); canvas.scale(s, s)
        KeepsakeArt.draw(canvas, RectF(0f, 0f, w, h), c.container(id)?.container?.argb ?: KeepsakeArt.paperFor(it.stationery.style?.let(art.styleOf)), it.stationery.tool, prints(id),
            // Mirrored for the left hand, what is written on it is left off, as on the flap.
            write = { p -> if (scaleX > 0) art.decor.ink.draw(p, c.label(id), k * s) }) {
            art.tools.draw(canvas, it.stationery.tool, it.stationery.style?.let(art.styleOf)); KeepsakeArt.ribbon(canvas, it.stationery.tool)
        }
        canvas.restore()
    }

    override fun onTouchEvent(e: MotionEvent): Boolean {
        if (e.actionMasked != MotionEvent.ACTION_UP) return true
        if (pocketRect()?.contains(e.x, e.y) == true) { onCollection(keepsake()!!.stationery.keepsake!!); return true }
        val mx = (e.x - pad) / k; val my = (e.y - flapBottom) / k
        val items = slots()
        if (!CoverFlap.onBuckle(mx, my)) {
            val i = CoverFlap.slotAt(mx, my)
            if (i in items.indices && mx < CoverFlap.slotX(items.size - 1) + CoverFlap.PITCH / 2) { when (val it = items[i]) { is BagContents.Item -> onPick(it); is BagContents.Holder -> onHolder(it.id) }; return true }
            // The ruler hanging there goes back in the bag (RULER-04).
            ruler()?.let { (r, x) -> if (mx > x - ToolSize.of(r.stationery.tool).widthMm / 2 - 2f) { onPick(r); return true } }
            // The tool in hand beside the flap: already in hand, so nothing to do.
            active()?.let { a -> if (mx > CoverFlap.activeX(items.size, a) - 10f) return true }
        }
        onOpen()
        return true
    }

    companion object {
        /** Screen dp per flap millimetre: a slot is then about 44 dp wide. */
        const val PX_PER_MM_DP = 1.6f
        /** How much of the flap shows above its lower edge, in millimetres. */
        const val VISIBLE_MM = 24f
        /** The width of the little clipping pocket beside a Keepsake in hand: a full 48 dp to touch. */
        const val POCKET_MM = 31f
        /** What a tap on something in a quick slot does, for screen readers; [out] is the ruler lying out. */
        internal fun pressing(it: BagContents.Slotted, out: Id?) = if (it is BagContents.Holder) "Open" else if (it.id == out) "Put away" else "Pick up"
    }
}

/**
 * The open bag in study (BAG-01): pulled in over the page from the satchel's edge, showing the
 * divider it was last left on with large quick slots along its top or bottom edge. Picking only
 * (BAG-13): a drawing tool closes the bag (BAG-07); tapping outside closes it with no other
 * effect (BAG-08). The study screen puts an "Edit bag" control and the settings cog over it (BAG-15).
 */
/** A bound book as it shows in the bag: its cover (CREATE-08) and [label], the name written on it (BAG-17), empty if none; [open] is the one in study. */
class BookCover(val book: Book, val coverArgb: Int, val open: Boolean,
    val label: LabelInk = LabelInk.EMPTY,
    /** Ink on its spine, what is laid on its cover and its spine, and how it stands (BAG-03, BAG-17). */
    val spineLabel: LabelInk = LabelInk.EMPTY, val decor: Laid? = null, val spineDecor: Laid? = null, val spineOut: Boolean = false) {
    constructor(book: Book, coverArgb: Int, open: Boolean, bag: BagContents) : this(book, coverArgb, open, bag.label(book.id),
        bag.label(BagInk.spineOf(book.id)), bag.decorOn(book.id), bag.decorOn(BagInk.spineOf(book.id)), bag.spineOut(book.id))
    /** This book with other ink ([label]) and things ([decor]) on its cover. */
    fun wearing(label: LabelInk, decor: Laid?, spineLabel: LabelInk = this.spineLabel, spineDecor: Laid? = this.spineDecor) = BookCover(book, coverArgb, open, label, spineLabel, decor, spineDecor, spineOut)
}

class OpenBagView(
    context: Context,
    private val contents: () -> BagContents,
    private val art: BagArt,
    var divider: Id?,
    /** The pouch or pen roll left open in place (BAG-05); it stays open between visits. */
    var openContainer: Id?,
    private val onPick: (BagContents.Item) -> Unit,
    private val onDivider: (Id) -> Unit,
    private val onContainer: (Id?) -> Unit,
    private val onWorkshop: () -> Unit,
    private val onDismiss: () -> Unit,
    private val bibles: () -> List<BookCover> = { emptyList() },
    private val onBible: (Book) -> Unit = {},
    /**
     * The closed satchel at the top of the screen, to open out of: the flap's start and lower
     * edge in this view's pixels and its pixels per millimetre (owner, 2026-12-20: a cover-flap
     * opening). Null opens with no movement.
     */
    private val from: SatchelOrigin? = null,
    /** The satchel's look, so the flap matches it (BAG-17). */
    private val look: SatchelLook = SatchelLook(),
    chosen: Id? = null,
    out: Id? = null,
    /** Left-handed, the tool in hand stands beside the bag's left edge, as on the closed satchel. */
    private val activeLeft: Boolean = false,
    /** Opens a Keepsake's collection from its clipping pocket (TAG-05). */
    private val onCollection: (Id) -> Unit = {},
    /** How many places a Keepsake was used, up to the few its pocket shows (TAG-05). */
    prints: (Id) -> Int = { 0 },
    /** It lies open beside the work (BAG-22) instead of over a page: nothing is shaded, and a touch off it goes to the work. */
    private val beside: BagBeside? = null,
) : View(context), StatusBarInk.Sheet {
    /** The shade over the page behind the open bag. */
    override val sheetArgb get() = if (beside != null) 0 else (0x66 * openness).toInt() shl 24

    /** The tool in hand: raised in its slot, or shown beside the bag with its home spot faded. */
    var chosen: Id? = chosen
        set(v) { if (field != v) { field = v; invalidate() } }
    /** The ruler lying out over the paper: raised in its slot, or its home spot faded; picking it puts it away. */
    var out: Id? = out
        set(v) { if (field != v) { field = v; invalidate() } }

    /** Where the closed satchel's flap is on screen, to open out of and close back into. */
    class SatchelOrigin(val x: Float, val y: Float, val pxPerMm: Float)

    private val face = BagFace(art).also { it.prints = prints; it.lifted = beside?.lifted }
    private val scrim = Paint().apply { color = 0x66000000 }
    private var k = 1f; private var fx = 0f; private var fy = 0f
    /** 0 = still the closed satchel at the top edge, 1 = open in the middle. */
    private var openness = 1f
    private var anim: ValueAnimator? = null
    private var closing = false
    private val slotRects = ArrayList<Pair<RectF, BagContents.Slotted>>()
    /** The flap's lower edge (its hinge when open) in face millimetres: above the tab row. */
    private val hinge = -BagFace.TAB_H.toFloat() - GAP

    init {
        isClickable = true
        if (ValueAnimator.areAnimatorsEnabled() && from != null) {
            openness = 0f
            anim = ValueAnimator.ofFloat(0f, 1f).apply {
                duration = OPEN_MS; interpolator = PathInterpolator(0.2f, 0f, 0f, 1f)
                addUpdateListener { openness = it.animatedValue as Float; invalidate() }
                start()
            }
        }
    }

    /**
     * Folds the bag back up into the satchel, then runs [done] (which removes this view). Touches
     * pass through meanwhile, so the page takes the pen at once after picking a tool.
     */
    fun close(done: () -> Unit) {
        if (closing) return
        closing = true
        anim?.cancel()
        if (!ValueAnimator.areAnimatorsEnabled() || from == null) { done(); return }
        anim = ValueAnimator.ofFloat(openness, 0f).apply {
            duration = (CLOSE_MS * openness).toLong().coerceAtLeast(1); interpolator = PathInterpolator(0.4f, 0f, 0.8f, 0.6f)
            addUpdateListener { openness = it.animatedValue as Float; invalidate() }
            addListener(object : AnimatorListenerAdapter() { override fun onAnimationEnd(a: Animator) { done() } })
            start()
        }
    }

    /** The tool in hand when it is not in a quick slot. */
    private fun active(c: BagContents): BagContents.Item? {
        val id = chosen ?: return null
        if (c.inQuickSlot(id)) return null
        return c.items.firstOrNull { it.stationery.id == id } ?: visitor?.takeIf { it.stationery.id == id }
    }

    /** The tool in hand when it isn't one of the bag's, as on the closed satchel. */
    internal var visitor: BagContents.Item? = null

    private fun layoutFace() {
        beside?.stand(width, height)?.let { k = it.k; fx = it.x; fy = it.y; return }
        val top = -hinge + CoverFlap.H
        val totalH = top + BagFace.FACE_H.toFloat()
        k = scaleIn(width, height)
        fx = (width - BagFace.FACE_W.toFloat() * k) / 2
        fy = (height - totalH * k) / 2 + top * k
    }

    private fun ease(t: Float) = 1f - (1f - t) * (1f - t)

    /** The open bag for screen readers: the buckle, the tools in their loops, the tabs and what lies on the divider. */
    internal val spoken = SpokenParts(this) {
        layoutFace()
        val c = contents(); val out = ArrayList<SpokenParts.Part>()
        fun view(r: RectF) = RectF(fx + r.left * k, fy + r.top * k, fx + r.right * k, fy + r.bottom * k)
        out += SpokenParts.Part("buckle", "Close the bag", view(CoverFlap.starRect().apply { offset(0f, hinge) }))
        for ((r, it) in slotRects) out += SpokenParts.Part("slot" to it.id, BagWords.slotted(it, c, art.styleOf), RectF(r), selected = it.id == chosen || it.id == this.out, pressLabel = if (it.id == openContainer) "Close" else SatchelView.pressing(it, this.out))
        out + BagWords.face(c, face, divider, openContainer, books, art.styleOf, chosen, addTab = false, ::view)
    }

    override fun onDraw(canvas: Canvas) = Watch.time(What.DRAW_BAG) { drawAll(canvas) }

    private fun drawAll(canvas: Canvas) {
        spoken.drawn()
        layoutFace()
        val t = openness
        scrim.alpha = (0x66 * t).toInt()
        if (beside == null) canvas.drawRect(0f, 0f, width.toFloat(), height.toFloat(), scrim)
        face.pxPerMm = k
        val c = contents()
        val act = active(c)
        val covers = bibles(); val faint = beside?.faint(c, covers).orEmpty()
        face.ghosts = setOfNotNull(act?.stationery?.id, out) + faint
        // The whole bag travels from the satchel at the top edge to the middle, growing as it
        // comes; the flap swings up off the front meanwhile and the bag drops down below it.
        val m = ease(t)
        val flip = ((t - 0.12f) / 0.7f).coerceIn(0f, 1f)
        val theta = Math.PI * (1 - (1 - flip) * (1 - flip))
        val cos = Math.cos(theta).toFloat()
        val sc: Float; val ox: Float; val oy: Float
        if (from != null && t < 1f) {
            // At t = 0 the flap hangs down from the hinge, its lower edge exactly where the closed satchel's is.
            val startY = from.y - from.pxPerMm * (hinge + CoverFlap.H)
            sc = from.pxPerMm + (k - from.pxPerMm) * m
            ox = from.x + (fx - from.x) * m
            oy = startY + (fy - startY) * m
        } else { sc = k; ox = fx; oy = fy }
        canvas.save()
        canvas.translate(ox, oy); canvas.scale(sc, sc)
        // The bag below the hinge, revealed downward as it drops out of the satchel.
        val reveal = if (from != null && t < 1f) hinge + (BagFace.FACE_H.toFloat() + 4f - hinge) * ease(((t - 0.05f) / 0.8f).coerceIn(0f, 1f)) else Float.MAX_VALUE
        canvas.save()
        canvas.clipRect(-SIDE_MM - 40f, hinge - 2f, BagFace.FACE_W.toFloat() + SIDE_MM + 40f, reveal)
        books = BagBook.on(c, divider, covers, raise = beside == null)
        face.draw(canvas, c, divider, open = openContainer, books = books)
        canvas.restore()
        // The flap: hanging down over the front at first, then swung up above the hinge.
        canvas.save()
        if (cos >= 0f) { canvas.translate(0f, hinge + CoverFlap.H * cos); canvas.scale(1f, cos.coerceAtLeast(0.02f)) }
        else { canvas.translate(0f, hinge); canvas.scale(1f, (-cos).coerceAtLeast(0.02f)) }
        slotRects.clear()
        val names = NameTape.Names(c::label, sc)
        val drawn = CoverFlap.draw(canvas, c, look, art, names, chosen = chosen, out = out, faint = faint)
        canvas.restore()
        if (t >= 1f) for ((r, it) in drawn) slotRects += RectF(fx + r.left * k, fy + (hinge + r.top) * k, fx + r.right * k, fy + (hinge + r.bottom) * k) to it
        // The tool in hand stands beside the bag, full length, where it hangs on the closed satchel.
        if (act != null) {
            val w = ToolSize.of(act.stationery.tool).widthMm
            val x = if (activeLeft) -6f - w / 2 else BagFace.FACE_W.toFloat() + 6f + w / 2
            CoverFlap.drawActive(canvas, act, art, names, x, hinge - CoverFlap.H + ToolSize.of(act.stationery.tool).lengthMm)
        }
        canvas.restore()
    }

    /** The books on this divider as last drawn, covers or spines out (BAG-18); the one open in study sits a little raised. */
    private var books: List<BagBook> = emptyList()

    private fun setOpen(id: Id?) {
        val was = openContainer
        if (was != id) {
            openContainer = id; onContainer(id)
            if (id != null) face.animate(this, id, true) else if (was != null) face.animate(this, was, false)
        }
        invalidate()
    }

    /** A tool is picked up; a holder opens over the divider, under its slot (BAG-21). */
    private fun tapSlot(s: BagContents.Slotted) = when (s) { is BagContents.Item -> pick(s); is BagContents.Holder -> setOpen(s.id.takeIf { it != openContainer }) }

    private fun pick(item: BagContents.Item) { if (beside?.refuses(item) != true) onPick(item) }

    /** The middle of quick slot tool [id]'s tip, in this view's pixels, for a card about it. */
    internal fun tipOf(id: Id): PointF? = slotRects.firstOrNull { it.second.id == id }?.first?.let { PointF(it.centerX(), it.bottom) }

    override fun onTouchEvent(e: MotionEvent): Boolean {
        if (closing) return false
        layoutFace()
        if (e.actionMasked == MotionEvent.ACTION_DOWN && beside?.holds((e.x - fx) / k, (e.y - fy) / k) == false) return false
        if (e.actionMasked != MotionEvent.ACTION_UP) return true
        val mx = (e.x - fx) / k; val my = (e.y - fy) / k
        // The buckle fastens the bag: tapping it closes the bag.
        if (CoverFlap.onBuckle(mx, my - hinge)) { onDismiss(); return true }
        slotRects.firstOrNull { it.first.contains(e.x, e.y) }?.let { tapSlot(it.second); return true }
        val c = contents()
        when (val t = face.tabAt(c, mx, my, addTab = false)) {
            is Divider -> { divider = t.id; onDivider(t.id); setOpen(null); return true }
        }
        if (face.leafAt(c, divider, openContainer, mx, my)) { invalidate(); return true }
        face.itemInOpen(c, divider, openContainer, mx, my)?.let { pick(it); return true }
        face.containerAt(c, divider, openContainer, mx, my)?.let { h ->
            // The tool in its pocket was tried first, so this is the envelope: its clippings come out (TAG-06).
            if (h.container.kind == ContainerKind.KEEPSAKE) { onCollection(h.container.id); return true }
            // Tapping an open container's body closes it; a closed one opens in place. Loops stay as they are.
            if (h.container.kind.opens) setOpen(if (h.container.id == openContainer) null else h.container.id)
            return true
        }
        face.itemAt(c, divider, mx, my)?.let { pick(it); return true }
        face.bookAt(c, divider, openContainer, books, mx, my)?.let { if (beside != null) beside.refusesBook(it.id) else onBible(it.cover.book); return true }
        val onBag = mx in 0f..BagFace.FACE_W.toFloat() && my in (hinge - CoverFlap.H)..BagFace.FACE_H.toFloat()
        if (!onBag && beside == null) onDismiss()
        return true
    }

    companion object {
        /** Screen pixels per bag millimetre of the open bag in a view [w] by [h]: room either side for the tool in hand standing beside it. */
        fun scaleIn(w: Int, h: Int) = min(w * 0.9f / (BagFace.FACE_W.toFloat() + 2 * SIDE_MM), h * 0.88f / (BagFace.TAB_H.toFloat() + GAP + CoverFlap.H + BagFace.FACE_H.toFloat()))
        /** The gap between the flap's lower edge and the tab row, room for the poking tips. */
        const val GAP = 13f
        /** Room beside the bag for the tool in hand, in face millimetres. */
        const val SIDE_MM = 26f
    }
}

private const val OPEN_MS = 340L
private const val CLOSE_MS = 240L
