package app.gumpaper.app.pictures

import android.annotation.SuppressLint
import android.content.Context
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.DashPathEffect
import android.graphics.Paint
import android.graphics.Path
import android.graphics.drawable.GradientDrawable
import android.util.TypedValue
import android.view.Gravity
import android.view.MotionEvent
import android.view.View
import android.widget.FrameLayout
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.SeekBar
import android.widget.TextView
import app.gumpaper.app.ui.SwatchGrid
import app.gumpaper.app.ui.Ui
import app.gumpaper.core.MmRect
import app.gumpaper.core.MmSize
import app.gumpaper.core.model.Contour
import app.gumpaper.core.model.CutEdge
import app.gumpaper.core.model.CutShape
import app.gumpaper.core.model.Finish
import app.gumpaper.core.model.FrameStyle
import app.gumpaper.core.model.ObjectLook
import app.gumpaper.core.model.ObjectShape
import app.gumpaper.core.model.Outline
import app.gumpaper.ink.toPath
import kotlin.math.abs
import kotlin.math.hypot
import kotlin.math.max
import kotlin.math.min
import kotlin.math.roundToInt
import kotlin.random.Random

/**
 * Shape, edge, frame and crop of a photo, paper scrap or clipping (OBJECT-17 to OBJECT-20): the
 * thing itself, large, beside the choices, changing as they change. Nothing on the page changes
 * until Done, which is one undo step. Cropping and the freehand cut are done on the picture; both
 * only hide what is outside, so they can always be widened again.
 */
