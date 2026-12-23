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
import android.view.animation.DecelerateInterpolator
import android.widget.FrameLayout
import android.widget.LinearLayout
import android.widget.PopupWindow
import android.widget.TextView
import app.gumpaper.app.IconDrawable
import app.gumpaper.app.Ui
import app.gumpaper.app.letters.LetterEditor
import app.gumpaper.app.pictures.LetterArt
import app.gumpaper.app.pictures.LookCard
import app.gumpaper.app.pictures.ObjectArt
import app.gumpaper.app.surface.ClipGestures
import app.gumpaper.app.surface.Floating
import app.gumpaper.app.surface.HoldMenu
import app.gumpaper.app.surface.LiveInk
import app.gumpaper.app.surface.Pen
import app.gumpaper.app.surface.PenWriter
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
import app.gumpaper.core.model.TapeShape
import app.gumpaper.core.model.ToolLook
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
 * A cover, a spine, the flap or a divider's face brought up close to decorate it (BAG-14, BAG-17,
 * LETTER-01): stickers, tape and photos are laid on it and moved, turned and sized with the same
 * hands as on a page, and hold each other the same way (OBJECT-10). Tap where words go and type
 * them there. A book's cover and the flap can also be written on, with what lies there, once a pen is
 * picked. Each change is saved at once, as one undo step of the workshop.
 */
