package app.gumpaper.app.surface

import android.graphics.BlurMaskFilter
import android.graphics.Canvas
import android.graphics.Matrix
import android.graphics.Paint
import android.graphics.Path
import android.os.SystemClock
import android.view.HapticFeedbackConstants
import android.view.View
import app.gumpaper.app.clip.ClipPainter
import app.gumpaper.app.pictures.ObjectArt
import app.gumpaper.app.ui.Ui
import app.gumpaper.core.Id
import app.gumpaper.core.MmRect
import app.gumpaper.core.ink.Placement2D
import app.gumpaper.core.ink.Region
import app.gumpaper.core.ink.SurfacePlacement
import app.gumpaper.core.ink.SurfaceStack
import app.gumpaper.core.model.BrushStyle
import app.gumpaper.core.model.Fastening
import app.gumpaper.core.model.Outline
import app.gumpaper.core.model.Overhang
import app.gumpaper.core.model.Placed
import app.gumpaper.core.model.PlacedObject
import app.gumpaper.core.model.ScriptureClip
import app.gumpaper.core.model.SurfaceKind
import app.gumpaper.ink.LyingArt
import app.gumpaper.ink.TileCache
import app.gumpaper.ink.toPath
import app.gumpaper.store.Document
import app.gumpaper.store.NotebookShelf
import app.gumpaper.text.layout.BibleBinding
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
    /** The paper itself in its own millimetres where things may hang off its edge (OBJECT-27), or null where they cannot. */
    private val paperOn: (paper: Id) -> MmRect? = { null },
) {
    /** The colour of the paper beneath, for what blends into it. Read by tile threads. */
    @Volatile var paperArgb: Int = -1
    private val dark: Boolean get() = BibleBinding.dark(paperArgb)

    /** Draws a held clipping; set by the screen. */
    var clipPainter: ClipPainter? = null
    /** Draws placed objects; set by the screen, with the bag their pictures are kept in. */
    var objectArt: ObjectArt? = null
        set(v) { field = v; floating = null }
    var bag: Id? = null
        set(v) { field = v; floating = null }

    /** Everything lying on each page, lowest first (OBJECT-09). Read by tile threads. */
    @Volatile var lying: Map<Id, List<Placed>> = emptyMap()
        private set
    @Volatile private var byId: Map<Id, Placed> = emptyMap()
    /** What lies here and is not finished yet (CLIP-14, PASTE-03). */
    var loose: List<ScriptureClip> = emptyList()
        private set

    /** What holds what on each page (OBJECT-10), worked out once for each change. Read by tile threads. */
    @Volatile private var fastenings: Map<Id, Fastening> = emptyMap()
    fun fastening(page: Id): Fastening = fastenings[page] ?: Fastening(emptyList())

    /** [p], a strip or sticker just laid, holds something down: a small firm tick says so (OBJECT-11). */
    fun tellHeld(p: Placed) {
        val on = fastening(p.parent).stuckTo(p.id)
        if (on.size > 1) view.performHapticFeedback(HapticFeedbackConstants.CONTEXT_CLICK)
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
    fun reach(page: Id, region: MmRect): MmRect = LyingArtist.reach(on(page), region)

    fun on(page: Id): List<Placed> = lying[page].orEmpty()
    fun item(id: Id): Placed? = byId[id]

    /** The live clippings by the page they lie on, lowest first. */
    val clips: Map<Id, List<ScriptureClip>>
        get() = lying.mapValues { (_, l) -> l.filterIsInstance<ScriptureClip>() }.filterValues { it.isNotEmpty() }

    /** Sets what lies on the pages; redraws the tiles where something came, went or changed. */
    fun set(all: Map<Id, List<Placed>>) {
        val before = byId; val held = fastenings
        fastenings = all.mapValues { (page, l) -> if (lying[page] == l) fastening(page) else Fastening(l) }
        // What has just been fastened down lies flatter, and what came loose lifts again (OBJECT-11).
        val flat = fastenings.values.flatMapTo(HashSet()) { it.held }; val wasFlat = held.values.flatMapTo(HashSet()) { it.held }
        lying = all
        byId = all.values.flatten().associateBy { it.id }
        loose = byId.values.filterIsInstance<ScriptureClip>().filter { it.unfinished }
        for ((id, p) in byId) { val o = before[id]; if (o != p || (id in flat) != (id in wasFlat)) { redraw(p); if (o != null) redraw(o) } }
        for ((id, o) in before) if (id !in byId) redraw(o)
        // One just laid down and changed at once is drawn over its page as it is now, not as it landed.
        for (l in landing.toList()) { val p = byId[l.item.id]; if (p == null) landing -= l else if (p != l.item) land(p) }
        clipPainter?.keepOnly(byId.keys)
        floats?.keepOnly(byId.keys + setOfNotNull(pending?.id))
        view.invalidate()
    }

    // ---- Hanging off the edge (OBJECT-27) ----

    private class Hung(val of: List<Placed>, val paper: MmRect, val things: List<Placed>)
    private val hung = HashMap<Id, Hung>()

    /** What lies on [page] and reaches past its edge, lowest first. Main thread only. */
    fun hanging(page: Id): List<Placed> {
        val l = on(page)
        if (l.isEmpty()) return emptyList()
        val paper = paperOn(page) ?: return emptyList()
        hung[page]?.takeIf { it.of === l && it.paper == paper }?.let { return it.things }
        return l.filter { Overhang.hangs(it, paper) }.also { hung[page] = Hung(l, paper, it) }
    }

    /** [hanging], with what has just been laid down or is still being placed. */
    private fun hangingNow(page: Id): List<Placed> {
        val new = listOfNotNull(pending) + landing.map { it.item }
        if (new.isEmpty()) return hanging(page)
        val paper = paperOn(page) ?: return emptyList()
        return (new.filter { it.parent == page && Overhang.hangs(it, paper) } + hanging(page)).distinctBy { it.id }
    }

    /** The places of what hangs off [page] and meets [near], with room for shadows. */
    fun hangingAreas(page: Id, near: MmRect): List<MmRect> = hangingNow(page).map { it.area(ObjectArt.REACH_MM) }.filter { it.intersects(near) }

    /** [paper] of [page], as far as anything hanging off it within [near] reaches. */
    fun reachOf(page: Id, paper: MmRect, near: MmRect): MmRect = hangingAreas(page, near).fold(paper) { r, a -> r.union(a) }

    /** Whether something hanging off [paper] covers its point ([x], [y]), which is past its edge. */
    fun hangsOver(paper: Id, x: Double, y: Double): Boolean =
        paperOn(paper)?.contains(x, y) == false && hanging(paper).any { p -> !isLettering(p) && p.placement.toLocal(x, y).let { p.holds(it.x, it.y) } }

    /** [p]'s shape in the view's pixels, or null when its paper is not shown. */
    private fun shape(p: Placed, k: Float): Path? {
        val (x, y) = where(p.parent, p.xMm, p.yMm) ?: return null
        val m = Matrix().apply { setScale(k * p.scale, k * p.scale); postRotate(p.rotDeg); postTranslate(x, y) }
        return (p.surface.outline ?: Outline.rect(p.widthMm, p.heightMm)).toPath().apply { transform(m) }
    }

    /** Adds the shapes of what hangs off [page] and takes ink to [area], in the view's pixels. */
    fun addHanging(area: Path, page: Id, k: Float) {
        for (p in hanging(page)) if (!isLettering(p) && p.id !in lifted) shape(p, k)?.let { area.op(it, Path.Op.UNION) }
    }

    /**
     * Draws the parts of things that hang off [page], over whatever lies beside it: its tiles there
     * ([tiles] draws them for an area of the page), then fresh ink and what has just landed, then
     * [wet], the ink under the pen, on the pieces only. The canvas and the rest are as in [drawExtras].
     */
    fun drawHanging(canvas: Canvas, page: Id, k: Float, ox: Double, oy: Double, view: MmRect, covered: List<Pair<MmRect, Long>>, tiles: (MmRect) -> Unit, wet: () -> Unit) {
        val paper = paperOn(page) ?: return
        val areas = hangingAreas(page, view)
        if (areas.isEmpty()) return
        fun x(mm: Double) = ((mm - ox) * k).toFloat()
        fun y(mm: Double) = ((mm - oy) * k).toFloat()
        val all = areas.reduce { a, b -> a.union(b) }
        canvas.save()
        if (areas.size == 1) canvas.clipRect(x(all.minX), y(all.minY), x(all.maxX), y(all.maxY))
        else canvas.clipPath(Path().apply { for (a in areas) addRect(x(a.minX), y(a.minY), x(a.maxX), y(a.maxY), Path.Direction.CW) })
        // An endless side lies far beyond what a canvas can hold.
        canvas.clipOutRect(x(maxOf(paper.minX, view.minX - FAR_MM)), y(maxOf(paper.minY, view.minY - FAR_MM)), x(minOf(paper.maxX, view.maxX + FAR_MM)), y(minOf(paper.maxY, view.maxY + FAR_MM)))
        tiles(MmRect(maxOf(all.minX, view.minX), maxOf(all.minY, view.minY), minOf(all.maxX, view.maxX), minOf(all.maxY, view.maxY)))
        drawExtras(canvas, page, k, ox, oy, covered)
        if (live.wetAnywhere) {
            val on = Path().also { addHanging(it, page, k) }
            if (!on.isEmpty) { canvas.clipPath(on); wet() }
        }
        canvas.restore()
    }

    /** [p]'s place on its page shows something stale: its tiles redraw. */
    private fun redraw(p: Placed) = tiles.invalidate(p.parent, p.area(ObjectArt.REACH_MM))

    /** Rectangle [r] of [p]'s own millimetres as an upright box on its page. */
    private fun onParent(p: Placed, r: MmRect): MmRect {
        val pl = p.placement
        val c = listOf(pl.toView(r.minX, r.minY), pl.toView(r.maxX, r.minY), pl.toView(r.maxX, r.maxY), pl.toView(r.minX, r.maxY))
        return MmRect(c.minOf { it.x }, c.minOf { it.y }, c.maxOf { it.x }, c.maxOf { it.y })
    }

    /** What lies on [page] where it meets [region], as the tiles, thumbnails and export draw it. */
    fun art(page: Id, region: MmRect, preview: Boolean = true, lifted: Set<Id> = this.lifted): List<LyingArt> =
        LyingArtist(clipPainter?.art, objectArt, bag, paperArgb) { id, r -> doc.inkIn(id, r, withPreview = preview).map { it.portion to style(it.style) } }
            .art(on(page).filter { it.id !in lifted && it.id != typing }, fastening(page), region)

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
                for (m in riding) { redraw(m); (m as? ScriptureClip)?.let { c -> clipPainter?.art?.layout(c)?.let { l -> clipPainter?.seed(c, l) } } }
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
        set(v) { val was = field; field = v; if (v == null && was != null && was.id !in byId) floats?.forget(was.id); view.invalidate() }

    /** How wide lettering about to be typed may run, as the pen pulls it out on a paper, or null. */
    var room: Pair<Id, MmRect>? = null
        set(v) { field = v; view.invalidate() }
    private val roomPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.STROKE; color = (Ui.ACCENT and 0xFFFFFF) or 0x90000000.toInt(); strokeWidth = Ui.dp(view.context, 1.5f) }

    /** A point of [paper] in the view's pixels, or null when it is not shown. */
    fun toView(paper: Id, xMm: Double, yMm: Double): Pair<Float, Float>? = where(paper, xMm, yMm)

    /** Something new to the page still being placed, floating in the fingers (OBJECT-09, NAV-11), or null. */
    var pending: PlacedObject? = null
        set(v) { val was = field; field = v; if (v == null && was != null && was.id !in byId) floats?.forget(was.id); view.invalidate() }

    private class Landing(val item: Placed, val epoch: Long)
    private val landing = ArrayList<Landing>()

    /** Something is still drawn over its page, frame after frame, until the tiles there show it. */
    val stillLanding: Boolean get() = landing.isNotEmpty()

    /** Draws [p] over its page until the page's tiles have caught up with it. */
    fun land(p: Placed) {
        redraw(p)
        landing.removeAll { it.item.id == p.id }
        landing += Landing(p, tiles.epochNow)
        view.invalidate()
    }

    /** What floats over the page while it moves, turns and grows. */
    private var floating: Floating? = null
    private val floats: Floating? get() = floating ?: objectArt?.let { art -> bag?.let { b ->
        Floating(art, b, tiles.meshes) { o -> doc.inkIn(o.id, NotebookShelf.EVERYWHERE).map { it.portion to style(it.style) } }
    } }.also { floating = it }

    /** A finger rests on [p] and may be about to lift it: it is drawn ready, with all it is joined to. */
    fun ready(p: Placed) {
        if (held != null || fixed(p)) return
        val k = where(p.parent, 1.0, 0.0)?.let { (x, _) -> x - where(p.parent, 0.0, 0.0)!!.first } ?: return
        fastening(p.parent).grip(p.id).with.ifEmpty { listOf(p) }.forEach { if (it is ScriptureClip) clipPainter?.prepare(it, k, paperArgb) }
        floats?.prepare(fastening(p.parent).grip(p.id).with.filterIsInstance<PlacedObject>().ifEmpty { listOfNotNull(p as? PlacedObject) }, k, dark, paperArgb)
    }

    /** [p] floating over the page: held, being placed or landing. */
    private fun drawFloatingItem(canvas: Canvas, p: Placed, k: Float, lifted: Boolean) {
        val (x, y) = where(p.parent, p.xMm, p.yMm) ?: return
        when (p) {
            is ScriptureClip -> clipPainter?.draw(canvas, p, x, y, k, paperArgb, lifted = lifted)
            is PlacedObject -> {
                val f = floats ?: return
                canvas.save()
                canvas.translate(x, y); canvas.rotate(p.rotDeg); canvas.scale(k * p.scale, k * p.scale)
                f.draw(canvas, p, k, lifted, moving = held != null, dark, paperArgb)
                canvas.restore()
            }
        }
    }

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
            val at = e.item.area(1.0)
            // Every tile on screen shows it: the rest are drawn afresh when they are next looked at.
            if (covered.none { (r, epoch) -> epoch < e.epoch && r.intersects(at) }) { tiles.dropBefore(page, at, e.epoch); l.remove(); continue }
            if (e.item.id !in lifted) drawFloatingItem(canvas, e.item, k, lifted = false)
            view.postInvalidateOnAnimation()
        }
    }

    /** The paper fresh tints on [p] blend against, or null over a picture. */
    private fun paperOf(p: Placed): Int? = when (p) {
        is ScriptureClip -> clipPainter?.art?.look(p.sourceBook)?.binding?.paperArgb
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
    fun glow(id: Id) { glowing = id; glowSince = SystemClock.uptimeMillis(); view.invalidate() }

    private val gripPaint = Paint(Paint.ANTI_ALIAS_FLAG)
    private val glowPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.STROKE }

    /** A soft warm lamplight round [p] that fades, like the lit verse (CLIP-08, XREF-10). */
    private fun drawGlow(canvas: Canvas, p: Placed, k: Float) {
        val t = (SystemClock.uptimeMillis() - glowSince) / GLOW_MS.toFloat()
        if (t >= 1f) { glowing = null; return }
        val (x, y) = where(p.parent, p.xMm, p.yMm) ?: return
        canvas.save(); canvas.translate(x, y); canvas.rotate(p.rotDeg); canvas.scale(p.scale, p.scale)
        glowPaint.strokeWidth = 2.4f * k
        glowPaint.maskFilter = BlurMaskFilter(2f * k, BlurMaskFilter.Blur.NORMAL)
        val e = 1f - t * t
        glowPaint.color = ((e * (if (dark) 0x70 else 0x90)).toInt() shl 24) or 0xFFC861
        val v = p.visible.outset(1.2)
        canvas.drawRect(v.minX.toFloat() * k, v.minY.toFloat() * k, v.maxX.toFloat() * k, v.maxY.toFloat() * k, glowPaint)
        canvas.restore()
        view.postInvalidateOnAnimation()
    }

    /** The selected thing's grip, and what is held or still being placed, raised above everything at its moving place. */
    fun drawHeld(canvas: Canvas, k: Float) {
        if (held == null) for (p in (listOfNotNull(selected?.let(byId::get)) + loose).distinctBy { it.id }) {
            // Lettering rewraps from either side (LETTER-03).
            for ((x, y) in ClipGestures.gripsIn(p, view.height) { x, y -> where(p.parent, x, y) }) ClipGestures.drawGrip(canvas, x, y, view.context, gripPaint)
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
            val c = Ui.dp(view.context, 5f); canvas.drawRoundRect(l, t, r, m, c, c, roomPaint)
        }
        pending?.let { drawFloatingItem(canvas, it, k, lifted = true) }
        if (tweezers) (pending ?: selected?.let(byId::get)?.takeIf { held == null && !fixed(it) })?.let { p ->
            val t = ClipGestures.turnOn(p, k / view.resources.displayMetrics.density)
            val (x, y) = where(p.parent, t.x, t.y) ?: return@let
            ClipGestures.drawTurn(canvas, x, y, view.context, gripPaint)
        }
    }

    /** Ink on [id] changed over [r] of its own millimetres: its paper's tiles redraw. False when it is not here. */
    fun inkChanged(id: Id, r: MmRect, how: TileCache.Change): Boolean {
        val p = byId[id] ?: return false
        tiles.changed(p.parent, onParent(p, r), how)
        painter.dropSnap(p.parent); clipPainter?.inkChanged(id); floats?.forget(id)
        return true
    }

    /** What the finger gestures carry: something still being placed keeps its place itself, as it is not on the paper yet. */
    fun carry(v: Placed?) { if (pending != null && (v == null || v.id == pending?.id)) { if (v != null) pending = v as PlacedObject } else held = v }

    /** Everything on [paper] under its point ([x], [y]), topmost first. */
    fun at(paper: Id, x: Double, y: Double): List<Placed> {
        // Small things are easier to take hold of a little outside their edge.
        val k = where(paper, 1.0, 0.0)?.let { (a, _) -> a - where(paper, 0.0, 0.0)!!.first } ?: return emptyList()
        val slop = (Ui.dp(view.context, 6f) / k).toDouble()
        return on(paper).asReversed().filter { p ->
            val l = p.placement.toLocal(x, y)
            // Lettering is taken by its letters, never by the empty room in its box (LETTER-04).
            lettersOf(p)?.let { return@filter it.near(l.x, l.y, slop / p.scale) }
            val small = min(p.visible.width, p.visible.height) * p.scale < SMALL_MM
            p.holds(l.x, l.y, if (small) slop / p.scale else 0.0)
        }
    }

    /** Whether point ([x], [y]) of [paper] is on something lying there (ink begun there is that thing's own, OBJECT-01). */
    fun covers(paper: Id, x: Double, y: Double): Boolean = topAt(paper, x, y) != null
    /** The topmost thing on [paper] that takes ink at ([x], [y]). */
    fun topAt(paper: Id, x: Double, y: Double): Id? = on(paper).lastOrNull { p -> !isLettering(p) && p.placement.toLocal(x, y).let { p.holds(it.x, it.y) } }?.id
    /** Ink in [s] as it shows on [thing]: a clipping follows the paper of its Bible (CREATE-14), all else has a surface of its own. */
    fun shown(thing: Id, s: BrushStyle): BrushStyle = (byId[thing] as? ScriptureClip)?.let { c -> clipPainter?.art?.binding(c)?.ink?.of(s) } ?: s

    /** Whether something that cannot be seen through lies over point ([x], [y]) of [paper]. */
    fun hides(paper: Id, x: Double, y: Double): Boolean =
        on(paper).any { p -> !isLettering(p) && (p as? PlacedObject)?.look?.opaque != false && p.placement.toLocal(x, y).let { p.holds(it.x, it.y) } }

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

    /** The part of [stack] past the edge of [paper]: what hangs off one page lies over the pages beside it and all that is on them (OBJECT-27). */
    fun hangingStack(paper: Id, dy: Double = 0.0, erasing: Boolean = false): List<SurfaceStack.Layer> {
        val edge = paperOn(paper) ?: return emptyList()
        val over = hanging(paper).mapTo(HashSet()) { it.id }
        if (over.isEmpty()) return emptyList()
        return stack(paper, dy, erasing).filter { it.placed.surface in over }.map { l ->
            val at = l.placed.placement
            SurfaceStack.Layer(l.placed, covers = l.covers and Region { x, y -> at.toView(x, y).let { !edge.contains(it.x, it.y - dy) } })
        }
    }

    /** Leaves what lies on [paper] out of the canvas's clip, so light on the paper does not fall over it. */
    fun clipOut(canvas: Canvas, paper: Id, k: Float) {
        for (p in on(paper)) {
            if (isLettering(p)) continue // light falls on the paper all round its letters
            canvas.clipOutPath(shape(p, k) ?: return)
        }
    }

    private companion object {
        val NOWHERE = Region { _, _ -> false }
        const val GLOW_MS = 1600L
        const val FAR_MM = 50.0
        /** Things narrower than this can be taken hold of a little outside their edge. */
        const val SMALL_MM = 14.0
    }
}
