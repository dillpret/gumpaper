package app.gumpaper.app.study

import android.content.Context
import android.graphics.Canvas
import android.graphics.Matrix
import android.graphics.Paint
import android.graphics.Rect
import android.graphics.RectF
import android.view.View
import android.widget.OverScroller
import app.gumpaper.app.Ui
import app.gumpaper.core.Id
import app.gumpaper.core.MmRect
import app.gumpaper.core.cache.CacheBudget
import app.gumpaper.core.model.BrushStyle
import app.gumpaper.core.tiles.TileGrid
import app.gumpaper.core.tiles.TileKey
import app.gumpaper.ink.Strokes
import app.gumpaper.ink.SurfaceArt
import app.gumpaper.ink.TileCache
import app.gumpaper.ink.TileContent
import app.gumpaper.ink.TileSource
import app.gumpaper.store.Document
import app.gumpaper.store.Store
import app.gumpaper.text.layout.FrozenLayout
import java.util.concurrent.ConcurrentHashMap
import kotlin.math.max
import kotlin.math.min

/**
 * The page of one bound scroll, drawn from cached tiles (ADR 0005, 0013). The camera is a
 * position in surface millimetres ([ox], [oy] at the view's top-left) and a zoom in screen
 * pixels per millimetre. The text never reflows: resizing or rotating only changes how much
 * of the page is visible (BIBLE-01, ENG-06).
 */