@SuppressLint("ViewConstructor")
class LookCard(
    context: Context,
    name: String,
    private val size: MmSize,
    look: ObjectLook,
    /** How large it lies on the page: widths are chosen and shown as they look there. */
    private val scale: Float,
    /** The shapes it can take (a clipping's words need a rectangle, OBJECT-17). */
    shapes: List<CutShape>,
    private val canCrop: Boolean,
    swatches: List<Int>,
    /** The finishes it can be printed with (FINISH-01); none: it has no choice of one. */
    finishes: List<Finish> = emptyList(),
    /** Draws it with a look, in its own millimetres at the given pixels each, over the given part. */
    private val draw: (Canvas, ObjectLook, Double, MmRect) -> Unit,
    private val onDone: (ObjectLook) -> Unit,
    private val onClose: () -> Unit,
) : FrameLayout(context) {
    internal var look = look
        private set

    private enum class Mode { VIEW, CROP, TRACE }
    private var mode = Mode.VIEW

    private val gap = Ui.dp(context, 8f).toInt()
    private val refreshers = ArrayList<() -> Unit>()
    private val options = LinearLayout(context).apply { orientation = LinearLayout.VERTICAL; setPadding(0, 0, Ui.dp(context, 14f).toInt(), 0) }
    private val hint = TextView(context).apply { typeface = Ui.font(context); textSize = 14f; setTextColor(Ui.INK); alpha = 0.85f; accessibilityLiveRegion = View.ACCESSIBILITY_LIVE_REGION_POLITE }
    internal val stage = Stage(context)
    private val cropPill = Ui.pill(context, "Crop") { enter(if (mode == Mode.CROP) Mode.VIEW else Mode.CROP) }.apply { contentDescription = "Crop"; elevation = 0f }
    private val wholePill = Ui.pill(context, "Whole picture") { change { it.copy(crop = null) } }.apply { contentDescription = "Whole picture"; elevation = 0f }
    private val againPill = Ui.pill(context, "Trace again") { enter(Mode.TRACE) }.apply { contentDescription = "Trace again"; elevation = 0f }

    init {
        setBackgroundColor(if (Ui.palette.dark) 0x88000000.toInt() else 0x55000000)
        // A tap beside the card does nothing: closing here would lose the choices.
        isClickable = true
        val pad = Ui.dp(context, 18f).toInt()
        val card = LinearLayout(context).apply {
            orientation = LinearLayout.VERTICAL; setPadding(pad, pad, pad, pad); isClickable = true
            background = GradientDrawable().apply { cornerRadius = Ui.dp(context, 16f); setColor(Ui.CARD) }
            elevation = Ui.dp(context, 8f)
        }
        val wrap = LinearLayout.LayoutParams.WRAP_CONTENT; val fill = LinearLayout.LayoutParams.MATCH_PARENT
        card.addView(LinearLayout(context).apply {
            orientation = LinearLayout.HORIZONTAL; gravity = Gravity.CENTER_VERTICAL
            addView(Ui.cancelPill(context, "leave it as it was") { onClose() }, LinearLayout.LayoutParams(wrap, wrap))
            addView(Ui.title(context, name, 20f), LinearLayout.LayoutParams(0, wrap, 1f))
            addView(Ui.pill(context, "Done") { onDone(this@LookCard.look) }.apply { contentDescription = "Done"; Ui.selected(this, true) }, LinearLayout.LayoutParams(wrap, wrap))
        })
        val dm = resources.displayMetrics
        val cardW = minOf(Ui.dp(context, 980f).toInt(), dm.widthPixels - 2 * Ui.dp(context, 24f).toInt())
        val beside = cardW > Ui.dp(context, 640f)
        val left = LinearLayout(context).apply {
            orientation = LinearLayout.VERTICAL
            addView(stage, LinearLayout.LayoutParams(fill, 0, 1f))
            addView(LinearLayout(context).apply {
                orientation = LinearLayout.HORIZONTAL; gravity = Gravity.CENTER_VERTICAL
                if (canCrop) for (p in listOf(cropPill, wholePill, againPill)) addView(p, LinearLayout.LayoutParams(wrap, wrap).apply { rightMargin = gap })
                addView(hint, LinearLayout.LayoutParams(0, wrap, 1f).apply { leftMargin = gap / 2 })
                minimumHeight = Ui.dp(context, 48f).toInt()
            }, LinearLayout.LayoutParams(fill, wrap).apply { topMargin = gap })
        }
        val body = LinearLayout(context).apply { orientation = if (beside) LinearLayout.HORIZONTAL else LinearLayout.VERTICAL }
        val choices = ScrollView(context).apply { addView(options); isScrollbarFadingEnabled = false }
        if (beside) {
            body.addView(left, LinearLayout.LayoutParams(0, fill, 1.35f))
            body.addView(choices, LinearLayout.LayoutParams(0, fill, 1f).apply { leftMargin = gap * 2 })
        } else {
            body.addView(left, LinearLayout.LayoutParams(fill, 0, 1f))
            body.addView(choices, LinearLayout.LayoutParams(fill, 0, 1f).apply { topMargin = gap })
        }
        card.addView(body, LinearLayout.LayoutParams(fill, 0, 1f).apply { topMargin = gap })
        val top = Ui.dp(context, 84f).toInt()
        addView(card, LayoutParams(cardW, minOf(Ui.dp(context, 720f).toInt(), dm.heightPixels - top - Ui.dp(context, 32f).toInt()), Gravity.TOP or Gravity.CENTER_HORIZONTAL).apply { topMargin = top })

        cells("Shape", shapes.map { it to SHAPE_NAMES.getValue(it) }, { if (mode == Mode.TRACE) CutShape.FREE else it.shape }, { s -> ObjectLook(shape = if (s == CutShape.FREE) CutShape.RECT else s, cornerMm = 5.0, seed = 3) }) { s ->
            if (s == CutShape.FREE) { if (this.look.cut != null && this.look.shape != CutShape.FREE) change { it.copy(shape = s) } else enter(Mode.TRACE) }
            else { mode = Mode.VIEW; change(force = true) { it.copy(shape = s) } }
        }
        slider("Corners", 1.0, 20.0, 0.5, { it.shape == CutShape.ROUNDED && (it.frame == FrameStyle.NONE || it.frame == FrameStyle.PRINT) }, { it.cornerMm }) { l, v -> l.copy(cornerMm = v) }
        cells("Edge", CutEdge.entries.map { it to EDGE_NAMES.getValue(it) }, { it.edge }, { e -> ObjectLook(edge = e, seed = 3) }) { e ->
            // Each torn or deckled piece gets an edge of its own, the same every time it is drawn.
            change { it.copy(edge = e, seed = seeded(it)) }
        }
        cells("Frame", FrameStyle.entries.map { it to FRAME_NAMES.getValue(it) }, { it.frame }, { f -> framed(ObjectLook(), f, 0.36) }) { f -> change { framed(it, f, 1.0 / scale) } }
        slider("Frame width", 1.0, 25.0, 0.5, { it.frame != FrameStyle.NONE }, { it.frameMm }) { l, v -> l.copy(frameMm = v) }
        colours("Mat colour", (MATS + swatches.map { it or OPAQUE }).distinct()) { it.frame == FrameStyle.MAT }
        cells("Paper", CRINKLES, { it.crinkled }, { v -> ObjectLook(crinkled = v) }) { v -> change { it.copy(crinkled = v, seed = seeded(it)) } }
        if (finishes.isNotEmpty()) cells("Print", finishes.map { it to FINISH_NAMES.getValue(it) }, { it.finish }, { f -> ObjectLook(finish = f) }) { f -> change { it.copy(finish = f) } }
        refresh()
    }

    private fun seeded(l: ObjectLook) = if (l.seed == 0) 1 + Random.nextInt(1_000_000) else l.seed

    private fun framed(l: ObjectLook, f: FrameStyle, k: Double): ObjectLook = if (f == l.frame) l else l.copy(
        frame = f,
        frameMm = when (f) { FrameStyle.NONE -> 0.0; FrameStyle.PRINT -> ObjectLook.PRINT_MM * k; FrameStyle.POLAROID -> ObjectLook.POLAROID_MM * k; FrameStyle.MAT -> ObjectLook.MAT_MM * k },
        frameArgb = if (f == FrameStyle.MAT) MATS[0] else ObjectLook.WHITE,
    )

    internal fun change(force: Boolean = false, f: (ObjectLook) -> ObjectLook) {
        val next = f(look)
        if (next == look && !force) return
        look = next; refresh()
    }

    private fun enter(m: Mode) { mode = m; refresh() }

    /** Back: out of cropping or tracing first; false when the card itself should close. */
    fun back(): Boolean { if (mode == Mode.VIEW) return false; enter(Mode.VIEW); return true }

    private fun refresh() {
        refreshers.forEach { it() }
        cropPill.text = if (mode == Mode.CROP) "Done cropping" else "Crop"
        Ui.selected(cropPill, mode == Mode.CROP)
        cropPill.visibility = if (look.shape != CutShape.FREE && mode != Mode.TRACE) VISIBLE else GONE
        wholePill.visibility = if (mode == Mode.CROP && look.crop != null) VISIBLE else GONE
        againPill.visibility = if (look.shape == CutShape.FREE && mode == Mode.VIEW) VISIBLE else GONE
        hint.text = when (mode) {
            Mode.VIEW -> ""
            Mode.CROP -> "Drag the edges or the corners."
            Mode.TRACE -> "Draw round the part to keep, in one go."
        }
        stage.changed()
    }

    // ---- Choices ----

    private fun heading(name: String, end: View? = null): View = LinearLayout(context).apply {
        orientation = LinearLayout.HORIZONTAL; gravity = Gravity.CENTER_VERTICAL
        addView(TextView(context).apply { typeface = Ui.font(context); textSize = 15.5f; setTextColor(Ui.INK); text = name }, LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f))
        end?.let { addView(it) }
        options.addView(this, LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT).apply { topMargin = if (options.childCount == 0) 0 else gap * 3 / 2; bottomMargin = gap / 2 })
    }

    /** Choices shown as little cards cut that way, each with its name. */
    private fun <T> cells(name: String, values: List<Pair<T, String>>, get: (ObjectLook) -> T, sample: (T) -> ObjectLook, pick: (T) -> Unit) {
        heading(name)
        val per = if (values.size > 5) 3 else maxOf(4, values.size)
        values.chunked(per).forEach { some ->
            val row = LinearLayout(context).apply { orientation = LinearLayout.HORIZONTAL }
            for (i in 0 until per) {
                val v = some.getOrNull(i)
                val cell: View = if (v == null) View(context) else Cell(context, v.second, sample(v.first), v.first == CutShape.FREE) { pick(v.first) }.also { c -> refreshers += { c.on(get(look) == v.first) } }
                row.addView(cell, LinearLayout.LayoutParams(0, Ui.dp(context, 78f).toInt(), 1f).apply { if (i < per - 1) rightMargin = gap })
            }
            options.addView(row, LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT).apply { bottomMargin = gap })
        }
    }

    /** A length, chosen and shown as it looks on the page. */
    private fun slider(name: String, min: Double, max: Double, step: Double, shown: (ObjectLook) -> Boolean, get: (ObjectLook) -> Double, set: (ObjectLook, Double) -> ObjectLook) {
        val value = TextView(context).apply { typeface = Ui.font(context); textSize = 14f; setTextColor(Ui.INK); alpha = 0.8f }
        val head = heading(name, value)
        val steps = ((max - min) / step).roundToInt()
        val bar = SeekBar(context).apply {
            this.max = steps; contentDescription = name
            setOnSeekBarChangeListener(object : SeekBar.OnSeekBarChangeListener {
                override fun onProgressChanged(sb: SeekBar, p: Int, fromUser: Boolean) { if (fromUser) change { set(it, (min + p * step) / scale) } }
                override fun onStartTrackingTouch(sb: SeekBar) = Unit
                override fun onStopTrackingTouch(sb: SeekBar) = Unit
            })
        }
        options.addView(bar, LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, Ui.dp(context, 48f).toInt()))
        refreshers += {
            val vis = if (shown(look)) VISIBLE else GONE; head.visibility = vis; bar.visibility = vis
            val v = get(look) * scale; value.text = "%.1f mm".format(v)
            val p = ((v - min) / step).roundToInt().coerceIn(0, steps); if (bar.progress != p) bar.progress = p
        }
    }

    private fun colours(name: String, list: List<Int>, shown: (ObjectLook) -> Boolean) {
        val head = heading(name)
        val grid = SwatchGrid(context, { list }, { look.frameArgb }) { c -> change { it.copy(frameArgb = c or OPAQUE) } }.apply { contentDescription = name }
        options.addView(grid, LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT))
        refreshers += { val vis = if (shown(look)) VISIBLE else GONE; head.visibility = vis; grid.visibility = vis; grid.invalidate() }
    }

    /** One choice: a little sheet cut or framed that way over its name. */
    private class Cell(context: Context, private val name: String, sample: ObjectLook, private val traced: Boolean, act: () -> Unit) : View(context) {
        private val back = GradientDrawable().apply { cornerRadius = Ui.dp(context, 12f) }
        private val words = Paint(Paint.ANTI_ALIAS_FLAG).apply { typeface = Ui.font(context); textSize = TypedValue.applyDimension(TypedValue.COMPLEX_UNIT_SP, 12.5f, resources.displayMetrics); textAlign = Paint.Align.CENTER }
        private val paint = Paint(Paint.ANTI_ALIAS_FLAG)
        private val outer: Path; private val window: Path?; private val box: MmRect; private val frame = sample.frameArgb
        private val glossy = sample.finish == Finish.GLOSSY; private val crinkled = sample.crinkled
        init {
            val sheet = MmSize(26.0, 19.0)
            val o = if (traced) Outline(listOf(DoubleArray(80) { i -> val t = i / 2 * Math.PI * 2 / 40; val r = 1 + 0.09 * Math.sin(3 * t + 0.6) + 0.05 * Math.cos(2 * t); if (i % 2 == 0) 13 + 11.0 * r * Math.cos(t) else 9.5 + 8.2 * r * Math.sin(t) }))
                else ObjectShape.outline(sheet, sample) ?: Outline.rect(sheet.width, sheet.height)
            outer = o.toPath(); box = o.bounds
            window = if (sample.frame == FrameStyle.NONE) null else ObjectShape.window(sheet, sample).toPath()
            background = back; contentDescription = name; isClickable = true
            setOnClickListener { act() }
        }
        fun on(yes: Boolean) {
            isSelected = yes
            back.setColor(if (yes) Ui.palette.cellOn else Ui.palette.cell)
            back.setStroke(Ui.dp(context, if (yes) 2f else 1f).toInt(), if (yes) Ui.ACCENT else Ui.palette.line)
            invalidate()
        }
        override fun onDraw(canvas: Canvas) {
            val k = Ui.dp(context, 1.55f)
            canvas.save()
            canvas.translate(width / 2f, height * 0.4f); canvas.scale(k, k)
            canvas.translate(-((box.minX + box.maxX) / 2).toFloat(), -((box.minY + box.maxY) / 2).toFloat())
            paint.style = Paint.Style.FILL
            paint.color = if (window == null) SAMPLE else frame; canvas.drawPath(outer, paint)
            if (window != null) { paint.color = SAMPLE; canvas.drawPath(window, paint) }
            if (glossy) SheetArt.gloss(canvas, box)
            if (crinkled) Crinkle.draw(canvas, CREASED, box, box, k.toDouble())
            paint.style = Paint.Style.STROKE; paint.strokeWidth = 0.5f; paint.color = (Ui.INK and 0xFFFFFF) or 0x66000000
            if (traced) paint.pathEffect = DashPathEffect(floatArrayOf(2f, 1.6f), 0f)
            canvas.drawPath(outer, paint); paint.pathEffect = null
            canvas.restore()
            words.color = Ui.INK
            canvas.drawText(name, width / 2f, height - Ui.dp(context, 10f), words)
        }
    }

    // ---- The thing itself ----

    /** The thing as it will look; or whole, to be cropped or traced round. */
    internal inner class Stage(context: Context) : View(context) {
        private val sheet = MmRect(0.0, 0.0, size.width, size.height)
        private var k = 1f; private var ox = 0f; private var oy = 0f
        private var shown: Bitmap? = null
        private var shownFor: Any? = null
        private val paint = Paint(Paint.ANTI_ALIAS_FLAG or Paint.FILTER_BITMAP_FLAG)
        private val trace = ArrayList<Double>()
        private var grabbed = 0
        private var lastX = 0.0; private var lastY = 0.0

        init {
            background = GradientDrawable().apply { cornerRadius = Ui.dp(context, 12f); setColor(Ui.palette.desk) }
            clipToOutline = true
        }

        fun changed() { trace.clear(); contentDescription = "How it will look"; invalidate() }

        private fun plain() = look.copy(crop = null, shape = CutShape.RECT, edge = CutEdge.STRAIGHT, frame = FrameStyle.NONE, frameMm = 0.0)

        override fun onDraw(canvas: Canvas) {
            if (width == 0 || height == 0) return
            val l = if (mode == Mode.VIEW) look else plain()
            val area = if (mode == Mode.VIEW) (ObjectShape.outline(size, look)?.bounds ?: sheet) else sheet
            val room = Ui.dp(context, 26f)
            k = min((width - 2 * room) / area.width, (height - 2 * room) / area.height).toFloat().coerceAtMost(Ui.dp(context, 160f) / 25.4f * 1.6f)
            ox = (width / 2f - (area.minX + area.maxX) / 2 * k).toFloat(); oy = (height / 2f - (area.minY + area.maxY) / 2 * k).toFloat()
            val key = Triple(l, k, width to height)
            if (shownFor != key) {
                val b = Bitmap.createBitmap(width, height, Bitmap.Config.ARGB_8888)
                val c = Canvas(b); c.translate(ox, oy); c.scale(k, k)
                draw(c, l, k.toDouble(), area.outset(room / k.toDouble()))
                shown = b; shownFor = key
            }
            canvas.drawBitmap(shown!!, 0f, 0f, null)
            when (mode) {
                Mode.VIEW -> Unit
                Mode.CROP -> drawCrop(canvas)
                Mode.TRACE -> drawTrace(canvas)
            }
        }

        private fun sx(x: Double) = (ox + x * k).toFloat()
        private fun sy(y: Double) = (oy + y * k).toFloat()

        private fun drawCrop(canvas: Canvas) {
            val c = look.crop ?: sheet
            val l = sx(c.minX); val t = sy(c.minY); val r = sx(c.maxX); val b = sy(c.maxY)
            canvas.save(); canvas.clipRect(sx(0.0), sy(0.0), sx(size.width), sy(size.height)); canvas.clipOutRect(l, t, r, b); canvas.drawColor(0xA0000000.toInt()); canvas.restore()
            paint.style = Paint.Style.STROKE; paint.strokeCap = Paint.Cap.ROUND
            // Light over dark, so the lines show on any picture.
            for ((colour, w) in listOf(0x80000000.toInt() to 3.5f, 0xFFFFFFFF.toInt() to 1.8f)) {
                paint.color = colour; paint.strokeWidth = Ui.dp(context, w); canvas.drawRect(l, t, r, b, paint)
                paint.strokeWidth = Ui.dp(context, w + 2.6f)
                val a = min(Ui.dp(context, 18f), min(r - l, b - t) / 3)
                for ((x, dx) in listOf(l to a, r to -a)) for ((y, dy) in listOf(t to a, b to -a)) { canvas.drawLine(x, y, x + dx, y, paint); canvas.drawLine(x, y, x, y + dy, paint) }
                for (y in listOf(t, b)) canvas.drawLine((l + r) / 2 - a / 2, y, (l + r) / 2 + a / 2, y, paint)
                for (x in listOf(l, r)) canvas.drawLine(x, (t + b) / 2 - a / 2, x, (t + b) / 2 + a / 2, paint)
            }
        }

        private fun drawTrace(canvas: Canvas) {
            if (trace.size < 4) return
            val p = Path().apply { moveTo(sx(trace[0]), sy(trace[1])); for (i in 2 until trace.size step 2) lineTo(sx(trace[i]), sy(trace[i + 1])) }
            paint.style = Paint.Style.STROKE; paint.strokeJoin = Paint.Join.ROUND; paint.strokeCap = Paint.Cap.ROUND
            paint.color = 0x99000000.toInt(); paint.strokeWidth = Ui.dp(context, 4.5f); canvas.drawPath(p, paint)
            paint.color = 0xFFFFFFFF.toInt(); paint.strokeWidth = Ui.dp(context, 2.2f); canvas.drawPath(p, paint)
        }

        @SuppressLint("ClickableViewAccessibility")
        override fun onTouchEvent(e: MotionEvent): Boolean {
            if (mode == Mode.VIEW) return false
            parent?.requestDisallowInterceptTouchEvent(true)
            val x = ((e.x - ox) / k).toDouble(); val y = ((e.y - oy) / k).toDouble()
            if (mode == Mode.CROP) crop(e, x, y) else traceTouch(e)
            return true
        }

        private fun crop(e: MotionEvent, x: Double, y: Double) {
            val c = look.crop ?: sheet
            when (e.actionMasked) {
                MotionEvent.ACTION_DOWN -> {
                    // The nearest edges within a fingertip; inside, away from them all, the crop itself moves.
                    val reach = Ui.dp(context, 28f) / k.toDouble()
                    grabbed = 0
                    val within = x > c.minX - reach && x < c.maxX + reach && y > c.minY - reach && y < c.maxY + reach
                    if (within) {
                        val dl = abs(x - c.minX); val dr = abs(x - c.maxX); val dt = abs(y - c.minY); val db = abs(y - c.maxY)
                        if (min(dl, dr) < reach) grabbed = grabbed or (if (dl < dr) LEFT else RIGHT)
                        if (min(dt, db) < reach) grabbed = grabbed or (if (dt < db) TOP else BOTTOM)
                        if (grabbed == 0) grabbed = MOVE
                    }
                    lastX = x; lastY = y
                }
                MotionEvent.ACTION_MOVE -> {
                    if (grabbed == 0) return
                    val dx = x - lastX; val dy = y - lastY; lastX = x; lastY = y
                    val least = min(MIN_CROP_MM, min(size.width, size.height))
                    var l = c.minX; var t = c.minY; var r = c.maxX; var b = c.maxY
                    if (grabbed == MOVE) {
                        val mx = dx.coerceIn(-l, size.width - r); val my = dy.coerceIn(-t, size.height - b)
                        l += mx; r += mx; t += my; b += my
                    } else {
                        if (grabbed and LEFT != 0) l = (l + dx).coerceIn(0.0, r - least)
                        if (grabbed and RIGHT != 0) r = (r + dx).coerceIn(l + least, size.width)
                        if (grabbed and TOP != 0) t = (t + dy).coerceIn(0.0, b - least)
                        if (grabbed and BOTTOM != 0) b = (b + dy).coerceIn(t + least, size.height)
                    }
                    val next = MmRect(l, t, r, b)
                    change { it.copy(crop = next.takeIf { n -> n != sheet }) }
                }
                else -> grabbed = 0
            }
        }

        private fun traceTouch(e: MotionEvent) {
            fun add(px: Float, py: Float) {
                val x = ((px - ox) / k).toDouble().coerceIn(0.0, size.width); val y = ((py - oy) / k).toDouble().coerceIn(0.0, size.height)
                if (trace.size < 2 || hypot(x - trace[trace.size - 2], y - trace.last()) * k > 2) { trace += x; trace += y }
            }
            when (e.actionMasked) {
                MotionEvent.ACTION_DOWN -> { trace.clear(); add(e.x, e.y) }
                MotionEvent.ACTION_MOVE -> { for (h in 0 until e.historySize) add(e.getHistoricalX(h), e.getHistoricalY(h)); add(e.x, e.y); invalidate() }
                MotionEvent.ACTION_UP -> {
                    val cut = Contour.simplify(trace.toDoubleArray(), 0.4 / k).takeIf { it.size >= 6 }?.let { Outline(listOf(it)) }
                    trace.clear()
                    if (cut == null || cut.bounds.width < MIN_CROP_MM || cut.bounds.height < MIN_CROP_MM) { hint.text = "That was too small to cut out. Draw all the way round it."; invalidate(); return }
                    mode = Mode.VIEW
                    change(force = true) { it.copy(shape = CutShape.FREE, cut = cut) }
                }
                MotionEvent.ACTION_CANCEL -> { trace.clear(); invalidate() }
            }
        }
    }

    companion object {
        private const val OPAQUE = 0xFF000000.toInt()
        private const val LEFT = 1; private const val RIGHT = 2; private const val TOP = 4; private const val BOTTOM = 8; private const val MOVE = 16
        private const val MIN_CROP_MM = 5.0
        private const val SAMPLE = 0xFF8FA9BF.toInt()
        internal val SHAPE_NAMES = mapOf(CutShape.RECT to "Rectangle", CutShape.ROUNDED to "Rounded", CutShape.OVAL to "Oval", CutShape.FREE to "Traced")
        internal val EDGE_NAMES = mapOf(CutEdge.STRAIGHT to "Straight", CutEdge.TORN to "Torn", CutEdge.DECKLED to "Deckled", CutEdge.SCALLOPED to "Scalloped", CutEdge.PINKED to "Pinked", CutEdge.NOTEBOOK to "Notebook")
        private val CREASED = ObjectLook(crinkled = true)
        internal val CRINKLES = listOf(false to "Smooth", true to "Crinkled")
        internal val FRAME_NAMES = mapOf(FrameStyle.NONE to "None", FrameStyle.PRINT to "White border", FrameStyle.POLAROID to "Polaroid", FrameStyle.MAT to "Mat")
        private val FINISH_NAMES = mapOf(Finish.MATTE to "Matte", Finish.GLOSSY to "Glossy", Finish.METALLIC to "Metallic", Finish.GLITTER to "Glitter")
        /** Mat board colours: cream, black, and muted card colours. */
        private val MATS = listOf(0xFFF1EADB, 0xFF2B2A28, 0xFF8A9A7B, 0xFF7D8FA3, 0xFFB98B73, 0xFF7A4B50, 0xFFC9A95B, 0xFFD8B9B5).map { it.toInt() }
    }
}
