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
import app.gumpaper.core.nav.DividerFollow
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
import kotlin.math.abs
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
    private val budget: CacheBudget,
    private val meshes: Strokes.MeshCache,
    private val reader: Store,
    private val doc: Document,
) : View(context) {
    var surface: Id? = null
        private set
    var layout: FrozenLayout? = null
        private set

    /** The shown surface's outline when it is not simply its page rectangle (ENG-15). */
    var outline: app.gumpaper.core.model.Outline? = null

    /** The bound cover colour peeking around the page (null: none) and the page-edge colour. */
    var coverArgb: Int? = null
        set(v) { field = v; invalidate() }
    var edgeArgb: Int = 0xFFE7DFCF.toInt()
    private val coverPaint = android.graphics.Paint(android.graphics.Paint.ANTI_ALIAS_FLAG)

    /** Screen pixels per millimetre; 0 until the first layout pass fits the page width. */
    var pxPerMm = 0f
        private set
    var ox = 0.0
        private set(v) {
            if (traceOx && kotlin.math.abs(v - field) > 20.0) android.util.Log.i("GumPaper", "ox $field -> $v", Throwable("ox jump"))
            field = v
        }
    /** Debug: logs where large horizontal camera jumps come from. */
    var traceOx = false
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
        doc.addListener { s, r -> post { tiles.invalidate(s, r); if (snap?.surface == s) snap = null; invalidate() } }
    }

    fun artFor(surface: Id): SurfaceArt? = arts[surface]

    /** Ink of [surface] in [region] with its brush styles, for drawing outside the tiles (margin clippings). */
    fun inkFor(surface: Id, region: MmRect) = doc.inkIn(surface, region).map { it.portion to style(it.style) }

    fun style(id: Id): BrushStyle = styles.getOrPut(id) { reader.style(id) ?: error("missing brush style $id") }

    /** Shows [surface] with [art], at [yMm] from the top (or the saved camera when given). */
    fun show(surface: Id, layout: FrozenLayout, art: SurfaceArt, yMm: Double, zoom: Float = 0f) {
        val newSurface = this.surface != surface
        if (newSurface) arts.clear()
        arts[surface] = art
        this.surface = surface
        snap = null
        this.layout = layout
        scroller.forceFinished(true)
        pxPerMm = zoom
        autoZoom = false
        oy = yMm
        // A new page starts with its text column centred in the part of the panel clear of the
        // satchel and cluster (CTRL-01, CTRL-02), once the zoom is known.
        if (newSurface) startPending = true
        if (width > 0) fitIfNeeded()
        invalidate()
        onCameraChanged?.invoke()
    }

    override fun onSizeChanged(w: Int, h: Int, oldw: Int, oldh: Int) {
        super.onSizeChanged(w, h, oldw, oldh)
        // The divider moved or the margin opened or closed: the page never rescales (MARGIN-03);
        // it slides with the divider only as far as keeps the text in view (DividerFollow).
        val l = layout
        if (l != null && oldw > 0 && pxPerMm > 0f && !startPending) followDivider(l, lastLeft, oldw)
        else fitIfNeeded()
        lastLeft = left
    }

    override fun onLayout(changed: Boolean, left: Int, top: Int, right: Int, bottom: Int) {
        super.onLayout(changed, left, top, right, bottom)
        lastLeft = left
    }

    /** Where the panel's left edge was, to tell which edge the divider moved. */
    private var lastLeft = 0

    /**
     * Owner 2026-12-19: widening the margin trims blank paper before it covers Bible text, and
     * narrowing it brings the text back before the paper, without the page ever jumping.
     */
    private fun followDivider(l: FrozenLayout, oldLeft: Int, oldW: Int) {
        val k = pxPerMm.toDouble()
        // First hold the page still on screen (left-handed, the panel's own left edge moved).
        val dl = left - oldLeft
        ox += dl / k
        val edgeMove = if (dl != 0) dl.toDouble() else (width - oldW).toDouble()
        // When the whole page fits, it is the page that centres; otherwise the text column.
        val whole = fits(l)
        val (a, b) = if (whole) 0.0 to l.widthMm else textSpan(l)
        val m = DividerFollow.shift(edgeMove, (a - ox) * k, (b - ox) * k, chromeLeftPx.toDouble(),
            (width - chromeRightPx).toDouble(), if (whole) 0.0 else START_GAP_MM * k)
        ox -= m / k
        clamp(); invalidate(); onCameraChanged?.invoke()
    }

    private var startPending = false
    /** The zoom is still the starting fit (not restored or pinched), so it may follow the chrome. */
    private var autoZoom = false

    /** The text column of the first screenful, in page millimetres. */
    private fun textSpan(l: FrozenLayout): Pair<Double, Double> {
        val rs = l.runs.asSequence().take(400)
        val a = rs.minOfOrNull { it.x } ?: 0.0
        val b = rs.maxOfOrNull { it.x + it.width } ?: l.widthMm
        return a to b
    }

    /** The whole page width in the panel: the furthest a pinch zooms out is a bit beyond this. */
    private val pageFitZoom: Float get() = layout?.let { (width / it.widthMm).toFloat() } ?: 1f

    /**
     * The starting zoom (critique 2026-12-19: fitting the whole page made the print tiny beside
     * an open margin): the text column with a little paper either side fills the part of the
     * panel clear of the satchel, but never larger than 1.25 times actual size.
     */
    private val fitZoom: Float get() = layout?.let { l ->
        val (a, b) = textSpan(l)
        val clear = width - chromeLeftPx - chromeRightPx
        val actual = resources.displayMetrics.xdpi / 25.4f
        (clear / (b - a + 2 * START_GAP_MM)).toFloat().coerceAtMost(actual * 1.25f).coerceAtLeast(pageFitZoom)
    } ?: 1f

    private fun fitIfNeeded() {
        val l = layout ?: return
        if (pxPerMm <= 0f) { pxPerMm = fitZoom; autoZoom = true }
        if (startPending) {
            startPending = false
            ox = restOx(l)
            atTop = oy <= 0.0
            if (atTop) oy = restOy(l)
        }
        if (fits(l)) ox = centredOx(l)
        clamp()
    }

    /**
     * Where the page rests sideways, so no text sits under the satchel or cluster: the text
     * column centred in the part of the panel clear of them when it fits there; otherwise its
     * line starts just clear of them (reading starts at the line start; the rest pans into view).
     */
    private fun restOx(l: FrozenLayout): Double {
        val (a, b) = textSpan(l)
        val k = pxPerMm
        val clear = (width - chromeLeftPx - chromeRightPx) / k
        return if (b - a + 2 * START_GAP_MM <= clear) (a + b) / 2 - (chromeLeftPx / k + clear / 2)
        else a - START_GAP_MM - chromeLeftPx / k
    }

    /** At the top of a page, the first line rests below the reference pills. */
    private fun restOy(l: FrozenLayout): Double {
        val first = l.lines.firstOrNull()?.top ?: return 0.0
        return minOf(0.0, first - chromeTopPx / pxPerMm - 1.0)
    }

    /** The page is still at its starting top position (not scrolled or jumped). */
    private var atTop = false

    /** The whole page width shows clear of the satchel and cluster, so it is centred and never pans. */
    private fun centredOx(l: FrozenLayout): Double = -(chromeLeftPx / pxPerMm + ((width - chromeLeftPx - chromeRightPx) / pxPerMm - l.widthMm) / 2.0)

    private fun fits(l: FrozenLayout) = l.widthMm * pxPerMm <= width - chromeLeftPx - chromeRightPx + 0.5f

    // ---- Camera ----

    fun panBy(dxPx: Float, dyPx: Float) {
        if (dyPx != 0f) atTop = false
        // A page that fits beside the satchel does not pan sideways.
        if (layout?.let { fits(it) } != true) ox -= dxPx / pxPerMm
        oy -= dyPx / pxPerMm
        clamp(); invalidate(); onCameraChanged?.invoke()
    }

    fun zoomBy(factor: Float, fx: Float, fy: Float) {
        val l = layout ?: return
        val minZoom = pageFitZoom * 0.6f
        val maxZoom = TileGrid.pxPerMm(TileGrid.MAX_LEVEL).toFloat()
        val next = (pxPerMm * factor).coerceIn(minZoom, max(minZoom, maxZoom))
        autoZoom = false
        val mx = ox + fx / pxPerMm; val my = oy + fy / pxPerMm
        pxPerMm = next
        ox = mx - fx / pxPerMm; oy = my - fy / pxPerMm
        // A pinch holds the tile level steady, but never more than one step from the true one
        // (far too many or far too coarse tiles otherwise).
        gestureLevel?.let { g -> val t = TileGrid.levelFor(pxPerMm.toDouble()); if (kotlin.math.abs(t - g) > 1) gestureLevel = t }
        if (fits(l)) ox = centredOx(l)
        clamp(); invalidate(); onCameraChanged?.invoke()
    }

    fun jumpTo(yMm: Double) {
        scroller.forceFinished(true)
        atTop = false
        oy = yMm
        clamp(); invalidate(); onCameraChanged?.invoke()
    }

    fun fling(vx: Float, vy: Float) {
        if (vy != 0f) atTop = false
        val l = layout ?: return
        val s = pxPerMm
        val maxX = ((l.widthMm * s) - width + chromeRightPx).toInt().coerceAtLeast(0)
        val maxY = ((l.heightMm * s) - height * 0.5).toInt().coerceAtLeast(0)
        val canPanX = !fits(l)
        scroller.fling((ox * s).toInt(), (oy * s).toInt(), if (canPanX) -vx.toInt() else 0, -vy.toInt(),
            if (canPanX) -chromeLeftPx.toInt() else (ox * s).toInt(), if (canPanX) maxX else (ox * s).toInt(), (-height * 0.3).toInt(), maxY)
        postInvalidateOnAnimation()
    }

    fun stopFling() { scroller.forceFinished(true); glide?.cancel() }

    /**
     * Screen pixels on each side of the panel covered by the satchel and control cluster: a page
     * wider than the panel can always be panned clear of them (CTRL-01, CTRL-02).
     */
    var chromeLeftPx = 0f
        set(v) { if (field != v) { val first = field == 0f && chromeRightPx == 0f; field = v; chromeChanged(first) } }
    var chromeRightPx = 0f
        set(v) { if (field != v) { val first = field == 0f && chromeLeftPx == 0f; field = v; chromeChanged(first) } }
    /** Screen pixels from the top covered by the reference pills. */
    var chromeTopPx = 0f
        set(v) { if (field != v) { field = v; chromeChanged(false) } }

    /** The satchel is measured after the page's first layout, so the page rests again once it is known. */
    private fun chromeChanged(first: Boolean) {
        if (width <= 0) return
        val l = layout
        if (l != null && pxPerMm > 0f) {
            // Only the first measurement refits a starting zoom; later the zoom never changes by itself.
            if (autoZoom && first) pxPerMm = fitZoom
            autoZoom = false
            ox = restOx(l)
            if (atTop) oy = restOy(l)
        }
        clamp(); invalidate(); onCameraChanged?.invoke()
    }

    private fun clamp() {
        val l = layout ?: return
        val viewW = width / pxPerMm; val viewH = height / pxPerMm
        // A page wider than the clear part can pan until either edge meets it; a page that fits
        // stays wholly inside it (centred where it rests: start, zoom; DividerFollow on resize).
        val a = -chromeLeftPx / pxPerMm.toDouble(); val b = l.widthMm - viewW + chromeRightPx / pxPerMm
        ox = ox.coerceIn(min(a, b), max(a, b))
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
        // Only the page itself has tiles: a camera a hair above the top (oy = -0.000002 after a
        // jump) must not wait on tiles that are never drawn.
        val l = layout
        fun onPage(v: MmRect) = if (l == null) v else MmRect(max(0.0, v.minX), max(0.0, v.minY), min(l.widthMm, v.maxX), min(l.heightMm, v.maxY))
        val vis = onPage(visibleMm()); val wanted = onPage(region)
        if (vis.isEmpty || wanted.isEmpty) return true
        return TileGrid.covering(s, wanted, level).all { !it.rect.intersects(vis) || tiles.isFresh(it) }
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
        val t0 = System.nanoTime()
        canvas.drawColor(Ui.DESK)
        val s = surface ?: return
        val l = layout ?: return
        if (pxPerMm <= 0f) return
        val k = pxPerMm
        val page = RectF(((0 - ox) * k).toFloat(), ((0 - oy) * k).toFloat(), ((l.widthMm - ox) * k).toFloat(), ((l.heightMm - oy) * k).toFloat())
        canvas.drawRect(page.left + 3f, page.top + 4f, page.right + 3f, page.bottom + 4f, shadowPaint)
        // CREATE-08: the cover peeks out a little behind the page, with the page edges showing.
        coverArgb?.let { c ->
            val o = 1.5f * k
            coverPaint.color = c
            canvas.drawRoundRect(page.left - o, page.top - o, page.right + o, page.bottom + o, o, o, coverPaint)
            coverPaint.color = edgeArgb
            canvas.drawRect(page.right - 0.2f * k, page.top - 0.6f * k, page.right + 0.8f * k, page.bottom + 0.6f * k, coverPaint)
        }
        canvas.drawRect(page, paperPaint)

        val visible = MmRect(max(0.0, ox), max(0.0, oy), min(l.widthMm, ox + width / k), min(l.heightMm, oy + height / k))
        if (visible.isEmpty) return
        val level = gestureLevel ?: TileGrid.levelFor(k.toDouble())
        val cx = (visible.minX + visible.maxX) / 2; val cy = (visible.minY + visible.maxY) / 2
        fun near(keys: List<TileKey>) = keys.sortedBy { key -> val r = key.rect; kotlin.math.hypot((r.minX + r.maxX) / 2 - cx, (r.minY + r.maxY) / 2 - cy) }

        // 1. A coarse level two steps down is kept ready under everything: cheap to render, so a
        //    tile still rendering shows a soft version of itself instead of bare paper.
        val coarse = max(TileGrid.MIN_LEVEL, level - 2)
        if (coarse < level) for (key in TileGrid.covering(s, visible, coarse)) if (!tiles.isFresh(key)) tiles.request(key)

        // 2. The visible tiles, centre first. While any is missing, the last whole frame is laid
        //    under them, stretched to the new camera, so a quick run of zooms never flashes paper
        //    or swaps between coarse and sharp stand-ins.
        val keys = near(TileGrid.covering(s, visible, level))
        val complete = keys.all { tiles.get(it) != null }
        if (!complete) drawSnap(canvas, s)
        var missing = 0; var blank = 0
        for (key in keys) {
            val tile = tiles.get(key)
            if (tile != null) draw(canvas, tile.bitmap, key, null)
            else { missing++; if (!drawFallback(canvas, key)) blank++ }
            if (tile == null || !tiles.isFresh(key)) tiles.request(key)
        }

        // 3. A prefetch band half a screen above and below, so scrolling finds tiles ready, but
        //    only while the cache has room: prefetching must never evict what is on screen.
        if (tiles.busy < tiles.maxInFlight && budget.usedBytes < budget.maxBytes * 0.6) {
            val h = height / k * 0.5
            val ahead = MmRect(visible.minX, max(0.0, visible.minY - h), visible.maxX, min(l.heightMm, visible.maxY + h))
            for (key in near(TileGrid.covering(s, ahead, level))) {
                if (tiles.busy >= tiles.maxInFlight) break
                if (tiles.get(key) == null) tiles.request(key)
            }
        }

        // 4. Ink committed since its tiles were drawn, drawn directly until the tiles catch up.
        drawFresh(canvas, level)
        drawWetTint(canvas)

        // 5. Note labels, stuck to the paper.
        drawLabels(canvas)

        eraser?.let { (x, y, r) -> canvas.drawCircle(x, y, r, cursorPaint) }

        if (complete) keepSnap(s, keys)

        stats.frame((System.nanoTime() - t0) / 1e6, missing, blank)
        if (missing > 0 || tiles.busy > 0 || fresh.isNotEmpty()) postInvalidateOnAnimation()
        onFrame?.invoke()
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

    // ---- Last whole frame (rapid-zoom stand-in) ----

    // Tile bitmaps are hardware bitmaps and are never recycled (an evicted tile is only dropped),
    // so holding the last whole frame's tiles keeps them drawable at little cost: one screenful.
    private class Snap(val surface: Id, val tiles: List<Pair<TileKey, android.graphics.Bitmap>>, val ox: Double, val oy: Double, val k: Float)
    private var snap: Snap? = null

    private fun drawSnap(canvas: Canvas, s: Id) {
        val sn = snap ?: return
        if (sn.surface != s) return
        for ((key, bmp) in sn.tiles) draw(canvas, bmp, key, null)
    }

    /** Remembers the frame's tiles once every one is present. */
    private fun keepSnap(s: Id, keys: List<TileKey>) {
        val sn = snap
        if (sn != null && sn.surface == s && sn.ox == ox && sn.oy == oy && sn.k == pxPerMm) return
        snap = Snap(s, keys.map { key -> key to (tiles.get(key)?.bitmap ?: return) }, ox, oy, pxPerMm)
    }

    /**
     * Stand-ins while a tile renders, layered so no part of it ever shows bare paper: the nearest
     * coarser tile (upscaled) first, then any finer tiles one or two levels down on top. After a
     * quick zoom out and back in, part-covered tiles stay whole. False if nothing was drawn.
     */
    private fun drawFallback(canvas: Canvas, key: TileKey): Boolean {
        var any = false
        var p = key
        for (i in 0 until 4) {
            if (p.level <= TileGrid.MIN_LEVEL) break
            p = p.parent()
            val t = tiles.get(p) ?: continue
            draw(canvas, t.bitmap, p, key.rect); any = true
            break
        }
        for (depth in 2 downTo 1) {
            if (key.level + depth > TileGrid.MAX_LEVEL) continue
            val n = 1 shl depth
            for (dx in 0 until n) for (dy in 0 until n) {
                val c = TileKey(key.surface, key.level + depth, key.tx * n + dx, key.ty * n + dy)
                tiles.get(c)?.let { draw(canvas, it.bitmap, c, null); any = true }
            }
        }
        return any
    }

    // ---- Fresh ink (wet to dry hand-off) ----

    private class Fresh(val ink: List<Pair<app.gumpaper.core.model.InkPortion, BrushStyle>>, val region: MmRect)
    private val fresh = ArrayList<Fresh>()
    private val freshRenderer = app.gumpaper.ink.TileRenderer(meshes)
    private val meshWorker = java.util.concurrent.Executors.newSingleThreadExecutor { r -> Thread(r, "gumpaper-mesh") }
    private val meshCache = meshes

    /**
     * Takes over drawing of just-committed ink: its meshes are built off the UI thread, then
     * [ready] runs (the caller drops the wet stroke) and the ink is drawn here, directly, until
     * every tile under it has been redrawn with it. Nothing blinks at the hand-off or on a pan.
     */
    fun addFresh(ink: List<Pair<app.gumpaper.core.model.InkPortion, BrushStyle>>, ready: () -> Unit) {
        if (ink.isEmpty()) { ready(); return }
        meshWorker.execute {
            for ((p, st) in ink) if (st.tool != app.gumpaper.core.model.ToolType.PENCIL && st.tool != app.gumpaper.core.model.ToolType.WAX) {
                meshCache.get(p.id) { Strokes.build(st, app.gumpaper.core.StrokeCodec.decode(p.points)) }
            }
            post {
                fresh += Fresh(ink, ink.map { it.first.bounds }.reduce { a, b -> a.union(b) })
                ready()
                invalidate()
            }
        }
    }

    /** Drops fresh ink (after undo, redo or erasing, the tiles are the truth again). */
    fun clearFresh() { if (fresh.isNotEmpty()) { fresh.clear(); invalidate() } }

    private fun drawFresh(canvas: Canvas, level: Int) {
        if (fresh.isEmpty()) return
        val s = surface
        val it = fresh.iterator()
        while (it.hasNext()) {
            val f = it.next()
            val draw = f.ink.filter { p -> p.first.surface == s }
            // Retired once every visible tile under it has been redrawn with it.
            if (draw.isEmpty() || isFresh(f.region)) { it.remove(); continue }
            canvas.save()
            canvas.scale(pxPerMm, pxPerMm)
            canvas.translate(-ox.toFloat(), -oy.toFloat())
            val (tints, inks) = draw.partition { p -> p.second.isTint }
            // Tints go on blended so the printed text in the tiles shows through as if on top (W1).
            if (tints.isNotEmpty()) {
                canvas.saveLayer(null, underText)
                freshRenderer.draw(canvas, f.region, pxPerMm.toDouble(), TileContent(null, tints))
                canvas.restore()
            }
            if (inks.isNotEmpty()) freshRenderer.draw(canvas, f.region, pxPerMm.toDouble(), TileContent(null, inks))
            canvas.restore()
        }
    }

    // ---- Wet tints (W1: highlighter and wax sit under the text while drawing too) ----

    /** Whether the Bible paper is dark (light ink): tints then blend lighter instead of darker. */
    var paperDark = false
        set(v) { field = v; underText.blendMode = if (v) android.graphics.BlendMode.SCREEN else android.graphics.BlendMode.MULTIPLY }
    // BlendMode, not PorterDuff.Mode.MULTIPLY: the latter multiplies alpha too, so the empty parts
    // of the layer blacked out the whole page while a highlighter or wax stroke was wet.
    private val underText = Paint().apply { blendMode = android.graphics.BlendMode.MULTIPLY }

    class WetTint(val style: BrushStyle) { val xy = ArrayList<Float>(); val pressure = ArrayList<Float>() }
    var wetTint: WetTint? = null
        private set
    private val wetPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.STROKE; strokeCap = Paint.Cap.ROUND; strokeJoin = Paint.Join.ROUND }
    private val wetPath = android.graphics.Path()

    fun startWetTint(style: BrushStyle) { wetTint = WetTint(style) }

    /** Adds a pen position in view pixels, with the pen's pressure (wax grain follows it, F15). */
    fun addWetTint(xPx: Float, yPx: Float, pressure: Float = 0.6f) {
        val w = wetTint ?: return
        w.xy += (ox + xPx / pxPerMm).toFloat(); w.xy += (oy + yPx / pxPerMm).toFloat()
        w.pressure += pressure.coerceIn(0f, 1f)
        invalidate()
    }

    /** Ends the wet tint; with [handOff] the fresh dry ink drawn this frame takes its place. */
    fun endWetTint(@Suppress("UNUSED_PARAMETER") handOff: Boolean = false) { if (wetTint != null) { wetTint = null; invalidate() } }

    private val wetGrain = app.gumpaper.ink.GrainRenderer()
    private val wetCap = Paint()

    private fun drawWetTint(canvas: Canvas) {
        val w = wetTint ?: return
        if (w.xy.size < 2) return
        val st = w.style
        canvas.save()
        canvas.scale(pxPerMm, pxPerMm)
        canvas.translate(-ox.toFloat(), -oy.toFloat())
        canvas.saveLayer(null, underText)
        if (st.tool == app.gumpaper.core.model.ToolType.WAX) {
            // Wet wax is drawn exactly as it will dry: the same grain passes, fixed to the paper,
            // composited once at the cap (F15: it used to be a smooth bar until it dried).
            val n = w.xy.size / 2
            val pts = app.gumpaper.core.StrokePoints(FloatArray(n) { w.xy[2 * it] }, FloatArray(n) { w.xy[2 * it + 1] }, FloatArray(n) { w.pressure.getOrElse(it) { 0.6f } }, null)
            wetCap.alpha = (255 * st.saturationCap).toInt().coerceIn(0, 255)
            canvas.saveLayer(null, wetCap)
            wetGrain.drawWax(canvas, st, pts, 0f, 0f)
            canvas.restore()
        } else {
            // One path stroked once never darkens itself (TOOL-04).
            wetPaint.color = app.gumpaper.ink.Brushes.argb(st)
            wetPaint.strokeWidth = st.sizeMm
            wetPaint.strokeCap = if (st.nib == app.gumpaper.core.model.Nib.RECTANGLE) Paint.Cap.SQUARE else Paint.Cap.ROUND
            wetPath.reset(); wetPath.moveTo(w.xy[0], w.xy[1])
            var i = 2
            while (i + 1 < w.xy.size) { wetPath.lineTo(w.xy[i], w.xy[i + 1]); i += 2 }
            if (w.xy.size == 2) wetPath.lineTo(w.xy[0] + 0.01f, w.xy[1])
            canvas.drawPath(wetPath, wetPaint)
        }
        canvas.restore()
        canvas.restore()
    }

    // ---- Note labels (LABEL-01, LABEL-05) ----

    /** A note's flag in the outer margin beside the first line of its text. */
    class Label(val note: Id, val yMm: Double, val argb: Int)

    var labels: List<Label> = emptyList()
        set(v) { field = v; invalidate() }
    var focusedNote: Id? = null
        set(v) { if (field != v) { field = v; invalidate() } }

    private val flagPaint = Paint(Paint.ANTI_ALIAS_FLAG)
    private val flagShadow = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = 0x30000000 }
    private val flagPath = android.graphics.Path()

    /** The flag's box in surface mm: in the outer margin on the margin side, pointing at the text. */
    private fun flagBox(l: Label, index: Int): MmRect {
        val layout = layout ?: return MmRect(0.0, 0.0, 0.0, 0.0)
        // Overlapping labels fan apart, and a tapped stack spreads further (LABEL-03).
        val step = app.gumpaper.core.notes.LabelFan.offsets(labels.map { it.yMm }, FLAG_H_MM, FLAG_W_MM, spreadY)[index]
        // In the outer margin on the margin side (CTRL-02 mirrors it for left-handed use), but
        // never hidden behind the divider when the Bible panel is narrow.
        val x0 = if (leftHanded) kotlin.math.max(3.0, ox + 1.5) + step
            else min(layout.widthMm - 3.0, ox + width / pxPerMm - 1.5) - FLAG_W_MM - step
        return MmRect(x0 - 0.0, l.yMm, x0 + FLAG_W_MM, l.yMm + FLAG_H_MM)
    }

    private fun drawLabels(canvas: Canvas) {
        val k = pxPerMm
        labels.forEachIndexed { i, l ->
            val b = flagBox(l, i)
            val x0 = ((b.minX - ox) * k).toFloat(); val x1 = ((b.maxX - ox) * k).toFloat()
            val y0 = ((b.minY - oy) * k).toFloat(); val y1 = ((b.maxY - oy) * k).toFloat()
            if (y1 < 0 || y0 > height) return@forEachIndexed
            val point = (y1 - y0) * 0.45f
            // Soft corners: a sticky tab is cut paper, never a sharp point (owner, 2026-12-18).
            val soft = android.graphics.CornerPathEffect((y1 - y0) * 0.22f)
            flagPaint.pathEffect = soft; flagShadow.pathEffect = soft
            flagPath.reset()
            if (leftHanded) {
                // Mirrored: the pointed end faces the text on the right.
                flagPath.moveTo(x1, (y0 + y1) / 2); flagPath.lineTo(x1 - point, y0); flagPath.lineTo(x0, y0)
                flagPath.lineTo(x0, y1); flagPath.lineTo(x1 - point, y1); flagPath.close()
            } else {
                flagPath.moveTo(x0, (y0 + y1) / 2); flagPath.lineTo(x0 + point, y0); flagPath.lineTo(x1, y0)
                flagPath.lineTo(x1, y1); flagPath.lineTo(x0 + point, y1); flagPath.close()
            }
            // The flat end looks very slightly lifted: a little more shadow there; more when focused.
            val lift = if (l.note == focusedNote) 3.5f else 1.5f
            canvas.save(); canvas.translate(lift * 0.6f, lift); canvas.drawPath(flagPath, flagShadow); canvas.restore()
            flagPaint.color = l.argb or 0xFF000000.toInt()
            canvas.drawPath(flagPath, flagPaint)
        }
    }

    /** The note whose label is under screen point ([sx], [sy]), or null. */
    /** CTRL-02: the margin, and so the note labels, sit on the left for left-handed use. */
    var leftHanded = false
        set(v) { if (field != v) { field = v; invalidate() } }

    /** The line of the label stack spread by a tap (LABEL-03), or null. */
    var spreadY: Double? = null
        set(v) { if (field != v) { field = v; invalidate() } }

    /**
     * A finger tap on the labels: a crowded stack first spreads so each flag can be picked
     * (returns null, the tap is used); a tap on a lone or spread flag returns its note. A tap
     * anywhere else closes a spread stack.
     */
    fun tapLabel(sx: Float, sy: Float): Id? {
        val note = labelAt(sx, sy)
        val l = labels.firstOrNull { it.note == note }
        if (l == null) { spreadY = null; return null }
        val ys = labels.map { it.yMm }
        val spread = spreadY?.let { abs(it - l.yMm) < FLAG_H_MM } == true
        if (!spread && app.gumpaper.core.notes.LabelFan.stackSize(ys, l.yMm, FLAG_H_MM) > 1) { spreadY = l.yMm; return null }
        return note
    }

    /** Whether a tap at ([sx], [sy]) lands on a label. */
    fun onLabel(sx: Float, sy: Float) = labelAt(sx, sy) != null

    fun labelAt(sx: Float, sy: Float): Id? {
        val (x, y) = toSurface(sx, sy)
        val slop = 2.0
        return labels.indices.reversed().firstOrNull { i -> val b = flagBox(labels[i], i); x >= b.minX - slop && x <= b.maxX + slop && y >= b.minY - slop && y <= b.maxY + slop }?.let { labels[it].note }
    }

    private var glide: android.animation.ValueAnimator? = null

    /** Glides (UX-05) so surface y [yMm] sits at screen y [screenY]; instant with reduced motion. */
    fun glideTo(yMm: Double, screenY: Float) {
        val target = yMm - screenY / pxPerMm
        glide?.cancel()
        if (!android.animation.ValueAnimator.areAnimatorsEnabled()) { jumpTo(target); return }
        val from = oy
        glide = android.animation.ValueAnimator.ofFloat(0f, 1f).apply {
            duration = MarginView.GLIDE_MS; interpolator = android.view.animation.DecelerateInterpolator(1.6f)
            addUpdateListener { oy = from + (target - from) * (it.animatedValue as Float); clamp(); invalidate(); onCameraChanged?.invoke() }
            start()
        }
    }

    fun screenY(yMm: Double): Float = ((yMm - oy) * pxPerMm).toFloat()

    // ---- Eraser cursor and frame stats (debug overlay) ----

    /** Screen x, y and radius of the eraser while erasing. */
    var eraser: Triple<Float, Float, Float>? = null
    private val cursorPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.STROKE; strokeWidth = 2f; color = 0x88000000.toInt() }
    val stats = FrameStats()
    var onFrame: (() -> Unit)? = null

    fun release() { glide?.cancel(); snap = null; tiles.shutdown(); meshWorker.shutdownNow() }

    private companion object {
        const val FLAG_W_MM = 7.0
        const val FLAG_H_MM = 3.2
        /** Paper left showing between the divider and the text when a left-handed page opens. */
        const val START_GAP_MM = 4.0
    }
}
