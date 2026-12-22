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
import app.gumpaper.core.model.Heading
import app.gumpaper.core.model.InkPortion
import app.gumpaper.core.model.Placed
import app.gumpaper.core.model.PlacedObject
import app.gumpaper.store.NotebookShelf
import app.gumpaper.core.model.Surface
import app.gumpaper.core.tiles.TileGrid
import app.gumpaper.ink.Strokes
import app.gumpaper.ink.TileCache
import app.gumpaper.ink.TileContent
import app.gumpaper.ink.TileSource
import app.gumpaper.ink.toPath
import app.gumpaper.store.Document
import app.gumpaper.store.Store
import app.gumpaper.text.layout.NotebookBinding
import java.util.concurrent.ConcurrentHashMap
import kotlin.math.ceil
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
        pageContent(key.surface, key.rect)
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
    fun pageContent(page: Id, region: MmRect, preview: Boolean = true, skip: Id? = held?.id, outline: app.gumpaper.core.model.Outline? = null, lifted: Id? = heldItem?.id): TileContent {
        val lying = lyingArt(page, region, preview, lifted)
        val heads = headingsOn(page).filter { it.id != skip && it.rect.intersects(region) }
        val ink = doc.inkIn(page, region, withPreview = preview).map { it.portion to style(it.style) }
        if (heads.isEmpty()) return TileContent(art, ink, outline, lying = lying)
        val titles = ArrayList<Pair<InkPortion, BrushStyle>>()
        for (h in heads) doc.inkIn(h.id, region.offset(-h.xMm, -h.yMm), withPreview = preview).mapTo(titles) { onPage(it.portion, h) to style(it.style) }
        return TileContent(art, ink, outline, above = TileContent(HeadingArt(art, binding, heads, cover = true), titles), lying = lying)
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
    val tiles = TileCache(budget, source, meshes) { postInvalidateOnAnimation() }
    val painter = app.gumpaper.app.surface.TilePainter(tiles, budget)
    val live = app.gumpaper.app.surface.LiveInk(this, meshes, painter)
    private val frame = app.gumpaper.app.surface.TilePainter.Frame()
    private val scroller = OverScroller(context)
    private var dirY = 0
    private var lastOy = 0.0
    val stats = FrameStats()

    private val docListener = Document.Listener { s, r ->
        post {
            // A heading's title is drawn by its page's tiles.
            val h = headingById[s]
            // So is the ink on anything lying on the page, wherever it is turned to.
            val on = lyingById[s]
            if (h != null) { tiles.invalidate(h.page, r.offset(h.xMm, h.yMm)); painter.dropSnap(h.page) }
            else if (on != null) { tiles.invalidate(on.parent, onParent(on, r)); painter.dropSnap(on.parent); clipPainter?.inkChanged(s); floats.remove(s) }
            else { tiles.invalidate(s, r); painter.dropSnap(s) }
            invalidate()
        }
    }

    // ---- What lies on the pages: clippings (WU-23), photos, stickers, notes and scraps (WU-26) ----

    /** Draws a held clipping; set by the notebook mode. */
    var clipPainter: app.gumpaper.app.study.ClipPainter? = null
    /** Draws placed objects; set by the notebook mode, with the bag their pictures are kept in. */
    var objectArt: app.gumpaper.app.pictures.ObjectArt? = null
    var bag: Id? = null

    /** Everything lying on each page, lowest first (OBJECT-09). Read by tile threads. */
    @Volatile var lying: Map<Id, List<Placed>> = emptyMap()
        private set
    @Volatile private var lyingById: Map<Id, Placed> = emptyMap()

    fun lyingOn(page: Id): List<Placed> = lying[page].orEmpty()
    fun lyingItem(id: Id): Placed? = lyingById[id]

    /** The live clippings by the page they lie on, lowest first. */
    val clips: Map<Id, List<app.gumpaper.core.model.ScriptureClip>>
        get() = lying.mapValues { (_, l) -> l.filterIsInstance<app.gumpaper.core.model.ScriptureClip>() }.filterValues { it.isNotEmpty() }

    /** Sets what lies on the pages; redraws the tiles where something came, went or changed. */
    fun setLying(all: Map<Id, List<Placed>>) {
        val before = lyingById
        lying = all
        lyingById = all.values.flatten().associateBy { it.id }
        for ((id, p) in lyingById) { val o = before[id]; if (o != p) { redraw(p); if (o != null) redraw(o) } }
        for ((id, o) in before) if (id !in lyingById) redraw(o)
        clipPainter?.keepOnly(lyingById.keys)
        floats.keys.retainAll(lyingById.keys + setOfNotNull(pending?.id))
        invalidate()
    }

    /** [p]'s place on its page shows something stale: its tiles redraw. */
    private fun redraw(p: Placed) = tiles.invalidate(p.parent, p.area(app.gumpaper.app.pictures.ObjectArt.REACH_MM))

    /** Rectangle [r] of [p]'s own millimetres as an upright box on its page. */
    private fun onParent(p: Placed, r: MmRect): MmRect {
        val pl = p.placement
        val c = listOf(pl.toView(r.minX, r.minY), pl.toView(r.maxX, r.minY), pl.toView(r.maxX, r.maxY), pl.toView(r.minX, r.maxY))
        return MmRect(c.minOf { it.x }, c.minOf { it.y }, c.maxOf { it.x }, c.maxOf { it.y })
    }

    /** What lies on [page] where it meets [region], as the tiles, thumbnails and export draw it. */
    private fun lyingArt(page: Id, region: MmRect, preview: Boolean, lifted: Id?): List<app.gumpaper.ink.LyingArt> =
        lyingOn(page).filter { it.id != lifted && it.area(app.gumpaper.app.pictures.ObjectArt.REACH_MM).intersects(region) }.map { p ->
            val ink = doc.inkIn(p.id, p.placement.viewRectToLocal(region), withPreview = preview).map { it.portion to style(it.style) }
            object : app.gumpaper.ink.LyingArt {
                override val seeThrough = p is PlacedObject && !p.look.opaque
                override val area = p.area(app.gumpaper.app.pictures.ObjectArt.REACH_MM)
                override fun draw(canvas: Canvas, local: MmRect, pxPerMm: Double, renderer: app.gumpaper.ink.TileRenderer, beneath: app.gumpaper.ink.Beneath?) =
                    drawLying(canvas, p, local, pxPerMm, ink, renderer, beneath)
            }
        }

    /** Draws [p] with its [ink] on [canvas], which is in its page's millimetres. */
    private fun drawLying(canvas: Canvas, p: Placed, local: MmRect, k: Double, ink: List<Pair<InkPortion, BrushStyle>>, renderer: app.gumpaper.ink.TileRenderer, beneath: app.gumpaper.ink.Beneath?) {
        canvas.save()
        when (p) {
            is app.gumpaper.core.model.ScriptureClip -> {
                // Clippings are drawn in pixels.
                canvas.scale((1 / k).toFloat(), (1 / k).toFloat())
                clipPainter?.art?.drawPlaced(canvas, p, (p.xMm * k).toFloat(), (p.yMm * k).toFloat(), k.toFloat(), binding.paperArgb, ink, renderer)
            }
            is app.gumpaper.core.model.PlacedObject -> {
                canvas.translate(p.xMm.toFloat(), p.yMm.toFloat()); canvas.rotate(p.rotDeg); canvas.scale(p.scale, p.scale)
                objectArt?.draw(canvas, p, bag ?: return canvas.restore(), k * p.scale, p.placement.viewRectToLocal(local), ink, renderer, binding.night, beneath = beneath)
            }
        }
        canvas.restore()
    }

    // ---- Held and landing ----

    /** What a finger is holding, drawn lifted at its moving place instead of in the tiles, or null. */
    @Volatile var heldItem: Placed? = null
        set(v) {
            val was = field
            field = v
            if (v != null && was?.id != v.id) lyingById[v.id]?.let { redraw(it); (it as? app.gumpaper.core.model.ScriptureClip)?.let { c -> clipPainter?.art?.layout(c)?.let { l -> clipPainter?.seed(c, l) } } }
            // Let go: it stays drawn over the page until the tiles show it where it now lies (no blink).
            if (v == null && was != null) lyingById[was.id]?.let(::land)
            invalidate()
        }

    /** Something new to the page still being placed, floating in the fingers (OBJECT-09, NAV-11), or null. */
    var pending: PlacedObject? = null
        set(v) { val was = field; field = v; if (v == null && was != null && was.id !in lyingById) floats.remove(was.id); invalidate() }

    private class Landing(val item: Placed, val epoch: Long)
    private val landing = ArrayList<Landing>()

    /** Draws [p] over its page until the page's tiles have caught up with it. */
    fun land(p: Placed) {
        redraw(p)
        landing.removeAll { it.item.id == p.id }
        landing += Landing(p, tiles.epochNow)
        invalidate()
    }

    /** A placed object drawn once whole, to float over the page while it moves, turns and grows. */
    private class Drawn(val bmp: android.graphics.Bitmap, val area: MmRect, val look: app.gumpaper.core.model.ObjectLook, val pxPerMm: Float)
    private val floats = HashMap<Id, Drawn>()

    private fun float(o: PlacedObject, k: Float): Drawn? {
        val want = k * o.scale
        floats[o.id]?.let { f -> if (f.look == o.look && (want < f.pxPerMm * 1.6f || heldItem != null)) return f }
        val art = objectArt ?: return null; val bag = bag ?: return null
        val area = o.visible.outset(LIFT_MM / o.scale)
        val px = min(want, FLOAT_PX / max(area.width, area.height).toFloat())
        val bmp = android.graphics.Bitmap.createBitmap(ceil(area.width * px).toInt().coerceAtLeast(1), ceil(area.height * px).toInt().coerceAtLeast(1), android.graphics.Bitmap.Config.ARGB_8888)
        val c = Canvas(bmp)
        c.scale(px, px); c.translate(-area.minX.toFloat(), -area.minY.toFloat())
        val path = (o.surface.outline ?: app.gumpaper.core.model.Outline.rect(o.widthMm, o.heightMm)).toPath()
        val lift = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = 0x46000000; maskFilter = android.graphics.BlurMaskFilter(1.5f / o.scale, android.graphics.BlurMaskFilter.Blur.NORMAL) }
        c.save(); c.translate(0.6f / o.scale, 1.7f / o.scale); c.drawPath(path, lift); c.restore()
        val ink = doc.inkIn(o.id, NotebookShelf.EVERYWHERE).map { it.portion to style(it.style) }
        art.draw(c, o, bag, px.toDouble(), area, ink, floatRenderer, binding.night, shadow = false)
        return Drawn(bmp, area, o.look, px).also { floats[o.id] = it }
    }

    private val floatPaint = Paint(Paint.FILTER_BITMAP_FLAG)

    /** [p] floating over the page: held, being placed or landing. */
    private fun drawFloatingItem(canvas: Canvas, p: Placed, k: Float, lifted: Boolean) {
        val i = indexOf(p.parent).takeIf { it >= 0 } ?: return
        val (x, y) = pageScreen(i, p.xMm, p.yMm)
        when (p) {
            is app.gumpaper.core.model.ScriptureClip -> clipPainter?.draw(canvas, p, x, y, k, binding.paperArgb, lifted = lifted)
            is PlacedObject -> {
                val f = float(p, k) ?: return
                canvas.save()
                canvas.translate(x, y); canvas.rotate(p.rotDeg); canvas.scale(k * p.scale, k * p.scale)
                canvas.drawBitmap(f.bmp, null, RectF(f.area.minX.toFloat(), f.area.minY.toFloat(), f.area.maxX.toFloat(), f.area.maxY.toFloat()), floatPaint)
                canvas.restore()
            }
        }
    }

    /** Fresh ink on what lies on page [i], the glow and the grip, over its tiles. */
    private fun drawLyingExtras(canvas: Canvas, i: Int, page: Surface, k: Float, ox: Double, oy: Double, covered: List<Pair<MmRect, Long>>) {
        for (p in lyingOn(page.id)) {
            if (p.id == heldItem?.id) continue
            if (live.drawsOn(p.id)) live.drawOn(canvas, p, page.id, k, ox, oy, covered, paperOf(p))
            if (p.id == glowing) drawGlow(canvas, i, p, k)
        }
        val l = landing.iterator()
        while (l.hasNext()) {
            val e = l.next()
            if (e.item.parent != page.id) continue
            if (tiles.showsSince(page.id, e.item.area(1.0), e.epoch)) { l.remove(); continue }
            if (e.item.id != heldItem?.id) drawFloatingItem(canvas, e.item, k, lifted = false)
            postInvalidateOnAnimation()
        }
        selected?.let(lyingById::get)?.takeIf { it.parent == page.id && heldItem == null }?.let { p ->
            val g = app.gumpaper.app.surface.ClipGestures.gripOn(p)
            val (x, y) = pageScreen(i, g.x, g.y)
            app.gumpaper.app.surface.ClipGestures.drawGrip(canvas, x, y, context, gripPaint)
        }
    }

    /** The paper fresh tints on [p] blend against, or null over a picture. */
    private fun paperOf(p: Placed): Int? = when (p) {
        is app.gumpaper.core.model.ScriptureClip -> clipPainter?.art?.look(p.sourceBook)?.binding?.paperArgb
        is PlacedObject -> if (p.look.shownPicture != null) null else p.look.paperArgb
        else -> binding.paperArgb
    }

    /** The one whose grip shows (its menu is open), or null. */
    var selected: Id? = null
        set(v) { if (field != v) { field = v; invalidate() } }
    /** A clipping to glow briefly (arriving from its backlink, CLIP-08), and since when. */
    private var glowing: Id? = null
    private var glowSince = 0L
    fun glow(id: Id) { glowing = id; glowSince = android.os.SystemClock.uptimeMillis(); invalidate() }

    /** The page index a page id is at, or -1. */
    fun indexOf(page: Id): Int = pages.indexOfFirst { it.id == page }

    /** Page [i]'s millimetres to screen pixels. */
    fun pageScreen(i: Int, xMm: Double, yMm: Double): Pair<Float, Float> =
        ((pageX + xMm - ox) * pxPerMm).toFloat() to ((pageY(i) + yMm - oy) * pxPerMm).toFloat()

    /** Everything under screen point ([sx], [sy]), topmost first. */
    fun lyingAt(sx: Float, sy: Float): List<Placed> {
        val at = pageAt(sx, sy) ?: nearestPage(sx, sy) ?: return emptyList()
        // Small things are easier to take hold of a little outside their edge.
        val slop = (Ui.dp(context, 6f) / pxPerMm).toDouble()
        return pages.getOrNull(at.first)?.let { lyingOn(it.id) }.orEmpty().asReversed().filter { p ->
            val l = p.placement.toLocal(at.second, at.third)
            val small = min(p.visible.width, p.visible.height) * p.scale < SMALL_MM
            p.holds(l.x, l.y, if (small) slop / p.scale else 0.0)
        }
    }

    /** The page under or nearest to screen point ([sx], [sy]) in page millimetres (in the gap between sheets: the closer one). */
    fun nearestPage(sx: Float, sy: Float): Triple<Int, Double, Double>? {
        if (pages.isEmpty() || pxPerMm <= 0f) return null
        val x = ox + sx / pxPerMm; val y = oy + sy / pxPerMm
        val i = pageIndexAt(y)
        return Triple(i, x - pageX, y - pageY(i))
    }

    /** What lies on the pages for the shared finger gestures (move, twist, resize, menu). */
    val clipHost = object : app.gumpaper.app.surface.ClipGestures.Host {
        override val view get() = this@NotebookView
        override val pxPerMm get() = this@NotebookView.pxPerMm
        override fun clipAt(x: Float, y: Float) = lyingAt(x, y).firstOrNull()
        override fun clipsAt(x: Float, y: Float) = lyingAt(x, y)
        override fun clipById(id: Id) = lyingById[id]
        override fun toParent(c: Placed, x: Float, y: Float): Pair<Double, Double> {
            val i = indexOf(c.parent).coerceAtLeast(0)
            return (ox + x / pxPerMm - pageX) to (oy + y / pxPerMm - pageY(i))
        }
        override fun toView(c: Placed, xMm: Double, yMm: Double) = pageScreen(indexOf(c.parent).coerceAtLeast(0), xMm, yMm)
        override var held: Placed?
            get() = heldItem
            // Something still being placed keeps its place itself: it is not on the page yet.
            set(v) { if (pending != null && (v == null || v.id == pending?.id)) { if (v != null) pending = v as PlacedObject } else heldItem = v }
        override var selected: Id?
            get() = this@NotebookView.selected
            set(v) { this@NotebookView.selected = v }
    }

    private val ripple = app.gumpaper.app.study.PressRipple(this)
    fun startRipple(x: Float, y: Float, ms: Long) = ripple.start(x, y, ms)
    fun stopRipple() = ripple.stop()

    private val gripPaint = Paint(Paint.ANTI_ALIAS_FLAG)
    private val glowPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.STROKE }

    /** A soft warm lamplight round [p] that fades, like the lit verse (CLIP-08, XREF-10). */
    private fun drawGlow(canvas: Canvas, i: Int, p: Placed, k: Float) {
        val t = (android.os.SystemClock.uptimeMillis() - glowSince) / GLOW_MS.toFloat()
        if (t >= 1f) { glowing = null; return }
        val (x, y) = pageScreen(i, p.xMm, p.yMm)
        canvas.save(); canvas.translate(x, y); canvas.rotate(p.rotDeg); canvas.scale(p.scale, p.scale)
        glowPaint.strokeWidth = 2.4f * k
        glowPaint.maskFilter = android.graphics.BlurMaskFilter(2f * k, android.graphics.BlurMaskFilter.Blur.NORMAL)
        val e = 1f - t * t
        glowPaint.color = ((e * (if (binding.night) 0x70 else 0x90)).toInt() shl 24) or 0xFFC861
        val v = p.visible.outset(1.2)
        canvas.drawRect(v.minX.toFloat() * k, v.minY.toFloat() * k, v.maxX.toFloat() * k, v.maxY.toFloat() * k, glowPaint)
        canvas.restore()
        postInvalidateOnAnimation()
    }

    /** The held thing, raised above everything at its moving place, and one still being placed. */
    private fun drawHeld(canvas: Canvas, k: Float) {
        heldItem?.let { drawFloatingItem(canvas, it, k, lifted = true) }
        pending?.let { drawFloatingItem(canvas, it, k, lifted = true) }
    }

    init {
        doc.addListener(docListener)
        live.paperArgb = binding.paperArgb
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

    /** While flinging, the area the screen sweeps until it stops (mm), so tiles are asked for ahead (PERF-06). */
    private fun flingPath(): MmRect? {
        if (scroller.isFinished) return null
        val k = pxPerMm.toDouble()
        val fx = scroller.finalX / k; val fy = scroller.finalY / k
        return MmRect(min(ox, fx), min(oy, fy), max(ox, fx) + width / k, max(oy, fy) + height / k)
    }

    fun stopFling() { scroller.forceFinished(true); glide?.cancel() }

    private var glide: android.animation.ValueAnimator? = null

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
        if (!animate || !android.animation.ValueAnimator.areAnimatorsEnabled()) { oy = target; clamp(); invalidate(); onCameraChanged?.invoke(); return }
        val from = oy
        glide = android.animation.ValueAnimator.ofFloat(0f, 1f).apply {
            duration = 320; interpolator = android.view.animation.DecelerateInterpolator(1.6f)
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
        if (!android.animation.ValueAnimator.areAnimatorsEnabled()) { ox = tx; oy = ty; clamp(); invalidate(); onCameraChanged?.invoke(); return }
        glide?.cancel()
        glide = android.animation.ValueAnimator.ofFloat(0f, 1f).apply {
            duration = 360; interpolator = android.view.animation.DecelerateInterpolator(1.6f)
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
        val path = flingPath()
        painter.beginFrame()
        clipPainter?.beginFrame()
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
            painter.draw(canvas, s.id, bounds, local, level, k, ox - px, oy - py, dirY, frame,
                path?.let { MmRect(it.minX - px, it.minY - py, it.maxX - px, it.maxY - py) })
            missing += frame.missing; blank += frame.blank
            val covered = ArrayList(frame.covered)
            drawLyingExtras(canvas, i, s, k, ox - px, oy - py, covered)
            live.draw(canvas, s.id, k, ox - px, oy - py, covered)
            // Wet ink begun on the page above or below that has run onto this one.
            if (paged) for (j in intArrayOf(i - 1, i + 1)) if (j in pages.indices) live.drawWet(canvas, pages[j].id, k, ox - pageX, oy - pageY(j))
            drawFloating(canvas, i, k, px, py)
            canvas.restore()
            if (paged && binding.pageNumbers) {
                // Small page numbers at the outer foot of each sheet (paged look, CREATE-08).
                canvas.drawText((i + 1).toString(), ((r.minX + pageW / 2 - ox) * k).toFloat(), ((r.maxY - NotebookArt.NUMBER_FOOT_MM - oy) * k).toFloat(), numberPaint)
            }
        }
        drawHeld(canvas, k)
        if (ripple.draw(canvas, binding.night)) postInvalidateOnAnimation()
        eraser?.let { (x, y, r) -> canvas.drawCircle(x, y, r, cursorPaint) }
        stats.frame((System.nanoTime() - t0) / 1e6, missing, blank)
        if (missing > 0 || tiles.busy > 0 || painter.animating || clipPainter?.behind == true) postInvalidateOnAnimation()
        onFrame?.invoke()
    }

    private val floatRenderer by lazy { app.gumpaper.ink.TileRenderer(meshes) }
    private val draftPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE; color = HeadingArt.frameColour(binding) or 0xFF000000.toInt()
        pathEffect = android.graphics.DashPathEffect(floatArrayOf(12f, 8f), 0f)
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
        floatRenderer.draw(canvas, MmRect(0.0, 0.0, h.widthMm, h.heightMm), k.toDouble(), TileContent(null, floatingInk))
        canvas.restore()
    }

    fun release() {
        doc.removeListener(docListener)
        glide?.cancel(); painter.dropSnaps(); tiles.shutdown(); live.release(); clipPainter?.release()
    }

    /** Draws nothing: a heading floating over the page shows the page's own paper. */
    private object NoPaper : app.gumpaper.ink.SurfaceArt {
        override fun drawPaper(canvas: Canvas, local: MmRect, pxPerMm: Double) {}
    }

    companion object {
        /** Onto [h]'s page: the same stroke data, placed where the heading lies. */
        fun onPage(p: InkPortion, h: Heading) =
            InkPortion(p.id, p.mark, h.page, app.gumpaper.core.MmPoint(p.origin.x + h.xMm, p.origin.y + h.yMm), p.bounds.offset(h.xMm, h.yMm), p.points)

        /** Gap between paged sheets, and desk left either side of a page at the starting zoom. */
        const val GAP_MM = 8.0
        const val SIDE_MM = 6.0
        private const val INF = 1e7
        const val GLOW_MS = 1600L
        /** Room round a floating object's picture for its shadow, and the picture's longest side. */
        private const val LIFT_MM = 5.0
        private const val FLOAT_PX = 1800f
        /** Things narrower than this can be taken hold of a little outside their edge. */
        private const val SMALL_MM = 14.0
    }
}
