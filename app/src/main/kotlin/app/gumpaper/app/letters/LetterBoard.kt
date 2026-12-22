package app.gumpaper.app.letters

import android.animation.ValueAnimator
import android.annotation.SuppressLint
import android.content.Context
import android.graphics.Canvas
import android.graphics.Matrix
import android.graphics.Paint
import android.graphics.RectF
import android.graphics.drawable.GradientDrawable
import android.view.Gravity
import android.view.MotionEvent
import android.view.View
import android.view.animation.DecelerateInterpolator
import android.widget.FrameLayout
import android.widget.LinearLayout
import android.widget.PopupWindow
import android.widget.TextView
import app.gumpaper.app.IconDrawable
import app.gumpaper.app.Ui
import app.gumpaper.app.bag.BagLetterArt
import app.gumpaper.app.pictures.LetterArt
import app.gumpaper.app.surface.ClipGestures
import app.gumpaper.app.surface.HoldMenu
import app.gumpaper.core.Id
import app.gumpaper.core.MmRect
import app.gumpaper.core.MmSize
import app.gumpaper.core.model.LetterAlign
import app.gumpaper.core.model.LetterStyle
import app.gumpaper.core.model.ObjectLook
import app.gumpaper.core.model.Placed
import app.gumpaper.core.model.PlacedObject
import app.gumpaper.core.model.Surface
import app.gumpaper.core.model.SurfaceKind
import app.gumpaper.store.Workshop
import app.gumpaper.text.letter.BagLetters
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
 * A cover, a spine, the flap or a divider's face brought up close to put lettering on it (LETTER-01,
 * BAG-17). Tap where words go and type them there; words already on it are tapped to retype, and
 * dragged, sized, turned and rewrapped with the same handles as on a page. Each change is saved at
 * once, as one undo step of the workshop.
 */
