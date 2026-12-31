package app.gumpaper.app.bag

import android.content.Context
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.LinearGradient
import android.graphics.Paint
import android.graphics.RectF
import android.graphics.Shader
import android.graphics.Typeface
import android.view.MotionEvent
import android.view.ScaleGestureDetector
import android.view.View
import app.gumpaper.app.pictures.ObjectArt
import app.gumpaper.app.surface.PenAhead
import app.gumpaper.app.surface.PenPoint
import app.gumpaper.core.Id
import app.gumpaper.core.MmPoint
import app.gumpaper.core.MmRect
import app.gumpaper.core.StrokeCodec
import app.gumpaper.core.StrokePoints
import app.gumpaper.core.ink.EraseSession
import app.gumpaper.core.ink.Placement2D
import app.gumpaper.core.ink.Region
import app.gumpaper.core.ink.SurfacePlacement
import app.gumpaper.core.ink.SurfaceStack
import app.gumpaper.core.model.BrushStyle
import app.gumpaper.core.model.InkPortion
import app.gumpaper.core.model.Outline
import app.gumpaper.core.model.PlacedObject
import app.gumpaper.core.model.Sheet
import app.gumpaper.core.model.Surface
import app.gumpaper.core.model.SurfaceKind
import app.gumpaper.core.model.ToolType
import app.gumpaper.ink.Beneath
import app.gumpaper.ink.Brushes
import app.gumpaper.ink.Gleam
import app.gumpaper.ink.Light
import app.gumpaper.ink.PaperEdge
import app.gumpaper.ink.Shine
import app.gumpaper.ink.ShineArt
import app.gumpaper.ink.Strokes
import app.gumpaper.ink.SurfaceArt
import app.gumpaper.ink.TileContent
import app.gumpaper.ink.TileRenderer
import app.gumpaper.ink.TintBlend
import app.gumpaper.ink.toPath
import kotlin.math.cos
import kotlin.math.sin

/**
 * The stationery bench's scratch sheet (TOOL-02): real drawing behaviour at actual size, cut into
 * test strips (plain, ruled, printed scripture, a photo edge, a pre-inked line so tints can be
 * seen going beneath ink). Pinch to zoom; Undo and the sponge work on the sheet; nothing on it
 * is ever saved. The strips are on the paper picked above the sheet; what was drawn stays when it changes.
 */
