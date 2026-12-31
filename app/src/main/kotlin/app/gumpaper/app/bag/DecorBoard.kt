package app.gumpaper.app.bag

import android.animation.ValueAnimator
import android.annotation.SuppressLint
import android.content.Context
import android.graphics.Canvas
import android.graphics.Matrix
import android.graphics.Paint
import android.graphics.RectF
import android.graphics.drawable.GradientDrawable
import android.view.Gravity
import android.view.HapticFeedbackConstants
import android.view.MotionEvent
import android.view.View
import android.view.ViewConfiguration
import android.widget.FrameLayout
import android.widget.LinearLayout
import android.widget.PopupWindow
import android.widget.TextView
import app.gumpaper.app.letters.LetterEditor
import app.gumpaper.app.pictures.LookCard
import app.gumpaper.app.pictures.ObjectArt
import app.gumpaper.app.surface.ClipGestures
import app.gumpaper.app.surface.Floating
import app.gumpaper.app.surface.LiveInk
import app.gumpaper.app.surface.Pen
import app.gumpaper.app.surface.PenWriter
import app.gumpaper.app.surface.StillScene
import app.gumpaper.app.ui.HoldMenu
import app.gumpaper.app.ui.IconDrawable
import app.gumpaper.app.ui.Ui
import app.gumpaper.core.Id
import app.gumpaper.core.MmRect
import app.gumpaper.core.MmSize
import app.gumpaper.core.bag.BagContents
import app.gumpaper.core.bag.CoverPen
import app.gumpaper.core.bag.LabelInk
import app.gumpaper.core.model.BrushStyle
import app.gumpaper.core.model.CutShape
import app.gumpaper.core.model.Fastening
import app.gumpaper.core.model.LetterAlign
import app.gumpaper.core.model.LetterStyle
import app.gumpaper.core.model.ObjectLook
import app.gumpaper.core.model.Picture
import app.gumpaper.core.model.Place
import app.gumpaper.core.model.Placed
import app.gumpaper.core.model.PlacedObject
import app.gumpaper.core.model.Sheet
import app.gumpaper.core.model.Stationery
import app.gumpaper.core.model.SurfaceKind
import app.gumpaper.core.model.ToolType
import app.gumpaper.ink.Strokes
import app.gumpaper.ink.TileRenderer
import app.gumpaper.store.Workshop
import app.gumpaper.text.decor.Decor
import app.gumpaper.text.layout.BibleBinding
import app.gumpaper.text.letter.LetterSetting
import app.gumpaper.text.letter.LetterTypesetter
import app.gumpaper.text.letter.Lettering
import app.gumpaper.text.paste.TypedText
import kotlin.math.abs
import kotlin.math.cos
import kotlin.math.hypot
import kotlin.math.min
import kotlin.math.sin

/**
 * A cover, a spine or a divider's face brought up close to decorate it (BAG-14, BAG-17,
 * LETTER-01), as if it were a page of a notebook (owner, 2026-12-23): lifted out of the bag onto the
 * desk, with the bag open beside it and staying open from pick to pick (BAG-22). It is brought close,
 * slid and turned like paper under the hand ([PieceCamera]), and whatever is picked from the bag
 * works here as it does on paper. The pen in hand writes and rubs out, tape is pulled, stickers and
 * paper are laid down, lettering is typed where it is tapped, and what lies there is moved, turned
 * and sized with the same hands and holds each other the same way (OBJECT-10). Each change is saved
 * at once, as one undo step of the workshop.
 */