@SuppressLint("ViewConstructor")
class LetterBoard(
    context: Context,
    private val art: LetterArt,
    private val workshop: Workshop,
    private val on: Wearer,
    private val styles: () -> List<LetterStyle>,
    private val onClose: () -> Unit,
) : FrameLayout(context) {
    enum class Kind { COVER, SPINE, FLAP, FACE }

    /** What is lettered: its key, its size and colour, where words go on it, and how it is drawn with the lettering given. */
    class Wearer(val id: Id, val kind: Kind, val widthMm: Float, val heightMm: Float, val area: RectF, val argb: Int,
        /** What stands above it, such as a divider's tabs. */
        val aboveMm: Float = 0f,
        /** Whether a tool or holder lies over this point of it. */
        val covered: (Float, Float) -> Boolean = { _, _ -> false },
        val draw: (Canvas, pxPerMm: Float, letters: (Canvas) -> Unit) -> Unit)

    // ---- The words on it ----

    private val drawn = HashMap<Id, LetterArt.Piece>()
    private var shown: ByteArray? = null
    private var pieces: List<PlacedObject> = emptyList()

    private fun placed(id: Id, l: Lettering, x: Double, y: Double, rot: Float, scale: Float): PlacedObject {
        val words = Id.new(); drawn[words] = art.Piece(l)
        return PlacedObject(Surface(id, on.id, SurfaceKind.LETTERING, parent = on.id, orderKey = "", createdAt = 0, modifiedAt = 0, size = MmSize(l.widthMm, l.heightMm)), ObjectLook(letters = words), x, y, rot, scale)
    }
    private fun lettering(o: PlacedObject) = drawn.getValue(o.letters!!)

    private fun load() {
        val bytes = workshop.contents.lettersOn(on.id)
        if (bytes === shown && bytes != null) return
        shown = bytes
        if (drawn.size > 300) drawn.clear()
        pieces = BagLetters.decode(bytes).pieces.map { placed(it.id, it.lettering, it.xMm, it.yMm, it.rotDeg, it.scale) }
        if (pieces.none { it.id == face.selected }) face.selected = null
        face.invalidate()
    }

    private var steps = 0; private var undone = 0
    private fun save(next: List<PlacedObject>) {
        workshop.setLetters(on.id, BagLetters(next.map { BagLetters.Piece(it.id, it.xMm, it.yMm, it.rotDeg, it.scale, lettering(it).lettering) }).encode())
        steps++; undone = 0
        load(); refresh()
    }
    /** Undo goes back only over what was done here; the rest of the workshop is out of sight. */
    private fun undo() { if (steps > 0 && workshop.undo()) { steps--; undone++; load(); refresh() } }
    private fun redo() { if (undone > 0 && workshop.redo()) { undone--; steps++; load(); refresh() } }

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

    /** A spine lies on its side, so words along it read straight; it stands up when they are stacked. */
    private fun lying() = on.kind == Kind.SPINE && pieces.none { lettering(it).lettering.setting.stacked }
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
            set(v) { field = v; invalidate() }
        override var selected: Id? = null
            set(v) { field = v; invalidate() }
        override fun clipById(id: Id) = pieces.firstOrNull { it.id == id }
        override fun clipAt(x: Float, y: Float) = clipsAt(x, y).firstOrNull()
        override fun clipsAt(x: Float, y: Float): List<Placed> {
            val (mx, my) = seen.toMm(x, y); val slop = Ui.dp(context, 12f).toDouble() / seen.k
            return pieces.asReversed().filter { o -> o.placement.toLocal(mx, my).let { drawn.getValue(o.letters!!).shapes.near(it.x, it.y, slop / o.scale) } }
        }
        override fun fixed(c: Placed) = false
        override fun toParent(c: Placed, x: Float, y: Float) = seen.toMm(x, y)
        override fun toView(c: Placed, xMm: Double, yMm: Double) = seen.toView(xMm, yMm)

        private fun draw(c: Canvas, o: PlacedObject) = BagLetterArt.piece(c, lettering(o), o.xMm, o.yMm, o.rotDeg, o.scale, on.argb, seen.k)

        override fun onDraw(canvas: Canvas) {
            canvas.drawRect(0f, 0f, width.toFloat(), height.toFloat(), table)
            canvas.save()
            canvas.translate(seen.x, seen.y); canvas.rotate(seen.turn); canvas.scale(seen.k, seen.k); canvas.translate(-seen.xMm, -seen.yMm)
            on.draw(canvas, seen.k) { c -> for (o in pieces) if (o.id != typing && o.id != held?.id) draw(c, o) }
            (held as? PlacedObject)?.let { o ->
                canvas.save(); canvas.translate(o.xMm.toFloat() + 0.4f, o.yMm.toFloat() + 0.9f); canvas.rotate(o.rotDeg); canvas.scale(o.scale, o.scale)
                art.drawLift(canvas, lettering(o), 0x46000000, 0.7f); canvas.restore()
                draw(canvas, o)
            }
            canvas.restore()
            val s = held ?: selected?.let(::clipById) ?: return
            if (typing != null) return
            // Stacked words have no wrap to pull at.
            if (!lettering(s as PlacedObject).lettering.setting.stacked) for (g in ClipGestures.gripsOn(s)) { val (x, y) = seen.toView(g.x, g.y); ClipGestures.drawGrip(canvas, x, y, context, chrome) }
            val t = ClipGestures.turnOn(s); val (x, y) = seen.toView(t.x, t.y); ClipGestures.drawTurn(canvas, x, y, context, chrome)
        }

        private var downX = 0f; private var downY = 0f
        override fun onTouchEvent(e: MotionEvent): Boolean {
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

    private var menu: PopupWindow? = null

    // ---- Typing ----

    /** The open typing box (test hook), or null. */
    internal var editor: LetterEditor? = null
        private set

    private fun begin(vx: Float, vy: Float) {
        val (x, y) = seen.toMm(vx, vy)
        if (x in on.area.left.toDouble()..on.area.right.toDouble() && y in on.area.top.toDouble()..on.area.bottom.toDouble()) begin(x, y)
    }

    /** The longest free stretch for a label: high up first, clear of tools and holders. */
    private fun free(): RectF? {
        val a = on.area; val h = 11f
        for (w in floatArrayOf(90f, 60f, 40f, 26f)) {
            var y = a.top
            while (y + h <= a.bottom) {
                var x = a.left
                while (x + w <= a.right) {
                    var clear = true; var dx = 0f
                    while (clear && dx <= w) { for (dy in floatArrayOf(0f, h / 2, h)) if (on.covered(x + dx, y + dy)) clear = false; dx += 3f }
                    if (clear) return RectF(x, y, x + w, y + h)
                    x += 4f
                }
                y += 4f
            }
        }
        return null
    }

    /** New words: at ([xMm], [yMm]), or where a title goes. */
    internal fun begin(xMm: Double? = null, yMm: Double? = null, picked: LetterStyle? = null) {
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
    private fun added(t: LetterEditor.Typed?) { if (t != null) save(pieces + settled(placed(Id.new(), t.lettering, t.xMm, t.yMm, t.rotDeg, 1f))) }

    private fun typeIn(o: PlacedObject): Boolean {
        val was = lettering(o).lettering
        typing = o.id
        val room = if (on.kind == Kind.SPINE) on.area.height().toDouble() else on.area.width().toDouble()
        open(was.text, was.setting, LetterEditor.Spot(o.xMm, o.yMm, o.rotDeg, o.scale, roomMm = maxOf(room / o.scale, was.widthMm))) { t ->
            if (t == null) save(pieces.filter { it.id != o.id })
            else if (t.lettering.text != was.text || t.lettering.setting != was.setting) put(o, settled(placed(o.id, t.lettering, t.xMm, t.yMm, t.rotDeg, o.scale)))
        }
        return true
    }

    private fun put(from: PlacedObject, to: PlacedObject) = save(pieces.map { if (it.id == from.id) to else it })

    /** Words close to the middle of a cover or spine stand in the middle. */
    private fun settled(o: PlacedObject): PlacedObject {
        if (on.kind != Kind.COVER && on.kind != Kind.SPINE) return o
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
    private val done = Ui.iconPill(context, IconDrawable.Icon.DONE, "Done") { onClose() }
    private val hint = TextView(context).apply {
        typeface = Ui.font(context); textSize = 14f; setTextColor(Ui.INK); gravity = Gravity.CENTER
        background = GradientDrawable().apply { cornerRadius = Ui.dp(context, 12f); setColor(Ui.palette.pill) }
        val p = Ui.dp(context, 8f).toInt(); setPadding(p * 2, p, p * 2, p)
        text = "Tap where words should go. Tap words to change them, or drag them somewhere else."
    }
    private val tools = LinearLayout(context).apply {
        orientation = LinearLayout.HORIZONTAL
        for (v in listOf(undo, redo)) addView(v, LinearLayout.LayoutParams(LinearLayout.LayoutParams.WRAP_CONTENT, LinearLayout.LayoutParams.WRAP_CONTENT).apply { rightMargin = gap })
        addView(Ui.iconTextPill(context, IconDrawable.Icon.LETTERS, "Add words") { begin() })
    }

    private fun chromeShown(on: Boolean) { for (v in listOf(tools, done, hint)) v.visibility = if (on) VISIBLE else GONE }
    private fun refresh() {
        for ((v, can) in listOf(undo to (steps > 0), redo to (undone > 0))) { v.isEnabled = can; v.alpha = if (can) 1f else 0.4f }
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
        gestures.rewrap = { o, w -> val l = lettering(o).lettering; placed(o.id, art.set(l.text, l.setting.copy(wrapMm = w)), o.xMm, o.yMm, o.rotDeg, o.scale) }
        gestures.onPenTap = { (it as? PlacedObject)?.let(::typeIn) ?: false }
        gestures.onDragStart = { menu?.dismiss() }
        gestures.onDropped = { from, to -> put(from as PlacedObject, settled(to as PlacedObject)) }
        gestures.onHeld = { c, x, y ->
            val o = c as PlacedObject; val r = Ui.dp(context, 26f)
            face.selected = o.id
            menu = HoldMenu.show(this, RectF(x - r, y - r, x + r, y + r), "Lettering", listOf(
                HoldMenu.Item(IconDrawable.Icon.LETTERS, "Edit the words") { typeIn(o) },
                HoldMenu.Item(IconDrawable.Icon.COPY, "Duplicate") { save(pieces + placed(Id.new(), lettering(o).lettering, o.xMm + 2, o.yMm + 4, o.rotDeg, o.scale)) },
                HoldMenu.Item(IconDrawable.Icon.THROW_AWAY, "Delete", danger = true) { save(pieces.filter { it.id != o.id }) },
            ), top = inTop.toFloat())
        }
        load(); refresh()
    }

    override fun onSizeChanged(w: Int, h: Int, oldW: Int, oldH: Int) { super.onSizeChanged(w, h, oldW, oldH); if (editor == null) look(whole(), glide = false) }
    override fun onDetachedFromWindow() { moving?.cancel(); menu?.dismiss(); super.onDetachedFromWindow() }

    /** Keeps what is being typed; true when there was a typing box to close (Back). */
    fun finishTyping(): Boolean { (editor ?: return false).finish(); return true }
    val hasWords get() = pieces.isNotEmpty()
}
