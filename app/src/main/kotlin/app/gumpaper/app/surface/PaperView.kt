package app.gumpaper.app.surface

import android.animation.ValueAnimator
import android.content.Context
import android.graphics.Paint
import android.util.Log
import android.view.View
import android.view.animation.DecelerateInterpolator
import android.widget.OverScroller
import app.gumpaper.app.ui.PressRipple
import app.gumpaper.core.Id
import app.gumpaper.core.MmRect
import app.gumpaper.core.cache.CacheBudget
import app.gumpaper.core.model.BrushStyle
import app.gumpaper.core.model.InkOnPaper
import app.gumpaper.core.model.Placed
import app.gumpaper.core.tiles.TileGrid
import app.gumpaper.core.tiles.TileKey
import app.gumpaper.ink.Strokes
import app.gumpaper.ink.TileCache
import app.gumpaper.ink.TileCache.Change
import app.gumpaper.ink.TileContent
import app.gumpaper.ink.TileSource
import app.gumpaper.store.Document
import app.gumpaper.store.Store
import java.util.concurrent.ConcurrentHashMap
import kotlin.math.abs
import kotlin.math.max
import kotlin.math.min

/**
 * The paper of an open book, the Bible's scroll or a notebook's pages, drawn from cached tiles
 * (ADR 0005). What the two share lives here once: the camera and how it pans, pinches, flings and
 * glides; which tiles redraw when ink changes; and what lies on the paper.
 *
 * The camera is the millimetre point ([ox], [oy]) at the view's top left and a zoom in screen
 * pixels per millimetre. Each book says how far it may go ([clamp], [flingRange], [minZoom]).
 * [PaperTouch] drives it from the pen and fingers.
 */
