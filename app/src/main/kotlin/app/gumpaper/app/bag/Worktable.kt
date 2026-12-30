package app.gumpaper.app.bag

import android.annotation.SuppressLint
import android.graphics.Canvas
import android.graphics.Paint
import android.graphics.PointF
import android.graphics.RectF
import android.view.MotionEvent
import android.view.View
import app.gumpaper.app.surface.StillScene
import app.gumpaper.app.ui.SpokenParts
import app.gumpaper.app.ui.Ui
import app.gumpaper.core.Id
import app.gumpaper.core.bag.BagContents
import app.gumpaper.core.debug.Watch
import app.gumpaper.core.debug.What

/**
 * The worktable: the open bag's current divider face, its tabs, the tools and books on it, the cover flap
 * and the wastebasket. This draws them and says where they are. What a touch does is for [Arranging] or
 * [Decorating] to say, one gesture at a time ([TableTouch]).
 */
@SuppressLint("ViewConstructor")
internal class Worktable(val shop: WorkshopView) : View(shop.context) {
    private val wood = Paint().apply { color = Ui.palette.table }
    val face = BagFace(shop.art).apply { editPills = true; prints = shop.prints }
    val camera = TableCamera(this)
    /** The books on this divider as last drawn. */
    var books: List<BagBook> = emptyList()
        private set
    /** The wastebasket in screen pixels, for drops and taps; it stays its size when the bag comes closer. */
    val basket = RectF()
    /** The cover flap in screen pixels, for taps (BAG-06). */
    val strip = RectF()
    /** Each filled quick slot's cell in face millimetres (flap's own y), from the last draw. */
    private val slotRects = ArrayList<Pair<RectF, BagContents.Item>>()

    val spots = TableSpots(this)
    val menus = TableMenus(this)
    private val arranging = Arranging(this)
    private val decorating = Decorating(this)
    private val touch = TableTouch(this) { e -> if (shop.decorating) decorating.begin(e) else arranging.begin(e) }

    /** Everything but the lifted thing, kept as one picture while dragging. */
    val still = StillScene("worktable")
    /** The worktable under a line being written, which alone is drawn again for each point. */
    val written = StillScene("written on", picture = false)

    /** The contents changed: the still picture must be drawn again. */
    fun refresh() { still.invalidate(); written.invalidate(); invalidate() }

    fun layoutTable() {
        camera.layout()
        strip.set(camera.toView(RectF(0f, WorkshopView.HINGE - CoverFlap.H, BagFace.FACE_W.toFloat(), WorkshopView.HINGE + CoverFlap.POKE + CoverFlap.RAISE)))
        val b = 30f * camera.wholeK
        basket.set(width - b * 1.6f, height - b * 1.9f, width - b * 0.6f, height - b * 0.6f)
    }

    /** A face point in this view's pixels. */
    fun toView(mx: Float, my: Float): FloatArray { layoutTable(); return camera.toView(mx, my) }

    /** Back to the whole bag. */
    fun resetZoom() { camera.whole(); refresh() }

    /** For checks: zoom by [z] about the face point ([mx], [my]), which stays where it is on screen. */
    fun zoomForTest(z: Float, mx: Float, my: Float) { val s = toView(mx, my); camera.zoomAbout(z, PointF(mx, my), s[0], s[1]); refresh() }

    /** The worktable for screen readers: the flap, the tabs, what lies on the divider and the wastebasket. */
    val spoken = SpokenParts(this) {
        layoutTable()
        val out = ArrayList<SpokenParts.Part>()
        fun onFlap(r: RectF) = camera.toView(RectF(r).apply { offset(0f, WorkshopView.HINGE) })
        out += SpokenParts.Part("buckle", "The bag's look", onFlap(CoverFlap.starRect()))
        for ((r, it) in slotRects) out += SpokenParts.Part("slot" to it.stationery.id, BagWords.tool(it, it.stationery.style?.let(shop.art.styleOf)) + ", on the flap", onFlap(r))
        out += BagWords.face(shop.contents, face, shop.divider, shop.openContainer, books, shop.art.styleOf, shop.held.takeIf { shop.decorating }, addTab = true, camera::toView)
        out += SpokenParts.Part("bin", "Wastebasket", RectF(basket))
        out
    }

