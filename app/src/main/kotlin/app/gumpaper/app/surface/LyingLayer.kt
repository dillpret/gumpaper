package app.gumpaper.app.surface

import android.graphics.Canvas
import android.graphics.Paint
import android.graphics.RectF
import android.view.View
import app.gumpaper.core.Id
import app.gumpaper.core.MmRect
import app.gumpaper.core.ink.Placement2D
import app.gumpaper.core.ink.Region
import app.gumpaper.core.ink.SurfacePlacement
import app.gumpaper.core.ink.SurfaceStack
import app.gumpaper.core.model.BrushStyle
import app.gumpaper.core.model.Fastening
import app.gumpaper.core.model.InkPortion
import app.gumpaper.core.model.Placed
import app.gumpaper.core.model.PlacedObject
import app.gumpaper.core.model.SeeThrough
import app.gumpaper.core.model.SurfaceKind
import app.gumpaper.core.model.TapeEnd
import app.gumpaper.core.model.TapeShape
import app.gumpaper.ink.TileCache
import app.gumpaper.ink.toPath
import app.gumpaper.store.Document
import kotlin.math.ceil
import kotlin.math.max
import kotlin.math.min

/**
 * Everything laid on the paper a view shows: clippings, photos, stickers, sticky notes and scraps
 * (OBJECT-09). They are drawn into the paper's own tiles, so a page full of them scrolls like any
 * other; only what a finger holds, what has just landed and ink still wet are drawn over them. The
 * Bible page, the margin and notebooks each have one, so all three behave the same.
 */