abstract class PaperView(
    context: Context,
    val budget: CacheBudget,
    val meshes: Strokes.MeshCache,
    private val reader: Store,
    protected val doc: Document,
    standIns: CacheBudget,
) : View(context) {

    // ---- What each book adds. Tile threads call the first two. ----

    /** What tile [key] shows in [region], or null when its surface isn't here. */
    protected abstract fun content(key: TileKey, region: MmRect): TileContent?
    /** The paper of [surface] in its own millimetres where things may hang off its edge (OBJECT-27), or null where they can't. */
    protected abstract fun paperOn(surface: Id): MmRect?
    /** How far [surface]'s stand-ins reach, when that is known. */
    protected open fun standInArea(surface: Id): MmRect? = paperOn(surface)?.let { layer.reachOf(surface, it, EVERYWHERE) }
    /** A tile is ready: draws it. */
    protected open fun tileReady(key: TileKey) = postInvalidateOnAnimation()

    /** A point in [surface]'s millimetres in view pixels, or null when that paper is not shown. */
    protected abstract fun onScreen(surface: Id, xMm: Double, yMm: Double): Pair<Float, Float>?
    /** View point ([x], [y]) in [surface]'s millimetres. */
    protected abstract fun onPaper(surface: Id, x: Float, y: Float): Pair<Double, Double>
    /** Everything lying under view point ([x], [y]), topmost first (turned and scaled as it lies). */
    abstract fun lyingAt(x: Float, y: Float): List<Placed>

    // ---- Tiles, ink and what lies on the paper ----

    private val styles = ConcurrentHashMap<Id, BrushStyle>()
    fun style(id: Id): BrushStyle = styles.getOrPut(id) { reader.style(id) ?: error("missing brush style $id") }
    /** How ink straight on [surface] shows when that is this book's own paper (CREATE-14), or null when it is not. */
    protected abstract fun inkOn(surface: Id): InkOnPaper?
    /** Ink in [s] as it shows on [surface], the paper itself or something lying on it. */
    fun shown(surface: Id, s: BrushStyle, things: LyingLayer = layer): BrushStyle = inkOn(surface)?.of(s) ?: things.shown(surface, s)
    /** Ink kept in look [id] as it shows straight on the paper [surface]. */
    fun styleOn(surface: Id, id: Id): BrushStyle = style(id).let { s -> inkOn(surface)?.of(s) ?: s }

    val tiles: TileCache = TileCache(budget, TileSource { key, region -> content(key, region) }, meshes, standIns = standIns, extent = { standInArea(it) }) { tileReady(it) }
    /** Draws tiles the same way for every paper (shared stand-ins, fade-in, last frame). */
    val painter = TilePainter(tiles, budget)
    /** Wet and fresh ink. */
    val live = LiveInk(this, meshes, painter)
    private val rehearsal = Rehearsal(live)
    /** An ink in [style] is in hand: it is made ready before the pen comes down. */
    fun expect(style: BrushStyle) = rehearsal.play(style, pxPerMm)
    /** Clippings, photos, stickers, notes and scraps lying on the paper (OBJECT-09). */
    val layer: LyingLayer = LyingLayer(this, tiles, painter, live, doc, { style(it) }, { paper, x, y -> onScreen(paper, x, y) }, { paperOn(it) })

    private val inkListener = object : Document.Listener {
        override fun changed(surface: Id, region: MmRect) { post { inkChanged(surface, region, Change.OTHER) } }
        override fun written(surface: Id, region: MmRect) { post { inkChanged(surface, region, Change.WRITTEN) } }
        // The tiles follow the eraser closely.
        override fun rubbed(surface: Id, region: MmRect) = inkChanged(surface, region, Change.RUBBED)
        // They have followed it already.
        override fun rubbedOut(surface: Id, region: MmRect) = Unit
    }
    init { doc.addListener(inkListener) }

    /** Ink of [s] changed in [r] of its own millimetres, on the paper or on something lying there. */
    protected open fun inkChanged(s: Id, r: MmRect, how: Change) {
        if (!layer.inkChanged(s, r, how)) paperChanged(s, r, how)
        invalidate()
    }

    /** What paper [s] shows in [r] changed. */
    protected fun paperChanged(s: Id, r: MmRect, how: Change) { tiles.changed(s, r, how); painter.dropSnap(s) }

    /** What lies on the paper, for the shared finger gestures (move, twist, resize, menu). */
    val clipHost = object : ClipGestures.Host {
        override val view get() = this@PaperView
        override val pxPerMm get() = this@PaperView.pxPerMm
        override fun clipAt(x: Float, y: Float) = lyingAt(x, y).firstOrNull()
        override fun clipsAt(x: Float, y: Float) = lyingAt(x, y)
        override fun clipById(id: Id) = layer.item(id)
        override fun fixed(c: Placed) = layer.fixed(c)
        override fun ready(c: Placed) = layer.ready(c)
        override fun toParent(c: Placed, x: Float, y: Float) = onPaper(c.parent, x, y)
        override fun toView(c: Placed, xMm: Double, yMm: Double) = onScreen(c.parent, xMm, yMm) ?: OFF_SCREEN
        override var held: Placed?
            get() = layer.held
            set(v) { layer.carry(v) }
        override var selected: Id?
            get() = layer.selected
            set(v) { layer.selected = v }
        override val loose get() = layer.loose
    }

    // ---- Camera ----

    /** Screen pixels per millimetre; 0 until the first layout. */
    var pxPerMm = 0f
        protected set
    var ox = 0.0
        protected set(v) {
            if (traceOx && abs(v - field) > 20.0) Log.i("GumPaper", "ox $field -> $v", Throwable("ox jump"))
            field = v
        }
    var oy = 0.0
        protected set
    /** Debug: logs where large sideways camera jumps come from. */
    var traceOx = false

    /** Fired after the camera moves (reference and page pills, the remembered place). */
    var onCameraChanged: (() -> Unit)? = null

    /** The tile level held steady during a pinch, so tiles are not rebuilt at every step; null otherwise. */
    var gestureLevel: Int? = null
        private set
    /** The tile level that is drawn. */
    val level: Int get() = gestureLevel ?: TileGrid.levelFor(pxPerMm.toDouble())

    protected val scroller = OverScroller(context)
    private var glide: ValueAnimator? = null

    /** The furthest a pinch zooms out. */
    protected abstract val minZoom: Float
    /** Keeps the paper in view. Moving on from [was], it never springs back from where it had been panned to. */
    protected abstract fun clamp(was: Double? = null)
    /** A finger may pan the paper sideways now. */
    protected open val pansSideways: Boolean get() = true
    /** The paper leaves the place it rested at: panned, flung or sent elsewhere. */
    protected open fun leftRest() = Unit
    /** A pinch changed the zoom, before the paper is brought back into view. */
    protected open fun zoomed() = Unit

    /** How far a fling may go, in screen pixels of the camera; [x] is null when it can't go sideways. */
    protected class FlingRange(val x: IntRange?, val y: IntRange)
    protected abstract fun flingRange(): FlingRange?

    /** The camera moved: keeps the paper in view, draws it and tells the screen. */
    protected fun moved(was: Double? = null) { clamp(was); invalidate(); onCameraChanged?.invoke() }

    fun panBy(dxPx: Float, dyPx: Float) {
        if (dyPx != 0f) leftRest()
        val was = ox
        if (pansSideways) ox -= dxPx / pxPerMm
        oy -= dyPx / pxPerMm
        moved(was)
    }

    /** Zooms by [factor] about view point ([fx], [fy]). */
    fun zoomBy(factor: Float, fx: Float, fy: Float) {
        if (pxPerMm <= 0f) return
        val least = minZoom
        val next = (pxPerMm * factor).coerceIn(least, max(least, TileGrid.pxPerMm(TileGrid.MAX_LEVEL).toFloat()))
        val mx = ox + fx / pxPerMm; val my = oy + fy / pxPerMm
        pxPerMm = next
        ox = mx - fx / pxPerMm; oy = my - fy / pxPerMm
        // A pinch holds the tile level steady, but never more than one step from the true one
        // (far too many or far too coarse tiles otherwise).
        gestureLevel?.let { g -> val t = TileGrid.levelFor(pxPerMm.toDouble()); if (abs(t - g) > 1) gestureLevel = t }
        zoomed()
        moved()
    }

    open fun pinchBegins() { gestureLevel = TileGrid.levelFor(pxPerMm.toDouble()) }
    fun pinchEnds() { gestureLevel = null; invalidate() }

    fun fling(vx: Float, vy: Float) {
        if (vy != 0f) leftRest()
        val to = flingRange() ?: return
        val x = (ox * pxPerMm).toInt(); val across = to.x ?: x..x
        scroller.fling(x, (oy * pxPerMm).toInt(), if (to.x != null) -vx.toInt() else 0, -vy.toInt(), across.first, across.last, to.y.first, to.y.last)
        postInvalidateOnAnimation()
    }

    /** While flinging, the area the screen sweeps until it stops (mm), so tiles are asked for ahead (PERF-06). */
    protected fun flingPath(): MmRect? {
        if (scroller.isFinished) return null
        val k = pxPerMm.toDouble()
        val fx = scroller.finalX / k; val fy = scroller.finalY / k
        return MmRect(min(ox, fx), min(oy, fy), max(ox, fx) + width / k, max(oy, fy) + height / k)
    }

    /** Stops the paper where it is, whether flung or gliding. */
    open fun stopFling() { scroller.forceFinished(true); glide?.cancel() }

    /** One finger moved by ([dx], [dy]) and the paper went [went] of it sideways. Two fingers: [pinchBegins]. */
    open fun dragged(dx: Float, dy: Float, went: Float) = Unit
    /** The last finger lifts at [vx] pixels a second sideways. True when that was for something other than a fling. */
    open fun letGo(vx: Float): Boolean = false

    override fun computeScroll() {
        if (!scroller.computeScrollOffset()) return
        val was = ox
        ox = scroller.currX / pxPerMm.toDouble(); oy = scroller.currY / pxPerMm.toDouble()
        moved(was)
        postInvalidateOnAnimation()
    }

    /**
     * Glides (UX-05) until [toY] is at the top, and [toX] at the left unless it is null: then it
     * keeps to wherever the paper is moved sideways meanwhile. Instant with reduced motion.
     */
    protected fun glideCamera(toX: Double?, toY: Double, ms: Long = GLIDE_MS) {
        stopFling(); leftRest()
        val fromX = ox; val fromY = oy
        fun at(t: Float) { if (toX != null) ox = fromX + (toX - fromX) * t; oy = fromY + (toY - fromY) * t; moved() }
        if (!ValueAnimator.areAnimatorsEnabled()) { at(1f); return }
        glide = ValueAnimator.ofFloat(0f, 1f).apply {
            duration = ms; interpolator = DecelerateInterpolator(1.6f)
            addUpdateListener { at(it.animatedValue as Float) }
            start()
        }
    }

    // ---- Over the paper ----

    protected val ripple = PressRipple(this)
    /** XREF-01: a small ripple under the finger while a long-press registers; lifting early cancels it. */
    fun startRipple(x: Float, y: Float, ms: Long) = ripple.start(x, y, ms)
    fun stopRipple() = ripple.stop()

    /** Screen x, y and radius of the eraser while erasing. */
    var eraser: Triple<Float, Float, Float>? = null
    protected val cursorPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.STROKE; strokeWidth = 2f; color = 0x88000000.toInt() }

    /** Frame numbers for the debug overlay. */
    val stats = FrameStats()
    /** Each draw, once it is done. */
    var onFrame: (() -> Unit)? = null
    /** Each draw, for what follows the picture on screen (screen readers). */
    var onDrawn: (() -> Unit)? = null

    open fun release() {
        doc.removeListener(inkListener)
        glide?.cancel(); painter.dropSnaps(); tiles.shutdown(); live.release(); rehearsal.release()
    }

    protected companion object {
        const val GLIDE_MS = 320L
        /** An area with no edges, as a surface's own millimetres can be counted. */
        val EVERYWHERE = MmRect(-1e7, -1e7, 1e7, 1e7)
        private val OFF_SCREEN = -1e6f to -1e6f
    }
}
