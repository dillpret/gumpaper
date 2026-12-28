package app.gumpaper.app.study

import android.animation.ValueAnimator
import android.content.Context
import android.graphics.BlendMode
import android.graphics.BlurMaskFilter
import android.graphics.Canvas
import android.graphics.CornerPathEffect
import android.graphics.Matrix
import android.graphics.Paint
import android.graphics.Path
import android.graphics.RectF
import android.util.Log
import android.view.View
import android.view.animation.DecelerateInterpolator
import android.widget.OverScroller
import app.gumpaper.app.Ui
import app.gumpaper.app.surface.ClipGestures
import app.gumpaper.app.surface.LiveInk
import app.gumpaper.app.surface.LyingLayer
import app.gumpaper.app.surface.TilePainter
import app.gumpaper.app.surface.WetInk
import app.gumpaper.core.Id
import app.gumpaper.core.MmRect
import app.gumpaper.core.cache.CacheBudget
import app.gumpaper.core.model.BrushStyle
import app.gumpaper.core.model.InkPortion
import app.gumpaper.core.model.Outline
import app.gumpaper.core.model.Overhang
import app.gumpaper.core.model.Placed
import app.gumpaper.core.model.ScriptureClip
import app.gumpaper.core.nav.DividerFollow
import app.gumpaper.core.notes.LabelFan
import app.gumpaper.core.tiles.TileGrid
import app.gumpaper.core.tiles.TileKey
import app.gumpaper.core.tiles.TilePlan
import app.gumpaper.ink.PaperEdge
import app.gumpaper.ink.Strokes
import app.gumpaper.ink.SurfaceArt
import app.gumpaper.ink.TileCache
import app.gumpaper.ink.TileCache.Change
import app.gumpaper.ink.TileContent
import app.gumpaper.ink.TileSource
import app.gumpaper.store.Document
import app.gumpaper.store.Store
import app.gumpaper.text.layout.BibleBinding
import app.gumpaper.text.layout.FrozenLayout
import app.gumpaper.text.layout.VerseHit
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.CopyOnWriteArrayList
import kotlin.math.abs
import kotlin.math.floor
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
    val budget: CacheBudget,
    val meshes: Strokes.MeshCache,
    private val reader: Store,
    private val doc: Document,
    standIns: CacheBudget = budget,
) : View(context) {
    var surface: Id? = null
        private set
    var layout: FrozenLayout? = null
        private set

    /** The shown surface's outline when it is not simply its page rectangle (ENG-15). */
    var outline: Outline? = null

    /** The bound cover colour peeking around the page (null: none) and the page-edge colour. */
    var coverArgb: Int? = null
        set(v) { field = v; invalidate() }
    var edgeArgb: Int = 0xFFE7DFCF.toInt()
    private val coverPaint = Paint(Paint.ANTI_ALIAS_FLAG)

    /** Screen pixels per millimetre; 0 until the first layout pass fits the page width. */
    var pxPerMm = 0f
        private set
    var ox = 0.0
        private set(v) {
            if (traceOx && abs(v - field) > 20.0) Log.i("GumPaper", "ox $field -> $v", Throwable("ox jump"))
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
    private val source = TileSource { key, region ->
        // Bible pages carry their printed art; margin sections are ink on the margin's own paper.
        val art = arts[key.surface]
        if (art == null && key.surface !in inkOnly) return@TileSource null
        val seen = otherLayers.fold(layer.reach(key.surface, region)) { r, l -> if (r === region) l.reach(key.surface, region) else r }
        val ink = doc.inkIn(key.surface, seen).map { it.portion to style(it.style) }
        TileContent(art, ink, lying = layer.art(key.surface, region) + otherLayers.flatMap { it.art(key.surface, region) }, paperArgb = if (art == null) marginPaperArgb else art.paperArgb, edge = paperOn(key.surface)?.let { PaperEdge(it, Ui.DESK) })
    }
    /** The page itself, whose edge things may hang off (OBJECT-27); a margin section has none. */
    private fun paperOn(id: Id): MmRect? = papers[id]
    private val papers = ConcurrentHashMap<Id, MmRect>()
    val tiles: TileCache = TileCache(budget, source, meshes, standIns = standIns, extent = { id -> paperOn(id)?.let { layer.reachOf(id, it, EVERYWHERE) } }) { key ->
        // Only the view showing the tile's surface redraws: a margin tile arriving must not redraw
        // the page mid-scroll, nor a page tile the margin.
        if (key.surface == surface) postInvalidateOnAnimation()
        onTilesReady?.invoke(); tileListeners.forEach { it(key) }
    }
    var onTilesReady: (() -> Unit)? = null
    /** Other views drawing from [tiles] (the margin), told when a tile is ready. */
    val tileListeners = CopyOnWriteArrayList<(TileKey) -> Unit>()

    /** Surfaces tiled without printed art (margin sections), drawn by other views through [painter]. */
    val inkOnly: MutableSet<Id> = ConcurrentHashMap.newKeySet()

    /** The paper [inkOnly] surfaces lie on. */
    @Volatile var marginPaperArgb: Int? = null

    /** Draws tiles the same way for the page and the margin (shared stand-ins, fade-in, last frame). */
    val painter = TilePainter(tiles, budget)
    /** Wet and fresh ink on the page, drawn the same way as in the margin. */
    val live = LiveInk(this, meshes, painter)
    /** Clippings, photos, stickers, notes and scraps lying on the page (OBJECT-09), as in notebooks. */
    val layer: LyingLayer = LyingLayer(this, tiles, painter, live, doc, { style(it) }, { paper, x, y ->
        if (paper == surface) ((x - ox) * pxPerMm).toFloat() to ((y - oy) * pxPerMm).toFloat() else null
    }, ::paperOn)
    /** What lies on paper that other views draw from [tiles] (the margin's sections). */
    val otherLayers = CopyOnWriteArrayList<LyingLayer>()
    private val frame = TilePainter.Frame()
    /** The sign of the last vertical camera move, so tiles are fetched ahead of a scroll. */
    private var dirY = 0
    private var aheadOf: Any? = null
    private var lastOy = 0.0

    private val scroller = OverScroller(context)
    private val paperPaint = Paint().apply { color = Ui.PAPER }
    private val shadowPaint = Paint().apply { color = 0x22000000 }

    init {
        doc.addListener(object : Document.Listener {
            override fun changed(surface: Id, region: MmRect) { post { inkChanged(surface, region, Change.OTHER) } }
            override fun written(surface: Id, region: MmRect) { post { inkChanged(surface, region, Change.WRITTEN) } }
            override fun rubbed(surface: Id, region: MmRect) = inkChanged(surface, region, Change.RUBBED)
            // The tiles followed the eraser.
            override fun rubbedOut(surface: Id, region: MmRect) = Unit
        })
    }

    /** Ink of [s] changed in [r]; the tiles follow the eraser closely. */
    private fun inkChanged(s: Id, r: MmRect, how: Change) {
        tiles.changed(s, r, how)
        painter.dropSnap(s); layer.inkChanged(s, r, how); otherLayers.forEach { it.inkChanged(s, r, how) }
        invalidate()
    }

    fun artFor(surface: Id): SurfaceArt? = arts[surface]

    /** Ink of [surface] in [region] with its brush styles, for drawing outside the tiles (margin clippings). */
    fun inkFor(surface: Id, region: MmRect) = doc.inkIn(surface, region).map { it.portion to style(it.style) }

    fun style(id: Id): BrushStyle = styles.getOrPut(id) { reader.style(id) ?: error("missing brush style $id") }

    /** Shows [surface] with [art], at [yMm] from the top (or the saved camera when given). */
    fun show(surface: Id, layout: FrozenLayout, art: SurfaceArt, yMm: Double, zoom: Float = 0f) {
        val newSurface = this.surface != surface
        if (newSurface) { arts.clear(); live.clearFresh() }
        papers[surface] = MmRect(0.0, 0.0, layout.widthMm, layout.heightMm)
        arts[surface] = art
        this.surface = surface
        painter.dropSnaps()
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
        val was = ox
        if (layout?.let(::pansSideways) == true) ox -= dxPx / pxPerMm
        oy -= dyPx / pxPerMm
        clamp(was); invalidate(); onCameraChanged?.invoke()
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
        gestureLevel?.let { g -> val t = TileGrid.levelFor(pxPerMm.toDouble()); if (abs(t - g) > 1) gestureLevel = t }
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
        val (lo, hi) = sideways(l)
        val maxY = ((l.heightMm * s) - height * 0.5).toInt().coerceAtLeast(0)
        val canPanX = pansSideways(l)
        scroller.fling((ox * s).toInt(), (oy * s).toInt(), if (canPanX) -vx.toInt() else 0, -vy.toInt(),
            if (canPanX) (min(lo, ox) * s).toInt() else (ox * s).toInt(), if (canPanX) (max(hi, ox) * s).toInt() else (ox * s).toInt(), (-height * 0.3).toInt(), maxY)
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
    /** Screen pixels from the top covered by the satchel, buttons and reference pills. */
    var chromeTopPx = 0f
        set(v) {
            if (field == v) return
            field = v
            autoZoom = false
            // The controls change rows while the divider moves, and that must not pull the page
            // sideways (MARGIN-03): only the first line's resting place depends on them.
            layout?.takeIf { width > 0 && pxPerMm > 0f && atTop }?.let { oy = restOy(it) }
            if (width > 0) { clamp(); invalidate(); onCameraChanged?.invoke() }
        }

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

    /** How far the page may go sideways by itself: [ox] from the first to the second. */
    private fun pageSideways(l: FrozenLayout): Pair<Double, Double> {
        // A page wider than the clear part can pan until either edge meets it; a page that fits
        // stays wholly inside it (centred where it rests: start, zoom; DividerFollow on resize).
        val a = -chromeLeftPx / pxPerMm.toDouble(); val b = l.widthMm - width / pxPerMm + chromeRightPx / pxPerMm
        return min(a, b) to max(a, b)
    }

    /** [pageSideways], and as far as what hangs off the page near the screen reaches (OBJECT-27). */
    private fun sideways(l: FrozenLayout): Pair<Double, Double> {
        val (lo, hi) = pageSideways(l); val s = surface ?: return lo to hi
        val h = height / pxPerMm / 2.0
        val near = layer.hangingAreas(s, MmRect(-FAR_MM, oy - h, l.widthMm + FAR_MM, oy + 3 * h))
        return Overhang.pan(lo, hi, near, width / pxPerMm.toDouble(), chromeLeftPx / pxPerMm.toDouble(), chromeRightPx / pxPerMm.toDouble())
    }

    /** A page that fits stays put, unless something hanging off it is out of sight or it was panned to one. */
    private fun pansSideways(l: FrozenLayout): Boolean {
        if (!fits(l)) return true
        val own = pageSideways(l)
        return ox < own.first - 0.01 || ox > own.second + 0.01 || sideways(l) != own
    }

    /** Keeps the page in view. Moving on from [was], it never springs back from where it had been panned to. */
    private fun clamp(was: Double? = null) {
        val l = layout ?: return
        val viewH = height / pxPerMm
        val (lo, hi) = sideways(l)
        ox = ox.coerceIn(min(lo, was ?: lo), max(hi, was ?: hi))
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
            val was = ox
            ox = scroller.currX / pxPerMm.toDouble(); oy = scroller.currY / pxPerMm.toDouble()
            clamp(was); onCameraChanged?.invoke()
            postInvalidateOnAnimation()
        }
    }

    /** The colour at screen point ([sx], [sy]): the paper, or the desk around the page. */
    fun paperAt(sx: Float, sy: Float): Int {
        val l = layout ?: return Ui.DESK
        val (x, y) = toSurface(sx, sy)
        return if (pxPerMm > 0f && x >= 0 && x <= l.widthMm && y >= 0 && y <= l.heightMm) paperArgb else Ui.DESK
    }

    /** Each draw, for what follows the picture on screen (screen readers). */
    var onDrawn: (() -> Unit)? = null

    override fun onDraw(canvas: Canvas) {
        onDrawn?.invoke()
        val t0 = System.nanoTime()
        val s = surface
        val l = layout
        if (s == null || l == null || pxPerMm <= 0f) { canvas.drawColor(Ui.DESK); return }
        val k = pxPerMm
        val page = RectF(((0 - ox) * k).toFloat(), ((0 - oy) * k).toFloat(), ((l.widthMm - ox) * k).toFloat(), ((l.heightMm - oy) * k).toFloat())
        // The desk only around the page: under it, the paper and tiles cover every pixel.
        canvas.save(); canvas.clipOutRect(page); canvas.drawColor(Ui.DESK); canvas.restore()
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

        val paper = MmRect(0.0, 0.0, l.widthMm, l.heightMm)
        val view = visibleMm()
        val reach = layer.reachOf(s, paper, view)
        val visible = MmRect(max(reach.minX, ox), max(reach.minY, oy), min(reach.maxX, ox + width / k), min(reach.maxY, oy + height / k))
        if (visible.isEmpty) return
        if (oy != lastOy) { dirY = if (oy > lastOy) 1 else -1; lastOy = oy }
        val level = gestureLevel ?: TileGrid.levelFor(k.toDouble())

        // Tiles are whole squares: the last column and row run past the page, and their paper
        // must not cover the binding's edge and cover (owner 2026-12-19, a wide binding).
        canvas.save()
        canvas.clipRect(page)
        // Stand-ins kept ready round the screen, so a fling faster than the tiles still finds a blurry page.
        val cell = Triple(s, l, floor((visible.minY + visible.maxY) / 2 / TileGrid.mmSize(TilePlan.FLOOR_LEVEL)))
        if (cell != aheadOf) { aheadOf = cell; tiles.ahead(TilePlan.around(s, visible, paper, 8000.0)) }
        painter.beginFrame()
        painter.draw(canvas, s, layer.reachOf(s, paper, view.outset(2 * view.height)), visible, level, k, ox, oy, dirY, frame)
        // Ink committed since its tiles were drawn, and the stroke under the pen.
        live.draw(canvas, s, k, ox, oy, frame.covered)
        // XREF-10: the pressed verse softly lit while its slip is open.
        drawLit(canvas)
        // What lies on the page is in its tiles; here only its fresh ink, what has just landed and a glow.
        clipPainter?.beginFrame()
        layer.drawExtras(canvas, s, k, ox, oy, frame.covered)
        canvas.restore()
        layer.drawHanging(canvas, s, k, ox, oy, view, frame.covered, { painter.again(canvas, s, it, level, k, ox, oy) }) { live.drawWet(canvas, s, k, ox, oy) }
        // The selected thing's grip, the carried one and one still being placed, over everything on the page.
        layer.drawHeld(canvas, k)

        // Note labels, stuck to the paper, and backlinks to clippings cut from it (CLIP-08).
        drawLabels(canvas)
        drawBacklinks(canvas)
        drawRipple(canvas)

        eraser?.let { (x, y, r) -> canvas.drawCircle(x, y, r, cursorPaint) }

        stats.frame((System.nanoTime() - t0) / 1e6, frame.missing, frame.blank)
        if (frame.missing > 0 || tiles.busy > 0 || painter.animating || clipPainter?.behind == true) postInvalidateOnAnimation()
        onFrame?.invoke()
    }

    // ---- Fresh and wet ink (shared with the margin: LiveInk) ----

    /** Hands just-committed ink to the live layer; [ready] runs in the frame it first draws. */
    fun addFresh(ink: List<Pair<InkPortion, BrushStyle>>, ready: () -> Unit) = live.addFresh(ink, ready)

    /** Drops fresh ink (after undo, redo or erasing, the tiles are the truth again). */
    fun clearFresh() = live.clearFresh()

    /** The Bible paper's colour: wet and fresh tints are matched to it so they look as they will dry. */
    var paperArgb: Int
        get() = live.paperArgb
        set(v) { live.paperArgb = v; layer.paperArgb = v }
    /** True on dark paper (night bindings): the hold ripple and the lit verse adapt. */
    private val paperDark: Boolean get() = BibleBinding.dark(paperArgb)

    /** The stroke being written when the page draws it itself (tints, pencil), else null. */
    val wet get() = live.wet

    fun startWet(style: BrushStyle) { surface?.let { live.startWet(it, style) } }

    /** Adds a pen position in view pixels, with the pen's pressure and event time. */
    fun addWet(xPx: Float, yPx: Float, pressure: Float, timeMs: Long) =
        live.addWet((ox + xPx / pxPerMm).toFloat(), (oy + yPx / pxPerMm).toFloat(), pressure, timeMs)

    fun endWet() = live.endWet()
    fun releaseWet() = live.releaseWet()
    fun dropWet(w: WetInk?) = live.dropWet(w)


    // ---- Cross references (XREF-01, XREF-10) and placed clippings ----

    /** Draws a held clipping; set by the study screen. */
    var clipPainter: ClipPainter? by layer::clipPainter
    /** The clippings on the scroll on screen, lowest first. */
    val clips: List<ScriptureClip> get() = surface?.let { s -> layer.on(s).filterIsInstance<ScriptureClip>() }.orEmpty()

    /** Everything lying under view point ([x], [y]), topmost first (turned and scaled as it lies). */
    fun lyingAt(x: Float, y: Float): List<Placed> {
        val (mx, my) = toSurface(x, y)
        return surface?.let { layer.at(it, mx, my) }.orEmpty()
    }

    /** The page's clippings for the shared finger gestures (move, twist, resize, menu). */
    val clipHost = object : ClipGestures.Host {
        override val view get() = this@StudyView
        override val pxPerMm get() = this@StudyView.pxPerMm
        override fun clipAt(x: Float, y: Float) = lyingAt(x, y).firstOrNull()
        override fun clipsAt(x: Float, y: Float) = lyingAt(x, y)
        override fun clipById(id: Id) = layer.item(id)
        override fun fixed(c: Placed) = layer.fixed(c)
        override fun ready(c: Placed) = layer.ready(c)
        override fun toParent(c: Placed, x: Float, y: Float) = toSurface(x, y)
        override fun toView(c: Placed, xMm: Double, yMm: Double) = ((xMm - ox) * pxPerMm).toFloat() to ((yMm - oy) * pxPerMm).toFloat()
        override var held: Placed?
            get() = layer.held
            set(v) { layer.carry(v) }
        override var selected: Id?
            get() = layer.selected
            set(v) { layer.selected = v }
        override val loose get() = layer.loose
    }

    private val ripple = PressRipple(this)

    /** XREF-01: a small ripple under the finger while a long-press registers; lifting early cancels it. */
    fun startRipple(x: Float, y: Float, ms: Long) = ripple.start(x, y, ms)
    fun stopRipple() = ripple.stop()

    private fun drawRipple(canvas: Canvas) { if (ripple.draw(canvas, paperDark)) postInvalidateOnAnimation() }

    /** The lit verse's boxes in scroll mm (XREF-10), and how lit it is (0..1, animated by the slip). */
    var lit: List<VerseHit.Box> = emptyList()
        set(v) { field = v; invalidate() }
    var litLevel = 0f
        set(v) { field = v; invalidate() }
    private val litPaint = Paint(Paint.ANTI_ALIAS_FLAG)
    private val litRect = RectF()

    private fun drawLit(canvas: Canvas) {
        if (lit.isEmpty() || litLevel <= 0f) return
        val k = pxPerMm
        canvas.save()
        surface?.let { layer.clipOut(canvas, it, k) }
        // Warm lamplight on the paper: multiplied on light paper, added on dark, so print stays crisp.
        litPaint.color = if (paperDark) ((0x30 * litLevel).toInt() shl 24) or 0xFFE7B0 else ((0x55 * litLevel).toInt() shl 24) or 0xFFD36E
        litPaint.blendMode = if (paperDark) BlendMode.SCREEN else BlendMode.MULTIPLY
        litPaint.maskFilter = BlurMaskFilter((0.8f * k).coerceAtLeast(1f), BlurMaskFilter.Blur.NORMAL)
        for (b in lit) {
            litRect.set(((b.left - 0.8 - ox) * k).toFloat(), ((b.top - oy) * k).toFloat(), ((b.right + 0.8 - ox) * k).toFloat(), ((b.bottom - oy) * k).toFloat())
            canvas.drawRoundRect(litRect, 0.8f * k, 0.8f * k, litPaint)
        }
        canvas.restore()
    }

    /** View rectangle around the lit verse (for placing the slip beside or below it), or null. */
    fun litBounds(): RectF? {
        if (lit.isEmpty()) return null
        val k = pxPerMm
        return RectF(((lit.minOf { it.left } - ox) * k).toFloat(), ((lit.first().top - oy) * k).toFloat(),
            ((lit.maxOf { it.right } - ox) * k).toFloat(), ((lit.last().bottom - oy) * k).toFloat())
    }

    // ---- Scripture clipping backlinks (CLIP-08, LABEL-04) ----

    /** A live clipping cut from this Bible: a small scrap beside its first verse that leads to it. */
    class Backlink(val clip: Id, val yMm: Double, val argb: Int)

    var backlinks: List<Backlink> = emptyList()
        set(v) { field = v; linkFanFor = null; invalidate() }

    private var linkFanFor: List<Backlink>? = null
    private var linkFan: List<Double> = emptyList()
    private fun linkSteps(): List<Double> {
        if (linkFanFor !== backlinks) {
            // Crowding fans out like note labels (CLIP-08).
            linkFan = LabelFan.offsets(backlinks.map { it.yMm }, LINK_H_MM, LINK_W_MM, null)
            linkFanFor = backlinks
        }
        return linkFan
    }

    /**
     * On the text's other side from the note labels (never a margin section, LABEL-04): the
     * line-start edge of the column, so the two kinds never mix.
     */
    private fun linkBox(l: Backlink, index: Int): MmRect {
        val layout = layout ?: return MmRect(0.0, 0.0, 0.0, 0.0)
        val step = linkSteps().getOrElse(index) { 0.0 }
        val x0 = if (leftHanded) min(layout.widthMm - 1.0, ox + width / pxPerMm - 1.0) - LINK_W_MM - step
            else max(1.0, ox + 1.0) + step
        return MmRect(x0, l.yMm, x0 + LINK_W_MM, l.yMm + LINK_H_MM)
    }

    private val linkPaper = Paint(Paint.ANTI_ALIAS_FLAG)
    private val linkPrint = Paint(Paint.ANTI_ALIAS_FLAG).apply { strokeCap = Paint.Cap.ROUND }
    private val linkPath = Path()

    /** Each backlink is a tiny scissor-cut scrap of print (a pinked foot), tinted with where it went. */
    private fun drawBacklinks(canvas: Canvas) {
        val k = pxPerMm
        val top = oy - LINK_H_MM; val bottom = oy + height / k
        backlinks.forEachIndexed { i, l ->
            if (l.yMm < top || l.yMm > bottom) return@forEachIndexed
            val b = linkBox(l, i)
            val x0 = ((b.minX - ox) * k).toFloat(); val x1 = ((b.maxX - ox) * k).toFloat()
            val y0 = ((b.minY - oy) * k).toFloat(); val y1 = ((b.maxY - oy) * k).toFloat()
            linkPath.reset()
            linkPath.moveTo(x0, y0); linkPath.lineTo(x1, y0); linkPath.lineTo(x1, y1)
            val teeth = 5; val tw = (x1 - x0) / teeth; val td = (y1 - y0) * 0.16f
            for (t in 1..teeth) { linkPath.lineTo(x1 - tw * (t - 0.5f), y1 - td); linkPath.lineTo(x1 - tw * t, y1) }
            linkPath.close()
            canvas.save(); canvas.translate(0.6f, 1.2f)
            linkPaper.color = 0x30000000; canvas.drawPath(linkPath, linkPaper)
            canvas.restore()
            linkPaper.color = l.argb or 0xFF000000.toInt(); canvas.drawPath(linkPath, linkPaper)
            // Two lines of "print" on the scrap, in a contrasting ink.
            val dark = BibleBinding.dark(l.argb)
            linkPrint.color = if (dark) 0xCCFFFFFF.toInt() else 0x99000000.toInt()
            linkPrint.strokeWidth = ((y1 - y0) * 0.11f).coerceAtLeast(1f)
            val px0 = x0 + (x1 - x0) * 0.2f; val px1 = x1 - (x1 - x0) * 0.2f
            canvas.drawLine(px0, y0 + (y1 - y0) * 0.32f, px1, y0 + (y1 - y0) * 0.32f, linkPrint)
            canvas.drawLine(px0, y0 + (y1 - y0) * 0.56f, px1 - (px1 - px0) * 0.3f, y0 + (y1 - y0) * 0.56f, linkPrint)
        }
    }

    /** The clipping whose backlink is under screen point ([sx], [sy]), or null. */
    fun backlinkAt(sx: Float, sy: Float): Id? {
        if (backlinks.isEmpty()) return null
        val (x, y) = toSurface(sx, sy)
        val slop = 2.0
        return backlinks.indices.reversed().firstOrNull { i -> val b = linkBox(backlinks[i], i); x >= b.minX - slop && x <= b.maxX + slop && y >= b.minY - slop && y <= b.maxY + slop }?.let { backlinks[it].clip }
    }

    // ---- Note labels (LABEL-01, LABEL-05) ----

    /** A note's flag in the outer margin beside the first line of its text. */
    data class Label(val note: Id, val yMm: Double, val argb: Int)

    var labels: List<Label> = emptyList()
        set(v) { if (field != v) { field = v; invalidate() } }
    var focusedNote: Id? = null
        set(v) { if (field != v) { field = v; invalidate() } }

    private val flagPaint = Paint(Paint.ANTI_ALIAS_FLAG)
    private val flagShadow = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = 0x30000000 }
    private val flagPath = Path()
    private val flagEdge = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.STROKE; strokeJoin = Paint.Join.ROUND }

    /** [argb] darkened to [f] of its brightness, opaque. */
    private fun shade(argb: Int, f: Float): Int {
        val r = (((argb shr 16) and 255) * f).toInt(); val g = (((argb shr 8) and 255) * f).toInt(); val b = ((argb and 255) * f).toInt()
        return (0xFF shl 24) or (r shl 16) or (g shl 8) or b
    }

    // The fan offsets of every label, worked out once per change of labels or spread (owner
    // 2026-12-20, heavy Psalms lagged): worked out per label per frame it cost the cube of the
    // book's note count on every frame, several hundred notes in a single-scroll Psalms.
    private var fanFor: Pair<List<Label>, Double?>? = null
    private var fan: List<Double> = emptyList()
    private fun fanSteps(): List<Double> {
        val key = labels to spreadY
        if (fanFor?.first !== labels || fanFor?.second != spreadY) {
            fan = LabelFan.offsets(labels.map { it.yMm }, FLAG_H_MM, FLAG_W_MM, spreadY)
            fanFor = key
        }
        return fan
    }

    /** The flag's box in surface mm: in the outer margin on the margin side, pointing at the text. */
    private fun flagBox(l: Label, index: Int): MmRect {
        val layout = layout ?: return MmRect(0.0, 0.0, 0.0, 0.0)
        // Overlapping labels fan apart, and a tapped stack spreads further (LABEL-03).
        val step = fanSteps()[index]
        // In the outer margin on the margin side (CTRL-02 mirrors it for left-handed use), but
        // never hidden behind the divider when the Bible panel is narrow.
        val x0 = if (leftHanded) max(3.0, ox + 1.5) + step
            else min(layout.widthMm - 3.0, ox + width / pxPerMm - 1.5) - FLAG_W_MM - step
        return MmRect(x0 - 0.0, l.yMm, x0 + FLAG_W_MM, l.yMm + FLAG_H_MM)
    }

    /** Each note's label and its box in view pixels, for screen readers. */
    internal fun labelBoxes(): List<Pair<Id, RectF>> = labels.mapIndexed { i, l ->
        val b = flagBox(l, i); val k = pxPerMm
        l.note to RectF(((b.minX - ox) * k).toFloat(), ((b.minY - oy) * k).toFloat(), ((b.maxX - ox) * k).toFloat(), ((b.maxY - oy) * k).toFloat())
    }

    private var softRadius = -1f
    private var softEffect: CornerPathEffect? = null

    private fun drawLabels(canvas: Canvas) {
        val k = pxPerMm
        val top = oy - FLAG_H_MM; val bottom = oy + height / k
        labels.forEachIndexed { i, l ->
            if (l.yMm < top || l.yMm > bottom) return@forEachIndexed
            val b = flagBox(l, i)
            val x0 = ((b.minX - ox) * k).toFloat(); val x1 = ((b.maxX - ox) * k).toFloat()
            val y0 = ((b.minY - oy) * k).toFloat(); val y1 = ((b.maxY - oy) * k).toFloat()
            if (y1 < 0 || y0 > height) return@forEachIndexed
            val point = (y1 - y0) * 0.45f
            // Soft corners: a sticky tab is cut paper, never a sharp point (owner, 2026-12-18).
            val radius = (y1 - y0) * 0.22f
            if (radius != softRadius) { softRadius = radius; softEffect = CornerPathEffect(radius) }
            val soft = softEffect!!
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
            // A cut paper edge, a shade darker than the flag, so flags of one colour stacked in a
            // fan still read as separate pieces (owner 2026-12-19).
            flagEdge.pathEffect = soft
            flagEdge.strokeWidth = (0.18f * k).coerceIn(1f, 2.5f)
            flagEdge.color = shade(l.argb, 0.62f)
            canvas.drawPath(flagPath, flagEdge)
        }
    }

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
        if (!spread && LabelFan.stackSize(ys, l.yMm, FLAG_H_MM) > 1) { spreadY = l.yMm; return null }
        return note
    }

    /** Whether a tap at ([sx], [sy]) lands on a label. */
    fun onLabel(sx: Float, sy: Float) = labelAt(sx, sy) != null

    /** The note whose label is under screen point ([sx], [sy]), or null. */
    fun labelAt(sx: Float, sy: Float): Id? {
        val (x, y) = toSurface(sx, sy)
        val slop = 2.0
        return labels.indices.reversed().firstOrNull { i -> val b = flagBox(labels[i], i); x >= b.minX - slop && x <= b.maxX + slop && y >= b.minY - slop && y <= b.maxY + slop }?.let { labels[it].note }
    }

    private var glide: ValueAnimator? = null

    /** Glides (UX-05) so surface y [yMm] sits at screen y [screenY]; instant with reduced motion. */
    fun glideTo(yMm: Double, screenY: Float) {
        val target = yMm - screenY / pxPerMm
        glide?.cancel()
        if (!ValueAnimator.areAnimatorsEnabled()) { jumpTo(target); return }
        val from = oy
        glide = ValueAnimator.ofFloat(0f, 1f).apply {
            duration = MarginView.GLIDE_MS; interpolator = DecelerateInterpolator(1.6f)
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

    fun release() { glide?.cancel(); painter.dropSnaps(); tiles.shutdown(); live.release() }

    private companion object {
        const val FAR_MM = 1e4
        val EVERYWHERE = MmRect(-1e7, -1e7, 1e7, 1e7)
        const val FLAG_W_MM = 7.0
        const val FLAG_H_MM = 3.2
        const val LINK_W_MM = 5.0
        const val LINK_H_MM = 4.2
        /** Paper left showing between the divider and the text when a left-handed page opens. */
        const val START_GAP_MM = 4.0
    }
}