    override fun onDraw(canvas: Canvas) = Watch.time(What.DRAW_WORKSHOP) { drawAll(canvas) }

    private fun drawAll(canvas: Canvas) {
        spoken.drawn()
        layoutTable()
        face.pxPerMm = camera.k
        val now = touch.now
        val scene = now?.scene
        if (scene == null) drawScene(canvas, null) else scene.draw(canvas, width, height) { drawScene(it, now.lifted) }
        now?.drawUnderBasket(canvas)
        WickerBasket.draw(canvas, basket, now?.lid() ?: 0f)
        now?.draw(canvas)
    }

    /** The worktable, the bag face, its flap and books: everything except the lifted [skip]. */
    private fun drawScene(canvas: Canvas, skip: Id?) {
        canvas.drawRect(0f, 0f, width.toFloat(), height.toFloat(), wood)
        camera.inMm(canvas) {
            // While decorating, the tool in hand is out beside the bag and faded in its home spot.
            val inHand = if (shop.decorating) shop.heldTool() else null
            face.ghosts = setOfNotNull(inHand?.stationery?.id, shop.ruler.id)
            books = shop.booksOn(shop.divider)
            face.draw(canvas, shop.contents, shop.divider, skip = skip, addTab = true, open = shop.openContainer, books = books)
            drawFlap(canvas, skip, inHand)
            if (inHand != null) {
                val s = ToolSize.of(inHand.stationery.tool)
                CoverFlap.drawActive(canvas, inHand, shop.art, names, BESIDE_X + s.widthMm / 2, WorkshopView.HINGE - CoverFlap.H + s.lengthMm)
            }
        }
    }

    /** What is written on the tools on the flap and in hand. */
    private val names get() = NameTape.Names(shop.contents::label, camera.k)

    /** The tool in hand while decorating is there, beside the bag. */
    fun onInHand(mx: Float, my: Float): Boolean {
        val s = ToolSize.of(shop.heldTool()?.takeIf { shop.decorating }?.stationery?.tool ?: return false)
        return mx in BESIDE_X - 2f..BESIDE_X + s.widthMm + 3f && my - (WorkshopView.HINGE - CoverFlap.H) in -2f..s.lengthMm + 2f
    }

    /**
     * The satchel's cover flap with the quick slots, above the tab row as on the open bag in
     * study (BAG-06; owner, 2026-12-20): drag tools in and out of its loops, or along it. Its
     * buckle fastens the bag and opens the satchel picker.
     */
    private fun drawFlap(canvas: Canvas, skip: Id?, inHand: BagContents.Item?) {
        canvas.save(); canvas.translate(0f, WorkshopView.HINGE)
        slotRects.clear()
        slotRects += CoverFlap.draw(canvas, shop.contents.quickSlots, shop.satchelLook(), shop.art, names, ghost = inHand?.stationery?.id, out = shop.ruler.id,
            skip = skip, dropAt = -1)
        canvas.restore()
    }

    override fun dispatchHoverEvent(e: MotionEvent): Boolean { if (shop.decorating) shop.ruler.overlay.hover(e); return super.dispatchHoverEvent(e) }

    @SuppressLint("ClickableViewAccessibility") // [spoken] gives screen readers each thing to press.
    override fun onTouchEvent(e: MotionEvent): Boolean { touch.onTouch(e); return true }

    private companion object {
        /** The left edge of the tool in hand, just past the bag's right one. */
        const val BESIDE_X = BagFace.FACE_W.toFloat() + 6f
    }
}