class StudyView(
    context: Context,
    budget: CacheBudget,
    meshes: Strokes.MeshCache,
    private val reader: Store,
    private val doc: Document,
) : View(context) {
    var surface: Id? = null
        private set
    var layout: FrozenLayout? = null
        private set

    /** Screen pixels per millimetre; 0 until the first layout pass fits the page width. */
    var pxPerMm = 0f
        private set
    var ox = 0.0
        private set
    var oy = 0.0
        private set

    /** Fired after the camera moves (for the reference pill and remembering the position). */
    var onCameraChanged: (() -> Unit)? = null

    /** Holds the tile level steady during a pinch so tiles are not rebuilt at every step. */
    var gestureLevel: Int? = null

    private val arts = ConcurrentHashMap<Id, SurfaceArt>()
    private val styles = ConcurrentHashMap<Id, BrushStyle>()
    private val source = TileSource { key ->
        val art = arts[key.surface] ?: return@TileSource null
        val ink = doc.inkIn(key.surface, key.rect).map { it.portion to style(it.style) }
        TileContent(art, ink)
    }
    val tiles = TileCache(budget, source, meshes) { postInvalidateOnAnimation(); onTilesReady?.invoke() }
    var onTilesReady: (() -> Unit)? = null

    private val scroller = OverScroller(context)
    private val bitmapPaint = Paint(Paint.FILTER_BITMAP_FLAG)
    private val paperPaint = Paint().apply { color = Ui.PAPER }
    private val shadowPaint = Paint().apply { color = 0x22000000 }
    private val src = Rect()
    private val dst = RectF()

    init {
        doc.addListener { s, r -> post { tiles.invalidate(s, r); invalidate() } }
    }

    fun style(id: Id): BrushStyle = styles.getOrPut(id) { reader.style(id) ?: error("missing brush style $id") }

    /** Shows [surface] with [art], at [yMm] from the top (or the saved camera when given). */
    fun show(surface: Id, layout: FrozenLayout, art: SurfaceArt, yMm: Double, zoom: Float = 0f) {
        if (this.surface != surface) arts.clear()
        arts[surface] = art
        this.surface = surface
        this.layout = layout
        scroller.forceFinished(true)
        pxPerMm = zoom
        oy = yMm
        if (width > 0) fitIfNeeded()
        invalidate()
        onCameraChanged?.invoke()
    }

    override fun onSizeChanged(w: Int, h: Int, oldw: Int, oldh: Int) {
        super.onSizeChanged(w, h, oldw, oldh)
        fitIfNeeded()
        clamp()
    }

    private val fitZoom: Float get() = layout?.let { (width / it.widthMm).toFloat() } ?: 1f

    private fun fitIfNeeded() {
        val l = layout ?: return
        if (pxPerMm <= 0f) pxPerMm = fitZoom
        if (pxPerMm * l.widthMm <= width) ox = -(width / pxPerMm - l.widthMm) / 2
        clamp()
    }

    // ---- Camera ----

    fun panBy(dxPx: Float, dyPx: Float) {
        ox -= dxPx / pxPerMm; oy -= dyPx / pxPerMm
        clamp(); invalidate(); onCameraChanged?.invoke()
    }

    fun zoomBy(factor: Float, fx: Float, fy: Float) {
        val l = layout ?: return
        val minZoom = fitZoom * 0.6f
        val maxZoom = TileGrid.pxPerMm(TileGrid.MAX_LEVEL).toFloat()
        val next = (pxPerMm * factor).coerceIn(minZoom, max(minZoom, maxZoom))
        val mx = ox + fx / pxPerMm; val my = oy + fy / pxPerMm
        pxPerMm = next
        ox = mx - fx / pxPerMm; oy = my - fy / pxPerMm
        if (pxPerMm * l.widthMm <= width) ox = -(width / pxPerMm - l.widthMm) / 2
        clamp(); invalidate(); onCameraChanged?.invoke()
    }

    fun jumpTo(yMm: Double) {
        scroller.forceFinished(true)
        oy = yMm
        clamp(); invalidate(); onCameraChanged?.invoke()
    }

    fun fling(vx: Float, vy: Float) {
        val l = layout ?: return
        val s = pxPerMm
        val maxX = ((l.widthMm * s) - width).toInt().coerceAtLeast(0)
        val maxY = ((l.heightMm * s) - height * 0.5).toInt().coerceAtLeast(0)
        val canPanX = l.widthMm * s > width
        scroller.fling((ox * s).toInt(), (oy * s).toInt(), if (canPanX) -vx.toInt() else 0, -vy.toInt(),
            if (canPanX) 0 else (ox * s).toInt(), if (canPanX) maxX else (ox * s).toInt(), (-height * 0.3).toInt(), maxY)
        postInvalidateOnAnimation()
    }

    fun stopFling() = scroller.forceFinished(true)

    private fun clamp() {
        val l = layout ?: return
        val viewW = width / pxPerMm; val viewH = height / pxPerMm
        ox = if (l.widthMm <= viewW) -(viewW - l.widthMm) / 2 else ox.coerceIn(0.0, l.widthMm - viewW)
        oy = oy.coerceIn(-viewH * 0.3, max(0.0, l.heightMm - viewH * 0.5))
    }

    /** Screen pixels to surface millimetres, as Ink's wet-stroke transform. */
    fun screenToSurface(): Matrix = Matrix().apply {
        setScale(1f / pxPerMm, 1f / pxPerMm)
        postTranslate(ox.toFloat(), oy.toFloat())
    }

    fun toSurface(sx: Float, sy: Float): Pair<Double, Double> = (ox + sx / pxPerMm) to (oy + sy / pxPerMm)

    /** The part of the surface on screen. */
    fun visibleMm(): MmRect = MmRect(ox, oy, ox + width / pxPerMm, oy + height / pxPerMm)

    /** True when every tile now on screen that meets [region] shows current content. */
    fun isFresh(region: MmRect): Boolean {
        val s = surface ?: return true
        val level = gestureLevel ?: TileGrid.levelFor(pxPerMm.toDouble())
        val vis = visibleMm()
        return TileGrid.covering(s, region, level).all { !it.rect.intersects(vis) || tiles.isFresh(it) }
    }

    // ---- Drawing ----

    override fun computeScroll() {
        if (scroller.computeScrollOffset()) {
            ox = scroller.currX / pxPerMm.toDouble(); oy = scroller.currY / pxPerMm.toDouble()
            clamp(); onCameraChanged?.invoke()
            postInvalidateOnAnimation()
        }
    }

    override fun onDraw(canvas: Canvas) {
        canvas.drawColor(Ui.DESK)
        val s = surface ?: return
        val l = layout ?: return
        if (pxPerMm <= 0f) return
        val k = pxPerMm
        val page = RectF(((0 - ox) * k).toFloat(), ((0 - oy) * k).toFloat(), ((l.widthMm - ox) * k).toFloat(), ((l.heightMm - oy) * k).toFloat())
        canvas.drawRect(page.left + 3f, page.top + 4f, page.right + 3f, page.bottom + 4f, shadowPaint)
        canvas.drawRect(page, paperPaint)

        val visible = MmRect(max(0.0, ox), max(0.0, oy), min(l.widthMm, ox + width / k), min(l.heightMm, oy + height / k))
        if (visible.isEmpty) return
        val level = gestureLevel ?: TileGrid.levelFor(k.toDouble())
        val keys = TileGrid.covering(s, visible, level)
        for (key in keys) {
            val tile = tiles.get(key)
            if (tile != null) {
                draw(canvas, tile.bitmap, key, null)
            } else {
                drawFallback(canvas, key)
            }
            if (tile == null || !tiles.isFresh(key)) tiles.request(key)
        }
        // Prefetch a screen above and below at the same level when idle.
        if (tiles.busy < tiles.maxInFlight / 2) {
            val h = height / k
            val ahead = MmRect(visible.minX, max(0.0, visible.minY - h), visible.maxX, min(l.heightMm, visible.maxY + h))
            for (key in TileGrid.covering(s, ahead, level)) if (tiles.get(key) == null && !tiles.request(key) && tiles.busy >= tiles.maxInFlight) break
        }
    }

    private fun draw(canvas: Canvas, bmp: android.graphics.Bitmap, key: TileKey, part: MmRect?) {
        val r = part ?: key.rect
        val k = pxPerMm
        dst.set(((r.minX - ox) * k).toFloat(), ((r.minY - oy) * k).toFloat(), ((r.maxX - ox) * k).toFloat(), ((r.maxY - oy) * k).toFloat())
        if (part == null) {
            canvas.drawBitmap(bmp, null, dst, bitmapPaint)
        } else {
            val tr = key.rect
            val ppm = TileGrid.PX / tr.width
            src.set(((r.minX - tr.minX) * ppm).toInt(), ((r.minY - tr.minY) * ppm).toInt(), ((r.maxX - tr.minX) * ppm).toInt(), ((r.maxY - tr.minY) * ppm).toInt())
            canvas.drawBitmap(bmp, src, dst, bitmapPaint)
        }
    }

    /** Until a tile is ready, show the matching part of a coarser one, if any. */
    private fun drawFallback(canvas: Canvas, key: TileKey) {
        var p = key
        repeat(3) {
            if (p.level <= TileGrid.MIN_LEVEL) return
            p = p.parent()
            val t = tiles.get(p) ?: return@repeat
            draw(canvas, t.bitmap, p, key.rect)
            return
        }
    }

    fun release() = tiles.shutdown()
}
