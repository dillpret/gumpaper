package app.gumpaper.app.notebook

import android.animation.ValueAnimator
import android.content.Context
import android.graphics.Canvas
import android.graphics.DashPathEffect
import android.graphics.Matrix
import android.graphics.Paint
import android.graphics.RectF
import android.view.View
import android.view.animation.DecelerateInterpolator
import android.widget.OverScroller
import app.gumpaper.app.Ui
import app.gumpaper.app.pictures.ObjectArt
import app.gumpaper.app.study.ClipPainter
import app.gumpaper.app.study.FrameStats
import app.gumpaper.app.study.PressRipple
import app.gumpaper.app.surface.ClipGestures
import app.gumpaper.app.surface.CoverPeek
import app.gumpaper.app.surface.LiveInk
import app.gumpaper.app.surface.LyingLayer
import app.gumpaper.app.surface.TilePainter
import app.gumpaper.core.Id
import app.gumpaper.core.MmPoint
import app.gumpaper.core.MmRect
import app.gumpaper.core.cache.CacheBudget
import app.gumpaper.core.model.BrushStyle
import app.gumpaper.core.model.Heading
import app.gumpaper.core.model.InkPortion
import app.gumpaper.core.model.Outline
import app.gumpaper.core.model.Overhang
import app.gumpaper.core.model.Placed
import app.gumpaper.core.model.PlacedObject
import app.gumpaper.core.model.ScriptureClip
import app.gumpaper.core.model.Surface
import app.gumpaper.core.tiles.TileGrid
import app.gumpaper.core.tiles.TilePlan
import app.gumpaper.ink.PaperEdge
import app.gumpaper.ink.Strokes
import app.gumpaper.ink.SurfaceArt
import app.gumpaper.ink.TileCache
import app.gumpaper.ink.TileCache.Change
import app.gumpaper.ink.TileContent
import app.gumpaper.ink.TileRenderer
import app.gumpaper.ink.TileSource
import app.gumpaper.store.Document
import app.gumpaper.store.NotebookShelf
import app.gumpaper.store.Store
import app.gumpaper.text.layout.NotebookBinding
import java.util.concurrent.ConcurrentHashMap
import kotlin.math.abs
import kotlin.math.floor
import kotlin.math.max
import kotlin.math.min