@SuppressLint("ViewConstructor")
class DecorBoard(
    context: Context,
    private val kit: DecorArt.Kit,
    private val workshop: Workshop,
    private val on: Wearer,
    private val styleOf: (Id) -> ToolLook?,
    private val desk: PictureDesk?,
    /** What was just made ("Bible", "notebook") when this is the last step of making it (CREATE-11), else null. */
    private val finishing: String? = null,
    private val onClose: () -> Unit,
) : FrameLayout(context) {
    private val art: LetterArt get() = kit.letters
    private fun styles(): List<LetterStyle> = workshop.contents.lettering().mapNotNull { it.stationery.style?.let(styleOf) as? LetterStyle }

    enum class Kind { COVER, SPINE, FLAP, FACE }

    /** What is decorated: its key, its size and colour, where things go on it, and how it is drawn with what lies on it. */
    class Wearer(val id: Id, val kind: Kind, val widthMm: Float, val heightMm: Float, val area: RectF, val argb: Int,
        /** What stands above it, such as a divider's tabs. */
        val aboveMm: Float = 0f,
        /** Whether a tool or holder lies over this point of it. */
        val covered: (Float, Float) -> Boolean = { _, _ -> false },
        /** How it is written on up close, or null when it isn't. */
        val ink: Ink? = null,
        val draw: (Canvas, pxPerMm: Float, decor: Decor) -> Unit)

    /** Its own ink, in its millimetres, and how a working copy of it is shown while the pen is down (all null: what is stored). */
    class Ink(val meshes: Strokes.MeshCache, val base: () -> LabelInk, val show: (base: LabelInk?, stroke: Pair<LabelInk.Stroke, BrushStyle>?, decor: Decor?) -> Unit)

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
        val now = DecorArt.decor(on.id, workshop.contents.decorOn(on.id))
        if (now === decor) return
        val inkWas = decor.pieces.associate { it.id to DecorArt.stampOf(it.ink) }
        for (p in now.pieces) if (inkWas[p.id].let { it != null && it != DecorArt.stampOf(p.ink) }) floating.forget(p.id)
        decor = now
        for (p in now.pieces) p.lettering?.let { set[p.item.letters!!] = it }
        pieces = now.pieces.map { it.item }; fastening = Fastening(pieces)
        floating.keepOnly(pieces.mapTo(HashSet()) { it.id })
        // Here things come up at a touch, so they are drawn ready as soon as they lie there.
        if (width > 0) floating.prepare(pieces.filter { it.letters == null }, whole().k, BibleBinding.dark(on.argb), on.argb)
        if (pieces.none { it.id == face.selected }) face.selected = null
        face.invalidate()
    }

    /** What lies there without what is in the fingers or being typed, so all of it is one still picture meanwhile. */
    private var resting: Triple<Decor, Set<Id>, Decor>? = null
    private fun resting(without: Set<Id>): Decor =
        if (without.isEmpty()) decor else (resting?.takeIf { it.first === decor && it.second == without } ?: Triple(decor, without, decor.without(without)).also { resting = it }).third

    private var steps = 0; private var undone = 0
    private fun save(next: List<Decor.Piece>) {
        val was = workshop.contents.decorOn(on.id)
        workshop.setDecor(on.id, Decor.of(next))
        if (workshop.contents.decorOn(on.id) !== was) { steps++; undone = 0 }
        load(); refresh()
    }
    private fun change(to: List<Decor.Piece>) { val by = to.associateBy { it.id }; save(decor.pieces.map { by[it.id] ?: it }) }
    private fun add(p: Decor.Piece) = save(decor.pieces + p)
    private fun remove(ids: Set<Id>) = save(decor.pieces.filter { it.id !in ids })
    /** Undo goes back only over what was done here; the rest of the workshop is out of sight. */
    private fun undo() { if (steps > 0 && workshop.undo()) { steps--; undone++; load(); refresh(); face.invalidate() } }
    private fun redo() { if (undone > 0 && workshop.redo()) { undone--; steps++; load(); refresh(); face.invalidate() } }

    // ---- How close it is ----

    /** Its point ([xMm], [yMm]) stands at view ([x], [y]), at [k] pixels per millimetre, turned by [turn]. */
    private class Seen(val xMm: Float, val yMm: Float, val x: Float, val y: Float, val k: Float, val turn: Float) {
        fun toward(o: Seen, t: Float) = Seen(xMm + (o.xMm - xMm) * t, yMm + (o.yMm - yMm) * t, x + (o.x - x) * t, y + (o.y - y) * t, k + (o.k - k) * t, turn + (o.turn - turn) * t)
        fun toView(mx: Double, my: Double): Pair<Float, Float> {
            val a = Math.toRadians(turn.toDouble()); val dx = (mx - xMm) * k; val dy = (my - yMm) * k
            return (x + dx * cos(a) - dy * sin(a)).toFloat() to (y + dx * sin(a) + dy * cos(a)).toFloat()
        }
        fun toMm(vx: Float, vy: Float): Pair<Double, Double> {
            val a = Math.toRadians(-turn.toDouble()); val dx = (vx - x).toDouble() / k; val dy = (vy - y).toDouble() / k
            return xMm + dx * cos(a) - dy * sin(a) to yMm + dx * sin(a) + dy * cos(a)
        }
    }

    private var seen = Seen(on.widthMm / 2, on.heightMm / 2, 0f, 0f, 1f, 0f)
    private var moving: ValueAnimator? = null
    private fun look(to: Seen, glide: Boolean = true) {
        moving?.cancel()
        if (!glide || !ValueAnimator.areAnimatorsEnabled()) { seen = to; face.invalidate(); return }
        val from = seen
        moving = ValueAnimator.ofFloat(0f, 1f).apply {
            duration = 260; interpolator = DecelerateInterpolator()
            addUpdateListener { seen = from.toward(to, it.animatedValue as Float); face.invalidate() }
            start()
        }
    }

    /** A spine lies on its side when it has words along it, so they read straight. */
    private fun lying() = on.kind == Kind.SPINE && decor.pieces.mapNotNull { it.lettering }.let { l -> l.isNotEmpty() && l.none { it.setting.stacked } }
    private fun turnFor(lying: Boolean) = if (lying) -90f else 0f

    private fun whole(): Seen {
        val turn = turnFor(lying()); val wide = if (turn == 0f) on.widthMm else on.heightMm; val high = (if (turn == 0f) on.heightMm else on.widthMm) + on.aboveMm
        val top = Ui.dp(context, 84f) + inTop; val low = Ui.dp(context, 96f) + inBottom
        val k = minOf((width * 0.88f) / wide, (height - top - low) / high, Ui.dp(context, 15f))
        return Seen(on.widthMm / 2, on.heightMm / 2, width / 2f, top + (height - top - low) / 2 + on.aboveMm * k / 2, k, turn)
    }

    /** Close in on ([xMm], [yMm]) to type there. */
    private fun close(xMm: Double, yMm: Double, turn: Float): Seen {
        val k = min(Ui.dp(context, 15f), width * 0.8f / (if (turn == 0f) on.widthMm else on.heightMm)).coerceAtLeast(whole().k)
        return Seen(on.widthMm / 2, yMm.toFloat(), width / 2f, height * 0.36f, k, turn).let { if (turn == 0f) it else Seen(on.widthMm / 2, on.heightMm / 2, width / 2f, height * 0.36f, k, turn) }
    }

    // ---- The view of it ----

    private val face = Face()
    internal val gestures = ClipGestures(face)
    private var typing: Id? = null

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
                if (v == null) { from = null; riding = emptyList() }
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
                if (o.letters != null) DecorArt.piece(piece(o)).shapes.near(at.x, at.y, slop / o.scale)
                // A small sticker can be taken a little outside its edge.
                else o.holds(at.x, at.y, if (min(o.visible.width, o.visible.height) * o.scale < SMALL_MM) slop / o.scale else 0.0)
            }.sortedBy { o -> if (o.letters != null || o.placement.toLocal(mx, my).let { o.holds(it.x, it.y) }) 0 else 1 }
        }
        override fun fixed(c: Placed) = fastening.grip(c.id).fixed
        override fun toParent(c: Placed, x: Float, y: Float) = seen.toMm(x, y)
        override fun toView(c: Placed, xMm: Double, yMm: Double) = seen.toView(xMm, yMm)

        /** [o] off its place, over everything else. */
        private fun float(canvas: Canvas, o: PlacedObject, lifted: Boolean) {
            canvas.save(); canvas.translate(o.xMm.toFloat() + if (o.letters != null && lifted) 0.4f else 0f, o.yMm.toFloat() + if (o.letters != null && lifted) 0.9f else 0f); canvas.rotate(o.rotDeg); canvas.scale(o.scale, o.scale)
            // Letters are few and stay sharp drawn as they are.
            if (o.letters != null) { if (lifted) art.drawLift(canvas, DecorArt.piece(piece(o)), 0x46000000, 0.7f) }
            else floating.draw(canvas, o, seen.k, lifted, moving = true, BibleBinding.dark(on.argb), on.argb)
            canvas.restore()
            if (o.letters != null) DecorArt.letters(canvas, piece(o), on.argb, seen.k)
        }

        override fun onDraw(canvas: Canvas) {
            canvas.drawRect(0f, 0f, width.toFloat(), height.toFloat(), table)
            canvas.save()
            canvas.translate(seen.x, seen.y); canvas.rotate(seen.turn); canvas.scale(seen.k, seen.k); canvas.translate(-seen.xMm, -seen.yMm)
            on.draw(canvas, seen.k, resting(riding.mapTo(HashSet()) { it.id }.apply { typing?.let(::add); held?.let { add(it.id) } }))
            (held as? PlacedObject)?.let { h ->
                val f = from
                // Only what lies lowest casts the shadow of being held: the rest is stuck to it.
                if (f == null || riding.size < 2) float(canvas, h, true)
                else riding.forEachIndexed { i, m -> float(canvas, if (m.id == h.id) h else Fastening.carried(m, f, h) as PlacedObject, i == 0) }
            }
            pulling?.let { float(canvas, it, true) }
            canvas.restore()
            if (typing != null || rolling != null) return
            val s = held ?: selected?.let(::clipById)?.takeIf { !fixed(it) } ?: return
            // Stacked words have no wrap to pull at.
            if ((s as PlacedObject).letters == null || !words(s).setting.stacked) for (g in ClipGestures.gripsOn(s)) { val (x, y) = seen.toView(g.x, g.y); ClipGestures.drawGrip(canvas, x, y, context, chrome) }
            val t = ClipGestures.turnOn(s, seen.k / resources.displayMetrics.density); val (x, y) = seen.toView(t.x, t.y); ClipGestures.drawTurn(canvas, x, y, context, chrome)
        }

        private var downX = 0f; private var downY = 0f
        override fun onTouchEvent(e: MotionEvent): Boolean {
            rolling?.let { pull(it, e); return true }
            if (writes(e)) return true
            if (gestures.carrying) return gestures.touch(e)
            when (e.actionMasked) {
                MotionEvent.ACTION_DOWN -> { menu?.dismiss(); downX = e.x; downY = e.y; requestUnbufferedDispatch(e); if (gestures.penDown(null, e.x, e.y)) gestures.touch(e) }
                MotionEvent.ACTION_UP -> if (hypot(e.x - downX, e.y - downY) < Ui.dp(context, 12f)) {
                    if (selected != null) selected = null else begin(e.x, e.y)
                }
            }
            return true
        }
    }

    private val floating = Floating(kit.objects, kit.bag, kit.meshes) { o -> kit.ink.portions(piece(o).ink) }

    private var menu: PopupWindow? = null

    // ---- Stickers, paper and photos ----

    /** The Keepsake [item] is, where its use counts: only on the front of a book (TAG-14, TAG-15). */
    private fun keepsakeOf(item: BagContents.Item): Id? = item.stationery.keepsake.takeIf { on.kind == Kind.COVER }

    /**
     * Lays down one piece of [item] (a sticker, or a sheet off a pad), at ([xMm], [yMm]) or where
     * there is room, its handles out ready to be moved. With a roll of tape, takes it in hand.
     */
    internal fun lay(item: BagContents.Item, xMm: Double? = null, yMm: Double? = null) {
        val sheet = item.stationery.style?.let(styleOf) as? Sheet ?: return
        if (item.stationery.tool == ToolType.TAPE) { roll(item); return }
        // A big sticker is made to fit a small cover.
        val a = on.area; val share = if (on.kind == Kind.SPINE) 0.86f else 0.7f
        val scale = minOf(1.0, a.width() * share / sheet.size.width, a.height() * share / sheet.size.height).toFloat()
        lay(ObjectArt.kindOf(item.stationery.tool), sheet.look, sheet.size, scale, keepsakeOf(item), xMm, yMm)
    }

    /** Lays down photo [p]. */
    internal fun lay(p: Picture) {
        val a = on.area
        val k = minOf(a.width() * 0.86 / p.widthPx, a.height() * 0.6 / p.heightPx, PHOTO_MM / maxOf(p.widthPx, p.heightPx))
        lay(SurfaceKind.PHOTO, ObjectLook(picture = p.hash), MmSize(p.widthPx * k, p.heightPx * k), 1f, null, null, null)
    }

    private fun lay(kind: SurfaceKind, look: ObjectLook, size: MmSize, scale: Float, keepsake: Id?, xMm: Double?, yMm: Double?) {
        stopRolling(); stopWriting(); menu?.dismiss()
        val a = on.area; val w = size.width * scale; val h = size.height * scale
        var x = xMm ?: a.centerX().toDouble(); var y = yMm ?: a.centerY().toDouble(); var fit = 1f
        if (xMm == null) {
            if (on.kind == Kind.FACE || on.kind == Kind.FLAP) listOf(1f, 0.75f, 0.5f).firstNotNullOfOrNull { s -> clear(w.toFloat() * s + 2, h.toFloat() * s + 2)?.let { s to it } }?.let { (s, at) ->
                // Smaller, where only that lies clear of the tools.
                fit = s; x = at.centerX().toDouble(); y = at.centerY().toDouble()
            }
            // Never exactly over the one laid down before it.
            var tries = 0
            while (tries++ < 8 && pieces.any { hypot(it.centre.x - x, it.centre.y - y) < STEP_MM * 0.8 }) { y += STEP_MM; if (y > a.bottom - h / 2) { y = a.top + h / 2; x += STEP_MM / 2 } }
        }
        val o = Decor.item(Id.new(), on.id, kind, look, size, 0.0, 0.0, 0f, scale * fit, keepsake, topKey())
        val c = o.centre
        add(Decor.Piece(kept(o.placedAt(xMm = x - c.x, yMm = y - c.y))))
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

    // ---- Tape ----

    /** The roll in hand: a finger or the pen pulls strips off it until it is put away. */
    internal var rolling: BagContents.Item? = null
        private set
    private var pulling: PlacedObject? = null
    private var pullId = Id.new(); private var pullX = 0.0; private var pullY = 0.0; private var square = false

    private fun roll(item: BagContents.Item) {
        stopWriting(); menu?.dismiss(); face.selected = null; rolling = item
        Ui.selected(tape, true); hint.text = "Pull the tape across with your finger or pen. Tap Tape again when you are done."
        face.invalidate()
    }
    private fun stopRolling() {
        if (rolling == null) return
        rolling = null; pulling = null; Ui.selected(tape, false); hint.text = HINT; face.invalidate()
    }

    private fun pull(item: BagContents.Item, e: MotionEvent) {
        val sheet = item.stationery.style?.let(styleOf) as? Sheet ?: return
        // A strip ends at the edge of what it is laid on.
        val (x, y) = seen.toMm(e.x, e.y).let { (a, b) -> a.coerceIn(0.0, on.widthMm.toDouble()) to b.coerceIn(0.0, on.heightMm.toDouble()) }
        when (e.actionMasked) {
            MotionEvent.ACTION_DOWN -> { requestUnbufferedDispatch(e); pullId = Id.new(); pullX = x; pullY = y; square = false }
            MotionEvent.ACTION_MOVE -> {
                val p = TapeShape.pull(pullX, pullY, x, y, sheet.size.height)
                if (p.square != square && p.lengthMm > 8) { square = p.square; if (square) performHapticFeedback(HapticFeedbackConstants.CLOCK_TICK) }
                pulling = TapeShape.strip(p, sheet, pullId, on.id, on.id, 0L)
            }
            MotionEvent.ACTION_UP -> {
                val o = TapeShape.strip(TapeShape.pull(pullX, pullY, x, y, sheet.size.height), sheet, pullId, on.id, on.id, 0L)
                pulling = null
                if (o != null) { add(Decor.Piece(o.copy(surface = o.surface.copy(orderKey = topKey()), keepsake = keepsakeOf(item)))); tellHeld(o.id) }
            }
            MotionEvent.ACTION_CANCEL -> pulling = null
        }
        face.invalidate()
    }

    // ---- Writing ----

    /** The tool in hand to write or rub out with on the cover or flap itself, until it is put away. */
    internal var writing: BagContents.Item? = null
        private set
    private val liveInk by lazy { LiveInk(face, on.ink!!.meshes, null) }
    private val writer by lazy { PenWriter(null, null, null) { styleOf(it) as? BrushStyle ?: error("missing brush style $it") } }
    private var penDown = false
    /** Once a stylus has written here, a finger or the palm no longer does. */
    private var stylus = false

    /** A pen that shows up on this colour when none in the bag does; it stays out of the bag (CREATE-11). */
    private val spare: BagContents.Item by lazy {
        BagContents.Item(Stationery(Id.new(), workshop.bag, ToolType.PEN, workshop.keepStyle(CoverPen.spare(on.argb)), createdAt = 0), Place(on.id, 0.0, 0.0))
    }
    private fun shows(i: BagContents.Item) = (i.stationery.style?.let(styleOf) as? BrushStyle)?.let { CoverPen.shows(it, on.argb) } ?: false
    /** The pen to start with: the first at hand that can be read on this colour. */
    private fun firstPen(): BagContents.Item = (workshop.contents.quickSlots + workshop.contents.inkTools()).firstOrNull(::shows) ?: spare

    internal fun openPens() {
        val c = workshop.contents; val own = c.inkTools()
        choose("Write or draw on the ${if (on.kind == Kind.FLAP) "flap" else "cover"}", listOf(null to (if (own.any(::shows)) own else listOf(spare) + own) + listOfNotNull(c.eraser)), "", ::write)
    }

    /** Takes a pen in hand at once. */
    internal fun startWriting() = write(firstPen())

    /** Takes [item] in hand to write with. */
    internal fun write(item: BagContents.Item) {
        stopRolling(); menu?.dismiss(); face.selected = null; writing = item
        Ui.selected(writePill, true)
        hint.text = if (item.stationery.tool == ToolType.ERASER) "Rub out what you wrote. Tap Write to pick a pen or put the eraser away." else WRITE_HINT
        face.invalidate()
    }
    private fun stopWriting() {
        if (writing == null) return
        dropPen(); writing = null; Ui.selected(writePill, false); hint.text = HINT
        if (editor == null) look(whole())
    }
    private fun dropPen() { if (penDown) { writer.cancel(); penUp() } }
    private fun penUp() { penDown = false; on.ink?.show?.invoke(null, null, null); face.invalidate() }

    private inner class CoverInk(pen: Pen?) : BagInkTarget(workshop, on.id, on.ink!!.base(), liveInk, pen, cover = on.kind == Kind.COVER) {
        private val m = Matrix().also { m -> toView().invert(m) }
        private val labelled = workshop.contents.labelBytes(on.id); private val laid = workshop.contents.decorOn(on.id)
        override val pxPerMm = seen.k
        override fun viewToSurface() = Matrix(m)
        override fun eraserCursor(at: Triple<Float, Float, Float>?) = face.invalidate()
        override fun show(base: LabelInk, stroke: Pair<LabelInk.Stroke, BrushStyle>?, decor: Decor?) { on.ink!!.show(base, stroke, decor); face.invalidate() }
        override fun ended() {
            if (workshop.contents.labelBytes(on.id) !== labelled || workshop.contents.decorOn(on.id) !== laid) { steps++; undone = 0 }
            penUp(); load(); refresh()
        }
    }
    private fun toView() = Matrix().apply { setTranslate(-seen.xMm, -seen.yMm); postScale(seen.k, seen.k); postRotate(seen.turn); postTranslate(seen.x, seen.y) }

    /** Writes, rubs out or, with two fingers, zooms with [e]; false when no pen is in hand and the touch means something else. */
    private fun writes(e: MotionEvent): Boolean {
        val item = writing ?: return false
        when (e.actionMasked) {
            MotionEvent.ACTION_DOWN -> {
                spread = null; moving?.end()
                val type = e.getToolType(0)
                if (type == MotionEvent.TOOL_TYPE_STYLUS || type == MotionEvent.TOOL_TYPE_ERASER) stylus = true else if (stylus) return true
                val (x, y) = seen.toMm(e.x, e.y)
                if (x < -EDGE_MM || y < -EDGE_MM || x > on.widthMm + EDGE_MM || y > on.heightMm + EDGE_MM) return true
                val rub = type == MotionEvent.TOOL_TYPE_ERASER || item.stationery.tool == ToolType.ERASER
                val pen = if (rub) null else item.stationery.style?.let { id -> (styleOf(id) as? BrushStyle)?.let { Pen(it, id, item.stationery.keepsake) } }
                penDown = writer.down(face, e, CoverInk(pen), pen, rub, 9f)
            }
            MotionEvent.ACTION_POINTER_DOWN -> if (e.pointerCount == 2 && e.getToolType(0) == MotionEvent.TOOL_TYPE_FINGER) {
                dropPen()
                val (mx, my) = seen.toMm(midX(e), midY(e)); spread = Spread(span(e).coerceAtLeast(1f), seen.k, mx.toFloat(), my.toFloat())
            }
            MotionEvent.ACTION_MOVE -> { val s = spread
                if (penDown) writer.move(e)
                else if (s != null && e.pointerCount >= 2) { seen = held(Seen(s.xMm, s.yMm, midX(e), midY(e), (s.k * span(e) / s.span).coerceIn(whole().k, closest()), seen.turn)); face.invalidate() }
            }
            MotionEvent.ACTION_POINTER_UP -> if (spread != null) { spread = null; if (seen.k <= whole().k * 1.05f) look(whole()) }
            MotionEvent.ACTION_UP, MotionEvent.ACTION_CANCEL -> if (penDown) { writer.up(e); if (penDown) penUp() }
        }
        return true
    }

    /** Two fingers on it: how far apart they began, how close it was then, and what lay between them. */
    private class Spread(val span: Float, val k: Float, val xMm: Float, val yMm: Float)
    private var spread: Spread? = null
    private fun span(e: MotionEvent) = hypot(e.getX(1) - e.getX(0), e.getY(1) - e.getY(0))
    private fun midX(e: MotionEvent) = (e.getX(0) + e.getX(1)) / 2
    private fun midY(e: MotionEvent) = (e.getY(0) + e.getY(1)) / 2
    private fun closest() = maxOf(Ui.dp(context, 15f), whole().k)
    /** [s] slid so that the middle of the screen stays on it. */
    private fun held(s: Seen): Seen {
        val (x, y) = s.toMm(width / 2f, height / 2f)
        return Seen(x.toFloat().coerceIn(0f, on.widthMm), y.toFloat().coerceIn(0f, on.heightMm), width / 2f, height / 2f, s.k, s.turn)
    }

    // ---- Choosing what to add ----

    /** The open card of stickers or tape (test hook), or null. */
    internal var chooser: PieceChooser? = null
        private set
    private var catcher: View? = null

    private fun have(vararg tools: ToolType) = workshop.contents.items.filter { it.stationery.tool in tools && it.stationery.trashedAt == null }

    internal fun openStickers() = choose("Lay down a sticker or paper", listOf(null to have(ToolType.STICKER), "Paper and sticky notes" to have(ToolType.SCRAP, ToolType.STICKY_NOTE)), "Your bag has no stickers yet. Close this and use Make new on the worktable to make one.")
    internal fun openTapes() = choose("Pull some tape", listOf(null to have(ToolType.TAPE)), "Your bag has no tape yet. Close this and use Make new on the worktable to make a roll.")

    private fun choose(title: String, groups: List<Pair<String?, List<BagContents.Item>>>, empty: String, onPick: (BagContents.Item) -> Unit = { lay(it) }) {
        menu?.dismiss(); closeChooser(picked = true); face.selected = null
        val card = PieceChooser(context, title, groups, (rolling ?: writing)?.stationery?.id, empty, styleOf) { closeChooser(picked = true); onPick(it) }
        chooser = card
        catcher = FrameLayout(context).apply {
            isClickable = true; elevation = Ui.dp(context, 20f); setOnClickListener { closeChooser() }
            addView(card, LayoutParams(LayoutParams.WRAP_CONTENT, LayoutParams.WRAP_CONTENT, Gravity.BOTTOM or Gravity.CENTER_HORIZONTAL).apply { topMargin = inTop + gap * 2; bottomMargin = (this@DecorBoard.height - tools.top).coerceAtLeast(0) + gap })
        }.also { addView(it, LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.MATCH_PARENT)) }
    }
    /** Away with the card; with nothing [picked] from it, a pen in hand is put away too. */
    private fun closeChooser(picked: Boolean = false): Boolean {
        val c = catcher ?: return false
        removeView(c); catcher = null; chooser = null
        if (!picked) stopWriting()
        return true
    }

    /** BAG-14: a picture from the tablet, or the one just copied. */
    private fun addPhoto(from: View) {
        val desk = desk ?: return
        stopRolling(); stopWriting(); menu?.dismiss(); face.selected = null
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
        val ink = kit.ink.portions(piece(o).ink); val renderer = TileRenderer(kit.meshes)
        lookCard = LookCard(context, "Shape and frame", o.surface.size!!, o.look, o.scale, CutShape.entries, canCrop = true, workshop.contents.swatches, draw = { c, look, k, region ->
            kit.objects.draw(c, o.looking(look).copy(rotDeg = 0f), kit.bag, k, region, ink, renderer, Ui.palette.dark)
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
        val end = kept(settled(to))
        val all = fastening.grip(from.id).with.ifEmpty { listOf(from) }
        change(Fastening.restacked(all.map { if (it.id == from.id) end else Fastening.carried(it, from, end) }, top()).map { piece(it as PlacedObject) })
        tellHeld(from.id)
    }

    // ---- Typing ----

    /** The open typing box (test hook), or null. */
    internal var editor: LetterEditor? = null
        private set

    private fun begin(vx: Float, vy: Float) {
        val (x, y) = seen.toMm(vx, vy)
        if (x in on.area.left.toDouble()..on.area.right.toDouble() && y in on.area.top.toDouble()..on.area.bottom.toDouble()) begin(x, y)
    }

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
        stopRolling(); stopWriting()
        val a = on.area; val mid = a.centerX().toDouble()
        val base = picked ?: last ?: styles().firstOrNull() ?: LetterStyle()
        val title = on.kind == Kind.COVER || on.kind == Kind.SPINE
        if (xMm == null && !title) free()?.let { f ->
            val s = base.copy(align = LetterAlign.CENTRE, sizeMm = base.sizeMm.coerceAtMost(8f))
            open(TypedText.EMPTY, LetterSetting(s), LetterEditor.Spot(f.centerX().toDouble(), f.top.toDouble(), roomMm = f.width().toDouble(), fresh = true), ::added)
            return
        }
        // Titles stand in the middle; a tap near it means it.
        var style = if (title || xMm == null) base.copy(align = LetterAlign.CENTRE) else base
        if (on.kind == Kind.SPINE) style = style.copy(sizeMm = style.sizeMm.coerceAtMost(on.widthMm * 0.42f))
        val y = yMm ?: (a.top + a.height() * (if (on.kind == Kind.SPINE) 0.5f else 0.24f)).toDouble()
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
    private fun added(t: LetterEditor.Typed?) { if (t != null) add(placed(Id.new(), t.lettering, t.xMm, t.yMm, t.rotDeg, 1f).let { it.with(item = settled(it.item)) }) }

    private fun typeIn(o: PlacedObject): Boolean {
        val was = words(o)
        typing = o.id
        val room = if (on.kind == Kind.SPINE) on.area.height().toDouble() else on.area.width().toDouble()
        open(was.text, was.setting, LetterEditor.Spot(o.xMm, o.yMm, o.rotDeg, o.scale, roomMm = maxOf(room / o.scale, was.widthMm))) { t ->
            if (t == null) remove(setOf(o.id))
            else if (t.lettering.text != was.text || t.lettering.setting != was.setting) change(listOf(placed(o.id, t.lettering, t.xMm, t.yMm, t.rotDeg, o.scale).let { it.with(item = settled(it.item).withSurface(it.item.surface.copy(orderKey = o.surface.orderKey))) }))
        }
        return true
    }

    /** Words close to the middle of a cover or spine stand in the middle. */
    private fun settled(o: PlacedObject): PlacedObject {
        if (o.letters == null || on.kind != Kind.COVER && on.kind != Kind.SPINE) return o
        val off = on.area.centerX() - o.centre.x
        return if (abs(off) < (if (on.kind == Kind.SPINE) 3.0 else 1.6)) o.placedAt(xMm = o.xMm + off) else o
    }

    private fun open(text: TypedText, setting: LetterSetting, spot: LetterEditor.Spot, done: (LetterEditor.Typed?) -> Unit) {
        menu?.dismiss(); face.selected = null
        val from = seen
        val turn = if (on.kind == Kind.SPINE) turnFor(!setting.stacked) else 0f
        val near = close(spot.xMm, spot.yMm, turn)
        moving?.cancel(); seen = near
        val paper = object : LetterEditor.Paper {
            override fun at(xMm: Double, yMm: Double) = seen.toView(xMm, yMm)
            override val pxPerMm get() = seen.k
            override val argb get() = on.argb
            override val turnDeg get() = seen.turn
            override fun slide(dyPx: Float) { moving?.end(); seen = Seen(seen.xMm, seen.yMm, seen.x, seen.y + dyPx, seen.k, seen.turn); face.invalidate() }
        }
        val e = LetterEditor(context, art, paper, text, setting, spot, styles(), workshop.contents.swatches, inTop, spine = on.kind == Kind.SPINE) { typed ->
            editor?.let(::removeView); editor = null
            typed?.let { last = it.lettering.setting.style }
            done(typed); typing = null
            chromeShown(true); look(whole())
        }
        e.acrossMm = on.widthMm - 2.5
        e.onTurn = { stacked -> look(close(spot.xMm, on.area.centerY().toDouble(), turnFor(!stacked))) }
        e.elevation = Ui.dp(context, 20f)
        editor = e; chromeShown(false)
        addView(e, LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.MATCH_PARENT))
        seen = from; look(near)
    }
    private var last: LetterStyle? = null

    // ---- Its few buttons ----

    private var inTop = 0; private var inBottom = 0
    private val gap = Ui.dp(context, 10f).toInt()
    private val undo = Ui.iconPill(context, IconDrawable.Icon.UNDO, "Undo") { undo() }
    private val redo = Ui.iconPill(context, IconDrawable.Icon.REDO, "Redo") { redo() }
    // The last step of making a book is left in words, and says when nothing was done (CREATE-11, UX-16).
    private val done = if (finishing == null) Ui.donePill(context) { onClose() } else Ui.notNowPill(context) { onClose() }
    private val hint = TextView(context).apply {
        typeface = Ui.font(context); textSize = 14f; setTextColor(Ui.INK); gravity = Gravity.CENTER
        background = GradientDrawable().apply { cornerRadius = Ui.dp(context, 12f); setColor(Ui.palette.pill) }
        val p = Ui.dp(context, 8f).toInt(); setPadding(p * 2, p, p * 2, p)
        text = HINT
        // Clear of Done in the corner, on an upright screen too.
        maxWidth = resources.displayMetrics.widthPixels - 2 * Ui.dp(context, 130f).toInt()
    }
    private val writePill = Ui.iconTextPill(context, IconDrawable.Icon.EDIT, "Write") { openPens() }
    private val tape = Ui.iconTextPill(context, IconDrawable.Icon.TAPE, "Tape") { if (rolling != null) stopRolling() else openTapes() }
    private val tools = LinearLayout(context).apply {
        orientation = LinearLayout.HORIZONTAL
        for (v in listOf(undo, redo)) addView(v, LinearLayout.LayoutParams(LinearLayout.LayoutParams.WRAP_CONTENT, LinearLayout.LayoutParams.WRAP_CONTENT).apply { rightMargin = gap })
        fun put(v: View) = addView(v, LinearLayout.LayoutParams(LinearLayout.LayoutParams.WRAP_CONTENT, LinearLayout.LayoutParams.WRAP_CONTENT).apply { if (childCount > 2) leftMargin = gap })
        if (on.ink != null) put(writePill)
        put(Ui.iconTextPill(context, IconDrawable.Icon.STICKER, "Sticker") { stopRolling(); openStickers() })
        put(tape)
        if (desk != null) put(Ui.iconTextPill(context, IconDrawable.Icon.PICTURE, "Photo") {}.also { v -> v.setOnClickListener { addPhoto(v) } })
        put(Ui.iconTextPill(context, IconDrawable.Icon.LETTERS, "Add words") { begin() })
    }

    private fun chromeShown(on: Boolean) { for (v in listOf(tools, done, hint)) v.visibility = if (on) VISIBLE else GONE }
    private fun refresh() {
        for ((v, can) in listOf(undo to (steps > 0), redo to (undone > 0))) { v.isEnabled = can; v.alpha = if (can) 1f else 0.4f }
        if (finishing != null) done.text = if (steps > 0) "Done" else "Not now"
    }

    init {
        isClickable = true
        addView(face, LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.MATCH_PARENT))
        val wrap = LayoutParams.WRAP_CONTENT
        addView(hint, LayoutParams(wrap, wrap, Gravity.TOP or Gravity.CENTER_HORIZONTAL))
        addView(done, LayoutParams(wrap, wrap, Gravity.TOP or Gravity.END))
        addView(tools, LayoutParams(wrap, wrap, Gravity.BOTTOM or Gravity.CENTER_HORIZONTAL))
        setOnApplyWindowInsetsListener { _, i ->
            @Suppress("DEPRECATION") run { inTop = i.systemWindowInsetTop; if (editor == null) inBottom = i.systemWindowInsetBottom }
            (hint.layoutParams as LayoutParams).topMargin = inTop + gap * 2; (done.layoutParams as LayoutParams).apply { topMargin = inTop + gap * 2; rightMargin = gap * 2 }
            (tools.layoutParams as LayoutParams).bottomMargin = inBottom + gap * 2
            requestLayout(); i
        }
        gestures.rewrap = { o, w -> val l = words(o); placed(o.id, art.set(l.text, l.setting.copy(wrapMm = w)), o.xMm, o.yMm, o.rotDeg, o.scale).item }
        gestures.onPenTap = { p -> (p as? PlacedObject)?.takeIf { it.letters != null }?.let(::typeIn) ?: false }
        gestures.onDragStart = { menu?.dismiss() }
        gestures.onDropped = { from, to -> dropped(from as PlacedObject, to as PlacedObject) }
        gestures.onHeld = { c, _, _ ->
            val o = c as PlacedObject
            if (!face.fixed(o)) face.selected = o.id
            menu = HoldMenu.show(this, onScreen(o), name(o), choices(o), passThrough = true, top = inTop.toFloat(), sides = listOf(HoldMenu.Side.LEFT, HoldMenu.Side.RIGHT, HoldMenu.Side.BELOW, HoldMenu.Side.ABOVE))
        }
        load(); refresh()
        if (finishing != null) { startWriting(); hint.text = "Your $finishing is bound. Write its name on the cover, so you can tell it apart in your bag." }
    }

    /** Words over the board never reach the button beside them. */
    override fun onMeasure(widthSpec: Int, heightSpec: Int) {
        val any = MeasureSpec.makeMeasureSpec(0, MeasureSpec.UNSPECIFIED); done.measure(any, any)
        hint.maxWidth = (MeasureSpec.getSize(widthSpec) - 2 * (done.measuredWidth + gap * 4)).coerceAtLeast(0)
        super.onMeasure(widthSpec, heightSpec)
    }

    /** Where a point of what is decorated is on screen, in this view's pixels (tests). */
    internal fun onScreen(xMm: Double, yMm: Double): Pair<Float, Float> = seen.toView(xMm, yMm)

    override fun onSizeChanged(w: Int, h: Int, oldW: Int, oldH: Int) { super.onSizeChanged(w, h, oldW, oldH); if (editor == null) look(whole(), glide = false) }
    /** Whatever changes the bag, what lies here is what is stored. */
    private val changed: () -> Unit = { post { load(); refresh(); face.invalidate() } }
    override fun onAttachedToWindow() { super.onAttachedToWindow(); workshop.addListener(changed) }
    override fun onDetachedFromWindow() { workshop.removeListener(changed); dropPen(); if (on.ink != null) liveInk.release(); moving?.cancel(); menu?.dismiss(); super.onDetachedFromWindow() }

    /** Keeps what is being typed; true when there was a typing box to close (Back). */
    fun finishTyping(): Boolean { (editor ?: return false).finish(); return true }

    /** Back: whatever is open over the board first; false when there is nothing and the board itself should go. */
    fun back(): Boolean {
        lookCard?.let { if (!it.back()) closeLook(); return true }
        if (closeChooser()) return true
        if (finishTyping()) return true
        if (rolling != null) { stopRolling(); return true }
        // A book just made opens with a pen in hand: Back leaves, without putting it away first.
        if (writing != null && finishing == null) { stopWriting(); return true }
        return false
    }

    private companion object {
        const val WRITE_HINT = "Write or draw with your pen or a finger. Two fingers zoom in. Tap Write to pick another pen or put this one away."
        /** A line can start this far off the edge. */
        const val EDGE_MM = 3f
        const val HINT = "Add a sticker, tape, a photo or words, or tap where words should go. Tap anything on it to change it, or drag it somewhere else."
        /** Things narrower than this can be taken hold of a little outside their edge. */
        const val SMALL_MM = 14.0
        /** The longest side of a photo as it is first laid down. */
        const val PHOTO_MM = 60.0
        const val STEP_MM = 6.0
    }
}
