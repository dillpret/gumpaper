package app.gumpaper.app.notebook

import android.content.Context
import android.graphics.Canvas
import android.graphics.Matrix
import android.graphics.Paint
import android.graphics.RectF
import android.view.View
import android.widget.OverScroller
import app.gumpaper.app.Ui
import app.gumpaper.app.study.FrameStats
import app.gumpaper.core.Id
import app.gumpaper.core.MmRect
import app.gumpaper.core.cache.CacheBudget
import app.gumpaper.core.model.BrushStyle
import app.gumpaper.core.model.Surface
import app.gumpaper.core.tiles.TileGrid
import app.gumpaper.ink.Strokes
import app.gumpaper.ink.TileCache
import app.gumpaper.ink.TileContent
import app.gumpaper.ink.TileSource
import app.gumpaper.store.Document
import app.gumpaper.store.Store
import app.gumpaper.text.layout.NotebookBinding
import java.util.concurrent.ConcurrentHashMap
import kotlin.math.max
import kotlin.math.min

/**
 * An extra notebook, full screen (NOTE-02), drawn from cached tiles through the same
 * [app.gumpaper.app.surface.TilePainter] and [app.gumpaper.app.surface.LiveInk] as the Bible and
 * its margin, so writing, stand-ins and fade-in behave the same everywhere.
 *
 * A paged notebook shows its pages as separate sheets one under another with a small gap and
 * shadow, scrolling continuously from page to page (NOTE-03); a continuous notebook is one
 * canvas, finite or infinite in each direction. The camera is in "spread" millimetres: page i's
 * top-left sits at ([pageX], [pageY] (i)); [ox], [oy] is the spread point at the view's top-left.
 */