class ScratchSheet(
    context: Context, private val meshes: Strokes.MeshCache,
    /** The papers to try it on, picked in a row above the sheet. */
    val papers: TestPapers? = null,
    private val styleNow: () -> BrushStyle,
) : View(context) {
    /** A tool out of the bag, tried here instead of the one being made (TOOL-02). */
    internal var borrowed: BrushStyle? = null
    /** What draws now. */
    internal val look get() = borrowed ?: styleNow()
    private val renderer = TileRenderer(meshes)
    private val ink = ArrayList<Pair<InkPortion, BrushStyle>>()
    private val surface = Id.new()

    /** Physical pixels per millimetre at actual size. */
    internal val actual = context.resources.displayMetrics.xdpi / 25.4f
    private var zoom = 1f
    private val k get() = actual * zoom
    /** Screen pixels per millimetre of the sheet, as it is zoomed now. */
    internal val pxPerMm get() = k
    private var ox = 0f; private var oy = 0f

    private val strips = listOf("Plain", "Ruled", "Scripture", "Photo edge", "Over ink")
    /** Lower on a short screen, so that every strip shows. */
    private var stripH = STRIP_MM
    private val widthMm get() = (width / actual).toDouble().coerceAtLeast(60.0)
    internal val sheetH get() = stripH * strips.size

    /** A piece off a pad, or a sticker, lying on the strips: fingers drag it, the pen writes on it. */
    class Piece(val art: ObjectArt, val bag: Id, val kind: SurfaceKind, val sheet: () -> Sheet)
    var piece: Piece? = null
        set(v) { field = v; invalidate() }
    /** Lettering on the sheet, drawn over the ink in the sheet's millimetres: given its pixels per millimetre, its width and how tall a strip is. */
    var letters: ((Canvas, Double, Double, Double) -> Unit)? = null
        set(v) { field = v; invalidate() }
    /** Where its top left corner would be if it lay straight; it is turned about its middle. */
    private var pieceX = Double.NaN; private var pieceY = Double.NaN
    /** How the piece is turned, in degrees (TOOL-14). */
    internal var pieceTurn = 0f
        private set
    private val turning = TwoFingerTurn()
    /** The middle of the piece, in this view's pixels. */
    internal val pieceMiddle get() = placed()?.centre?.let { (ox + it.x * k).toFloat() to (oy + it.y * k).toFloat() }
    private val pieceInk = ArrayList<Pair<InkPortion, BrushStyle>>()
    /** What was done, in order, for Undo: a stroke on the piece or the sheet, or ink rubbed out of [before]. */
    private class Step(val onPiece: Boolean, val before: List<Pair<InkPortion, BrushStyle>>? = null)
    private val order = ArrayList<Step>()

    /** The eraser is in hand: it cuts what is drawn, as on a page (OBJECT-08). */
    var erasing = false
    /** The eraser's radius on screen. */
    var eraserPx: () -> Float = { 9f }
    /** Loops as of joined writing lie on the first strips, and again once the sheet is wiped: something to rub out. */
    var scribbled = false
        set(v) { field = v; scribble() }
    private fun scribble() {
        if (!scribbled) return
        for (row in 0..3) StrokePoints(FloatArray(480) { it * 0.14f + 2.4f * Math.cos(it * 0.14).toFloat() }, FloatArray(480) { (-2.6f - 0.7f * Math.sin(it * 0.021 + row).toFloat()) * Math.sin(it * 0.14).toFloat() }, null, null)
            .let { ink += portion(it, 14.0, stripH * (row + 0.5)) to preInk.second }
    }
    private var rub: EraseSession? = null
    private var rubFrom: List<Pair<InkPortion, BrushStyle>> = emptyList()
    private var rubX = 0.0; private var rubY = 0.0

    private fun rubDown(x: Double, y: Double) {
        val all = ink.toList(); val looks = all.associate { it.first.mark to it.second }
        rubFrom = all; rubX = x; rubY = y
        rub = EraseSession(SurfaceStack(listOf(SurfaceStack.Layer(SurfacePlacement(surface, Placement2D.at(0.0, 0.0), Region.EVERYWHERE)))), (eraserPx() / k).toDouble(),
            { _, r -> all.map { it.first }.filter { it.bounds.intersects(r) } }, { Brushes.reachMm(looks.getValue(it.mark)) }, Id::new)
        rubTo(x, y)
    }
    private fun rubTo(x: Double, y: Double) {
        val s = rub ?: return
        val changed = s.sweep(rubX, rubY, x, y); rubX = x; rubY = y
        if (!changed) return
        // What is left of a line stays where it was among the others.
        val gone = s.removedSoFar.mapTo(HashSet()) { it.id }; val left = s.addedSoFar.groupBy { it.mark }
        ink.clear()
        for (p in rubFrom) if (p.first.id in gone) left[p.first.mark]?.forEach { ink += it to p.second } else ink += p
        changed()
    }
    private fun rubUp(keep: Boolean) {
        val s = rub ?: return; rub = null
        if (s.removedSoFar.isEmpty()) return
        if (keep) order += Step(false, rubFrom) else { ink.clear(); ink += rubFrom }
        changed()
    }
    private var onPiece = false
    private var dragging = false
    private var lastX = 0f; private var lastY = 0f

    private fun placed(): PlacedObject? {
        val p = piece ?: return null; val s = p.sheet()
        // Half over the scripture strip and half over the photo to begin with.
        if (pieceX.isNaN()) { pieceX = (widthMm - s.size.width) / 2; pieceY = (sheetH * 0.62 - s.size.height / 2).coerceAtLeast(3.0) }
        val on = Surface(surface, surface, p.kind, parent = surface, orderKey = "", size = s.size, createdAt = 0, modifiedAt = 0)
        val a = Math.toRadians(pieceTurn.toDouble()); val w = s.size.width / 2; val h = s.size.height / 2
        return PlacedObject(on, s.look, pieceX + w - w * cos(a) + h * sin(a), pieceY + h - w * sin(a) - h * cos(a), pieceTurn).looking(s.look)
    }

    override fun onSizeChanged(w: Int, h: Int, ow: Int, oh: Int) {
        stripH = (h / actual / strips.size.toDouble()).coerceIn(STRIP_MM * 0.6, STRIP_MM)
        if (scribbled && order.isEmpty()) { ink.clear(); scribble() }
        version++
    }

    /** The paper the strips are on. */
    var paper: TestPaper = papers?.now ?: TestPaper.PRESETS.first()
        set(v) {
            if (field == v) return
            field = v; tint.paperArgb = v.paperArgb
            // The loops are in ink that shows on the paper.
            if (scribbled) ink.replaceAll { it.first to preInk.second }
            version++; invalidate()
        }

    private val preLine =
        portion(StrokePoints(FloatArray(40) { it * 4f }, FloatArray(40) { (Math.sin(it / 4.0) * 1.5).toFloat() }, null, null), 12.0, 0.0)
    /** The line already on the last strip, in ink that shows on the paper. */
    private val preInk get() = preLine.at(stripH * 4.5) to BrushStyle(ToolType.PEN, (if (paper.dark) 0xFFE8E2D6 else 0xFF1F2A44).toInt(), 0.6f)

    private val art = object : SurfaceArt {
        private val p = Paint(Paint.ANTI_ALIAS_FLAG)
        private val text = Paint(Paint.ANTI_ALIAS_FLAG).apply { typeface = Typeface.SERIF; textSize = 42f }
        override val paperArgb: Int? get() = paper.paperArgb
        override fun drawPaper(canvas: Canvas, local: MmRect, pxPerMm: Double) {
            val w = widthMm.toFloat(); val h = stripH.toFloat()
            p.shader = null; p.color = paper.paperArgb; canvas.drawRect(0f, 0f, w, sheetH.toFloat(), p)
            p.color = (if (paper.dark) 0xFF56657D else 0xFF9CB8D8).toInt(); p.strokeWidth = 0.2f
            var y = h + 7f; while (y < 2 * h) { canvas.drawLine(0f, y, w, y, p); y += 7f }
            p.shader = LinearGradient(w * 0.45f, 0f, w, 0f, 0xFF6F8F6A.toInt(), 0xFFB79B72.toInt(), Shader.TileMode.CLAMP)
            canvas.drawRect(w * 0.45f, 3 * h + 2, w - 2, 4 * h - 2, p); p.shader = null
            p.color = if (paper.dark) 0x33FFFFFF else 0x22000000; p.strokeWidth = 0.25f
            for (i in 1 until strips.size) canvas.drawLine(0f, h * i, w, h * i, p)
            // No words on the strips (UX-13): each strip shows what it is.
        }
        override fun drawPrinted(canvas: Canvas, local: MmRect, pxPerMm: Double) {
            // Public-domain wording (KJV), never ESV text (TEXT-04).
            text.color = paper.printArgb
            canvas.save(); canvas.scale(0.1f, 0.1f)
            canvas.drawText("In the beginning God created the heaven and the earth.", 60f, stripH.toFloat() * 2.45f * 10, text)
            canvas.drawText("And the earth was without form, and void.", 60f, stripH.toFloat() * 2.8f * 10, text)
            canvas.restore()
        }
    }

    private var live: MutableList<FloatArray>? = null
    /** Where the pen is about to be: drawn after [live], never kept. */
    private val tail = ArrayList<FloatArray>()
    private val ahead = PenAhead(this)
    private var liveT0 = 0L
    private var livePortion: InkPortion? = null
    private val scaler = ScaleGestureDetector(context, object : ScaleGestureDetector.SimpleOnScaleGestureListener() {
        override fun onScale(d: ScaleGestureDetector): Boolean {
            val before = zoom
            zoom = (zoom * d.scaleFactor).coerceIn(1f, 6f)
            val f = zoom / before
            ox = d.focusX - (d.focusX - ox) * f; oy = d.focusY - (d.focusY - oy) * f
            ox = ox.coerceAtMost(0f); oy = oy.coerceAtMost(0f)
            invalidate(); return true
        }
    })

    val strokes get() = order.size
    /** Told whenever the finished ink changes. */
    var onInk: () -> Unit = {}

    fun undo() {
        val step = order.removeLastOrNull() ?: return
        if (step.before != null) { ink.forEach { meshes.drop(it.first.id) }; ink.clear(); ink += step.before }
        else (if (step.onPiece) pieceInk else ink).removeLastOrNull()?.let { meshes.drop(it.first.id) }
        changed()
    }
    fun sponge() { (ink + pieceInk).forEach { meshes.drop(it.first.id) }; ink.clear(); pieceInk.clear(); order.clear(); scribble(); changed() }
    private fun changed() { version++; invalidate(); onInk() }

    // The sheet with its finished ink, rendered once into a bitmap and only again when the ink,
    // pan or zoom changes: before, every pen move re-rendered every stroke and the printed strip,
    // and drawing on the bench was choppy (owner 2026-12-21). Only the stroke under the pen is
    // drawn each frame, on top (tints matched to the paper, as on pages).
    private var base: Bitmap? = null
    private var baseKey: List<Any>? = null
    private var version = 0
    private val tint = TintBlend(paper.paperArgb)

    // How the ink on the sheet and the piece on it catch the light (FINISH-03).
    private val light = Light()
    private val gleam = Gleam.orNull()
    private val shines = ShineArt(meshes)
    private var baseShine: Shine? = null
    private var pieceShine: Shine? = null
    private var litAt: DoubleArray? = null

    override fun onDraw(canvas: Canvas) {
        drawSheet(canvas)
        val l = letters ?: return
        canvas.save(); canvas.translate(ox, oy); canvas.scale(k, k); canvas.clipRect(0f, 0f, widthMm.toFloat(), sheetH.toFloat())
        l(canvas, k.toDouble(), widthMm, stripH)
        canvas.restore()
    }

    private fun drawSheet(canvas: Canvas) {
        if (width == 0 || height == 0) return
        val key = listOf(ox, oy, zoom, width, height, version)
        var b = base
        if (b == null || key != baseKey) {
            if (b == null || b.width != width || b.height != height) { b?.recycle(); b = Bitmap.createBitmap(width, height, Bitmap.Config.ARGB_8888); base = b }
            val c = Canvas(b!!)
            c.drawColor((if (paper.dark) 0xFF15161A else 0xFFE9E2D3).toInt())
            c.save()
            c.translate(ox, oy); c.scale(k, k)
            c.clipRect(0f, 0f, widthMm.toFloat(), sheetH.toFloat())
            val all = ArrayList<Pair<InkPortion, BrushStyle>>(ink.size + 1)
            all += preInk; all += ink
            renderer.draw(c, MmRect(0.0, 0.0, widthMm, sheetH), k.toDouble(), TileContent(art, all))
            c.restore()
            baseKey = key
            val seen = MmRect(-ox / k.toDouble(), -oy / k.toDouble(), (width - ox) / k.toDouble(), (height - oy) / k.toDouble())
            baseShine = if (gleam == null) null else shines.of(TileContent(art, all, edge = PaperEdge(MmRect(0.0, 0.0, widthMm, sheetH), 0)), seen, k.toDouble())
        }
        canvas.drawBitmap(b, 0f, 0f, null)
        val o = placed()
        // Pinching the sheet and dragging the piece about move the light, as scrolling a page does.
        val now = doubleArrayOf(ox.toDouble(), oy.toDouble(), k.toDouble(), (o?.xMm ?: 0.0) * k, (o?.yMm ?: 0.0) * k)
        litAt?.let { was -> light.moved(now[0] + now[3] - was[0] - was[3], now[1] + now[4] - was[1] - was[4], now[2] / was[2]) }
        litAt = now
        baseShine?.let { gleam?.draw(canvas, it, b, MmRect(-ox / k.toDouble(), -oy / k.toDouble(), (width - ox) / k.toDouble(), (height - oy) / k.toDouble()), k, -ox / k.toDouble(), -oy / k.toDouble(), light) }
        if (o != null) drawPiece(canvas, o, b)
        val lp = latest() ?: return
        val st = look
        if (o != null && onPiece) {
            canvas.save()
            canvas.translate(ox, oy); canvas.scale(k, k); canvas.translate(o.xMm.toFloat(), o.yMm.toFloat()); canvas.rotate(o.rotDeg)
            canvas.clipPath((o.surface.outline ?: Outline.rect(o.surface.size!!.width, o.surface.size!!.height)).toPath())
            renderer.draw(canvas, lp.bounds, k.toDouble(), TileContent(null, listOf(lp to st)))
            canvas.restore()
            return
        }
        canvas.save()
        canvas.translate(ox, oy); canvas.scale(k, k)
        canvas.clipRect(0f, 0f, widthMm.toFloat(), sheetH.toFloat())
        val region = lp.bounds
        val content = TileContent(null, listOf(lp to st), paperArgb = art.paperArgb)
        if (st.isTint) tint.draw(canvas, RectF(region.minX.toFloat(), region.minY.toFloat(), region.maxX.toFloat(), region.maxY.toFloat())) { renderer.draw(canvas, region, k.toDouble(), content) }
        else renderer.draw(canvas, region, k.toDouble(), content)
        canvas.restore()
    }

    // The piece as it last looked, drawn once: dragging it only draws it again where something
    // shows through it.
    private var pieceBmp: Bitmap? = null
    private var pieceKey: List<Any>? = null

    private fun drawPiece(canvas: Canvas, o: PlacedObject, base: Bitmap) {
        val p = piece!!; val r = o.area(3.0)
        val key = listOf(o.look, o.surface.size!!, k, version, o.rotDeg, if (o.look.opaque) 0 else baseKey!!, if (o.look.opaque) 0 else o.xMm, if (o.look.opaque) 0 else o.yMm)
        // The part of the sheet its picture covers, in the piece's own millimetres.
        val own = MmRect(r.minX - o.xMm, r.minY - o.yMm, r.maxX - o.xMm, r.maxY - o.yMm)
        var b = pieceBmp
        if (b == null || key != pieceKey) {
            b = Bitmap.createBitmap((r.width * k).toInt().coerceIn(1, 4096), (r.height * k).toInt().coerceIn(1, 4096), Bitmap.Config.ARGB_8888)
            val c = Canvas(b); c.scale(k, k); c.translate((o.xMm - r.minX).toFloat(), (o.yMm - r.minY).toFloat()); c.rotate(o.rotDeg)
            val beneath = Beneath(base, MmRect(-ox / k.toDouble(), -oy / k.toDouble(), (base.width - ox) / k.toDouble(), (base.height - oy) / k.toDouble()), k.toDouble())
            p.art.draw(c, o, p.bag, k.toDouble(), o.visible, pieceInk, renderer, darkBehind = paper.dark, beneath = if (o.look.opaque) null else beneath, pageArgb = paper.paperArgb)
            pieceBmp = b; pieceKey = key
            pieceShine = if (gleam == null || !p.art.shines(o) && pieceInk.none { ShineArt.shines(it.second) }) null else own.let { a ->
                shines.within(a, a, k.toDouble()) { cv, m, _ ->
                    cv.rotate(o.rotDeg)
                    val shape = (o.surface.outline ?: Outline.rect(o.surface.size!!.width, o.surface.size!!.height)).toPath()
                    p.art.drawShine(cv, o, p.bag, shape, shines)
                    cv.clipPath(shape); shines.ink(cv, pieceInk, m)
                }
            }
        }
        canvas.drawBitmap(b, ((r.minX * k) + ox).toFloat(), ((r.minY * k) + oy).toFloat(), null)
        pieceShine?.let { gleam?.draw(canvas, it, b, own, k, -ox / k - o.xMm, -oy / k - o.yMm, light) }
    }

    private val MotionEvent.isLast get() = actionMasked == MotionEvent.ACTION_UP || actionMasked == MotionEvent.ACTION_CANCEL

    private fun onPiece(o: PlacedObject, vx: Float, vy: Float) =
        o.placement.toLocal(((vx - ox) / k).toDouble(), ((vy - oy) / k).toDouble()).let { it.x in 0.0..o.surface.size!!.width && it.y in 0.0..o.surface.size!!.height }

    /** TOOL-14: two fingers on the piece turn it and move it, as on a page; beside it they zoom the sheet. True while they do. */
    private fun turned(e: MotionEvent): Boolean {
        if (e.actionMasked == MotionEvent.ACTION_POINTER_DOWN && e.pointerCount == 2 && !turning.on) {
            val o = placed() ?: return false
            if (!onPiece(o, turning.midX(e), turning.midY(e)) && !(onPiece(o, e.getX(0), e.getY(0)) && onPiece(o, e.getX(1), e.getY(1)))) return false
            cancelLive(); rubUp(keep = false); dragging = false
            turning.begin(e, pieceTurn)
            return true
        }
        if (!turning.on) return false
        if (e.actionMasked == MotionEvent.ACTION_MOVE && e.pointerCount >= 2) turning.move(e) { dx, dy, deg -> pieceTurn = deg; slide(dx, dy) }
        // The finger that stays does nothing more, or the piece would jump to it.
        if (e.isLast) turning.end()
        return true
    }

    /** Whether [e] is more than one finger's, which never draws. */
    private fun fingers(e: MotionEvent): Boolean {
        if (turned(e)) return true
        if (e.pointerCount < 2) return false
        cancelLive(); rubUp(keep = false); dragging = false
        return true
    }

    private fun slide(dx: Float, dy: Float) {
        val s = piece!!.sheet().size
        pieceX = (pieceX + dx / k).coerceIn(-s.width / 2, widthMm - s.width / 2); pieceY = (pieceY + dy / k).coerceIn(-s.height / 2, sheetH - s.height / 2)
        invalidate()
    }

    override fun onTouchEvent(e: MotionEvent): Boolean {
        if (!turning.on) scaler.onTouchEvent(e)
        if (fingers(e)) return true
        if (e.actionMasked == MotionEvent.ACTION_DOWN) {
            val o = placed()
            val inside = o != null && onPiece(o, e.x, e.y)
            onPiece = inside
            if (o != null && e.getToolType(0) == MotionEvent.TOOL_TYPE_FINGER) {
                dragging = inside; lastX = e.x; lastY = e.y; parent?.requestDisallowInterceptTouchEvent(true)
                return true
            }
        }
        if (dragging || piece != null && live == null && e.actionMasked != MotionEvent.ACTION_DOWN) {
            if (dragging && e.actionMasked == MotionEvent.ACTION_MOVE) {
                slide(e.x - lastX, e.y - lastY)
                lastX = e.x; lastY = e.y
            }
            if (e.isLast) dragging = false
            return true
        }
        val on = if (onPiece) placed() else null
        fun mm(vx: Float, vy: Float): Pair<Float, Float> = ((vx - ox) / k to (vy - oy) / k).let { (mx, my) -> on?.placement?.toLocal(mx.toDouble(), my.toDouble())?.let { it.x.toFloat() to it.y.toFloat() } ?: (mx to my) }
        val (x, y) = mm(e.x, e.y)
        if (rub != null || e.actionMasked == MotionEvent.ACTION_DOWN && erasing) {
            when (e.actionMasked) {
                MotionEvent.ACTION_DOWN -> { requestUnbufferedDispatch(e); rubDown(x.toDouble(), y.toDouble()) }
                MotionEvent.ACTION_MOVE -> { for (h in 0 until e.historySize) mm(e.getHistoricalX(h), e.getHistoricalY(h)).let { (hx, hy) -> rubTo(hx.toDouble(), hy.toDouble()) }; rubTo(x.toDouble(), y.toDouble()) }
                MotionEvent.ACTION_UP -> rubUp(keep = true)
                MotionEvent.ACTION_CANCEL -> rubUp(keep = false)
            }
            return true
        }
        fun onLine(l: MutableList<FloatArray>): PenPoint = { ax, ay, p, t -> val (mx, my) = mm(ax, ay); l += floatArrayOf(mx, my, p, (t - liveT0).toFloat()) }
        when (e.actionMasked) {
            MotionEvent.ACTION_DOWN -> { live = mutableListOf(floatArrayOf(x, y, e.pressure, 0f)); liveT0 = e.eventTime; tail.clear(); ahead.down(e, look.smoothing); parent?.requestDisallowInterceptTouchEvent(true) }
            MotionEvent.ACTION_MOVE -> live?.let { l ->
                tail.clear(); ahead.move(e, onLine(l), onLine(tail))
                stale = true; invalidate()
            }
            MotionEvent.ACTION_UP -> live?.let { l ->
                ahead.up(e, onLine(l))
                tail.clear(); rebuildLive()
                val done = livePortion
                livePortion = null; live = null
                if (done != null) { (if (onPiece) pieceInk else ink) += done to look; order += Step(onPiece); changed() } else invalidate()
            }
            MotionEvent.ACTION_CANCEL -> cancelLive()
        }
        return true
    }

    private fun cancelLive() { livePortion?.let { meshes.drop(it.id) }; livePortion = null; live = null; invalidate() }

    /** The pen has moved since [livePortion] was made. */
    private var stale = false
    /** The line under the pen. Several moves come in a frame, and it is made once, when it is drawn. */
    private fun latest(): InkPortion? { if (stale) rebuildLive(); return livePortion }
    private fun rebuildLive() {
        stale = false
        val l = (live ?: return) + tail
        if (l.size < 2) return
        livePortion?.let { meshes.drop(it.id) }
        val x0 = l[0][0]; val y0 = l[0][1]
        val pts = StrokePoints(FloatArray(l.size) { l[it][0] - x0 }, FloatArray(l.size) { l[it][1] - y0 }, FloatArray(l.size) { l[it][2].coerceIn(0f, 1f) }, IntArray(l.size) { l[it][3].toInt() })
        livePortion = portion(pts, x0.toDouble(), y0.toDouble())
    }

    private fun portion(pts: StrokePoints, x: Double, y: Double): InkPortion =
        InkPortion(Id.new(), Id.new(), surface, MmPoint(x, y), pts.bounds().offset(x, y).outset(6.0), StrokeCodec.encode(pts))

    private fun InkPortion.at(y: Double) = InkPortion(id, mark, surface, MmPoint(origin.x, y), bounds.offset(0.0, y - origin.y), points)

    private companion object { const val STRIP_MM = 20.0 }
}