@SuppressLint("ViewConstructor")
internal class DecorBoard(
    context: Context,
    private val workshop: Workshop,
    private val on: Wearer,
    private val bag: BagAtHand.Bag,
    private val desk: PictureDesk?,
    /** Where it lay in the bag, on this view, to be lifted from and put back to; null for what lay nowhere. */
    private val from: Seen? = null,
    /** Whether the bag opens beside it at once. */
    private val opensBag: Boolean = false,
    /** What was just made ("Bible", "notebook") when this is the last step of making it (CREATE-11), else null. */
    private val finishing: String? = null,
    private val store: DecorStore = BagStore(workshop),
    /** What the satchel and the open bag lie over, when that is more than this. */
    private val over: FrameLayout? = null,
    /** Leaves it, or null when something else does. */
    private val onClose: (() -> Unit)?,
) : FrameLayout(context) {
    private val art: BagArt get() = bag.art
    private fun styles(): List<LetterStyle> = workshop.contents.lettering().mapNotNull { it.stationery.style?.let(art.styleOf) as? LetterStyle }

    enum class Kind { COVER, SPINE, FACE,
        /** The blank card a sticker is made on (TOOL-15). */
        CARD }

    /** What is decorated: its key, its size and colour, where things go on it, and how it is drawn with what lies on it. */
    class Wearer(val id: Id, val kind: Kind, val widthMm: Float, val heightMm: Float, val area: RectF, val argb: Int,
        /** The divider or book that is out of the bag while this is on the desk. */
        val lifts: Id? = null,
        /** What stands above it, such as a divider's tab. */
        val aboveMm: Float = 0f,
        /** Whether a tool or holder lies over this point of it. */
        val covered: (Float, Float) -> Boolean = { _, _ -> false },
        /** A finger's tap at a point of it, shown in the view given: true when it did something, such as opening a pouch. */
        val tapped: (Float, Float, View) -> Boolean = { _, _, _ -> false },
        /** Whether something on it moves by itself now. */
        val busy: () -> Boolean = { false },
        val ink: Ink,
        val draw: (Canvas, pxPerMm: Float, decor: Decor) -> Unit)

    /**
     * How it is written on: what takes the ink at a point of it (nothing where [at] gives null), and
     * how a working copy of that ink is shown while the pen is down (all null: what is stored).
     * [show] says whether the line under the pen was drawn again by itself, so nothing else need be.
     */
    class Ink(val meshes: Strokes.MeshCache, val at: (Float, Float) -> Spot?, val show: (owner: Id?, base: LabelInk?, line: LiveLine?, decor: Decor?) -> Boolean)

    /** Part of the bag that takes ink: its key, its own ink in its millimetres, and where a point of the whole lies in those. */
    class Spot(val owner: Id, val base: LabelInk, val local: (Float, Float) -> FloatArray)

    // ---- What lies on it ----

    private var decor = Decor.NONE
    private var pieces: List<PlacedObject> = emptyList()
    private var fastening = Fastening(emptyList())
    /** Words set since, by the name their pieces give them. */
    private val set = HashMap<Id, Lettering>()

    private fun placed(id: Id, l: Lettering, x: Double, y: Double, rot: Float, scale: Float): Decor.Piece =
        Decor.lettering(id, on.id, l, x, y, rot, scale, topKey()).also { set[it.item.letters!!] = l }
    private fun words(o: PlacedObject): Lettering = set.getValue(o.letters!!)
    /** [o] with what it carries: its words, or the ink written on it. */
    private fun piece(o: PlacedObject): Decor.Piece = if (o.letters != null) Decor.Piece(o, lettering = words(o)) else Decor.Piece(o, decor.pieces.firstOrNull { it.id == o.id }?.ink ?: LabelInk.BLANK)

    /** Above everything there (OBJECT-09). */
    private fun top(): Long = (pieces.maxOfOrNull { Placed.stackValue(it.stackKey) } ?: 0L) + 1
    private fun topKey() = Placed.stackKeyOf(top())

    private fun load() {
        val now = art.decor.decor(on.id, store.laid(on.id))
        if (now === decor) return
        val inkWas = decor.pieces.associate { it.id to DecorArt.stampOf(it.ink) }
        for (p in now.pieces) if (inkWas[p.id].let { it != null && it != DecorArt.stampOf(p.ink) }) floating.forget(p.id)
        decor = now
        for (p in now.pieces) p.lettering?.let { set[p.item.letters!!] = it }
        pieces = now.pieces.map { it.item }; fastening = Fastening(pieces)
        floating.keepOnly(pieces.mapTo(HashSet()) { it.id })
        // Here things come up at a touch, so they are drawn ready as soon as they lie there.
        if (width > 0) floating.prepare(pieces.filter { it.letters == null }, camera.whole().k, BibleBinding.dark(on.argb), on.argb)
        if (pieces.none { it.id == face.selected }) face.selected = null
        redraw()
    }

    /** What lies there without what is in the fingers or being typed, so all of it is one still picture meanwhile. */
    private var resting: Triple<Decor, Set<Id>, Decor>? = null
    private fun resting(without: Set<Id>): Decor =
        if (without.isEmpty()) decor else (resting?.takeIf { it.first === decor && it.second == without } ?: Triple(decor, without, decor.without(without)).also { resting = it }).third

    private fun save(next: List<Decor.Piece>) {
        store.setDecor(on.id, Decor.of(next))
        load(); refresh()
    }
    private fun change(to: List<Decor.Piece>) { val by = to.associateBy { it.id }; save(decor.pieces.map { by[it.id] ?: it }) }
    private fun add(p: Decor.Piece) = save(decor.pieces + p)
    private fun remove(ids: Set<Id>) = save(decor.pieces.filter { it.id !in ids })
    private fun undo() { store.undo(); load(); refresh(); redraw() }
    private fun redo() { store.redo(); load(); refresh(); redraw() }

    // ---- How close it is ----

    /** A spine lies on its side when it has words along it, so they read straight. */
    private fun lying() = on.kind == Kind.SPINE && decor.pieces.mapNotNull { it.lettering }.let { l -> l.isNotEmpty() && l.none { it.setting.stacked } }

    private val face = Face()
    private val camera = PieceCamera(face, on, ::lying, ::openDesk) { refreshWhole() }
    private val seen get() = camera.seen

    /** The part of the desk that nothing stands over: not the bag, nor the buttons above and below. */
    private fun openDesk(): RectF = atHand.free(this).apply {
        top = maxOf(top, inTop.toFloat()) + Ui.dp(context, 76f)
        bottom = maxOf(bottom - inBottom - Ui.dp(context, 146f), top + 1f)
    }

    /** The bag was opened or shut beside it. */
    private fun bagMoved() { menu?.dismiss(); tell(); onBag(atHand.openBag != null); layoutChrome(); if (isLaidOut && editor == null && !leaving) camera.fit() }
    /** Told when the bag beside it opens or shuts. */
    internal var onBag: (Boolean) -> Unit = {}

    // ---- The view of it ----

    private val middle = CentrePull(face, on.kind, on.area)
    internal val gestures = ClipGestures(face)
    private var typing: Id? = null
    /** The piece with all that lies still on it, kept as it was drawn while it is slid or turned or a line is written on it. */
    private val still = StillScene("piece", picture = false)
    private var stillOf: Decor? = null
    private var stillK = 0f
    /** What wears it all looks different. */
    internal fun redraw() { still.invalidate(); face.invalidate() }
    /** How far it has come out of the bag onto the desk, up to 1: the worktable shows through until then. */
    private var out = 1f

    private inner class Face : View(context), ClipGestures.Host {
        private val table = Paint().apply { color = Ui.palette.table }
        private val chrome = Paint(Paint.ANTI_ALIAS_FLAG)
        private val m = Matrix()
        override val view get() = this
        override val pxPerMm get() = seen.k
        override val turnDeg get() = seen.turn
        override var held: Placed? = null
            set(v) {
                val was = field; field = v
                // All it is joined to comes up with it (OBJECT-13).
                if (v != null && was?.id != v.id) { from = pieces.firstOrNull { it.id == v.id }; riding = fastening.grip(v.id).with.map { it as PlacedObject } }
                if (v == null) { from = null; riding = emptyList(); middle.release() }
                invalidate()
            }
        private var from: PlacedObject? = null
        private var riding: List<PlacedObject> = emptyList()
        override var selected: Id? = null
            set(v) { field = v; invalidate() }
        override fun clipById(id: Id) = pieces.firstOrNull { it.id == id }
        override fun clipAt(x: Float, y: Float) = clipsAt(x, y).firstOrNull()
        override fun clipsAt(x: Float, y: Float): List<Placed> {
            val (mx, my) = seen.toMm(x, y); val slop = Ui.dp(context, 12f).toDouble() / seen.k
            // What is really under the finger comes before what is only near it.
            return pieces.asReversed().filter { o ->
                val at = o.placement.toLocal(mx, my)
                if (o.letters != null) art.decor.piece(piece(o)).shapes.near(at.x, at.y, slop / o.scale)
                // A small sticker can be taken a little outside its edge.
                else o.holds(at.x, at.y, if (min(o.visible.width, o.visible.height) * o.scale < SMALL_MM) slop / o.scale else 0.0)
            }.sortedBy { o -> if (o.letters != null || o.placement.toLocal(mx, my).let { o.holds(it.x, it.y) }) 0 else 1 }
        }
        override fun pulled(c: Placed) = middle.pulled(c, seen.k)
        override fun fixed(c: Placed) = fastening.grip(c.id).fixed
        override fun toParent(c: Placed, x: Float, y: Float) = seen.toMm(x, y)
        override fun toView(c: Placed, xMm: Double, yMm: Double) = seen.toView(xMm, yMm)

        /** [o] off its place, over everything else. */
        private fun float(canvas: Canvas, o: PlacedObject, lifted: Boolean) {
            canvas.save(); canvas.translate(o.xMm.toFloat() + if (o.letters != null && lifted) 0.4f else 0f, o.yMm.toFloat() + if (o.letters != null && lifted) 0.9f else 0f); canvas.rotate(o.rotDeg); canvas.scale(o.scale, o.scale)
            // Letters are few and stay sharp drawn as they are.
            if (o.letters != null) { if (lifted) art.letters.drawLift(canvas, art.decor.piece(piece(o)), 0x46000000, 0.7f) }
            else floating.draw(canvas, o, seen.k, lifted, moving = true, BibleBinding.dark(on.argb), on.argb)
            canvas.restore()
            if (o.letters != null) art.decor.letters(canvas, piece(o), on.argb, seen.k)
        }

        override fun onDraw(canvas: Canvas) {
            table.alpha = (255 * out).toInt()
            canvas.drawRect(0f, 0f, width.toFloat(), height.toFloat(), table)
            canvas.save()
            canvas.translate(seen.x, seen.y); canvas.rotate(seen.turn); canvas.scale(seen.k, seen.k); canvas.translate(-seen.xMm, -seen.yMm)
            piece(canvas, resting(riding.mapTo(HashSet()) { it.id }.apply { typing?.let(::add); held?.let { add(it.id) } }))
            (held as? PlacedObject)?.let { h ->
                val f = from
                // Only what lies lowest casts the shadow of being held: the rest is stuck to it.
                if (f == null || riding.size < 2) float(canvas, h, true)
                else riding.forEachIndexed { i, m -> float(canvas, if (m.id == h.id) h else Fastening.carried(m, f, h) as PlacedObject, i == 0) }
            }
            strip.strip?.let { float(canvas, it, true) }
            middle.draw(canvas)
            canvas.restore()
            if (typing != null) return
            val s = held ?: selected?.let(::clipById)?.takeIf { !fixed(it) } ?: return
            // Stacked words have no wrap to pull at.
            if ((s as PlacedObject).letters == null || !words(s).setting.stacked) for (g in ClipGestures.gripsOn(s)) { val (x, y) = seen.toView(g.x, g.y); ClipGestures.drawGrip(canvas, x, y, context, chrome) }
            val t = ClipGestures.turnOn(s, seen.k / resources.displayMetrics.density); val (x, y) = seen.toView(t.x, t.y); ClipGestures.drawTurn(canvas, x, y, context, chrome)
        }

        /** It with [laid] on it, as recorded unless something there has changed; under moving fingers that is stretched a little before it is drawn afresh. */
        private fun piece(canvas: Canvas, laid: Decor) {
            val k = if (camera.moving && seen.k / stillK in 0.7f..1.5f) stillK else seen.k
            if (laid !== stillOf || k != stillK || on.busy()) { still.invalidate(); stillOf = laid; stillK = k }
            val above = on.aboveMm + ROUND_MM
            canvas.save(); canvas.translate(-ROUND_MM, -above); canvas.scale(1 / k, 1 / k)
            still.draw(canvas, ((on.widthMm + 2 * ROUND_MM) * k).toInt() + 1, ((on.heightMm + ROUND_MM + above) * k).toInt() + 1) { c ->
                c.save(); c.scale(k, k); c.translate(ROUND_MM, above); on.draw(c, k, laid); c.restore()
            }
            canvas.restore()
        }

        override fun onTouchEvent(e: MotionEvent) = touched(e)
    }

    private val floating = Floating(art.objects, art.bag, art.meshes) { o -> art.decor.ink.portions(piece(o).ink) }

    private var menu: PopupWindow? = null

    // ---- Stickers, paper and photos ----

    /** The Keepsake [item] is, where its use counts: only on the front of a book (TAG-14, TAG-15). */
    private fun keepsakeOf(item: BagContents.Item): Id? = item.stationery.keepsake.takeIf { on.kind == Kind.COVER }

    /**
     * Lays down one piece of [item] (a sticker, or a sheet off a pad), at ([xMm], [yMm]) or where
     * there is room, its handles out ready to be moved. With a roll of tape, takes it in hand.
     */
    internal fun lay(item: BagContents.Item, xMm: Double? = null, yMm: Double? = null) {
        val sheet = item.stationery.style?.let(art.styleOf) as? Sheet ?: return
        if (item.stationery.tool == ToolType.TAPE) { take(item); return }
        // A big sticker is made to fit a small cover.
        val a = on.area; val share = if (on.kind == Kind.SPINE) 0.86f else 0.7f
        val scale = minOf(1.0, a.width() * share / sheet.size.width, a.height() * share / sheet.size.height).toFloat()
        lay(ObjectArt.kindOf(item.stationery.tool), sheet.look, sheet.size, scale, keepsakeOf(item), xMm, yMm)
    }

    /** Shows [piece] with its handles out, ready to be moved. */
    internal fun show(piece: Id) { face.selected = piece }

    /** Lays down photo [p]. */
    internal fun lay(p: Picture) {
        val a = on.area
        val k = minOf(a.width() * 0.86 / p.widthPx, a.height() * 0.6 / p.heightPx, PHOTO_MM / maxOf(p.widthPx, p.heightPx))
        lay(SurfaceKind.PHOTO, ObjectLook(picture = p.hash).let { l -> desk?.run { starting.photo(bag, l) } ?: l }, MmSize(p.widthPx * k, p.heightPx * k), 1f, null, null, null)
    }

    private fun lay(kind: SurfaceKind, look: ObjectLook, size: MmSize, scale: Float, keepsake: Id?, xMm: Double?, yMm: Double?) {
        dropTool(); menu?.dismiss()
        val a = on.area; val w = size.width * scale; val h = size.height * scale
        // Zoomed in, it goes where the eye is.
        val near = if (camera.isWhole) null else openDesk().let { seen.toMm(it.centerX(), it.centerY()) }
        var x = xMm ?: near?.first?.coerceIn(a.left.toDouble(), a.right.toDouble()) ?: a.centerX().toDouble()
        var y = yMm ?: near?.second?.coerceIn(a.top.toDouble(), a.bottom.toDouble()) ?: a.centerY().toDouble(); var fit = 1f
        if (xMm == null) {
            if (near == null && on.kind == Kind.FACE) listOf(1f, 0.75f, 0.5f).firstNotNullOfOrNull { s -> clear(w.toFloat() * s + 2, h.toFloat() * s + 2)?.let { s to it } }?.let { (s, at) ->
                // Smaller, where only that lies clear of the tools.
                fit = s; x = at.centerX().toDouble(); y = at.centerY().toDouble()
            }
            // Never exactly over the one laid down before it.
            var tries = 0
            while (tries++ < 8 && pieces.any { hypot(it.centre.x - x, it.centre.y - y) < STEP_MM * 0.8 }) { y += STEP_MM; if (y > a.bottom - h / 2) { y = a.top + h / 2; x += STEP_MM / 2 } }
        }
        val o = Decor.item(Id.new(), on.id, kind, look, size, 0.0, 0.0, 0f, scale * fit, keepsake, topKey())
        val c = o.centre
        add(Decor.Piece(kept(middle.pulled(o.placedAt(xMm = x - c.x, yMm = y - c.y), seen.k) as PlacedObject))); middle.release()
        face.selected = o.id
        tellHeld(o.id)
    }

    /** [o] with its middle on what wears it, so it can always be taken hold of again. */
    private fun kept(o: PlacedObject): PlacedObject {
        val c = o.centre; val x = c.x.coerceIn(1.0, on.widthMm - 1.0); val y = c.y.coerceIn(1.0, on.heightMm - 1.0)
        return if (x == c.x && y == c.y) o else o.placedAt(xMm = o.xMm + x - c.x, yMm = o.yMm + y - c.y)
    }

    /** A small firm tick when a strip or sticker just laid holds something down (OBJECT-11). */
    private fun tellHeld(id: Id) { if (fastening.stuckTo(id).size > 1) performHapticFeedback(HapticFeedbackConstants.CONTEXT_CLICK) }

    // ---- The tool in hand ----

    /** A pen that shows up on this colour when none in the bag does; it stays out of the bag (CREATE-11). */
    private val spare: BagContents.Item by lazy {
        BagContents.Item(Stationery(Id.new(), workshop.bag, ToolType.PEN, workshop.keepStyle(CoverPen.spare(on.argb)), createdAt = 0), Place(on.id, 0.0, 0.0))
    }
    private fun shows(i: BagContents.Item) = (i.stationery.style?.let(art.styleOf) as? BrushStyle)?.let { CoverPen.shows(it, on.argb) } ?: false
    /** The pen to start with: the first at hand that can be read on this colour. */
    private fun firstPen(): BagContents.Item = (workshop.contents.quickSlots + workshop.contents.inkTools()).firstOrNull(::shows) ?: spare

    /** The satchel over it, with the eraser and all the bag's tools. */
    internal lateinit var atHand: BagAtHand
        private set

    /** What the pen does now: an ink tool or the eraser, a roll of tape, a lettering style or the tweezers. */
    internal var inHand: BagContents.Item = begun() ?: firstPen()
        private set
    /** The ink tool to go back to when something else is put away. */
    private var pen: BagContents.Item = inHand.takeIf { it.stationery.tool in BrushStyle.INK_TOOLS } ?: firstPen()

    /** The tool last used up close, unless it is a pen that can't be read on this; a new book begins with a pen for its name. */
    private fun begun(): BagContents.Item? = bag.inHand?.takeIf { finishing == null }?.let { id -> workshop.contents.items.firstOrNull { it.stationery.id == id } }
        ?.takeIf { it.stationery.trashedAt == null && it.stationery.tool.handy() && (it.stationery.tool !in BrushStyle.INK_TOOLS || shows(it)) }

    private fun ToolType.handy() = this in BrushStyle.INK_TOOLS || this == ToolType.ERASER || this == ToolType.TAPE || this == ToolType.LETTERING || this == ToolType.TWEEZERS

    /** The tool in hand when it writes or rubs out, else null. */
    internal val writing: BagContents.Item? get() = inHand.takeIf { it.stationery.tool in BrushStyle.INK_TOOLS || it.stationery.tool == ToolType.ERASER }
    /** The roll in hand, or null. */
    internal val rolling: BagContents.Item? get() = inHand.takeIf { it.stationery.tool == ToolType.TAPE }

    /** Takes a pen in hand at once. */
    internal fun startWriting() = take(firstPen())
    /** Takes [item] in hand to write with. */
    internal fun write(item: BagContents.Item) = take(item)

    /** Takes [item] in hand; the one before goes back to its place in the bag. */
    internal fun take(item: BagContents.Item) {
        dropTool(); menu?.dismiss(); face.selected = null
        inHand = item; bag.inHand = item.stationery.id
        if (item.stationery.tool in BrushStyle.INK_TOOLS) pen = item
        atHand.holding(item); tell()
    }

    /** Why [item] can't be used on it, for the bag beside it. */
    private fun whyNot(item: BagContents.Item) = if (item.stationery.tool == ToolType.HEADING) "Headings go on notebook pages. Everything else in your bag works here." else null

    /** Picked from the satchel or the bag beside it, which stays open (BAG-22). */
    internal fun pick(item: BagContents.Item) {
        val tool = item.stationery.tool; val again = item.stationery.id == inHand.stationery.id
        when {
            tool == ToolType.ERASER && again -> atHand.offerEraserSizes()
            tool.handy() -> if (again && tool !in BrushStyle.INK_TOOLS) take(pen) else take(item)
            else -> lay(item)
        }
    }

    /** Calls off a line or a strip half made. */
    private fun dropTool() { if (penDown) { writer.cancel(); penUp() }; strip.cancel(); face.invalidate() }

    /** The hint for what is in hand. */
    private fun tell() {
        val how = when (inHand.stationery.tool) {
            ToolType.ERASER -> "Rub out what is written here. Tap the eraser again for its size."
            ToolType.TAPE -> "Pull the tape from where it starts to where it ends. Tap the roll again to put it back."
            ToolType.LETTERING -> "Tap where the words go and type them."
            ToolType.TWEEZERS -> "Pick up anything lying here to move it, or tap it for its menu."
            else -> if (on.kind == Kind.CARD) if (atHand.openBag == null) "Draw your sticker, or pick anything from your bag: tape, stickers and lettering too. It is cut out round what is here."
                    else "Draw, or pick anything from your bag. Tap its buckle to shut it and choose the shape and border."
                else "Write, draw or pick anything from your bag. Two fingers bring it closer and turn it. Hold what lies here to move it."
        }
        hint.text = if (finishing != null && !store.canUndo) "Your $finishing is bound. Write its name on the cover, so you can tell it apart in your bag." else how
    }
    /** Says [words] where the hint is, until something else is picked. */
    internal fun say(words: String) { hint.text = words; hint.announceForAccessibility(words) }

    // ---- Hands on it ----

    /** Whether a finger does what the pen does: only until a stylus has been used, then fingers move things as over a page. */
    private fun fingerWorks(e: MotionEvent) = !byPen(e) && bag.fingersWrite() && !stylus
    private fun byPen(e: MotionEvent) = e.getToolType(0).let { it == MotionEvent.TOOL_TYPE_STYLUS || it == MotionEvent.TOOL_TYPE_ERASER }
    private var stylus = false

    /** What the hand on it does: the tool, moving something, sliding what is zoomed in, or nothing until it lifts. */
    private enum class Doing { NOTHING, TOOL, MOVING, SLIDING, ZOOMING, TAPPING }
    private var doing = Doing.NOTHING
    private var downX = 0f; private var downY = 0f; private var downAt = 0L; private var strayed = false
    private var lastX = 0f; private var lastY = 0f
    private val slop = Ui.dp(context, 10f)
    /** A finger has rested on something long enough: it comes up, and the line it began goes. */
    private val restedOn = Runnable {
        if (doing != Doing.TOOL && doing != Doing.SLIDING && doing != Doing.TAPPING || !gestures.canHold(downX, downY)) return@Runnable
        dropTool(); menu?.dismiss()
        if (gestures.hold(downX, downY) != null) doing = Doing.MOVING
    }

    private fun touched(e: MotionEvent): Boolean {
        if (leaving) return true
        when (e.actionMasked) {
            MotionEvent.ACTION_DOWN -> down(e)
            MotionEvent.ACTION_POINTER_DOWN -> if (doing == Doing.MOVING) gestures.touch(e) else if (e.pointerCount == 2 && !(doing == Doing.TOOL && byPen(e))) {
                // Two fingers bring it closer, whatever is in hand.
                removeCallbacks(restedOn); dropTool(); doing = Doing.ZOOMING
                camera.hold(e)
            }
            MotionEvent.ACTION_MOVE -> move(e)
            MotionEvent.ACTION_POINTER_UP -> if (doing == Doing.MOVING) gestures.touch(e) else if (doing == Doing.ZOOMING) { doing = Doing.NOTHING; camera.letGo() }
            MotionEvent.ACTION_UP, MotionEvent.ACTION_CANCEL -> { removeCallbacks(restedOn); up(e); doing = Doing.NOTHING; camera.letGo() }
        }
        return true
    }

    private fun down(e: MotionEvent) {
        menu?.dismiss(); camera.finish(); face.requestUnbufferedDispatch(e)
        downX = e.x; downY = e.y; lastX = e.x; lastY = e.y; downAt = e.eventTime; strayed = false
        val pen = byPen(e); if (pen) stylus = true
        val tool = inHand.stationery.tool; val tweezers = tool == ToolType.TWEEZERS
        // What is picked out has its handles, and moves at a touch of a finger or the tweezers.
        if ((!pen || tweezers) && face.selected != null || pen && tweezers) {
            if (gestures.penDown(null, e.x, e.y)) { gestures.touch(e); doing = Doing.MOVING; return }
            if (face.selected != null) { face.selected = null; doing = Doing.TAPPING; if (!pen) return }
        }
        if (pen) face.selected = null
        if (tweezers && pen) { doing = Doing.NOTHING; return }
        if (!pen && gestures.canHold(e.x, e.y)) { gestures.resting(e.x, e.y); postDelayed(restedOn, ViewConfiguration.getLongPressTimeout().toLong()) }
        doing = if (!pen && (tweezers || !fingerWorks(e))) Doing.SLIDING
            else if (tool == ToolType.LETTERING && e.getToolType(0) != MotionEvent.TOOL_TYPE_ERASER) Doing.TAPPING
            else if (use(e)) Doing.TOOL else Doing.NOTHING
    }

    private fun move(e: MotionEvent) {
        if (!strayed && hypot(e.x - downX, e.y - downY) > slop) { strayed = true; removeCallbacks(restedOn) }
        when (doing) {
            Doing.MOVING -> gestures.touch(e)
            Doing.TOOL -> if (penDown) writer.move(e) else if (strip.on != null) { val (x, y) = seen.toMm(e.x, e.y); strip.move(x, y); face.invalidate() }
            Doing.ZOOMING -> camera.spread(e)
            Doing.SLIDING -> if (strayed) camera.slide(e.x - lastX, e.y - lastY)
            Doing.TAPPING, Doing.NOTHING -> {}
        }
        lastX = e.x; lastY = e.y
    }

    private fun up(e: MotionEvent) {
        val off = e.actionMasked == MotionEvent.ACTION_CANCEL
        val quick = !off && !strayed && e.eventTime - downAt < ViewConfiguration.getLongPressTimeout()
        // A finger's tap on something lying there opens its menu, whatever is in hand.
        val tapped = quick && !byPen(e) && doing != Doing.MOVING && doing != Doing.ZOOMING && doing != Doing.NOTHING && inHand.stationery.tool.let { it != ToolType.LETTERING || !onWords(e.x, e.y) } && gestures.canHold(e.x, e.y)
        if (tapped) { dropTool(); if (gestures.penDown(null, e.x, e.y)) gestures.touch(e); return }
        if (quick && !byPen(e) && doing in TAPS && seen.toMm(e.x, e.y).let { (x, y) -> on.tapped(x.toFloat(), y.toFloat(), face) }) { dropTool(); redraw(); return }
        when (doing) {
            Doing.MOVING -> gestures.touch(e)
            Doing.TOOL -> if (penDown) { writer.up(e); if (penDown) penUp() } else if (strip.on != null) {
                val (x, y) = seen.toMm(e.x, e.y)
                if (off) strip.cancel() else strip.up(x, y).let { o -> if (o != null) laid(o) else say("Pull the pen across to lay tape.") }
                face.invalidate()
            }
            Doing.TAPPING -> if (quick && inHand.stationery.tool == ToolType.LETTERING) typeAt(e.x, e.y)
            Doing.SLIDING, Doing.ZOOMING, Doing.NOTHING -> {}
        }
    }

    /** Begins to use the tool in hand (or the pen's other end, which rubs out) where [e] landed; false where it can't be used. */
    private fun use(e: MotionEvent): Boolean {
        val (x, y) = seen.toMm(e.x, e.y); val item = inHand
        if (x < -EDGE_MM || y < -EDGE_MM - on.aboveMm || x > on.widthMm + EDGE_MM || y > on.heightMm + EDGE_MM) return false
        val rub = e.getToolType(0) == MotionEvent.TOOL_TYPE_ERASER || item.stationery.tool == ToolType.ERASER
        if (item.stationery.tool == ToolType.TAPE && !rub) {
            strip.down(on.id, item.stationery.style?.let(art.styleOf) as? Sheet ?: return false, on.widthMm, on.heightMm, x, y)
            return true
        }
        // A line may start a little off the edge.
        val spot = on.ink.at(x.toFloat().coerceIn(0f, on.widthMm), if (y < 0 && y > -EDGE_MM && on.aboveMm == 0f) 0f else y.toFloat().coerceAtMost(on.heightMm)) ?: return false
        val pen = if (rub) null else item.stationery.style?.let { id -> (art.styleOf(id) as? BrushStyle)?.let { Pen(it, id, item.stationery.keepsake) } } ?: return false
        penDown = writer.down(face, e, CoverInk(spot, pen), pen, rub, bag.eraser.px())
        return penDown
    }

    // ---- Tape ----

    private val strip by lazy { BagTape(face).also { it.ruled = { atHand.ruler.overlay.line != null } } }
    /** The strip [o] just pulled, on top of what lies there. */
    private fun laid(o: PlacedObject) {
        add(Decor.Piece(o.copy(surface = o.surface.copy(orderKey = topKey()), keepsake = keepsakeOf(inHand)))); tellHeld(o.id)
    }

    // ---- Lettering ----

    private fun onWords(vx: Float, vy: Float) = (face.clipAt(vx, vy) as? PlacedObject)?.letters != null
    /** The lettering style in hand was tapped at ([vx], [vy]): on words there to change them, elsewhere for new ones. */
    private fun typeAt(vx: Float, vy: Float) {
        (face.clipAt(vx, vy) as? PlacedObject)?.takeIf { it.letters != null }?.let { typeIn(it); return }
        val (x, y) = seen.toMm(vx, vy)
        if (x in on.area.left.toDouble()..on.area.right.toDouble() && y in on.area.top.toDouble()..on.area.bottom.toDouble()) begin(x, y, inHand.stationery.style?.let(art.styleOf) as? LetterStyle)
    }

    // ---- Writing ----

    private val liveInk by lazy { LiveInk(face, on.ink.meshes, null) }
    private val writer by lazy { PenWriter(null, null, null) { art.brushOf(it) ?: error("missing brush style $it") } }
    private var penDown = false
    private fun penUp() { penDown = false; on.ink.show(null, null, null, null); redraw() }

    private inner class CoverInk(private val spot: Spot, pen: Pen?) : BagInkTarget(store, art.decor, spot.owner, spot.base, liveInk, pen, cover = on.kind == Kind.COVER) {
        /** View pixels to the millimetres of what takes the ink, which may be turned: three points fix it. */
        private val m = Matrix().also { m ->
            val from = floatArrayOf(0f, 0f, 100f, 0f, 0f, 100f)
            val to = FloatArray(6)
            for (i in 0 until 3) { val (x, y) = seen.toMm(from[i * 2], from[i * 2 + 1]); val q = spot.local(x.toFloat(), y.toFloat()); to[i * 2] = q[0]; to[i * 2 + 1] = q[1] }
            m.setPolyToPoly(from, 0, to, 0, 3)
        }
        override val pxPerMm = seen.k; override val view: View get() = face
        override fun viewToSurface() = Matrix(m)
        override fun eraserCursor(at: Triple<Float, Float, Float>?) = face.invalidate()
        override fun show(base: LabelInk, line: LiveLine?, decor: Decor?) { if (!on.ink.show(spot.owner, base, line, decor)) still.invalidate(); face.invalidate() }
        override fun ended() { penUp(); load(); refresh() }
    }

    /** BAG-14: a picture from the tablet, or the one just copied. */
    private fun addPhoto(from: View) {
        val desk = desk ?: return
        dropTool(); menu?.dismiss(); face.selected = null
        val copied = desk.copied()
        if (copied == null) { desk.pick(::lay); return }
        menu = HoldMenu.show(this, RectF(tools.left + from.left.toFloat(), tools.top + from.top.toFloat(), tools.left + from.right.toFloat(), tools.top + from.bottom.toFloat()), "Add a photo", listOf(
            HoldMenu.Item(IconDrawable.Icon.PASTE, "Paste the copied one") { copied(::lay) },
            HoldMenu.Item(IconDrawable.Icon.PICTURE, "Choose from the tablet") { desk.pick(::lay) },
        ), sides = listOf(HoldMenu.Side.ABOVE, HoldMenu.Side.RIGHT))
    }

    // ---- Changing what is there ----

    /** The open shape and frame card (test hook), or null. */
    internal var lookCard: LookCard? = null
        private set
    private fun closeLook(): Boolean { val v = lookCard ?: return false; lookCard = null; removeView(v); return true }

    /** OBJECT-17 to OBJECT-20: the shape, edge, frame or crop of [o], with its ink as it is. */
    private fun shape(o: PlacedObject) {
        closeLook(); face.selected = null
        val ink = art.decor.ink.portions(piece(o).ink); val renderer = TileRenderer(art.meshes)
        lookCard = LookCard(context, "Shape and frame", o.surface.size!!, o.look, o.scale, CutShape.entries, canCrop = true, workshop.swatchBox(),
            onStart = desk?.takeIf { o.surface.kind == SurfaceKind.PHOTO }?.let { d -> "Use for new photos" to { l -> d.starting.usePhoto(d.bag, l, o.scale) } }, draw = { c, look, k, region ->
            art.objects.draw(c, o.looking(look).copy(rotDeg = 0f), art.bag, k, region, ink, renderer, Ui.palette.dark)
        }, onDone = { look -> closeLook(); pieces.firstOrNull { it.id == o.id }?.let { now -> if (now.look != look) change(listOf(piece(now).with(item = now.looking(look)))) } }, onClose = { closeLook() }).also {
            it.elevation = Ui.dp(context, 40f)
            addView(it, LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.MATCH_PARENT)); it.requestApplyInsets()
        }
    }

    /** What the menu of [o] offers: the same as on a page. */
    private fun choices(o: PlacedObject): List<HoldMenu.Item> {
        val items = ArrayList<HoldMenu.Item>(); val kind = o.surface.kind
        if (kind == SurfaceKind.LETTERING) items += HoldMenu.Item(IconDrawable.Icon.LETTERS, "Edit the words") { typeIn(o) }
        if (kind == SurfaceKind.PHOTO || kind == SurfaceKind.SCRAP) items += HoldMenu.Item(IconDrawable.Icon.FRAME, "Shape and frame") { shape(o) }
        // OBJECT-14: what lies across it and something else comes off.
        val off = if (fastening.grip(o.id).fixed) fastening.holding(o.id).filter { fastening.stuckTo(it.id).size > 1 } else emptyList()
        if (off.isNotEmpty()) items += HoldMenu.Item(IconDrawable.Icon.UNTAPE, if (off.any { it.surface.kind != SurfaceKind.TAPE }) "Peel it free" else "Peel the tape off") { remove(off.mapTo(HashSet()) { it.id }) }
        items += HoldMenu.Item(IconDrawable.Icon.COPY, "Duplicate") {
            val copy = Decor.item(Id.new(), on.id, kind, o.look, o.surface.size!!, o.xMm + 2, o.yMm + 4, o.rotDeg, o.scale, o.keepsake, topKey())
            add(Decor.Piece(kept(copy), piece(o).ink, piece(o).lettering)); face.selected = copy.id
        }
        // What lies on it stays on it (OBJECT-09).
        val all = fastening.withRiders(o.id).ifEmpty { listOf(o) }; val under = pieces.filter { p -> all.none { it.id == p.id } }
        if (under.any { it.stackKey < o.stackKey }) items += HoldMenu.Item(IconDrawable.Icon.TO_BACK, "Send to back") {
            change(Fastening.restacked(all, under.minOf { Placed.stackValue(it.stackKey) } - all.size).map { piece(it as PlacedObject) })
        }
        items += HoldMenu.Item(IconDrawable.Icon.REMOVE, if (kind == SurfaceKind.TAPE) "Peel it off" else "Take it off", danger = true) { remove(all.mapTo(HashSet()) { it.id }) }
        return items
    }

    private fun name(o: PlacedObject) = when (o.surface.kind) {
        SurfaceKind.PHOTO -> "Photo"; SurfaceKind.STICKER -> "Sticker"; SurfaceKind.STICKY_NOTE -> "Sticky note"; SurfaceKind.TAPE -> "Tape"; SurfaceKind.LETTERING -> "Lettering"; else -> "Paper scrap"
    } + if (face.fixed(o)) ", held down" else ""

    /** [o] as it lies, on screen: a menu sits beside it, never over it. */
    private fun onScreen(o: PlacedObject): RectF {
        val c = o.corners.map { seen.toView(it.x, it.y) }
        return RectF(c.minOf { it.first }, c.minOf { it.second }, c.maxOf { it.first }, c.maxOf { it.second })
    }

    /** Let go at [to]: it lies on top there with all it is joined to, in one step (OBJECT-09, OBJECT-13). */
    private fun dropped(from: PlacedObject, to: PlacedObject) {
        val end = kept(to)
        val all = fastening.grip(from.id).with.ifEmpty { listOf(from) }
        change(Fastening.restacked(all.map { if (it.id == from.id) end else Fastening.carried(it, from, end) }, top()).map { piece(it as PlacedObject) })
        tellHeld(from.id)
    }

    // ---- Typing ----

    /** The open typing box (test hook), or null. */
    internal var editor: LetterEditor? = null
        private set

    /** The longest free stretch for a label. */
    private fun free(): RectF? = listOf(90f, 60f, 40f, 26f).firstNotNullOfOrNull { clear(it, 11f) }

    /** A spot [w] by [h], high up first, clear of tools and holders and what lies there already. */
    private fun clear(w: Float, h: Float): RectF? {
        val a = on.area; val taken = pieces.map { it.area() }
        fun free(x: Float, y: Float): Boolean {
            if (taken.any { it.intersects(MmRect(x.toDouble(), y.toDouble(), (x + w).toDouble(), (y + h).toDouble())) }) return false
            var dy = 0f
            while (true) {
                var dx = 0f
                while (true) { if (on.covered(x + dx, y + dy)) return false; if (dx >= w) break; dx = min(dx + 3f, w) }
                if (dy >= h) return true
                dy = min(dy + 5f, h)
            }
        }
        var y = a.top
        while (y + h <= a.bottom) {
            var x = a.left
            while (x + w <= a.right) { if (free(x, y)) return RectF(x, y, x + w, y + h); x += 4f }
            y += 4f
        }
        return null
    }

    /** New words: at ([xMm], [yMm]), or where a title goes. */
    internal fun begin(xMm: Double? = null, yMm: Double? = null, picked: LetterStyle? = null) {
        dropTool()
        val a = on.area; val mid = a.centerX().toDouble()
        val base = picked ?: last ?: styles().firstOrNull() ?: LetterStyle()
        val title = on.kind != Kind.FACE
        if (xMm == null && !title) free()?.let { f ->
            val s = base.copy(align = LetterAlign.CENTRE, sizeMm = base.sizeMm.coerceAtMost(8f))
            open(TypedText.EMPTY, LetterSetting(s), LetterEditor.Spot(f.centerX().toDouble(), f.top.toDouble(), roomMm = f.width().toDouble(), fresh = true), ::added)
            return
        }
        // Titles stand in the middle; a tap near it means it.
        var style = if (title || xMm == null) base.copy(align = LetterAlign.CENTRE) else base
        if (on.kind == Kind.SPINE) style = style.copy(sizeMm = style.sizeMm.coerceAtMost(on.widthMm * 0.42f))
        if (on.kind == Kind.CARD) style = style.copy(sizeMm = style.sizeMm.coerceAtMost(CARD_LETTERS_MM))
        val y = yMm ?: (a.top + a.height() * (if (on.kind == Kind.COVER) 0.24f else 0.5f)).toDouble()
        val up = LetterTypesetter.baselineOf(style.sizeMm) - style.sizeMm * 0.33
        val spot = if (on.kind == Kind.SPINE) {
            // Along the spine, head to foot, half way across it.
            val along = if (abs(y - a.centerY()) < 12) a.centerY().toDouble() else y
            LetterEditor.Spot(mid + up, along, 90f, roomMm = 2 * min(along - a.top, a.bottom - along).coerceAtLeast(20.0), fresh = true)
        } else {
            val x = xMm?.takeIf { abs(it - mid) > a.width() * 0.15 } ?: if (title || xMm == null) mid else xMm
            val left = x - a.left; val right = a.right - x
            val room = when (style.align) { LetterAlign.LEFT -> right; LetterAlign.CENTRE -> 2 * min(left, right); LetterAlign.RIGHT -> left }.coerceAtLeast(14.0)
            LetterEditor.Spot(x, (y - up).coerceAtLeast(a.top.toDouble()), roomMm = room, fresh = true)
        }
        open(TypedText.EMPTY, LetterSetting(style), spot, ::added)
    }
    private fun added(t: LetterEditor.Typed?) { if (t != null) add(placed(Id.new(), t.lettering, t.xMm, t.yMm, t.rotDeg, 1f).let { it.with(item = middle.settled(it.item)) }) }

    private fun typeIn(o: PlacedObject): Boolean {
        val was = words(o)
        typing = o.id
        val room = if (on.kind == Kind.SPINE) on.area.height().toDouble() else on.area.width().toDouble()
        open(was.text, was.setting, LetterEditor.Spot(o.xMm, o.yMm, o.rotDeg, o.scale, roomMm = maxOf(room / o.scale, was.widthMm))) { t ->
            if (t == null) remove(setOf(o.id))
            else if (t.lettering.text != was.text || t.lettering.setting != was.setting) change(listOf(placed(o.id, t.lettering, t.xMm, t.yMm, t.rotDeg, o.scale).let { it.with(item = middle.settled(it.item).withSurface(it.item.surface.copy(orderKey = o.surface.orderKey))) }))
        }
        return true
    }

    private fun open(text: TypedText, setting: LetterSetting, spot: LetterEditor.Spot, done: (LetterEditor.Typed?) -> Unit) {
        menu?.dismiss(); face.selected = null
        camera.leaveOff()
        val far = seen
        val near = camera.closeOn(spot.yMm, if (on.kind == Kind.SPINE) camera.turnFor(!setting.stacked) else 0f)
        camera.look(near, glide = false)
        val paper = object : LetterEditor.Paper {
            override fun at(xMm: Double, yMm: Double) = seen.toView(xMm, yMm)
            override val pxPerMm get() = seen.k
            override val argb get() = on.argb
            override val turnDeg get() = seen.turn
            override fun slide(dyPx: Float) = camera.nudge(dyPx)
        }
        val e = LetterEditor(context, art.letters, paper, text, setting, spot, styles(), workshop.swatchBox(), inTop, spine = on.kind == Kind.SPINE) { typed ->
            editor?.let(::removeView); editor = null
            typed?.let { last = it.lettering.setting.style }
            done(typed); typing = null
            chromeShown(true); camera.resume()
        }
        e.acrossMm = on.widthMm - 2.5
        e.onTurn = { stacked -> camera.look(camera.closeOn(on.area.centerY().toDouble(), camera.turnFor(!stacked))) }
        e.elevation = Ui.dp(context, 20f)
        editor = e; chromeShown(false)
        addView(e, LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.MATCH_PARENT))
        camera.look(far, glide = false); camera.look(near)
    }
    private var last: LetterStyle? = null

    // ---- Its few buttons ----

    private var inTop = 0; private var inBottom = 0
    private val gap = Ui.dp(context, 10f).toInt()
    private val undo = Ui.iconPill(context, IconDrawable.Icon.UNDO, "Undo") { undo() }
    private val redo = Ui.iconPill(context, IconDrawable.Icon.REDO, "Redo") { redo() }
    // The last step of making a book is left in words, and says when nothing was done (CREATE-11, UX-16).
    private val done = onClose?.let { if (finishing == null) Ui.donePill(context) { leave() } else Ui.notNowPill(context) { leave() } }
    /** All of it in sight again, straight (BAG-23). */
    private val whole = Ui.iconTextPill(context, IconDrawable.Icon.WHOLE, "Whole piece") { camera.lookWhole() }
    private val hint = TextView(context).apply {
        typeface = Ui.font(context); textSize = 14f; setTextColor(Ui.INK); gravity = Gravity.CENTER
        background = GradientDrawable().apply { cornerRadius = Ui.dp(context, 12f); setColor(Ui.palette.pill) }
        val p = Ui.dp(context, 8f).toInt(); setPadding(p * 2, p, p * 2, p)
    }
    private val photo = Ui.iconTextPill(context, IconDrawable.Icon.PICTURE, "Photo") {}.also { v -> v.setOnClickListener { addPhoto(v) } }
    private val lettering = Ui.iconTextPill(context, IconDrawable.Icon.LETTERS, "Add words") { begin() }
    private val tools = LinearLayout(context).apply {
        orientation = LinearLayout.HORIZONTAL
        for (v in listOf(undo, redo)) addView(v, LinearLayout.LayoutParams(LinearLayout.LayoutParams.WRAP_CONTENT, LinearLayout.LayoutParams.WRAP_CONTENT).apply { rightMargin = gap })
        fun put(v: View) = addView(v, LinearLayout.LayoutParams(LinearLayout.LayoutParams.WRAP_CONTENT, LinearLayout.LayoutParams.WRAP_CONTENT).apply { if (childCount > 2) leftMargin = gap })
        if (desk != null) put(photo)
        put(lettering)
        put(whole)
    }

    private fun refreshWhole() { whole.isEnabled = !camera.isWhole; whole.alpha = if (camera.isWhole) 0.4f else 1f }

    /** The buttons and the hint stand in the middle of what the bag leaves free, and Done in its corner. */
    private fun layoutChrome() {
        if (width == 0) return
        val r = atHand.free(this)
        hint.maxWidth = (r.width() - gap * 4).toInt().coerceAtLeast(1)
        // On a narrow desk its buttons are only their pictures.
        for ((v, words, dp) in listOf(Triple(photo, "Photo", 480f), Triple(lettering, "Add words", 480f), Triple(whole, "Whole piece", 600f))) {
            val roomy = r.width() > Ui.dp(context, dp)
            v.contentDescription = words; v.text = if (roomy) words else ""; v.minWidth = Ui.dp(context, 48f).toInt(); v.compoundDrawablePadding = if (roomy) Ui.dp(context, 8f).toInt() else 0
        }
        for (v in listOf(tools, hint)) v.translationX = r.centerX() - width / 2f
        done?.translationY = r.top
    }

    private fun chromeShown(on: Boolean) { for (v in listOfNotNull(tools, done, hint)) v.visibility = if (on) VISIBLE else GONE; atHand.shown(on) }
    private fun refresh() {
        for ((v, can) in listOf(undo to store.canUndo, redo to store.canRedo)) { v.isEnabled = can; v.alpha = if (can) 1f else 0.4f }
        if (finishing != null) done?.text = if (store.canUndo) "Done" else "Not now"
        refreshWhole(); atHand.refresh()
    }

    init {
        isClickable = true
        addView(face, LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.MATCH_PARENT))
        val wrap = LayoutParams.WRAP_CONTENT
        addView(hint, LayoutParams(wrap, wrap, Gravity.BOTTOM or Gravity.CENTER_HORIZONTAL))
        if (done != null) addView(done, LayoutParams(wrap, wrap, Gravity.TOP or BagAtHand.side(!bag.leftHanded)))
        atHand = BagAtHand(over ?: this, bag, BagBeside(bag.leftHanded, BagBeside.half(bag.leftHanded) { inTop }, on.lifts, ::whyNot, ::say), ::bagMoved, ::pick)
        atHand.rule(face, { inHand.stationery.style?.let(art.styleOf) }, { writing != null || rolling != null }) { seen.k }
        addView(tools, LayoutParams(wrap, wrap, Gravity.BOTTOM or Gravity.CENTER_HORIZONTAL))
        setOnApplyWindowInsetsListener { _, i ->
            @Suppress("DEPRECATION") run { inTop = i.systemWindowInsetTop; if (editor == null) inBottom = i.systemWindowInsetBottom }
            (done?.layoutParams as? LayoutParams)?.apply { topMargin = inTop + gap * 2; leftMargin = gap * 2; rightMargin = gap * 2 }
            (tools.layoutParams as LayoutParams).bottomMargin = inBottom + gap * 2
            (hint.layoutParams as LayoutParams).apply { bottomMargin = inBottom + gap * 3 + Ui.dp(context, 48f).toInt(); leftMargin = gap * 2; rightMargin = gap * 2 }
            atHand.inset(inTop); layoutChrome()
            if (isLaidOut && editor == null) camera.fit(glide = false)
            requestLayout(); i
        }
        gestures.rewrap = { o, w -> val l = words(o); placed(o.id, art.letters.set(l.text, l.setting.copy(wrapMm = w)), o.xMm, o.yMm, o.rotDeg, o.scale).item }
        gestures.onPenTap = { p -> (p as? PlacedObject)?.takeIf { it.letters != null }?.let(::typeIn) ?: false }
        gestures.onDragStart = { menu?.dismiss() }
        gestures.onDropped = { from, to -> dropped(from as PlacedObject, to as PlacedObject) }
        gestures.onHeld = { c, _, _ ->
            val o = c as PlacedObject
            if (!face.fixed(o)) face.selected = o.id
            menu = HoldMenu.show(this, onScreen(o), name(o), choices(o), passThrough = true, top = inTop.toFloat(), sides = listOf(HoldMenu.Side.LEFT, HoldMenu.Side.RIGHT, HoldMenu.Side.BELOW, HoldMenu.Side.ABOVE))
        }
        load(); atHand.holding(inHand); refresh(); tell()
    }

    /** Where a point of what is decorated is on screen, in this view's pixels (tests). */
    internal fun onScreen(xMm: Double, yMm: Double): Pair<Float, Float> = seen.toView(xMm, yMm)

    override fun onLayout(changed: Boolean, l: Int, t: Int, r: Int, b: Int) {
        super.onLayout(changed, l, t, r, b)
        if (!changed || width == 0) return
        layoutChrome()
        if (arrived) { if (editor == null) camera.fit(glide = over != null); return }
        arrived = true
        if (from == null) camera.look(camera.whole(), glide = false) else { camera.start(from); fade(0f, 1f) }
        // Once all of this has its place, so that the bag can come out of the satchel.
        post { if (opensBag && isAttachedToWindow) atHand.open() else if (from != null) camera.fit() }
    }
    private var arrived = false

    private fun fade(a: Float, b: Float) {
        if (!ValueAnimator.areAnimatorsEnabled()) { out = b; return }
        out = a
        ValueAnimator.ofFloat(a, b).apply { duration = 240; addUpdateListener { out = it.animatedValue as Float; face.invalidate() }; start() }
    }

    private var leaving = false
    /** Done: it slides back to its place in the bag, and then this goes. */
    internal fun leave() {
        val close = onClose ?: return
        if (leaving) return
        finishTyping()
        if (from == null || !isLaidOut) { close(); return }
        leaving = true; dropTool(); menu?.dismiss(); face.selected = null
        atHand.shut(); chromeShown(false); fade(1f, 0f)
        camera.look(from) { close() }
    }
    /** Whatever changes the bag, what lies here is what is stored. */
    private val changed: () -> Unit = { post { load(); refresh(); redraw() } }
    override fun onAttachedToWindow() { super.onAttachedToWindow(); store.addListener(changed) }
    override fun onDetachedFromWindow() { store.removeListener(changed); removeCallbacks(restedOn); dropTool(); liveInk.release(); atHand.release(); camera.finish(); still.release(); menu?.dismiss(); super.onDetachedFromWindow() }

    /** Keeps what is being typed; true when there was a typing box to close (Back). */
    fun finishTyping(): Boolean { (editor ?: return false).finish(); return true }

    /** Back: whatever is open over the board first; false when there is nothing and the board itself should go. */
    fun back(): Boolean {
        lookCard?.let { if (!it.back()) closeLook(); return true }
        if (atHand.back()) return true
        if (finishTyping()) return true
        // Tape, tweezers and lettering are put away first, as over a page; the eraser stays in hand there too.
        if (writing == null) { take(pen); return true }
        return false
    }

    private companion object {
        /** What a quick touch may turn out to be a tap of. */
        val TAPS = setOf(Doing.TOOL, Doing.SLIDING, Doing.TAPPING)
        /** Room round a piece for its shadow, and for what hangs over its edge, in millimetres. */
        const val ROUND_MM = 10f
        /** A line can start this far off the edge. */
        const val EDGE_MM = 3f
        /** Things narrower than this can be taken hold of a little outside their edge. */
        const val SMALL_MM = 14.0
        /** The longest side of a photo as it is first laid down. */
        const val PHOTO_MM = 60.0
        const val STEP_MM = 6.0
        const val CARD_LETTERS_MM = 7f
    }
}