class LyingLayer(
    private val view: View,
    private val tiles: TileCache,
    private val painter: TilePainter,
    private val live: LiveInk,
    private val doc: Document,
    private val style: (Id) -> BrushStyle,
    /** A point in a paper's millimetres in the view's pixels, or null when that paper is not shown. */
    private val where: (paper: Id, xMm: Double, yMm: Double) -> Pair<Float, Float>?,
) {
    /** The colour of the paper beneath, for what blends into it. Read by tile threads. */
    @Volatile var paperArgb: Int = -1
    private val dark: Boolean get() = app.gumpaper.text.layout.BibleBinding.dark(paperArgb)

    /** Draws a held clipping; set by the screen. */
    var clipPainter: app.gumpaper.app.study.ClipPainter? = null
    /** Draws placed objects; set by the screen, with the bag their pictures are kept in. */
    var objectArt: app.gumpaper.app.pictures.ObjectArt? = null
    var bag: Id? = null

    /** Everything lying on each page, lowest first (OBJECT-09). Read by tile threads. */
    @Volatile var lying: Map<Id, List<Placed>> = emptyMap()
        private set
    @Volatile private var byId: Map<Id, Placed> = emptyMap()

    /** What holds what on each page (OBJECT-10), worked out once for each change. Read by tile threads. */
    @Volatile private var fastenings: Map<Id, Fastening> = emptyMap()
    fun fastening(page: Id): Fastening = fastenings[page] ?: Fastening(emptyList())

    /** [p], a strip or sticker just laid, holds something down: a small firm tick says so (OBJECT-11). */
    fun tellHeld(p: Placed) {
        val on = fastening(p.parent).stuckTo(p.id)
        if (on.size > 1) view.performHapticFeedback(android.view.HapticFeedbackConstants.CONTEXT_CLICK)
    }

    /** Lettering being typed: the typing box shows it instead of its page (LETTER-03). */
    var typing: Id? = null
        set(v) { val was = field; field = v; if (was != v) for (id in listOfNotNull(was, v)) byId[id]?.let(::redraw); view.invalidate() }

    /** The letters of [p] when it is lettering, or null. */
    private fun lettersOf(p: Placed) = (p as? PlacedObject)?.look?.letters?.let { objectArt?.letters?.of(it)?.shapes }
    private fun isLettering(p: Placed) = p.surface.kind == SurfaceKind.LETTERING

    /** Whether tape or stickers hold [p] to the paper, so it cannot be dragged (OBJECT-12). */
    fun fixed(p: Placed): Boolean = if (p.id in byId) fastening(p.parent).grip(p.id).fixed else p.taped

    /** Where something see-through lies, what is just beyond a tile shows in its cloudiness too. */
    fun reach(page: Id, region: MmRect): MmRect =
        if (on(page).any { it is PlacedObject && !it.look.opaque && it.area(app.gumpaper.app.pictures.ObjectArt.REACH_MM).intersects(region) }) region.outset(SeeThrough.REACH_MM) else region

    fun on(page: Id): List<Placed> = lying[page].orEmpty()
    fun item(id: Id): Placed? = byId[id]

    /** The live clippings by the page they lie on, lowest first. */
    val clips: Map<Id, List<app.gumpaper.core.model.ScriptureClip>>
        get() = lying.mapValues { (_, l) -> l.filterIsInstance<app.gumpaper.core.model.ScriptureClip>() }.filterValues { it.isNotEmpty() }

    /** Sets what lies on the pages; redraws the tiles where something came, went or changed. */
    fun set(all: Map<Id, List<Placed>>) {
        val before = byId; val held = fastenings
        fastenings = all.mapValues { (page, l) -> if (lying[page] == l) fastening(page) else Fastening(l) }
        // What has just been fastened down lies flatter, and what came loose lifts again (OBJECT-11).
        val flat = fastenings.values.flatMapTo(HashSet()) { it.held }; val wasFlat = held.values.flatMapTo(HashSet()) { it.held }
        lying = all
        byId = all.values.flatten().associateBy { it.id }
        for ((id, p) in byId) { val o = before[id]; if (o != p || (id in flat) != (id in wasFlat)) { redraw(p); if (o != null) redraw(o) } }
        for ((id, o) in before) if (id !in byId) redraw(o)
        clipPainter?.keepOnly(byId.keys)
        floats.keys.retainAll(byId.keys + setOfNotNull(pending?.id))
        view.invalidate()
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
    fun art(page: Id, region: MmRect, preview: Boolean = true, lifted: Set<Id> = this.lifted): List<app.gumpaper.ink.LyingArt> {
        val flat = fastening(page).held
        return on(page).filter { it.id !in lifted && it.id != typing && it.area(app.gumpaper.app.pictures.ObjectArt.REACH_MM).intersects(region) }.map { p ->
            val ink = doc.inkIn(p.id, p.placement.viewRectToLocal(reach(page, region)), withPreview = preview).map { it.portion to style(it.style) }
            object : app.gumpaper.ink.LyingArt {
                override val seeThrough = p is PlacedObject && !p.look.opaque
                override val area = p.area(app.gumpaper.app.pictures.ObjectArt.REACH_MM)
                override fun draw(canvas: Canvas, local: MmRect, pxPerMm: Double, renderer: app.gumpaper.ink.TileRenderer, beneath: app.gumpaper.ink.Beneath?) =
                    drawOne(canvas, p, local, pxPerMm, ink, renderer, beneath, held = p.id in flat)
            }
        }
    }

    /** Draws [p] with its [ink] on [canvas], which is in its page's millimetres. */
    private fun drawOne(canvas: Canvas, p: Placed, local: MmRect, k: Double, ink: List<Pair<InkPortion, BrushStyle>>, renderer: app.gumpaper.ink.TileRenderer, beneath: app.gumpaper.ink.Beneath?, held: Boolean) {
        canvas.save()
        when (p) {
            is app.gumpaper.core.model.ScriptureClip -> {
                // Clippings are drawn in pixels.
                canvas.scale((1 / k).toFloat(), (1 / k).toFloat())
                clipPainter?.art?.drawPlaced(canvas, p, (p.xMm * k).toFloat(), (p.yMm * k).toFloat(), k.toFloat(), paperArgb, ink, renderer, held)
            }
            is app.gumpaper.core.model.PlacedObject -> {
                canvas.translate(p.xMm.toFloat(), p.yMm.toFloat()); canvas.rotate(p.rotDeg); canvas.scale(p.scale, p.scale)
                objectArt?.draw(canvas, p, bag ?: return canvas.restore(), k * p.scale, p.placement.viewRectToLocal(local), ink, renderer, dark, beneath = beneath, held = held, pageArgb = paperArgb)
            }
        }
        canvas.restore()
    }

    // ---- Held and landing ----

    /** What a finger is holding, drawn lifted at its moving place instead of in the tiles, or null. */
    @Volatile var held: Placed? = null
        set(v) {
            val was = field
            field = v
            if (v != null && was?.id != v.id) {
                // All it is joined to comes up with it (OBJECT-13).
                heldFrom = byId[v.id]
                riding = if (heldFrom == null) emptyList() else fastening(heldFrom!!.parent).grip(v.id).with
                lifted = riding.mapTo(HashSet()) { it.id }.apply { add(v.id) }
                for (m in riding) { redraw(m); (m as? app.gumpaper.core.model.ScriptureClip)?.let { c -> clipPainter?.art?.layout(c)?.let { l -> clipPainter?.seed(c, l) } } }
            }
            // Let go: it stays drawn over the page until the tiles show it where it now lies (no blink).
            if (v == null && was != null) {
                val all = riding.map { it.id }.ifEmpty { listOf(was.id) }
                riding = emptyList(); lifted = emptySet(); heldFrom = null
                all.mapNotNull(byId::get).sortedWith(Placed.STACK).forEach(::land)
            }
            view.invalidate()
        }

    /** What is up with [held], itself included, lowest first, as it all lay before; and [held] as it lay. */
    private var riding: List<Placed> = emptyList()
    private var heldFrom: Placed? = null
    /** Everything off the page in the fingers, so the tiles leave it out. */
    @Volatile var lifted: Set<Id> = emptySet()
        private set

    /** A strip of tape being pulled out by the pen, or null. */
    var pulling: PlacedObject? = null
        set(v) { val was = field; field = v; if (v == null && was != null && was.id !in byId) floats.remove(was.id); view.invalidate() }

    /** How wide lettering about to be typed may run, as the pen pulls it out on a paper, or null. */
    var room: Pair<Id, MmRect>? = null
        set(v) { field = v; view.invalidate() }
    private val roomPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.STROKE; color = (app.gumpaper.app.Ui.ACCENT and 0xFFFFFF) or 0x90000000.toInt(); strokeWidth = app.gumpaper.app.Ui.dp(view.context, 1.5f) }

    /** A point of [paper] in the view's pixels, or null when it is not shown. */
    fun toView(paper: Id, xMm: Double, yMm: Double): Pair<Float, Float>? = where(paper, xMm, yMm)

    /** Something new to the page still being placed, floating in the fingers (OBJECT-09, NAV-11), or null. */
    var pending: PlacedObject? = null
        set(v) { val was = field; field = v; if (v == null && was != null && was.id !in byId) floats.remove(was.id); view.invalidate() }

    private class Landing(val item: Placed, val epoch: Long)
    private val landing = ArrayList<Landing>()

    /** Draws [p] over its page until the page's tiles have caught up with it. */
    fun land(p: Placed) {
        redraw(p)
        landing.removeAll { it.item.id == p.id }
        landing += Landing(p, tiles.epochNow)
        view.invalidate()
    }

    /** A placed object drawn once whole, to float over the page while it moves, turns and grows. */
    private class Drawn(val bmp: android.graphics.Bitmap, val area: MmRect, val size: app.gumpaper.core.MmSize, val look: app.gumpaper.core.model.ObjectLook, val pxPerMm: Float)
    private val floats = HashMap<Id, Drawn>()

    private fun float(o: PlacedObject, k: Float): Drawn? {
        val want = k * o.scale
        val tape = o.surface.kind == SurfaceKind.TAPE
        // Tape is drawn as a longer square-ended piece and cut to length as it goes on screen, so
        // pulling it out does not draw it again for every millimetre.
        val piece = if (!tape) o else TapeShape.lengthened(o.looking(o.look.copy(tapeEnd = TapeEnd.SQUARE)), ceil(o.widthMm / TAPE_PIECE_MM) * TAPE_PIECE_MM)
        val size = piece.surface.size!!
        floats[o.id]?.let { f -> if (f.look == o.look && f.size == size && (want < f.pxPerMm * 1.6f || held != null)) return f }
        val art = objectArt ?: return null; val bag = bag ?: return null
        val area = if (tape) piece.visible else o.visible.outset(LIFT_MM / o.scale)
        val px = min(want, FLOAT_PX / max(area.width, area.height).toFloat())
        val bmp = android.graphics.Bitmap.createBitmap(ceil(area.width * px).toInt().coerceAtLeast(1), ceil(area.height * px).toInt().coerceAtLeast(1), android.graphics.Bitmap.Config.ARGB_8888)
        val c = Canvas(bmp)
        c.scale(px, px); c.translate(-area.minX.toFloat(), -area.minY.toFloat())
        if (!tape) { c.save(); c.translate(0.6f / o.scale, 1.7f / o.scale); art.drawLift(c, o, bag, 0x46000000, 1.5f / o.scale); c.restore() }
        val ink = if (isLettering(o)) emptyList() else doc.inkIn(o.id, app.gumpaper.store.NotebookShelf.EVERYWHERE).map { it.portion to style(it.style) }
        art.draw(c, piece, bag, px.toDouble(), area, ink, floatRenderer, dark, shadow = false, pageArgb = if (isLettering(o)) paperArgb else o.look.paperArgb)
        return Drawn(bmp, area, size, o.look, px).also { floats[o.id] = it }
    }

    private val floatRenderer by lazy { app.gumpaper.ink.TileRenderer(tiles.meshes) }
    private val floatPaint = Paint(Paint.FILTER_BITMAP_FLAG)

    /** [p] floating over the page: held, being placed or landing. */
    private fun drawFloatingItem(canvas: Canvas, p: Placed, k: Float, lifted: Boolean) {
        val (x, y) = where(p.parent, p.xMm, p.yMm) ?: return
        when (p) {
            is app.gumpaper.core.model.ScriptureClip -> clipPainter?.draw(canvas, p, x, y, k, paperArgb, lifted = lifted)
            is PlacedObject -> {
                val f = float(p, k) ?: return
                canvas.save()
                canvas.translate(x, y); canvas.rotate(p.rotDeg); canvas.scale(k * p.scale, k * p.scale)
                if (p.surface.kind == SurfaceKind.TAPE) {
                    val cut = (p.surface.outline ?: app.gumpaper.core.model.Outline.rect(p.widthMm, p.heightMm)).toPath()
                    if (lifted) {
                        // Only round the strip: a see-through one would show its own shadow.
                        canvas.save(); canvas.clipOutPath(cut)
                        val a = Math.toRadians(-p.rotDeg.toDouble()); val up = 1.1f / p.scale
                        canvas.translate((0.35 * up * Math.cos(a) - up * Math.sin(a)).toFloat(), (0.35 * up * Math.sin(a) + up * Math.cos(a)).toFloat())
                        canvas.drawPath(cut, tapeLift); canvas.restore()
                    }
                    canvas.clipPath(cut)
                }
                canvas.drawBitmap(f.bmp, null, RectF(f.area.minX.toFloat(), f.area.minY.toFloat(), f.area.maxX.toFloat(), f.area.maxY.toFloat()), floatPaint)
                canvas.restore()
            }
        }
    }

    private val tapeLift = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = 0x3C000000; maskFilter = android.graphics.BlurMaskFilter(0.9f, android.graphics.BlurMaskFilter.Blur.NORMAL) }

    /** Fresh ink on what lies on [page], what has just landed there and the glow, over its tiles. */
    fun drawExtras(canvas: Canvas, page: Id, k: Float, ox: Double, oy: Double, covered: List<Pair<MmRect, Long>>) {
        for (p in on(page)) {
            if (p.id in lifted) continue
            if (live.drawsOn(p.id)) live.drawOn(canvas, p, page, k, ox, oy, covered, paperOf(p))
            if (p.id == glowing) drawGlow(canvas, p, k)
        }
        val l = landing.iterator()
        while (l.hasNext()) {
            val e = l.next()
            if (e.item.parent != page) continue
            if (tiles.showsSince(page, e.item.area(1.0), e.epoch)) { l.remove(); continue }
            if (e.item.id !in lifted) drawFloatingItem(canvas, e.item, k, lifted = false)
            view.postInvalidateOnAnimation()
        }
    }

    /** The paper fresh tints on [p] blend against, or null over a picture. */
    private fun paperOf(p: Placed): Int? = when (p) {
        is app.gumpaper.core.model.ScriptureClip -> clipPainter?.art?.look(p.sourceBook)?.binding?.paperArgb
        is PlacedObject -> if (p.look.shownPicture != null) null else p.look.paperArgb
        else -> paperArgb
    }

    /** The tweezers are in hand (OBJECT-06): the handle that sizes and turns shows too. */
    var tweezers = false
        set(v) { if (field != v) { field = v; view.invalidate() } }

    /** The one whose grip shows (its menu is open), or null. */
    var selected: Id? = null
        set(v) { if (field != v) { field = v; view.invalidate() } }
    /** A clipping to glow briefly (arriving from its backlink, CLIP-08), and since when. */
    private var glowing: Id? = null
    private var glowSince = 0L
    fun glow(id: Id) { glowing = id; glowSince = android.os.SystemClock.uptimeMillis(); view.invalidate() }

    private val gripPaint = Paint(Paint.ANTI_ALIAS_FLAG)
    private val glowPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.STROKE }

    /** A soft warm lamplight round [p] that fades, like the lit verse (CLIP-08, XREF-10). */
    private fun drawGlow(canvas: Canvas, p: Placed, k: Float) {
        val t = (android.os.SystemClock.uptimeMillis() - glowSince) / GLOW_MS.toFloat()
        if (t >= 1f) { glowing = null; return }
        val (x, y) = where(p.parent, p.xMm, p.yMm) ?: return
        canvas.save(); canvas.translate(x, y); canvas.rotate(p.rotDeg); canvas.scale(p.scale, p.scale)
        glowPaint.strokeWidth = 2.4f * k
        glowPaint.maskFilter = android.graphics.BlurMaskFilter(2f * k, android.graphics.BlurMaskFilter.Blur.NORMAL)
        val e = 1f - t * t
        glowPaint.color = ((e * (if (dark) 0x70 else 0x90)).toInt() shl 24) or 0xFFC861
        val v = p.visible.outset(1.2)
        canvas.drawRect(v.minX.toFloat() * k, v.minY.toFloat() * k, v.maxX.toFloat() * k, v.maxY.toFloat() * k, glowPaint)
        canvas.restore()
        view.postInvalidateOnAnimation()
    }

    /** The selected thing's grip, and what is held or still being placed, raised above everything at its moving place. */
    fun drawHeld(canvas: Canvas, k: Float) {
        selected?.let(byId::get)?.takeIf { held == null }?.let { p ->
            // Lettering rewraps from either side (LETTER-03).
            for (g in ClipGestures.gripsOn(p)) { val (x, y) = where(p.parent, g.x, g.y) ?: continue; ClipGestures.drawGrip(canvas, x, y, view.context, gripPaint) }
        }
        held?.let { h ->
            val from = heldFrom
            if (from == null || riding.size < 2) drawFloatingItem(canvas, h, k, lifted = true)
            // Only what lies lowest casts the shadow of being held: the rest is stuck to it.
            else riding.forEachIndexed { i, m -> drawFloatingItem(canvas, if (m.id == h.id) h else Fastening.carried(m, from, h), k, lifted = i == 0) }
        }
        pulling?.let { drawFloatingItem(canvas, it, k, lifted = true) }
        room?.let { (paper, b) ->
            val (l, t) = where(paper, b.minX, b.minY) ?: return@let; val (r, m) = where(paper, b.maxX, b.maxY) ?: return@let
            val c = app.gumpaper.app.Ui.dp(view.context, 5f); canvas.drawRoundRect(l, t, r, m, c, c, roomPaint)
        }
        pending?.let { drawFloatingItem(canvas, it, k, lifted = true) }
        if (tweezers) (pending ?: selected?.let(byId::get)?.takeIf { held == null && !fixed(it) })?.let { p ->
            val t = ClipGestures.turnOn(p)
            val (x, y) = where(p.parent, t.x, t.y) ?: return@let
            ClipGestures.drawTurn(canvas, x, y, view.context, gripPaint)
        }
    }

    /** Ink on [id] changed over [r] of its own millimetres: its paper's tiles redraw. False when it is not here. */
    fun inkChanged(id: Id, r: MmRect): Boolean {
        val p = byId[id] ?: return false
        tiles.invalidate(p.parent, onParent(p, r)); painter.dropSnap(p.parent); clipPainter?.inkChanged(id); floats.remove(id)
        return true
    }

    /** What the finger gestures carry: something still being placed keeps its place itself, as it is not on the paper yet. */
    fun carry(v: Placed?) { if (pending != null && (v == null || v.id == pending?.id)) { if (v != null) pending = v as PlacedObject } else held = v }

    /** Everything on [paper] under its point ([x], [y]), topmost first. */
    fun at(paper: Id, x: Double, y: Double): List<Placed> {
        // Small things are easier to take hold of a little outside their edge.
        val k = where(paper, 1.0, 0.0)?.let { (a, _) -> a - where(paper, 0.0, 0.0)!!.first } ?: return emptyList()
        val slop = (app.gumpaper.app.Ui.dp(view.context, 6f) / k).toDouble()
        return on(paper).asReversed().filter { p ->
            val l = p.placement.toLocal(x, y)
            // Lettering is taken by its letters, never by the empty room in its box (LETTER-04).
            lettersOf(p)?.let { return@filter it.near(l.x, l.y, slop / p.scale) }
            val small = min(p.visible.width, p.visible.height) * p.scale < SMALL_MM
            p.holds(l.x, l.y, if (small) slop / p.scale else 0.0)
        }
    }

    /** Whether point ([x], [y]) of [paper] is on something lying there (ink begun there is that thing's own, OBJECT-01). */
    fun covers(paper: Id, x: Double, y: Double): Boolean = on(paper).any { p -> !isLettering(p) && p.placement.toLocal(x, y).let { p.holds(it.x, it.y) } }

    /**
     * What lies on [paper], placed [dy] below the stroke's own paper, topmost first: ink goes to
     * whatever is on top there, inside its visible shape (OBJECT-01, OBJECT-20). Everything takes
     * ink like any slip of paper, taped or not (owner 2026-12-21: having to tape a clipping first
     * did not work in practice); the ink is its own, so it moves and scales with it.
     *
     * Lettering takes no ink: a stroke goes through it onto what lies beneath and shows round its
     * letters. Only when [erasing] are its letters in the way (LETTER-04, OBJECT-07).
     */
    fun stack(paper: Id, dy: Double = 0.0, erasing: Boolean = false): List<SurfaceStack.Layer> = on(paper).asReversed().filter { erasing || !isLettering(it) }.map { c ->
        if (isLettering(c)) { val letters = lettersOf(c); return@map SurfaceStack.Layer(SurfacePlacement(c.id, Placement2D(c.xMm, c.yMm + dy, c.rotDeg.toDouble(), c.scale.toDouble()), NOWHERE), covers = Region { x, y -> letters?.on(x, y) == true }) }
        val shape = c.surface.outline?.let(Region::outline) ?: Region.rect(MmRect(0.0, 0.0, c.widthMm, c.heightMm))
        SurfaceStack.Layer(SurfacePlacement(c.id, Placement2D(c.xMm, c.yMm + dy, c.rotDeg.toDouble(), c.scale.toDouble()), shape), covers = shape)
    }

    /** Leaves what lies on [paper] out of the canvas's clip, so light on the paper does not fall over it. */
    fun clipOut(canvas: Canvas, paper: Id, k: Float) {
        for (p in on(paper)) {
            if (isLettering(p)) continue // light falls on the paper all round its letters
            val (x, y) = where(paper, p.xMm, p.yMm) ?: return
            val m = android.graphics.Matrix().apply { setScale(k * p.scale, k * p.scale); postRotate(p.rotDeg); postTranslate(x, y) }
            canvas.clipOutPath((p.surface.outline ?: app.gumpaper.core.model.Outline.rect(p.widthMm, p.heightMm)).toPath().apply { transform(m) })
        }
    }

    private companion object {
        val NOWHERE = Region { _, _ -> false }
        const val GLOW_MS = 1600L
        /** Room round a floating object's picture for its shadow, and the picture's longest side. */
        const val LIFT_MM = 5.0
        const val FLOAT_PX = 1800f
        const val TAPE_PIECE_MM = 60.0
        /** Things narrower than this can be taken hold of a little outside their edge. */
        const val SMALL_MM = 14.0
    }
}