class NotebookView(
    context: Context,
    budget: CacheBudget,
    val meshes: Strokes.MeshCache,
    private val reader: Store,
    private val doc: Document,
    val binding: NotebookBinding,
) : View(context) {
    /** Every page shown, in order (the waiting blank page last), or the one canvas. */
    var pages: List<Surface> = emptyList()
        private set
    private var tops = DoubleArray(0)

    var pxPerMm = 0f
        private set
    var ox = 0.0
        private set
    var oy = 0.0
        private set

    /** Screen pixels from the top covered by the satchel and controls. */
    var chromeTopPx = 0f
        set(v) { if (field != v) { field = v; if (startPending && width > 0) fitIfNeeded() } }

    /** Fired after the camera moves (page pill, remembered place). */
    var onCameraChanged: (() -> Unit)? = null
    /** Holds the tile level steady during a pinch. */
    var gestureLevel: Int? = null

    private val art = NotebookArt(binding)
    private val styles = ConcurrentHashMap<Id, BrushStyle>()
    @Volatile private var known: Set<Id> = emptySet()
    private val source = TileSource { key ->
        if (key.surface !in known) return@TileSource null
        TileContent(art, doc.inkIn(key.surface, key.rect).map { it.portion to style(it.style) })
    }
    val tiles = TileCache(budget, source, meshes) { postInvalidateOnAnimation() }
    val painter = app.gumpaper.app.surface.TilePainter(tiles, budget)
    val live = app.gumpaper.app.surface.LiveInk(this, meshes, painter)
    private val frame = app.gumpaper.app.surface.TilePainter.Frame()
    private val scroller = OverScroller(context)
    private var dirY = 0
    private var lastOy = 0.0
    val stats = FrameStats()

    private val docListener = Document.Listener { s, r -> post { tiles.invalidate(s, r); painter.dropSnap(s); invalidate() } }

    init {
        doc.addListener(docListener)
        live.paperArgb = binding.paperArgb or 0xFF000000.toInt()
    }

    fun style(id: Id): BrushStyle = styles.getOrPut(id) { reader.style(id) ?: error("missing brush style $id") }

    // ---- Pages ----

    val paged: Boolean get() = binding.paged
    private val pageW: Double get() = binding.widthMm ?: 0.0
    private val pageH: Double get() = binding.heightMm ?: 0.0

    /** Spread x of every page's left edge (pages are one column). */
    val pageX: Double get() = 0.0
    fun pageY(i: Int): Double = tops.getOrElse(i) { 0.0 }

    /** Sets the pages shown; keeps the camera on the same spread point. */
    fun setPages(list: List<Surface>) {
        val removed = pages.map { it.id }.toSet() - list.map { it.id }.toSet()
        pages = list
        known = list.mapTo(HashSet()) { it.id }
        tops = DoubleArray(list.size) { i -> if (paged) i * (pageH + GAP_MM) else 0.0 }
        removed.forEach { tiles.invalidateSurface(it); painter.dropSnap(it) }
        if (width > 0) { fitIfNeeded(); clamp() }
        invalidate()
        onCameraChanged?.invoke()
    }

    /** Page index under spread y (paged), or 0. */
    fun pageIndexAt(yMm: Double): Int {
        if (!paged || pages.isEmpty()) return 0
        return ((yMm + GAP_MM / 2) / (pageH + GAP_MM)).toInt().coerceIn(0, pages.lastIndex)
    }

    /** The page at screen point ([sx], [sy]) and the point in its own millimetres, or null off paper. */
    fun pageAt(sx: Float, sy: Float): Triple<Int, Double, Double>? {
        val x = ox + sx / pxPerMm; val y = oy + sy / pxPerMm
        if (pages.isEmpty()) return null
        if (!paged) return if (inCanvas(x, y)) Triple(0, x, y) else null
        val i = pageIndexAt(y)
        val lx = x - pageX; val ly = y - pageY(i)
        return if (lx in 0.0..pageW && ly in 0.0..pageH) Triple(i, lx, ly) else null
    }

    private fun inCanvas(x: Double, y: Double): Boolean {
        val w = binding.widthMm; val h = binding.heightMm
        return (w == null || x in 0.0..w) && (h == null || y in 0.0..h)
    }

    /** The page a reader is mostly looking at: the one under the middle of the screen. */
    val currentPage: Int get() = if (pxPerMm <= 0f) 0 else pageIndexAt(oy + (chromeTopPx + (height - chromeTopPx) / 2) / pxPerMm)

    /** A page's area in spread mm (a page of a continuous notebook: its finite extent or a huge one). */
    private fun pageRect(i: Int): MmRect = if (paged) MmRect(pageX, pageY(i), pageX + pageW, pageY(i) + pageH)
        else MmRect(if (binding.widthMm == null) -INF else 0.0, if (binding.heightMm == null) -INF else 0.0, binding.widthMm ?: INF, binding.heightMm ?: INF)

    // ---- Camera ----

    private var startPending = true

    /** Restores a remembered camera (NAV-02), else fits on first layout. */
    fun restore(place: Triple<Double, Double, Float>?) {
        if (place == null || place.third <= 0f) { startPending = true; if (width > 0) fitIfNeeded(); return }
        startPending = false
        ox = place.first; oy = place.second; pxPerMm = place.third
        clamp(); invalidate(); onCameraChanged?.invoke()
    }

    override fun onSizeChanged(w: Int, h: Int, oldw: Int, oldh: Int) {
        super.onSizeChanged(w, h, oldw, oldh)
        fitIfNeeded(); clamp()
    }

    private val actualPxPerMm: Float get() = resources.displayMetrics.xdpi / 25.4f

    /** The width that fits: a page (with a little desk either side), else actual size. */
    private fun fitZoom(): Float {
        if (width <= 0) return actualPxPerMm
        val fitW = if (pageW > 0) (width / (pageW + 2 * SIDE_MM)).toFloat() else actualPxPerMm
        return min(fitW, actualPxPerMm * 1.25f).coerceAtLeast(minZoom())
    }

    private fun minZoom(): Float {
        val pageFit = if (pageW > 0) (width / pageW).toFloat() * 0.3f else 0f
        return max(TileGrid.pxPerMm(TileGrid.MIN_LEVEL).toFloat() * 0.5f, min(pageFit, actualPxPerMm * 0.25f))
    }

    private fun fitIfNeeded() {
        if (!startPending || width <= 0) return
        startPending = false
        pxPerMm = fitZoom()
        // Centred sideways when the page fits; the first page's top just below the chrome.
        ox = if (pageW > 0) (pageW - width / pxPerMm) / 2 else -SIDE_MM
        oy = -(chromeTopPx / pxPerMm + 4.0)
        clamp(); invalidate(); onCameraChanged?.invoke()
    }

    private fun contentHeight(): Double? = when {
        paged -> if (pages.isEmpty()) pageH else pageY(pages.lastIndex) + pageH
        else -> binding.heightMm
    }

    private fun clamp() {
        if (pxPerMm <= 0f || width <= 0) return
        val viewW = width / pxPerMm.toDouble(); val viewH = height / pxPerMm.toDouble()
        val w = if (paged) pageW else binding.widthMm
        if (w != null) {
            // A page narrower than the screen stays centred; a wider one pans edge to edge.
            ox = if (w + 2 * SIDE_MM <= viewW) (w - viewW) / 2 else ox.coerceIn(-SIDE_MM, w + SIDE_MM - viewW)
        }
        val h = contentHeight()
        if (h != null) {
            val top = -(chromeTopPx / pxPerMm + viewH * 0.3)
            oy = oy.coerceIn(min(top, h - viewH * 0.5), max(top, h - viewH * 0.5))
        }
    }

    fun panBy(dxPx: Float, dyPx: Float) {
        ox -= dxPx / pxPerMm; oy -= dyPx / pxPerMm
        clamp(); invalidate(); onCameraChanged?.invoke()
    }

    fun zoomBy(factor: Float, fx: Float, fy: Float) {
        val maxZoom = TileGrid.pxPerMm(TileGrid.MAX_LEVEL).toFloat()
        val next = (pxPerMm * factor).coerceIn(minZoom(), maxZoom)
        val mx = ox + fx / pxPerMm; val my = oy + fy / pxPerMm
        pxPerMm = next
        ox = mx - fx / pxPerMm; oy = my - fy / pxPerMm
        gestureLevel?.let { g -> val t = TileGrid.levelFor(pxPerMm.toDouble()); if (kotlin.math.abs(t - g) > 1) gestureLevel = t }
        clamp(); invalidate(); onCameraChanged?.invoke()
    }

    fun fling(vx: Float, vy: Float) {
        val s = pxPerMm
        val viewW = width / s.toDouble()
        val w = if (paged) pageW else binding.widthMm
        val canX = w == null || w + 2 * SIDE_MM > viewW
        val minX = if (w == null) Int.MIN_VALUE / 2 else (-SIDE_MM * s).toInt()
        val maxX = if (w == null) Int.MAX_VALUE / 2 else ((w + SIDE_MM) * s - width).toInt().coerceAtLeast(minX)
        val h = contentHeight()
        val minY = if (h == null) Int.MIN_VALUE / 2 else (-(chromeTopPx + height * 0.3)).toInt()
        val maxY = if (h == null) Int.MAX_VALUE / 2 else (h * s - height * 0.5).toInt().coerceAtLeast(minY)
        scroller.fling((ox * s).toInt(), (oy * s).toInt(), if (canX) -vx.toInt() else 0, -vy.toInt(),
            if (canX) minX else (ox * s).toInt(), if (canX) maxX else (ox * s).toInt(), minY, maxY)
        postInvalidateOnAnimation()
    }

    fun stopFling() { scroller.forceFinished(true); glide?.cancel() }

    private var glide: android.animation.ValueAnimator? = null

    /** Glides (UX-05) so page [i]'s top sits just under the chrome; instant with reduced motion. */
    fun showPage(i: Int, animate: Boolean = true) {
        if (!paged || i !in pages.indices) return
        stopFling()
        val target = pageY(i) - chromeTopPx / pxPerMm - 4.0
        if (!animate || !android.animation.ValueAnimator.areAnimatorsEnabled()) { oy = target; clamp(); invalidate(); onCameraChanged?.invoke(); return }
        val from = oy
        glide = android.animation.ValueAnimator.ofFloat(0f, 1f).apply {
            duration = 320; interpolator = android.view.animation.DecelerateInterpolator(1.6f)
            addUpdateListener { oy = from + (target - from) * (it.animatedValue as Float); clamp(); invalidate(); onCameraChanged?.invoke() }
            start()
        }
    }

    /** Page [i]'s millimetres to view pixels (Ink's wet-stroke transform is the inverse). */
    fun pageToScreen(i: Int): Matrix = Matrix().apply {
        setTranslate((pageX - ox).toFloat(), (pageY(i) - oy).toFloat())
        postScale(pxPerMm, pxPerMm)
    }

    /** View pixels to page [i]'s millimetres. */
    fun screenToPage(i: Int): Matrix = Matrix().apply {
        setScale(1f / pxPerMm, 1f / pxPerMm)
        postTranslate((ox - pageX).toFloat(), (oy - pageY(i)).toFloat())
    }

    override fun computeScroll() {
        if (scroller.computeScrollOffset()) {
            ox = scroller.currX / pxPerMm.toDouble(); oy = scroller.currY / pxPerMm.toDouble()
            clamp(); onCameraChanged?.invoke()
            postInvalidateOnAnimation()
        }
    }

    // ---- Drawing ----

    private val shadowPaint = Paint().apply { color = 0x26000000 }
    private val paperPaint = Paint()
    private val numberPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply { textAlign = Paint.Align.CENTER }
    private val cursorPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.STROKE; strokeWidth = 2f; color = 0x88000000.toInt() }
    private val coverPaint = Paint(Paint.ANTI_ALIAS_FLAG)
    private val page = RectF()

    /** Screen x, y and radius of the eraser while erasing. */
    var eraser: Triple<Float, Float, Float>? = null
    var onFrame: (() -> Unit)? = null

    override fun onDraw(canvas: Canvas) {
        val t0 = System.nanoTime()
        canvas.drawColor(Ui.DESK)
        val k = pxPerMm
        if (pages.isEmpty() || k <= 0f) return
        if (oy != lastOy) { dirY = if (oy > lastOy) 1 else -1; lastOy = oy }
        val level = gestureLevel ?: TileGrid.levelFor(k.toDouble())
        val view = MmRect(ox, oy, ox + width / k, oy + height / k)
        painter.beginFrame()
        var missing = 0; var blank = 0
        paperPaint.color = binding.paperArgb or 0xFF000000.toInt()
        numberPaint.color = NotebookArt.numberArgb(binding)
        numberPaint.textSize = (NotebookArt.NUMBER_SIZE_MM.toFloat() * k).coerceIn(9f, 40f)
        val first = if (paged) pageIndexAt(view.minY - pageH) else 0
        val last = if (paged) pageIndexAt(view.maxY + pageH) else 0
        for (i in first..last) {
            val r = pageRect(i)
            val vis = MmRect(max(r.minX, view.minX), max(r.minY, view.minY), min(r.maxX, view.maxX), min(r.maxY, view.maxY))
            if (vis.isEmpty) continue
            val s = pages[i]
            page.set(((max(r.minX, view.minX - 1) - ox) * k).toFloat(), ((max(r.minY, view.minY - 1) - oy) * k).toFloat(),
                ((min(r.maxX, view.maxX + 1) - ox) * k).toFloat(), ((min(r.maxY, view.maxY + 1) - oy) * k).toFloat())
            if (paged || binding.widthMm != null || binding.heightMm != null) {
                // A sheet of paper on the desk, with a soft shadow (and the cover peeking out for a paged book).
                canvas.drawRect(page.left + 3f, page.top + 4f, page.right + 3f, page.bottom + 4f, shadowPaint)
                if (paged && i == 0) {
                    coverPaint.color = binding.coverArgb or 0xFF000000.toInt()
                    val o = 1.2f * k
                    canvas.drawRoundRect(page.left - o, page.top - o, page.right + o, page.bottom + o * 0.3f, o, o, coverPaint)
                }
            }
            canvas.drawRect(page, paperPaint)
            canvas.save()
            canvas.clipRect(page)
            val local = MmRect(vis.minX - r.minX + (if (paged) 0.0 else r.minX), vis.minY - r.minY + (if (paged) 0.0 else r.minY),
                vis.maxX - r.minX + (if (paged) 0.0 else r.minX), vis.maxY - r.minY + (if (paged) 0.0 else r.minY))
            val bounds = if (paged) MmRect(0.0, 0.0, pageW, pageH) else r
            val px = if (paged) r.minX else 0.0; val py = if (paged) r.minY else 0.0
            painter.draw(canvas, s.id, bounds, local, level, k, ox - px, oy - py, dirY, frame)
            missing += frame.missing; blank += frame.blank
            live.draw(canvas, s.id, k, ox - px, oy - py, frame.covered)
            canvas.restore()
            if (paged && binding.pageNumbers) {
                // Small page numbers at the outer foot of each sheet (paged look, CREATE-08).
                canvas.drawText((i + 1).toString(), ((r.minX + pageW / 2 - ox) * k).toFloat(), ((r.maxY - NotebookArt.NUMBER_FOOT_MM - oy) * k).toFloat(), numberPaint)
            }
        }
        eraser?.let { (x, y, r) -> canvas.drawCircle(x, y, r, cursorPaint) }
        stats.frame((System.nanoTime() - t0) / 1e6, missing, blank)
        if (missing > 0 || tiles.busy > 0 || painter.animating) postInvalidateOnAnimation()
        onFrame?.invoke()
    }

    fun release() {
        doc.removeListener(docListener)
        glide?.cancel(); painter.dropSnaps(); tiles.shutdown(); live.release()
    }

    companion object {
        /** Gap between paged sheets, and desk left either side of a page at the starting zoom. */
        const val GAP_MM = 8.0
        const val SIDE_MM = 6.0
        private const val INF = 1e7
    }
}
