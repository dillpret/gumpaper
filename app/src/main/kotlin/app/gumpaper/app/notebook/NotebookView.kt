package app.gumpaper.app.notebook

import android.content.Context
import android.graphics.Canvas
import android.graphics.DashPathEffect
import android.graphics.Matrix
import android.graphics.Paint
import android.graphics.RectF
import app.gumpaper.app.clip.ClipPainter
import app.gumpaper.app.pictures.ObjectArt
import app.gumpaper.app.surface.CoverPeek
import app.gumpaper.app.surface.PaperView
import app.gumpaper.app.surface.TilePainter
import app.gumpaper.app.surface.TouchRule
import app.gumpaper.app.ui.Ui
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
import app.gumpaper.core.tiles.TileKey
import app.gumpaper.core.tiles.TilePlan
import app.gumpaper.ink.PaperEdge
import app.gumpaper.ink.Strokes
import app.gumpaper.ink.SurfaceArt
import app.gumpaper.ink.TileCache.Change
import app.gumpaper.ink.TileContent
import app.gumpaper.ink.TileRenderer
import app.gumpaper.store.Document
import app.gumpaper.store.NotebookShelf
import app.gumpaper.store.Store
import app.gumpaper.text.layout.NotebookBinding
import kotlin.math.abs
import kotlin.math.floor
import kotlin.math.max
import kotlin.math.min

/**
 * An extra notebook, full screen (NOTE-02), on the same [PaperView] as the Bible, so writing,
 * panning, pinching, stand-ins and fade-in behave the same in both.
 *
 * Its pages are separate sheets one under another with a small gap and shadow, scrolling
 * continuously from page to page (NOTE-03), or shown one at a time ([turned], NOTE-11), as endless
 * ones always are (NOTE-12). The camera is in "spread" millimetres: page i's top-left sits at
 * ([pageX], [pageY] (i)); [ox], [oy] is the spread point at the view's top-left. Shown one at a
 * time, every page has its top-left at the same point and only page [at] is there.
 */