/**
 * An extra notebook, full screen (NOTE-02), drawn from cached tiles through the same
 * [TilePainter] and [LiveInk] as the Bible and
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
    standIns: CacheBudget = budget,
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
    private val source = TileSource { key, region ->
        if (key.surface !in known) return@TileSource null
        pageContent(key.surface, region)
    }

    // ---- Headings (NOTE-06, NOTE-07) ----

    /** Each page's heading areas. Read by tile threads. */
    @Volatile private var headingsByPage: Map<Id, List<Heading>> = emptyMap()
    @Volatile private var headingById: Map<Id, Heading> = emptyMap()

    /** The heading a finger is moving: left out of the tiles and drawn floating at [heldRect]. */
    @Volatile var held: Heading? = null
        private set
    var heldRect: MmRect? = null
        private set
    /** A dropped heading drawn floating until the tiles show it in its new place (no blink). */
    private var settling: Triple<Heading, Int, Long>? = null
    /** The area being drawn with the heading stencil: page index and rect on it. */
    var draft: Pair<Int, MmRect>? = null
        set(v) { field = v; invalidate() }

    fun headingsOn(page: Id): List<Heading> = headingsByPage[page].orEmpty()
    fun heading(id: Id): Heading? = headingById[id]

    /** Sets every heading shown; redraws the page areas that changed. */
    fun setHeadings(all: List<Heading>) {
        val before = headingById
        headingById = all.associateBy { it.id }
        headingsByPage = all.groupBy { it.page }
        for (h in all) { val o = before[h.id]; if (o == null || o != h) { tiles.invalidate(h.page, h.rect); if (o != null) tiles.invalidate(o.page, o.rect) } }
        for ((id, o) in before) if (id !in headingById) tiles.invalidate(o.page, o.rect)
        invalidate()
    }

    /** The heading on page [i] at page point ([x], [y]), topmost (newest) first. */
    fun headingAt(i: Int, x: Double, y: Double): Heading? =
        pages.getOrNull(i)?.let { p -> headingsOn(p.id).lastOrNull { it.rect.contains(x, y) } }

    /**
     * Everything page [page] shows in [region]: paper and the page's ink, then each heading area
     * on top of it like a slip of the same paper, its title on it (owner 2026-12-21: a heading
     * drawn over writing must not look as if it took that writing for its title, so the area
     * covers what is under it). Shared by tiles, thumbnails, export and the contents (ENG-15).
     */
    fun pageContent(page: Id, region: MmRect, preview: Boolean = true, skip: Id? = held?.id, outline: Outline? = null, lifted: Set<Id> = layer.lifted, behindArgb: Int = Ui.DESK): TileContent {
        val heads = headingsOn(page).filter { it.id != skip }
        return pageContent(page, art, binding, region, heads, layer.art(page, region, preview, lifted), layer.reach(page, region), outline, paperOf?.let { PaperEdge(it, behindArgb) }) { id, r ->
            doc.inkIn(id, r, withPreview = preview).map { it.portion to style(it.style) }
        }
    }

    /** [h]'s title ink, in its own millimetres (floating, and contents miniatures). */
    fun headingInk(h: Heading, preview: Boolean = true): List<Pair<InkPortion, BrushStyle>> =
        doc.inkIn(h.id, NotebookShelf.EVERYWHERE, withPreview = preview).map { it.portion to style(it.style) }

    /** Just [h]'s frame and title, in its own millimetres (contents miniatures). */
    fun headingContent(h: Heading, preview: Boolean = true): TileContent {
        val local = h.copy(xMm = 0.0, yMm = 0.0)
        return TileContent(HeadingArt(NoPaper, binding, listOf(local)), headingInk(h, preview))
    }

    /** Starts moving [h] with a finger (NOTE-07, OBJECT-16: it follows continuously). */
    fun hold(h: Heading) {
        held = h; heldRect = h.rect
        // Read once: a database read every frame of the move made it stutter.
        floatingInk = headingInk(h)
        tiles.invalidate(h.page, h.rect)
        invalidate()
    }

    /** The held or settling heading's title ink, in its own millimetres. */
    private var floatingInk: List<Pair<InkPortion, BrushStyle>> = emptyList()

    fun moveHeld(r: MmRect) { heldRect = r; invalidate() }

    /** Lets go; [placed] is where it now lies (null when nothing changed). */
    fun drop(placed: Heading?) {
        val h = held ?: return
        val now = placed ?: h
        // The tiles draw it at its new place straight away: the stored change reaches
        // [setHeadings] a moment later, and a tile drawn in between showed it back at its old
        // place for a frame (owner 2026-12-21: headings flickered when moved).
        if (placed != null) {
            headingById = headingById + (placed.id to placed)
            val byPage = headingsByPage.mapValues { (_, l) -> l.filter { it.id != placed.id } }.toMutableMap()
            val same = headingsByPage[placed.page].orEmpty()
            val at = same.indexOfFirst { it.id == placed.id }
            byPage[placed.page] = if (at >= 0) same.toMutableList().also { it[at] = placed } else byPage[placed.page].orEmpty() + placed
            headingsByPage = byPage
        }
        held = null; heldRect = null
        tiles.invalidate(h.page, h.rect)
        tiles.invalidate(now.page, now.rect)
        settling = Triple(now, pages.indexOfFirst { it.id == now.page }, tiles.epochNow)
        invalidate()
    }
    val tiles = TileCache(budget, source, meshes, standIns = standIns, extent = { id -> if (paged) paperOf?.let { layer.reachOf(id, it, EVERYWHERE) } else null }) { postInvalidateOnAnimation() }
    val painter = TilePainter(tiles, budget)
    val live = LiveInk(this, meshes, painter)
    private val frame = TilePainter.Frame()
    private val scroller = OverScroller(context)
    private var dirY = 0
    private var lastOy = 0.0
    val stats = FrameStats()

    private val docListener = object : Document.Listener {
        override fun changed(surface: Id, region: MmRect) { post { inkChanged(surface, region, Change.OTHER) } }
        override fun written(surface: Id, region: MmRect) { post { inkChanged(surface, region, Change.WRITTEN) } }
        override fun rubbed(surface: Id, region: MmRect) = inkChanged(surface, region, Change.RUBBED)
        // The tiles followed the eraser.
        override fun rubbedOut(surface: Id, region: MmRect) = Unit
    }

    /** Ink of [s] changed in [r]; the tiles follow the eraser closely. */
    private fun inkChanged(s: Id, r: MmRect, how: Change) {
        // A heading's title is drawn by its page's tiles.
        val h = headingById[s]; val page = h?.page ?: s; val at = if (h != null) r.offset(h.xMm, h.yMm) else r
        if (h != null || !layer.inkChanged(s, r, how)) { tiles.changed(page, at, how); painter.dropSnap(page) }
        invalidate()
    }

    // ---- What lies on the pages: clippings (WU-23), photos, stickers, notes and scraps (WU-26) ----

    val layer: LyingLayer = LyingLayer(this, tiles, painter, live, doc, { style(it) }, { page, x, y -> indexOf(page).takeIf { it >= 0 }?.let { pageScreen(it, x, y) } }, { paperOf }).apply {
        paperArgb = binding.paperArgb
    }
    /** Draws a held clipping; set by the notebook mode. */
    var clipPainter: ClipPainter? by layer::clipPainter
    /** Draws placed objects; set by the notebook mode, with the bag their pictures are kept in. */
    var objectArt: ObjectArt? by layer::objectArt
    var bag: Id? by layer::bag

    /** Everything lying on each page, lowest first (OBJECT-09). */
    val lying: Map<Id, List<Placed>> get() = layer.lying
    fun lyingOn(page: Id): List<Placed> = layer.on(page)

    /** Whether page [i] shows its number: not where a note or photo lies over it. */
    fun numberShows(i: Int): Boolean {
        if (!paged || !binding.pageNumbers) return false
        val x = pageW / 2; val y = areaOf(i).height - NotebookArt.NUMBER_FOOT_MM - NotebookArt.NUMBER_SIZE_MM / 3
        return (-1..1).none { layer.hides(pages[i].id, x + it * NotebookArt.NUMBER_SIZE_MM / 2, y) }
    }
    fun lyingItem(id: Id): Placed? = layer.item(id)
    val clips: Map<Id, List<ScriptureClip>> get() = layer.clips
    /** Sets what lies on the pages; redraws the tiles where something came, went or changed. */
    fun setLying(all: Map<Id, List<Placed>>) = layer.set(all)
    /** What a finger is holding, or null. */
    val heldItem: Placed? get() = layer.held
    /** Something new to the page still being placed, floating in the fingers (OBJECT-09, NAV-11), or null. */
    var pending: PlacedObject? by layer::pending
    /** Draws [p] over its page until the page's tiles have caught up with it. */
    fun land(p: Placed) = layer.land(p)

    /** The one whose grip shows (its menu is open), or null. */
    var selected: Id? by layer::selected
    /** Glows [id] briefly (arriving from its backlink, CLIP-08). */
    fun glow(id: Id) = layer.glow(id)

    /** The page index a page id is at, or -1. */
    fun indexOf(page: Id): Int = pages.indexOfFirst { it.id == page }

    /** Page [i]'s millimetres to screen pixels. */
    fun pageScreen(i: Int, xMm: Double, yMm: Double): Pair<Float, Float> =
        ((pageX + xMm - ox) * pxPerMm).toFloat() to ((pageY(i) + yMm - oy) * pxPerMm).toFloat()

    /** Everything under screen point ([sx], [sy]), topmost first. */
    fun lyingAt(sx: Float, sy: Float): List<Placed> {
        hangingAt(sx, sy)?.let { i -> val (x, y) = onPage(i, sx, sy); return layer.at(pages[i].id, x, y) }
        val at = pageAt(sx, sy) ?: nearestPage(sx, sy) ?: return emptyList()
        return pages.getOrNull(at.first)?.let { layer.at(it.id, at.second, at.third) }.orEmpty()
    }

    /** Screen point ([sx], [sy]) in page [i]'s millimetres, on it or not. */
    private fun onPage(i: Int, sx: Float, sy: Float): Pair<Double, Double> = (ox + sx / pxPerMm - pageX) to (oy + sy / pxPerMm - pageY(i))

    /** The page something at screen point ([sx], [sy]) hangs off, past that page's edge (OBJECT-27), or null. */
    private fun hangingAt(sx: Float, sy: Float): Int? =
        pagesHanging().firstOrNull { i -> val (x, y) = onPage(i, sx, sy); layer.hangsOver(pages[i].id, x, y) }

    /** The page the pen writes on at screen point ([sx], [sy]): the one there, or the one a piece there hangs off. */
    fun writableAt(sx: Float, sy: Float): Int? = hangingAt(sx, sy) ?: pageAt(sx, sy)?.first

    /** The pages with something hanging off them, in order. */
    private fun pagesHanging(): List<Int> = lying.keys.filter { layer.hanging(it).isNotEmpty() }.map(::indexOf).filter { it >= 0 }.sorted()

    /**
     * The page [p] lies on where it is now, and [p] on that page: the one under its middle, else the
     * one most of it is on, with enough of it on the paper to hold (OBJECT-27). Null when it is
     * beside every page.
     */
    fun restingPlace(p: Placed): Pair<Int, Placed>? {
        val i0 = indexOf(p.parent).takeIf { it >= 0 } ?: return null
        val paper = paperOf ?: return i0 to p
        if (!paged) return Overhang.settled(p, paper)?.let { i0 to it }
        fun on(i: Int): Placed = if (i == i0) p else p.withSurface(p.surface.copy(parent = pages[i].id)).placedAt(yMm = p.yMm + pageY(i0) - pageY(i))
        val near = pageIndexAt(pageY(i0) + p.centre.y)
        val i = (near - 1..near + 1).filter { it in pages.indices }.maxByOrNull { n ->
            val here = on(n); if (here.centre.let { c -> paper.contains(c.x, c.y) }) 2.0 else Overhang.shareOn(here, paper)
        } ?: return null
        return Overhang.settled(on(i), paper)?.let { i to it }
    }

    /** The page under or nearest to screen point ([sx], [sy]) in page millimetres (in the gap between sheets: the closer one). */
    fun nearestPage(sx: Float, sy: Float): Triple<Int, Double, Double>? {
        if (pages.isEmpty() || pxPerMm <= 0f) return null
        val x = ox + sx / pxPerMm; val y = oy + sy / pxPerMm
        val i = pageIndexAt(y)
        return Triple(i, x - pageX, y - pageY(i))
    }

    /** What lies on the pages for the shared finger gestures (move, twist, resize, menu). */
    val clipHost = object : ClipGestures.Host {
        override val view get() = this@NotebookView
        override val pxPerMm get() = this@NotebookView.pxPerMm
        override fun clipAt(x: Float, y: Float) = lyingAt(x, y).firstOrNull()
        override fun clipsAt(x: Float, y: Float) = lyingAt(x, y)
        override fun clipById(id: Id) = layer.item(id)
        override fun fixed(c: Placed) = layer.fixed(c)
        override fun ready(c: Placed) = layer.ready(c)
        override fun toParent(c: Placed, x: Float, y: Float): Pair<Double, Double> {
            val i = indexOf(c.parent).coerceAtLeast(0)
            return (ox + x / pxPerMm - pageX) to (oy + y / pxPerMm - pageY(i))
        }
        override fun toView(c: Placed, xMm: Double, yMm: Double) = pageScreen(indexOf(c.parent).coerceAtLeast(0), xMm, yMm)
        override var held: Placed?
            get() = layer.held
            set(v) { layer.carry(v) }
        override var selected: Id?
            get() = this@NotebookView.selected
            set(v) { this@NotebookView.selected = v }
        override val loose get() = layer.loose
    }

    private val ripple = PressRipple(this)
    fun startRipple(x: Float, y: Float, ms: Long) = ripple.start(x, y, ms)
    fun stopRipple() = ripple.stop()

    init {
        doc.addListener(docListener)
        live.paperArgb = binding.paperArgb
    }

    fun style(id: Id): BrushStyle = styles.getOrPut(id) { reader.style(id) ?: error("missing brush style $id") }

    // ---- Pages ----

    val paged: Boolean get() = binding.paged
    private val pageW: Double get() = binding.widthMm ?: 0.0
    private val pageH: Double get() = binding.heightMm ?: 0.0

    /** A page's paper in its own millimetres, or null when it has no edges. */
    private val paperOf: MmRect? = binding.let { b ->
        if (b.widthMm == null && b.heightMm == null) null
        else MmRect(if (b.widthMm == null) -INF else 0.0, if (b.heightMm == null) -INF else 0.0, b.widthMm ?: INF, b.heightMm ?: INF)
    }

    /** Spread x of every page's left edge (pages are one column). */
    val pageX: Double get() = 0.0
    private val edgeArgb = CoverPeek.edge(binding.pageEdges, binding.edgeArgb)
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

    /** All of page [i], in its own millimetres (an endless side reaches as far as a page can). */
    fun areaOf(i: Int): MmRect = pageRect(i).offset(-pageX, -pageY(i))

    /** The part of page [i] on screen below the controls, in its own millimetres. */
    fun seenOf(i: Int): MmRect {
        val k = pxPerMm.toDouble(); val x = ox - pageX; val y = oy - pageY(i)
        return MmRect(x, y + chromeTopPx / k, x + width / k, y + height / k)
    }

    /**
     * Glides up just enough that something from [topMm] to [bottomMm] on page [i] shows with room to
     * write under it, never so far that its top goes under the controls. Stays still if it already does.
     */
    fun makeRoom(i: Int, topMm: Double, bottomMm: Double) {
        if (i !in pages.indices || pxPerMm <= 0f) return
        val seen = seenOf(i)
        val dy = minOf(bottomMm + ROOM_MM - seen.maxY, topMm - GAP_MM - seen.minY)
        if (dy <= 0.0) return
        stopFling()
        if (!ValueAnimator.areAnimatorsEnabled()) { oy += dy; clamp(); invalidate(); onCameraChanged?.invoke(); return }
        val from = oy
        glide = ValueAnimator.ofFloat(0f, 1f).apply {
            duration = 320; interpolator = DecelerateInterpolator(1.6f)
            addUpdateListener { oy = from + dy * (it.animatedValue as Float); clamp(); invalidate(); onCameraChanged?.invoke() }
            start()
        }
    }

    /** The page furthest down that is on screen at all. */
    val lastInView: Id? get() = if (pxPerMm <= 0f || !paged) null else pages.getOrNull(pageIndexAt(oy + height / pxPerMm - GAP_MM / 2))?.id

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

    /** How far the view may go sideways: over the pages, and as far as what hangs off them near the screen reaches (OBJECT-27). */
    private fun sideways(w: Double, viewW: Double): Pair<Double, Double> {
        // A page narrower than the screen stays centred; a wider one pans edge to edge.
        val fits = w + 2 * SIDE_MM <= viewW
        val lo = if (fits) (w - viewW) / 2 else -SIDE_MM; val hi = if (fits) lo else w + SIDE_MM - viewW
        val h = height / pxPerMm / 2.0
        val near = MmRect(-INF, oy - h, INF, oy + 3 * h)
        val areas = pagesNear(near).flatMap { i -> layer.hangingAreas(pages[i].id, near.offset(-pageX, -pageY(i))).map { it.offset(pageX, 0.0) } }
        return Overhang.pan(lo, hi, areas, viewW)
    }

    /** The pages in [area] of the spread, and those with something hanging into it. */
    private fun pagesNear(area: MmRect): List<Int> {
        if (pages.isEmpty()) return emptyList()
        if (!paged) return listOf(0)
        val seen = pageIndexAt(area.minY)..pageIndexAt(area.maxY)
        return (seen + pagesHanging().filter { i -> i !in seen && layer.hangingAreas(pages[i].id, area.offset(-pageX, -pageY(i))).isNotEmpty() }).sorted()
    }

    /** Keeps the pages in view. Moving on from [was], it never springs back from where it had been panned to. */
    private fun clamp(was: Double? = null) {
        if (pxPerMm <= 0f || width <= 0) return
        val viewW = width / pxPerMm.toDouble(); val viewH = height / pxPerMm.toDouble()
        val w = if (paged) pageW else binding.widthMm
        if (w != null) {
            val (lo, hi) = sideways(w, viewW)
            ox = ox.coerceIn(min(lo, was ?: lo), max(hi, was ?: hi))
        }
        val h = contentHeight()
        if (h != null) {
            val top = -(chromeTopPx / pxPerMm + viewH * 0.3)
            oy = oy.coerceIn(min(top, h - viewH * 0.5), max(top, h - viewH * 0.5))
        }
    }

    fun panBy(dxPx: Float, dyPx: Float) {
        val was = ox
        ox -= dxPx / pxPerMm; oy -= dyPx / pxPerMm
        clamp(was); invalidate(); onCameraChanged?.invoke()
    }

    fun zoomBy(factor: Float, fx: Float, fy: Float) {
        val maxZoom = TileGrid.pxPerMm(TileGrid.MAX_LEVEL).toFloat()
        val next = (pxPerMm * factor).coerceIn(minZoom(), maxZoom)
        val mx = ox + fx / pxPerMm; val my = oy + fy / pxPerMm
        pxPerMm = next
        ox = mx - fx / pxPerMm; oy = my - fy / pxPerMm
        gestureLevel?.let { g -> val t = TileGrid.levelFor(pxPerMm.toDouble()); if (abs(t - g) > 1) gestureLevel = t }
        clamp(); invalidate(); onCameraChanged?.invoke()
    }

    fun fling(vx: Float, vy: Float) {
        val s = pxPerMm
        val viewW = width / s.toDouble()
        val w = if (paged) pageW else binding.widthMm
        val (lo, hi) = if (w == null) 0.0 to 0.0 else sideways(w, viewW).let { (a, b) -> min(a, ox) to max(b, ox) }
        val canX = w == null || hi > lo
        val minX = if (w == null) Int.MIN_VALUE / 2 else (lo * s).toInt()
        val maxX = if (w == null) Int.MAX_VALUE / 2 else (hi * s).toInt().coerceAtLeast(minX)
        val h = contentHeight()
        val minY = if (h == null) Int.MIN_VALUE / 2 else (-(chromeTopPx + height * 0.3)).toInt()
        val maxY = if (h == null) Int.MAX_VALUE / 2 else (h * s - height * 0.5).toInt().coerceAtLeast(minY)
        scroller.fling((ox * s).toInt(), (oy * s).toInt(), if (canX) -vx.toInt() else 0, -vy.toInt(),
            if (canX) minX else (ox * s).toInt(), if (canX) maxX else (ox * s).toInt(), minY, maxY)
        postInvalidateOnAnimation()
    }

    private var aheadOf: Any? = null

    /** Keeps the coarsest stand-ins of the pages (or stretch of canvas) round the screen ready for a fling. */
    private fun standInsAhead(view: MmRect) {
        val here = if (paged) pageIndexAt((view.minY + view.maxY) / 2) else 0
        val s = TileGrid.mmSize(TilePlan.FLOOR_LEVEL)
        val sig: Any = if (paged) here to pages else listOf(floor(view.minX / s), floor(view.maxX / s), floor(view.minY / s), floor(view.maxY / s))
        if (sig == aheadOf) return
        aheadOf = sig
        tiles.ahead(if (!paged) TilePlan.around(pages[0].id, view, pageRect(0), AHEAD_MM)
            else (0..AHEAD_PAGES).flatMap { d -> if (d == 0) listOf(here) else listOf(here + d, here - d) }.mapNotNull(pages::getOrNull)
                .flatMap { p -> TileGrid.covering(p.id, layer.reachOf(p.id, MmRect(0.0, 0.0, pageW - 0.01, pageH - 0.01), EVERYWHERE), TilePlan.FLOOR_LEVEL) })
    }

    /** While flinging, the area the screen sweeps until it stops (mm), so tiles are asked for ahead (PERF-06). */
    private fun flingPath(): MmRect? {
        if (scroller.isFinished) return null
        val k = pxPerMm.toDouble()
        val fx = scroller.finalX / k; val fy = scroller.finalY / k
        return MmRect(min(ox, fx), min(oy, fy), max(ox, fx) + width / k, max(oy, fy) + height / k)
    }

    fun stopFling() { scroller.forceFinished(true); glide?.cancel() }

    private var glide: ValueAnimator? = null

    /** Glides (UX-05) so page [i]'s top sits just under the chrome; instant with reduced motion. */
    fun showPage(i: Int, animate: Boolean = true, atMm: Pair<Double, Double>? = null) {
        if (i !in pages.indices || (!paged && atMm == null)) return
        stopFling()
        // [atMm]: a point on the page (a clipping reached by its backlink) shown a third of the way down.
        if (atMm != null && pxPerMm > 0f) {
            val w = width / pxPerMm.toDouble()
            if (!paged || (binding.widthMm ?: 0.0) + 2 * SIDE_MM > w) ox = pageX + atMm.first - w / 2
        }
        val target = if (atMm != null) pageY(i) + atMm.second - (chromeTopPx + (height - chromeTopPx) / 3f) / pxPerMm
            else pageY(i) - chromeTopPx / pxPerMm - 4.0
        if (!animate || !ValueAnimator.areAnimatorsEnabled()) { oy = target; clamp(); invalidate(); onCameraChanged?.invoke(); return }
        val from = oy
        glide = ValueAnimator.ofFloat(0f, 1f).apply {
            duration = 320; interpolator = DecelerateInterpolator(1.6f)
            addUpdateListener { oy = from + (target - from) * (it.animatedValue as Float); clamp(); invalidate(); onCameraChanged?.invoke() }
            start()
        }
    }

    /**
     * Glides so [area] on page [i] sits a little below the chrome, horizontally in view (NOTE-09
     * contents jump; works on a continuous canvas too). Instant with reduced motion.
     */
    fun showArea(i: Int, area: MmRect) {
        if (i !in pages.indices || pxPerMm <= 0f) return
        stopFling()
        val viewW = width / pxPerMm.toDouble()
        val ty = pageY(i) + area.minY - chromeTopPx / pxPerMm - 12.0
        val wantX = pageX + area.minX - 12.0
        val tx = if (wantX < ox || pageX + area.maxX > ox + viewW) wantX else ox
        val fx = ox; val fy = oy
        if (!ValueAnimator.areAnimatorsEnabled()) { ox = tx; oy = ty; clamp(); invalidate(); onCameraChanged?.invoke(); return }
        glide?.cancel()
        glide = ValueAnimator.ofFloat(0f, 1f).apply {
            duration = 360; interpolator = DecelerateInterpolator(1.6f)
            addUpdateListener { val t = it.animatedValue as Float; ox = fx + (tx - fx) * t; oy = fy + (ty - fy) * t; clamp(); invalidate(); onCameraChanged?.invoke() }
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
            val was = ox
            ox = scroller.currX / pxPerMm.toDouble(); oy = scroller.currY / pxPerMm.toDouble()
            clamp(was); onCameraChanged?.invoke()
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

    /** The colour at screen point ([sx], [sy]): the paper, or the desk around the pages. */
    fun paperAt(sx: Float, sy: Float): Int {
        if (pages.isEmpty() || pxPerMm <= 0f) return Ui.DESK
        val x = ox + sx / pxPerMm; val y = oy + sy / pxPerMm
        val r = pageRect(if (paged) pageIndexAt(y) else 0)
        return if (x >= r.minX && x <= r.maxX && y >= r.minY && y <= r.maxY) binding.paperArgb or 0xFF000000.toInt() else Ui.DESK
    }

    /** Each draw, for what follows the picture on screen (screen readers). */
    var onDrawn: (() -> Unit)? = null

    /** Page [i]'s box in view pixels, clipped near the view (an endless page has no far edges). */
    internal fun pageBox(i: Int): RectF {
        val r = pageRect(i); val k = pxPerMm.toDouble()
        fun near(v: Double, max: Int) = v.coerceIn(-10.0, max + 10.0).toFloat()
        return RectF(near((r.minX - ox) * k, width), near((r.minY - oy) * k, height), near((r.maxX - ox) * k, width), near((r.maxY - oy) * k, height))
    }

    override fun onDraw(canvas: Canvas) {
        onDrawn?.invoke()
        val t0 = System.nanoTime()
        canvas.drawColor(Ui.DESK)
        val k = pxPerMm
        if (pages.isEmpty() || k <= 0f) return
        if (oy != lastOy) { dirY = if (oy > lastOy) 1 else -1; lastOy = oy }
        val level = gestureLevel ?: TileGrid.levelFor(k.toDouble())
        val view = MmRect(ox, oy, ox + width / k, oy + height / k)
        val path = flingPath()
        standInsAhead(view)
        painter.beginFrame()
        clipPainter?.beginFrame()
        var missing = 0; var blank = 0
        paperPaint.color = binding.paperArgb or 0xFF000000.toInt()
        numberPaint.color = NotebookArt.numberArgb(binding)
        numberPaint.textSize = (NotebookArt.NUMBER_SIZE_MM.toFloat() * k).coerceIn(9f, 40f)
        val shown = pagesNear(view)
        val coveredOn = HashMap<Int, List<Pair<MmRect, Long>>>()
        for (i in shown) {
            val r = pageRect(i)
            val vis = MmRect(max(r.minX, view.minX), max(r.minY, view.minY), min(r.maxX, view.maxX), min(r.maxY, view.maxY))
            val s = pages[i]
            // What the page takes up with everything hanging off it into view (OBJECT-27).
            val px = if (paged) r.minX else 0.0; val py = if (paged) r.minY else 0.0
            val bounds = r.offset(-px, -py); val here = view.offset(-px, -py)
            val reach = layer.reachOf(s.id, bounds, here)
            val local = MmRect(max(reach.minX, here.minX), max(reach.minY, here.minY), min(reach.maxX, here.maxX), min(reach.maxY, here.maxY))
            if (local.isEmpty) continue
            fun drawTiles() {
                painter.draw(canvas, s.id, layer.reachOf(s.id, bounds, here.outset(2 * view.height)), local, level, k, ox - px, oy - py, dirY, frame,
                    path?.let { MmRect(it.minX - px, it.minY - py, it.maxX - px, it.maxY - py) })
                missing += frame.missing; blank += frame.blank
                coveredOn[i] = ArrayList(frame.covered)
            }
            // The page itself is off screen: only what hangs off it is wanted, drawn below.
            if (vis.isEmpty) { canvas.save(); canvas.clipRect(0, 0, 0, 0); drawTiles(); canvas.restore(); continue }
            page.set(((max(r.minX, view.minX - 1) - ox) * k).toFloat(), ((max(r.minY, view.minY - 1) - oy) * k).toFloat(),
                ((min(r.maxX, view.maxX + 1) - ox) * k).toFloat(), ((min(r.maxY, view.maxY + 1) - oy) * k).toFloat())
            if (paged || binding.widthMm != null || binding.heightMm != null) {
                // A sheet of paper on the desk, with a soft shadow, and the cover and page edges peeking out as a Bible's do.
                canvas.drawRect(page.left + 3f, page.top + 4f, page.right + 3f, page.bottom + 4f, shadowPaint)
                CoverPeek.draw(canvas, page, k, binding.coverArgb or 0xFF000000.toInt(), edgeArgb, coverPaint)
            }
            canvas.drawRect(page, paperPaint)
            canvas.save()
            canvas.clipRect(page)
            drawTiles()
            val covered = coveredOn.getValue(i)
            layer.drawExtras(canvas, s.id, k, ox - px, oy - py, covered)
            live.draw(canvas, s.id, k, ox - px, oy - py, covered)
            // Wet ink begun on the page above or below that has run onto this one.
            if (paged) for (j in intArrayOf(i - 1, i + 1)) if (j in pages.indices) live.drawWet(canvas, pages[j].id, k, ox - pageX, oy - pageY(j))
            drawFloating(canvas, i, k, px, py)
            canvas.restore()
            if (numberShows(i)) {
                // Small page numbers at the outer foot of each sheet (paged look, CREATE-08).
                canvas.drawText((i + 1).toString(), ((r.minX + pageW / 2 - ox) * k).toFloat(), ((r.maxY - NotebookArt.NUMBER_FOOT_MM - oy) * k).toFloat(), numberPaint)
            }
        }
        // What hangs off a page lies over the pages beside it, an earlier page's on top as [NotebookInput] has it.
        for (i in shown.asReversed()) {
            val px = if (paged) pageX else 0.0; val py = if (paged) pageY(i) else 0.0
            layer.drawHanging(canvas, pages[i].id, k, ox - px, oy - py, view.offset(-px, -py), coveredOn[i] ?: continue, { painter.again(canvas, pages[i].id, it, level, k, ox - px, oy - py) }) {
                for (j in i - 1..i + 1) if (j in pages.indices) live.drawWet(canvas, pages[j].id, k, ox - px, oy - (if (paged) pageY(j) else 0.0))
            }
        }
        layer.drawHeld(canvas, k)
        if (ripple.draw(canvas, binding.night)) postInvalidateOnAnimation()
        eraser?.let { (x, y, r) -> canvas.drawCircle(x, y, r, cursorPaint) }
        stats.frame((System.nanoTime() - t0) / 1e6, missing, blank)
        if (missing > 0 || tiles.busy > 0 || painter.animating || clipPainter?.behind == true) postInvalidateOnAnimation()
        onFrame?.invoke()
    }

    private val floatRenderer by lazy { TileRenderer(meshes) }
    private val draftPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE; color = HeadingArt.frameColour(binding) or 0xFF000000.toInt()
        pathEffect = DashPathEffect(floatArrayOf(12f, 8f), 0f)
    }
    private val liftPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = 0x22000000 }

    /** The held or settling heading and the stencil's draft area, over page [i]. */
    private fun drawFloating(canvas: Canvas, i: Int, k: Float, px: Double, py: Double) {
        fun place(r: MmRect) = RectF(((r.minX + px - ox) * k).toFloat(), ((r.minY + py - oy) * k).toFloat(), ((r.maxX + px - ox) * k).toFloat(), ((r.maxY + py - oy) * k).toFloat())
        draft?.takeIf { it.first == i }?.let { (_, r) -> draftPaint.strokeWidth = Ui.dp(context, 1.5f); canvas.drawRect(place(r), draftPaint) }
        val h = held; val hr = heldRect
        if (h != null && hr != null && pages.getOrNull(i)?.id == h.page) {
            val at = place(hr)
            // Lifted a little: a soft shadow under it (UX-05).
            canvas.drawRoundRect(at.left + 4f, at.top + 6f, at.right + 4f, at.bottom + 6f, 6f, 6f, liftPaint)
            drawHeading(canvas, h, hr, k, px, py)
        }
        val st = settling
        if (st != null && st.second == i) {
            if (tiles.showsSince(st.first.page, st.first.rect, st.third)) { settling = null; return }
            drawHeading(canvas, st.first, st.first.rect, k, px, py)
            postInvalidateOnAnimation()
        }
    }

    /**
     * A heading floating over the page at [at]: a slip of the page's own paper (ruled where the
     * page is, so it lines up when dropped) covering what is under it, its frame, and its title.
     */
    private fun drawHeading(canvas: Canvas, h: Heading, at: MmRect, k: Float, px: Double, py: Double) {
        canvas.save()
        canvas.translate(((px - ox) * k).toFloat(), ((py - oy) * k).toFloat())
        canvas.scale(k, k)
        val moved = h.placed(at.minX, at.minY, at.width, at.height)
        floatRenderer.draw(canvas, at, k.toDouble(), TileContent(HeadingArt(art, binding, listOf(moved), cover = true), emptyList()))
        canvas.translate(at.minX.toFloat(), at.minY.toFloat())
        floatRenderer.draw(canvas, MmRect(0.0, 0.0, h.widthMm, h.heightMm), k.toDouble(), TileContent(null, floatingInk, paperArgb = binding.paperArgb))
        canvas.restore()
    }

    fun release() {
        doc.removeListener(docListener)
        glide?.cancel(); painter.dropSnaps(); tiles.shutdown(); live.release(); clipPainter?.release()
    }

    /** Draws nothing: a heading floating over the page shows the page's own paper. */
    private object NoPaper : SurfaceArt {
        override fun drawPaper(canvas: Canvas, local: MmRect, pxPerMm: Double) {}
    }

    companion object {
        /** Onto [h]'s page: the same stroke data, placed where the heading lies. */
        fun onPage(p: InkPortion, h: Heading) =
            InkPortion(p.id, p.mark, h.page, MmPoint(p.origin.x + h.xMm, p.origin.y + h.yMm), p.bounds.offset(h.xMm, h.yMm), p.points)

        /** Gap between paged sheets, and desk left either side of a page at the starting zoom. */
        const val GAP_MM = 8.0
        /** How far round the screen stand-ins are kept ready, as far as their budget goes. */
        const val AHEAD_PAGES = 60
        const val AHEAD_MM = 4000.0
        const val SIDE_MM = 6.0
        /** Paper kept in view under a clipping that just lay down, to write on. */
        const val ROOM_MM = 25.0
        private const val INF = 1e7
        private val EVERYWHERE = MmRect(-INF, -INF, INF, INF)
    }
}