class NotebookView(
    context: Context,
    budget: CacheBudget,
    meshes: Strokes.MeshCache,
    reader: Store,
    doc: Document,
    val binding: NotebookBinding,
    standIns: CacheBudget = budget,
) : PaperView(context, budget, meshes, reader, doc, standIns) {
    /** Every page shown, in order (the waiting blank page last). */
    var pages: List<Surface> = emptyList()
        private set
    private var tops = DoubleArray(0)

    /** Screen pixels from the top covered by the satchel and controls. */
    var chromeTopPx = 0f
        set(v) { if (field != v) { field = v; if (startPending && width > 0) fitIfNeeded() } }

    private val art = NotebookArt(binding)
    @Volatile private var known: Set<Id> = emptySet()
    override fun content(key: TileKey, region: MmRect): TileContent? = if (key.surface in known) pageContent(key.surface, region) else null

    private val ink = binding.ink
    override fun inkOn(surface: Id) = ink.takeIf { surface in known || surface in headingById }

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
        return pageContent(page, art, binding, region, heads, layer.art(page, region, preview, lifted), layer.reach(page, region), outline, PaperEdge(paperOf, behindArgb)) { id, r ->
            doc.inkIn(id, r, withPreview = preview).map { it.portion to styleOn(id, it.style) }
        }
    }

    /** [h]'s title ink, in its own millimetres (floating, and contents miniatures). */
    fun headingInk(h: Heading, preview: Boolean = true): List<Pair<InkPortion, BrushStyle>> =
        doc.inkIn(h.id, NotebookShelf.EVERYWHERE, withPreview = preview).map { it.portion to styleOn(h.id, it.style) }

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

    override fun paperOn(surface: Id): MmRect = paperOf
    override fun standInArea(surface: Id): MmRect? = if (finite) super.standInArea(surface) else null

    private val frame = TilePainter.Frame()
    private var dirY = 0
    private var lastOy = 0.0

    override fun inkChanged(s: Id, r: MmRect, how: Change) {
        // A heading's title is drawn by its page's tiles.
        val h = headingById[s] ?: return super.inkChanged(s, r, how)
        paperChanged(h.page, r.offset(h.xMm, h.yMm), how)
        invalidate()
    }

    // ---- What lies on the pages: clippings (WU-23), photos, stickers, notes and scraps (WU-26) ----

    override fun onScreen(surface: Id, xMm: Double, yMm: Double): Pair<Float, Float>? = indexOf(surface).takeIf { it >= 0 && shows(it) }?.let { pageScreen(it, xMm, yMm) }
    override fun onPaper(surface: Id, x: Float, y: Float) = onPage(indexOf(surface).coerceAtLeast(0), x, y)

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
        if (binding.heightMm == null || !binding.pageNumbers) return false
        val x = NotebookArt.numberX(binding); val y = areaOf(i).height - NotebookArt.NUMBER_FOOT_MM - NotebookArt.NUMBER_SIZE_MM / 3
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

    override fun lyingAt(x: Float, y: Float): List<Placed> {
        hangingAt(x, y)?.let { i -> val (px, py) = onPage(i, x, y); return layer.at(pages[i].id, px, py) }
        val at = pageAt(x, y) ?: nearestPage(x, y) ?: return emptyList()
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
    private fun pagesHanging(): List<Int> = lying.keys.filter { layer.hanging(it).isNotEmpty() }.map(::indexOf).filter { it >= 0 && shows(it) }.sorted()

    /**
     * The page [p] lies on where it is now, and [p] on that page: the one under its middle, else the
     * one most of it is on, with enough of it on the paper to hold (OBJECT-27). Null when it is
     * beside every page.
     */
    fun restingPlace(p: Placed): Pair<Int, Placed>? {
        val i0 = indexOf(p.parent).takeIf { it >= 0 } ?: return null
        val paper = paperOf
        if (turned) return Overhang.settled(p, paper)?.let { i0 to it }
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

    init { live.paperArgb = binding.paperArgb; layer.paperArgb = binding.paperArgb }

    // ---- Pages ----

    /** Pages are shown one at a time (NOTE-11). Changing it keeps the page and the place on it. */
    var turned: Boolean = binding.turned
        set(v) {
            if (field == v) return
            val here = place()
            field = v
            layPages()
            restore(here)
        }
    /** The page shown while they are [turned]. */
    private var at = 0
    /** Where each page was left while they are [turned]: its top left corner of the screen, in its millimetres. */
    private val left = HashMap<Id, MmPoint>()
    /** Whether page [i] can be on screen now: all can, or only the one turned to. */
    fun shows(i: Int): Boolean = !turned || i == at
    private val finite: Boolean get() = binding.widthMm != null && binding.heightMm != null
    private val pageW: Double get() = binding.widthMm ?: 0.0
    private val pageH: Double get() = binding.heightMm ?: 0.0

    /** A page's paper in its own millimetres. */
    private val paperOf: MmRect = binding.paperArea

    /** Spread x of every page's left edge (pages are one column). */
    val pageX: Double get() = 0.0
    fun pageY(i: Int): Double = tops.getOrElse(i) { 0.0 }

    /** Sets the pages shown; keeps the camera on the same spread point, and on the same page when they are [turned]. */
    fun setPages(list: List<Surface>) {
        val removed = pages.map { it.id }.toSet() - list.map { it.id }.toSet()
        // On the blank page after the last one the reader stays where a page comes back by Redo, instead of moving on with the blank one.
        val was = pages.getOrNull(at)?.id?.takeIf { at < pages.lastIndex || list.size <= pages.size }
        pages = list
        known = list.mapTo(HashSet()) { it.id }
        layPages()
        val now = if (was == null) at else indexOf(was)
        at = (if (now >= 0) now else at).coerceIn(0, max(0, list.lastIndex))
        // The page turned to is gone: the one in its place, from its top.
        if (now < 0 && turned && pxPerMm > 0f) toTop()
        removed.forEach { tiles.invalidateSurface(it); painter.dropSnap(it); left.remove(it) }
        if (width > 0) { fitIfNeeded(); clamp() }
        invalidate()
        onCameraChanged?.invoke()
    }

    private fun layPages() { tops = DoubleArray(pages.size) { i -> if (turned) 0.0 else i * (pageH + GAP_MM) } }

    /** Page index under spread y; the page turned to when they are shown one at a time. */
    fun pageIndexAt(yMm: Double): Int {
        if (pages.isEmpty()) return 0
        if (turned) return at
        return ((yMm + GAP_MM / 2) / (pageH + GAP_MM)).toInt().coerceIn(0, pages.lastIndex)
    }

    /** The page at screen point ([sx], [sy]) and the point in its own millimetres, or null off paper. */
    fun pageAt(sx: Float, sy: Float): Triple<Int, Double, Double>? {
        val x = ox + sx / pxPerMm; val y = oy + sy / pxPerMm
        if (pages.isEmpty()) return null
        val i = pageIndexAt(y)
        val lx = x - pageX; val ly = y - pageY(i)
        return if (paperOf.contains(lx, ly)) Triple(i, lx, ly) else null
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
        turnTo(i)
        val seen = seenOf(i)
        val dy = minOf(bottomMm + ROOM_MM - seen.maxY, topMm - GAP_MM - seen.minY)
        if (dy <= 0.0) return
        glideCamera(null, oy + dy)
    }

    /** The page furthest down that is on screen at all. */
    val lastInView: Id? get() = if (pxPerMm <= 0f) null else pages.getOrNull(pageIndexAt(oy + height / pxPerMm - GAP_MM / 2))?.id

    /** The page a reader is mostly looking at: the one under the middle of the screen. */
    val currentPage: Int get() = if (pxPerMm <= 0f && !turned) 0 else pageIndexAt(oy + (chromeTopPx + (height - chromeTopPx) / 2) / pxPerMm)

    /** A page's area in spread mm. */
    private fun pageRect(i: Int): MmRect = paperOf.offset(pageX, pageY(i))

    // ---- Camera ----

    private var startPending = true

    /** Where the reader is: the page mostly looked at, and the camera on it. */
    fun place() = NotebookPlace(pages.getOrNull(currentPage)?.id, ox, oy - pageY(currentPage), pxPerMm)

    /** Goes back to a remembered [place] (NAV-02), else fits on first layout. */
    fun restore(place: NotebookPlace?) {
        if (place == null || place.zoom <= 0f) { startPending = true; if (width > 0) fitIfNeeded(); return }
        startPending = false
        val i = place.page?.let(::indexOf) ?: 0
        pxPerMm = place.zoom; ox = place.x
        at = if (turned) max(i, 0) else 0
        // Its page may be gone: the first one from its top then.
        if (i >= 0) oy = pageY(i) + place.y else toTop()
        moved()
    }

    /** Shows page [i] instead of the one there, where it was left or else from its top. False when it is there, or all of them are. */
    private fun turnTo(i: Int): Boolean {
        if (!turned || i == at || i !in pages.indices) return false
        super.stopFling()
        val fromX = ox; val fromY = oy; val was = at
        pages.getOrNull(at)?.let { left[it.id] = MmPoint(ox, oy) }
        goTo(i)
        if (abs(i - was) == 1 && pxPerMm > 0f) slide.turned(was, i - was) else slide.settle()
        // Something still in the hand comes along, where it is on the screen.
        pending?.let { p -> pending = p.withSurface(p.surface.copy(parent = pages[i].id)).placedAt(xMm = p.xMm + ox - fromX, yMm = p.yMm + oy - fromY) as PlacedObject }
        moved()
        return true
    }

    private fun goTo(i: Int) { at = i; left[pages[i].id]?.let { ox = it.x; oy = it.y } ?: toTop() }

    // ---- Turning by finger, and sliding in (NOTE-11) ----

    private val pull = EdgePull()
    internal val slide = PageSlide(this, object : PageSlide.Book {
        override val at get() = this@NotebookView.at
        override val count get() = pages.size
        override fun turnTo(i: Int) { this@NotebookView.turnTo(i) }
        override fun draw(canvas: Canvas, i: Int) {
            if (i == at) { drawPages(canvas); return }
            val here = at; val x = ox; val y = oy
            goTo(i); clamp(); drawPages(canvas)
            this@NotebookView.at = here; ox = x; oy = y
        }
    })

    override fun stopFling() { super.stopFling(); slide.settle(); pull.lands() }
    override fun pinchBegins() { super.pinchBegins(); pull.pinches(); slide.settle() }
    override fun dragged(dx: Float, dy: Float, went: Float) {
        if (turned) pull.left(dx, dy, went, TouchRule.slop(context)).let { if (it != 0f) slide.pull(it) }
    }
    override fun letGo(vx: Float): Boolean = slide.letGo(vx)

    /** The page's top just below the controls; an endless width from its left edge. */
    private fun toTop() {
        if (binding.widthMm == null) ox = -SIDE_MM
        oy = -(chromeTopPx / pxPerMm + 4.0)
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
        return min(fitW, actualPxPerMm * 1.25f).coerceAtLeast(minZoom)
    }

    override val minZoom: Float get() {
        val pageFit = if (pageW > 0) (width / pageW).toFloat() * 0.3f else 0f
        return max(TileGrid.pxPerMm(TileGrid.MIN_LEVEL).toFloat() * 0.5f, min(pageFit, actualPxPerMm * 0.25f))
    }

    private fun fitIfNeeded() {
        if (!startPending || width <= 0) return
        startPending = false
        pxPerMm = fitZoom()
        // Centred sideways when the page fits; the first page's top just below the chrome.
        ox = (pageW - width / pxPerMm) / 2
        toTop()
        moved()
    }

    private fun contentHeight(): Double = (if (pages.isNotEmpty()) pageY(pages.lastIndex) else 0.0) + paperOf.height

    /** How far the view may go sideways: over the pages, and as far as what hangs off them near the screen reaches (OBJECT-27). */
    private fun sideways(viewW: Double): Pair<Double, Double> {
        val w = paperOf.width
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
        if (turned) return listOf(at)
        val seen = pageIndexAt(area.minY)..pageIndexAt(area.maxY)
        return (seen + pagesHanging().filter { i -> i !in seen && layer.hangingAreas(pages[i].id, area.offset(-pageX, -pageY(i))).isNotEmpty() }).sorted()
    }

    override fun clamp(was: Double?) {
        if (pxPerMm <= 0f || width <= 0) return
        val viewW = width / pxPerMm.toDouble(); val viewH = height / pxPerMm.toDouble()
        val (lo, hi) = sideways(viewW)
        ox = ox.coerceIn(min(lo, was ?: lo), max(hi, was ?: hi))
        val h = contentHeight(); val top = -(chromeTopPx / pxPerMm + viewH * 0.3)
        oy = oy.coerceIn(min(top, h - viewH * 0.5), max(top, h - viewH * 0.5))
    }

    override fun flingRange(): FlingRange {
        val s = pxPerMm
        val across = sideways(width / s.toDouble()).let { (a, b) ->
            val lo = min(a, ox); val hi = max(b, ox)
            if (hi > lo) (lo * s).toInt()..(hi * s).coerceAtMost(FAR_PX).toInt().coerceAtLeast((lo * s).toInt()) else null
        }
        val top = (-(chromeTopPx + height * 0.3)).toInt()
        return FlingRange(across, top..(contentHeight() * s - height * 0.5).coerceAtMost(FAR_PX).toInt().coerceAtLeast(top))
    }

    private var aheadOf: Any? = null

    /** Keeps the coarsest stand-ins of the pages (or stretch of canvas) round the screen ready for a fling. */
    private fun standInsAhead(view: MmRect) {
        val here = pageIndexAt((view.minY + view.maxY) / 2)
        val s = TileGrid.mmSize(TilePlan.FLOOR_LEVEL)
        val near = Triple(here, pages, if (finite) null else listOf(floor(view.minX / s), floor(view.maxX / s), floor(view.minY / s), floor(view.maxY / s)))
        if (near == aheadOf) return
        aheadOf = near
        val beside = (0..AHEAD_PAGES).flatMap { d -> if (d == 0) listOf(here) else listOf(here + d, here - d) }.filter { it in pages.indices }
        tiles.ahead(
            if (finite) beside.flatMap { i -> TileGrid.covering(pages[i].id, layer.reachOf(pages[i].id, MmRect(0.0, 0.0, pageW - 0.01, pageH - 0.01), EVERYWHERE), TilePlan.FLOOR_LEVEL) }
            // The stretch of this page round the screen, and what turning to the one after or before it shows first.
            else if (turned) TilePlan.around(pages[here].id, view, paperOf, AHEAD_MM) + beside.filter { it != here && abs(it - here) <= 1 }.flatMap { i ->
                val c = left[pages[i].id] ?: MmPoint(ox, 0.0)
                TilePlan.around(pages[i].id, MmRect(c.x, c.y, c.x + view.width, c.y + view.height), paperOf, 0.0)
            }
            // Pages endless to the right: the stretch of each that is under or over the screen.
            else beside.filter { abs(pageY(it) - view.minY) < AHEAD_MM }.flatMap { i -> TilePlan.around(pages[i].id, view.offset(-pageX, -pageY(i)), paperOf, AHEAD_MM) })
    }

    /** Glides (UX-05) so page [i]'s top sits just under the chrome, instant with reduced motion; or turns to it. */
    fun showPage(i: Int, animate: Boolean = true, atMm: Pair<Double, Double>? = null) {
        if (i !in pages.indices) return
        stopFling()
        turnTo(i)
        if (turned && atMm == null) return
        // [atMm]: a point on the page (a clipping reached by its backlink) shown a third of the way down.
        if (atMm != null && pxPerMm > 0f) {
            val w = width / pxPerMm.toDouble()
            if (paperOf.width + 2 * SIDE_MM > w) ox = pageX + atMm.first - w / 2
        }
        val target = if (atMm != null) pageY(i) + atMm.second - (chromeTopPx + (height - chromeTopPx) / 3f) / pxPerMm
            else pageY(i) - chromeTopPx / pxPerMm - 4.0
        if (!animate) { oy = target; moved(); return }
        glideCamera(null, target)
    }

    /**
     * Glides so [area] on page [i] sits a little below the chrome, horizontally in view (NOTE-09
     * contents jump). Instant with reduced motion, and on another page that is turned to.
     */
    fun showArea(i: Int, area: MmRect) {
        if (i !in pages.indices || pxPerMm <= 0f) return
        stopFling()
        val turning = turnTo(i)
        val viewW = width / pxPerMm.toDouble()
        val ty = pageY(i) + area.minY - chromeTopPx / pxPerMm - 12.0
        val wantX = pageX + area.minX - 12.0
        val tx = if (wantX < ox || pageX + area.maxX > ox + viewW) wantX else ox
        if (turning) { ox = tx; oy = ty; moved() } else glideCamera(tx, ty, ms = 360)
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

    // ---- Drawing ----

    private val shadowPaint = Paint().apply { color = 0x26000000 }
    private val paperPaint = Paint()
    private val numberPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply { textAlign = Paint.Align.CENTER }
    private val coverPaint = Paint(Paint.ANTI_ALIAS_FLAG)
    private val page = RectF()

    /** The colour at screen point ([sx], [sy]): the paper, or the desk around the pages. */
    fun paperAt(sx: Float, sy: Float): Int {
        if (pages.isEmpty() || pxPerMm <= 0f) return Ui.DESK
        val x = ox + sx / pxPerMm; val y = oy + sy / pxPerMm
        val r = pageRect(pageIndexAt(y))
        return if (x >= r.minX && x <= r.maxX && y >= r.minY && y <= r.maxY) binding.paperArgb or 0xFF000000.toInt() else Ui.DESK
    }

    /** Page [i]'s box in view pixels, clipped near the view (an endless page has no far edges). */
    internal fun pageBox(i: Int): RectF {
        val r = pageRect(i); val k = pxPerMm.toDouble()
        fun near(v: Double, max: Int) = v.coerceIn(-10.0, max + 10.0).toFloat()
        return RectF(near((r.minX - ox) * k, width), near((r.minY - oy) * k, height), near((r.maxX - ox) * k, width), near((r.maxY - oy) * k, height))
    }

    override fun onDraw(canvas: Canvas) { onDrawn?.invoke(); slide.draw(canvas) }

    private fun drawPages(canvas: Canvas) {
        val t0 = System.nanoTime()
        canvas.drawColor(Ui.DESK)
        val k = pxPerMm
        if (pages.isEmpty() || k <= 0f) return
        if (oy != lastOy) { dirY = if (oy > lastOy) 1 else -1; lastOy = oy }
        val level = this.level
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
            val px = r.minX; val py = r.minY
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
            // A sheet of paper on the desk, with a soft shadow, and the cover peeking out as a Bible's do.
            canvas.drawRect(page.left + 3f, page.top + 4f, page.right + 3f, page.bottom + 4f, shadowPaint)
            CoverPeek.draw(canvas, page, k, binding.coverArgb or 0xFF000000.toInt(), coverPaint)
            canvas.drawRect(page, paperPaint)
            canvas.save()
            canvas.clipRect(page)
            drawTiles()
            val covered = coveredOn.getValue(i)
            layer.drawExtras(canvas, s.id, k, ox - px, oy - py, covered)
            live.draw(canvas, s.id, k, ox - px, oy - py, covered)
            // Wet ink begun on the page above or below that has run onto this one.
            for (j in intArrayOf(i - 1, i + 1)) if (j in pages.indices && shows(j)) live.drawWet(canvas, pages[j].id, k, ox - pageX, oy - pageY(j))
            drawFloating(canvas, i, k, px, py)
            canvas.restore()
            if (numberShows(i)) {
                // Small page numbers at the outer foot of each sheet (paged look, CREATE-08).
                canvas.drawText((i + 1).toString(), ((r.minX + NotebookArt.numberX(binding) - ox) * k).toFloat(), ((r.maxY - NotebookArt.NUMBER_FOOT_MM - oy) * k).toFloat(), numberPaint)
            }
        }
        // What hangs off a page lies over the pages beside it, an earlier page's on top as [NotebookInput] has it.
        for (i in shown.asReversed()) {
            val px = pageX; val py = pageY(i)
            layer.drawHanging(canvas, pages[i].id, k, ox - px, oy - py, view.offset(-px, -py), coveredOn[i] ?: continue, { painter.again(canvas, pages[i].id, it, level, k, ox - px, oy - py) }) {
                for (j in i - 1..i + 1) if (j in pages.indices && shows(j)) live.drawWet(canvas, pages[j].id, k, ox - px, oy - pageY(j))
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

    override fun release() { super.release(); clipPainter?.release() }

    /** Draws nothing: a heading floating over the page shows the page's own paper. */
    private object NoPaper : SurfaceArt {
        override fun drawPaper(canvas: Canvas, local: MmRect, pxPerMm: Double) {}
    }

    companion object {
        /** Onto [h]'s page: the same stroke data, placed where the heading lies. */
        fun onPage(p: InkPortion, h: Heading) =
            InkPortion(p.id, p.mark, h.page, MmPoint(p.origin.x + h.xMm, p.origin.y + h.yMm), p.bounds.offset(h.xMm, h.yMm), p.points)

        /** Gap between sheets one under another, and desk left either side of a page at the starting zoom. */
        const val GAP_MM = 8.0
        /** How far round the screen stand-ins are kept ready, as far as their budget goes. */
        const val AHEAD_PAGES = 60
        const val AHEAD_MM = 4000.0
        const val SIDE_MM = 6.0
        /** Paper kept in view under a clipping that just lay down, to write on. */
        const val ROOM_MM = 25.0
        private const val INF = 1e7
        /** As far as a fling along an endless side is ever asked to go, in pixels. */
        private const val FAR_PX = Int.MAX_VALUE / 2.0
    }
}
