package app.gumpaper.app.bag

import android.content.Context
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.view.Gravity
import android.view.MotionEvent
import android.view.View
import android.widget.FrameLayout
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.SeekBar
import android.widget.TextView
import app.gumpaper.app.Ui
import app.gumpaper.app.IconDrawable.Icon as I
import app.gumpaper.core.Id
import app.gumpaper.core.model.Body
import app.gumpaper.core.model.BrushStyle
import app.gumpaper.core.model.Finish
import app.gumpaper.core.model.InkTexture
import app.gumpaper.core.model.Nib
import app.gumpaper.core.model.ToolType
import app.gumpaper.ink.Strokes
import app.gumpaper.store.Workshop

/**
 * The stationery bench (TOOL-02): opens over the bag workshop as a drill-down. The tool is shown
 * large beside its controls (UX-14: swatch box, sliders, small choices) on about 40% of the
 * screen, the scratch sheet fills the rest. Each control applies when released, as one undoable
 * workshop step (acceptance 4); while a slider moves, only the scratch sheet follows it.
 */
class BenchView(
    context: Context,
    private val workshop: Workshop,
    private val item: Id,
    meshes: Strokes.MeshCache,
    private val styleOf: (Id) -> BrushStyle?,
    private val onDone: () -> Unit,
) : FrameLayout(context) {
    private var draft: BrushStyle = current() ?: BrushStyle(ToolType.PEN, 0xFF1F2A44.toInt(), 0.5f)
    val scratch = ScratchSheet(context, meshes) { draft }
    /** The tool lying on the bench under the title, large enough to see its body and colour. */
    private val preview = object : View(context) {
        override fun onDraw(canvas: Canvas) {
            val size = ToolArt.size(draft.tool)
            val k = minOf(width * 0.92f / size.lengthMm, height * 0.8f / size.widthMm)
            canvas.translate((width - size.lengthMm * k) / 2f, height / 2f)
            canvas.scale(k, k)
            canvas.rotate(-90f)
            ToolArt.draw(canvas, draft.tool, draft)
        }
    }
    private val controls = LinearLayout(context).apply { orientation = LinearLayout.VERTICAL }
    /** The group card that rows are being added to (F9: controls are grouped under named cards). */
    private var target: LinearLayout = controls
    private val swatches = SwatchGrid(context, { workshop.contents.swatches }, { draft.argb }) { c -> commit(draft.copy(argb = c or 0xFF000000.toInt())) }

    private val controlsScroll = ScrollView(context)

    /** Scrolls the controls to their last group (for checks and screenshots). */
    internal fun scrollControlsToEnd() { controlsScroll.fullScroll(View.FOCUS_DOWN) }

    private fun current(): BrushStyle? = workshop.contents.item(item)?.stationery?.style?.let(styleOf)

    init {
        setBackgroundColor(Ui.palette.bench)
        isClickable = true
        val gap = Ui.dp(context, 12f).toInt()
        val left = LinearLayout(context).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(gap * 3 / 2, gap, gap * 3 / 2, gap)
            // F9: a title names what is on the bench, and one line says how changes apply (TOOL-03).
            addView(TextView(context).apply {
                typeface = Ui.font(context); textSize = 24f; setTextColor(Ui.INK)
                text = toolName(draft.tool)
            })
            addView(TextView(context).apply {
                typeface = Ui.font(context); textSize = 13f; setTextColor(Ui.INK); alpha = 0.72f
                text = "Changes apply at once. Ink already on your pages keeps its old look."
            })
            addView(preview, LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, Ui.dp(context, 64f).toInt()).apply { topMargin = gap / 2; bottomMargin = gap / 2 })
            addView(controlsScroll.apply { addView(controls) }, LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, 0, 1f))
            addView(LinearLayout(context).apply {
                orientation = LinearLayout.HORIZONTAL; gravity = Gravity.CENTER_VERTICAL
                setPadding(0, gap, 0, 0)
                addView(paper(Ui.iconPill(context, app.gumpaper.app.IconDrawable.Icon.UNDO, "Undo") { if (workshop.undo()) reload() }))
                addView(View(context), LinearLayout.LayoutParams(gap, 1))
                addView(paper(Ui.iconTextPill(context, app.gumpaper.app.IconDrawable.Icon.DONE, "Done") { onDone() }))
            })
        }
        val sheetSide = LinearLayout(context).apply {
            orientation = LinearLayout.VERTICAL
            addView(scratch, LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, 0, 1f))
            addView(LinearLayout(context).apply {
                orientation = LinearLayout.HORIZONTAL; gravity = Gravity.END; setPadding(gap, gap / 2, gap, gap / 2)
                addView(paper(Ui.iconPill(context, app.gumpaper.app.IconDrawable.Icon.UNDO, "Undo on sheet") { scratch.undo() }))
                addView(View(context), LinearLayout.LayoutParams(gap, 1))
                addView(paper(Ui.iconTextPill(context, app.gumpaper.app.IconDrawable.Icon.SPONGE, "Wipe the sheet") { scratch.sponge() }))
            })
        }
        val row = LinearLayout(context).apply {
            orientation = if (resources.configuration.orientation == android.content.res.Configuration.ORIENTATION_PORTRAIT) LinearLayout.VERTICAL else LinearLayout.HORIZONTAL
        }
        if (row.orientation == LinearLayout.HORIZONTAL) {
            row.addView(left, LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.MATCH_PARENT, 0.4f))
            row.addView(sheetSide, LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.MATCH_PARENT, 0.6f))
        } else {
            // Portrait: the sheet on top, the controls below (TOOL-02).
            row.addView(sheetSide, LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, 0, 0.55f))
            row.addView(left, LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, 0, 0.45f))
        }
        addView(row, LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.MATCH_PARENT))
        setOnApplyWindowInsetsListener { v, insets ->
            @Suppress("DEPRECATION") v.setPadding(insets.systemWindowInsetLeft, insets.systemWindowInsetTop, insets.systemWindowInsetRight, insets.systemWindowInsetBottom)
            insets
        }
        buildControls()
    }

    /** After an undo: show the tool as it now is. */
    private fun reload() { current()?.let { draft = it }; buildControls(); preview.invalidate(); scratch.invalidate() }

    /** Applies a new look as one workshop step; existing ink keeps the old one (TOOL-03). */
    fun commit(style: BrushStyle) {
        draft = style
        workshop.setStyle(item, style)
        preview.invalidate(); swatches.invalidate(); scratch.invalidate()
    }

    private fun buildControls() {
        // The swatch box is kept between rebuilds; free it from its old group card first.
        (swatches.parent as? android.view.ViewGroup)?.removeView(swatches)
        controls.removeAllViews()
        val s = draft
        group("Colour")
        target.addView(swatches, LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT))
        mixer()
        group(if (s.tool == ToolType.PEN || s.tool == ToolType.HIGHLIGHTER) "Line and nib" else "Line")
        val (lo, hi) = when (s.tool) { ToolType.PEN -> 0.2f to 3f; ToolType.PENCIL -> 0.3f to 2f; ToolType.HIGHLIGHTER -> 2f to 8f; else -> 1f to 5f }
        slider(I.SIZE, "Size", lo, hi, s.sizeMm, "%.1f mm") { v, done -> update(draft.copy(sizeMm = v), done) }
        when (s.tool) {
            ToolType.PEN -> {
                slider(I.OPACITY, "Opacity", 0.2f, 1f, s.opacity, "%.0f%%", 100f) { v, done -> update(draft.copy(opacity = v), done) }
                choice(I.NIB, "Nib", listOf("Round nib" to Sample.ROUND_NIB, "Chisel nib" to Sample.CHISEL_NIB), if (s.nib == Nib.CHISEL) 1 else 0) { i -> commit(draft.copy(nib = if (i == 1) Nib.CHISEL else Nib.ROUND)); buildControls() }
                if (s.nib == Nib.CHISEL) slider(I.NIB, "Nib angle", 0f, 180f, s.nibAngleDeg, "%.0f°") { v, done -> update(draft.copy(nibAngleDeg = v), done) }
                choice(I.PRESSURE, "Pressure", listOf("Fixed width" to Sample.FIXED, "Width follows pressure" to Sample.PRESSURE), if (s.pressureWidth) 1 else 0) { i -> commit(draft.copy(pressureWidth = i == 1)) }
            }
            ToolType.PENCIL -> {
                slider(I.HARDNESS, "Hardness, H to B", 0f, 1f, s.hardness, "%.0f%%", 100f) { v, done -> update(draft.copy(hardness = v), done) }
                slider(I.GRAIN, "Grain", 0f, 1f, s.grain, "%.0f%%", 100f) { v, done -> update(draft.copy(grain = v), done) }
            }
            ToolType.HIGHLIGHTER -> choice(I.NIB, "Nib", listOf("Round nib" to Sample.ROUND_NIB, "Flat nib" to Sample.FLAT_NIB), if (s.nib == Nib.RECTANGLE) 1 else 0) { i -> commit(draft.copy(nib = if (i == 1) Nib.RECTANGLE else Nib.ROUND)) }
            ToolType.WAX -> {
                slider(I.GRAIN, "Grain", 0f, 1f, s.grain, "%.0f%%", 100f) { v, done -> update(draft.copy(grain = v), done) }
                slider(I.STRENGTH, "Strongest colour", 0.3f, 1f, s.saturationCap, "%.0f%%", 100f) { v, done -> update(draft.copy(saturationCap = v), done) }
            }
            else -> Unit
        }
        if (s.tool == ToolType.PEN || s.tool == ToolType.HIGHLIGHTER) {
            // TOOL-09: the sides and ends can break up, from smooth to scrungly, splotchy or dry.
            group("Texture")
            slider(I.GRAIN, "Edge texture", 0f, 1f, s.grain, "%.0f%%", 100f) { v, done -> update(draft.copy(grain = v), done) }
            choice(I.GRAIN, "Kind of texture", listOf("Paper tooth" to Sample.TOOTH, "Splotchy" to Sample.SPLOTCHY, "Dry marker" to Sample.DRY), s.texture.ordinal) { i ->
                commit(draft.copy(texture = InkTexture.entries[i], grain = if (draft.grain > 0.004f) draft.grain else 0.5f)); buildControls()
            }
        }
        if (s.tool in BrushStyle.INK_TOOLS) {
            group(if (s.tool == ToolType.PEN) "Body and finish" else "Body")
            bodyChoice(s)
            if (s.tool == ToolType.PEN) choice(I.FINISH, "Finish", Finish.entries.map { f -> f.code to Sample.entries.first { it.name == f.name } }, s.finish.ordinal) { i -> commit(draft.copy(finish = Finish.entries[i])) }
        }
        target = controls
    }

    /** Starts a named group: a paper card on the bench that the next rows go into (F9). */
    private fun group(name: String) {
        val pad = Ui.dp(context, 14f).toInt()
        val card = LinearLayout(context).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(pad, pad * 3 / 4, pad, pad)
            background = android.graphics.drawable.GradientDrawable().apply {
                cornerRadius = Ui.dp(context, 16f); setColor(Ui.CARD); setStroke(Ui.dp(context, 1f).toInt(), Ui.palette.line)
            }
            addView(TextView(context).apply {
                typeface = Ui.font(context); textSize = 16f; setTextColor(Ui.INK); text = name
                isFocusable = true; isAccessibilityHeading = true
            })
        }
        controls.addView(card, LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT).apply { bottomMargin = Ui.dp(context, 10f).toInt() })
        target = card
    }

    /** Bench buttons wear the chrome theme like every other workshop control (owner, 2026-12-19). */
    private fun paper(v: TextView): TextView = v

    private fun toolName(t: ToolType) = when (t) {
        ToolType.PEN -> "Pen"; ToolType.PENCIL -> "Pencil"; ToolType.HIGHLIGHTER -> "Highlighter"; ToolType.WAX -> "Wax pencil"
        else -> t.code.replaceFirstChar { it.uppercase() }
    }

    /**
     * Body looks (TOOL-06): the tool itself drawn lying down in each look, no words. Soft
     * (Japanese and Korean study stationery), Academia and Pop.
     */
    private fun bodyChoice(s: BrushStyle) {
        heading(app.gumpaper.app.IconDrawable.Icon.BODY, "Look")
        val row = LinearLayout(context).apply { orientation = LinearLayout.HORIZONTAL }
        val names = mapOf(Body.SOFT to "Soft pastel body", Body.ACADEMIA to "Dark academia body", Body.POP to "Bright pop body")
        val cells = ArrayList<View>()
        Body.entries.forEach { b ->
            val cell = object : View(context) {
                override fun onDraw(canvas: Canvas) {
                    val size = ToolArt.size(s.tool)
                    val k = minOf(width * 0.84f / size.lengthMm, height * 0.7f / size.widthMm)
                    canvas.save(); canvas.translate(width * 0.08f, height / 2f); canvas.scale(k, k); canvas.rotate(-90f)
                    ToolArt.draw(canvas, s.tool, draft.copy(body = b)); canvas.restore()
                }
            }.apply {
                contentDescription = names[b]; tooltipText = names[b]; isClickable = true
                background = android.graphics.drawable.GradientDrawable().apply { cornerRadius = Ui.dp(context, 14f); setColor(Ui.palette.cell) }
                setOnClickListener {
                    commit(draft.copy(body = b))
                    cells.forEachIndexed { j, c -> mark(c, Body.entries[j] == b) }
                    cells.forEach { it.invalidate() }
                }
            }
            mark(cell, b == s.body); cells += cell
            row.addView(cell, LinearLayout.LayoutParams(Ui.dp(context, 104f).toInt(), Ui.dp(context, 48f).toInt()).apply { rightMargin = Ui.dp(context, 8f).toInt() })
        }
        target.addView(android.widget.HorizontalScrollView(context).apply { addView(row) })
    }

    private fun mark(v: View, on: Boolean) {
        (v.background as? android.graphics.drawable.GradientDrawable)?.setStroke(Ui.dp(context, if (on) 2.5f else 1f).toInt(), if (on) Ui.ACCENT else Ui.palette.line)
        v.isSelected = on
    }

    private fun update(style: BrushStyle, done: Boolean) {
        if (done) commit(style) else { draft = style; preview.invalidate(); scratch.invalidate() }
    }

    /**
     * A row's heading: a small drawn icon and a short name (UX-13: the bench has room, and names
     * like "Strongest colour" aren't simple enough for an icon alone), with the value at the end.
     */
    private fun heading(icon: app.gumpaper.app.IconDrawable.Icon, name: String, value: TextView? = null) = target.addView(LinearLayout(context).apply {
        orientation = LinearLayout.HORIZONTAL; gravity = Gravity.CENTER_VERTICAL
        setPadding(0, Ui.dp(context, 12f).toInt(), 0, Ui.dp(context, 4f).toInt())
        val s = Ui.dp(context, 20f).toInt()
        addView(View(context).apply { background = app.gumpaper.app.IconDrawable(icon, s, Ui.INK); importantForAccessibility = IMPORTANT_FOR_ACCESSIBILITY_NO }, LinearLayout.LayoutParams(s, s))
        addView(TextView(context).apply { typeface = Ui.font(context); textSize = 14f; setTextColor(Ui.INK); alpha = 0.85f; text = name },
            LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f).apply { leftMargin = Ui.dp(context, 8f).toInt() })
        if (value != null) addView(value, LinearLayout.LayoutParams(LinearLayout.LayoutParams.WRAP_CONTENT, LinearLayout.LayoutParams.WRAP_CONTENT))
    })

    private fun slider(icon: app.gumpaper.app.IconDrawable.Icon, name: String, lo: Float, hi: Float, value: Float, fmt: String, scale: Float = 1f, change: (Float, Boolean) -> Unit) {
        // Only the number shows, beside the drawn heading.
        val label = TextView(context).apply { typeface = Ui.font(context); setTextColor(Ui.INK); textSize = 14f }
        fun v(p: Int) = lo + (hi - lo) * p / 1000f
        fun show(x: Float) { label.text = fmt.format(x * scale) }
        show(value)
        heading(icon, name, label)
        target.addView(SeekBar(context).apply {
            contentDescription = name
            max = 1000; progress = (((value - lo) / (hi - lo)) * 1000).toInt().coerceIn(0, 1000)
            setOnSeekBarChangeListener(object : SeekBar.OnSeekBarChangeListener {
                override fun onProgressChanged(sb: SeekBar, p: Int, fromUser: Boolean) { if (fromUser) { show(v(p)); change(v(p), false) } }
                override fun onStartTrackingTouch(sb: SeekBar) {}
                override fun onStopTrackingTouch(sb: SeekBar) { change(v(sb.progress), true) }
            })
        })
    }

    /** Small drawn samples for choices, so a choice shows what it does instead of naming it. */
    enum class Sample { ROUND_NIB, CHISEL_NIB, FLAT_NIB, FIXED, PRESSURE, MATTE, GLOSSY, METALLIC, GLITTER, TOOTH, SPLOTCHY, DRY }

    private val sampleEdges = app.gumpaper.ink.EdgeTexture()
    private val sampleInk = androidx.ink.rendering.android.canvas.CanvasStrokeRenderer.create()

    /** A short real stroke in a texture, drawn by the same code as ink on paper (TOOL-09). */
    private fun textureSample(c: Canvas, w: Float, h: Float, t: InkTexture) {
        val k = h / 7f // the cell is 7 mm tall
        val n = 24; val wMm = w / k
        val pts = app.gumpaper.core.StrokePoints(
            FloatArray(n) { 1.2f + (wMm - 2.4f) * it / (n - 1) },
            FloatArray(n) { 3.5f + 1.2f * kotlin.math.sin(it / (n - 1f) * 6.28f).toFloat() },
            FloatArray(n) { 0.7f }, IntArray(n) { it * 8 },
        )
        val st = BrushStyle(ToolType.PEN, Ui.INK or 0xFF000000.toInt(), 1.4f, grain = maxOf(0.6f, draft.grain), texture = t)
        val stroke = Strokes.build(st, pts)
        c.save(); c.scale(k, k)
        sampleEdges.draw(c, stroke, st, pts, 0f, 0f) { k2 -> sampleInk.draw(c, k2, c.matrix) }
        c.restore()
    }

    private fun drawSample(c: Canvas, w: Float, h: Float, sample: Sample) {
        val p = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = Ui.INK }
        val cx = w / 2; val cy = h / 2; val u = h / 24f
        when (sample) {
            Sample.ROUND_NIB -> c.drawCircle(cx, cy, 5 * u, p)
            Sample.CHISEL_NIB -> { c.save(); c.rotate(-35f, cx, cy); c.drawRoundRect(cx - 8 * u, cy - 2.2f * u, cx + 8 * u, cy + 2.2f * u, 2 * u, 2 * u, p); c.restore() }
            Sample.FLAT_NIB -> c.drawRoundRect(cx - 2.2f * u, cy - 8 * u, cx + 2.2f * u, cy + 8 * u, 2 * u, 2 * u, p)
            Sample.FIXED -> { p.style = Paint.Style.STROKE; p.strokeWidth = 2.6f * u; p.strokeCap = Paint.Cap.ROUND; c.drawLine(cx - 14 * u, cy, cx + 14 * u, cy, p) }
            Sample.TOOTH -> textureSample(c, w, h, InkTexture.TOOTH)
            Sample.SPLOTCHY -> textureSample(c, w, h, InkTexture.SPLOTCHY)
            Sample.DRY -> textureSample(c, w, h, InkTexture.DRY)
            Sample.PRESSURE -> c.drawPath(android.graphics.Path().apply {
                moveTo(cx - 15 * u, cy); cubicTo(cx - 6 * u, cy - 1 * u, cx - 4 * u, cy - 5 * u, cx, cy - 5 * u); cubicTo(cx + 5 * u, cy - 5 * u, cx + 8 * u, cy - 1 * u, cx + 15 * u, cy)
                cubicTo(cx + 8 * u, cy + 1 * u, cx + 5 * u, cy + 5 * u, cx, cy + 5 * u); cubicTo(cx - 4 * u, cy + 5 * u, cx - 6 * u, cy + 1 * u, cx - 15 * u, cy); close()
            }, p)
            else -> {
                // A swatch of the pen's own colour in each finish.
                val col = draft.argb or 0xFF000000.toInt(); val rr = android.graphics.RectF(cx - 12 * u, cy - 8 * u, cx + 12 * u, cy + 8 * u)
                p.color = col; c.drawRoundRect(rr, 3 * u, 3 * u, p)
                when (sample) {
                    Sample.GLOSSY -> { p.shader = android.graphics.LinearGradient(rr.left, rr.top, rr.right, rr.bottom, intArrayOf(0xB0FFFFFF.toInt(), 0x00FFFFFF, 0x00FFFFFF), floatArrayOf(0f, 0.4f, 1f), android.graphics.Shader.TileMode.CLAMP); c.drawRoundRect(rr, 3 * u, 3 * u, p) }
                    Sample.METALLIC -> { p.shader = android.graphics.LinearGradient(rr.left, rr.top, rr.right, rr.bottom, intArrayOf(0x40000000, 0xC0FFFFFF.toInt(), 0x30000000, 0x90FFFFFF.toInt()), floatArrayOf(0f, 0.45f, 0.6f, 1f), android.graphics.Shader.TileMode.CLAMP); c.drawRoundRect(rr, 3 * u, 3 * u, p) }
                    Sample.GLITTER -> { p.color = 0xEEFFFFFF.toInt(); for (i in 0 until 14) c.drawCircle(rr.left + 2 * u + (i * 7 % 20) * u, rr.top + 2 * u + (i * 5 % 12) * u, if (i % 3 == 0) 1.1f * u else 0.6f * u, p) }
                    else -> Unit
                }
            }
        }
    }

    private fun choice(icon: app.gumpaper.app.IconDrawable.Icon, name: String, options: List<Pair<String, Sample>>, chosen: Int, pick: (Int) -> Unit) {
        heading(icon, name)
        val row = LinearLayout(context).apply { orientation = LinearLayout.HORIZONTAL }
        val cells = ArrayList<View>()
        options.forEachIndexed { i, (label, sample) ->
            val cell = object : View(context) { override fun onDraw(canvas: Canvas) = drawSample(canvas, width.toFloat(), height.toFloat(), sample) }.apply {
                contentDescription = label; tooltipText = label; isClickable = true
                background = android.graphics.drawable.GradientDrawable().apply { cornerRadius = Ui.dp(context, 14f); setColor(Ui.palette.cell) }
                setOnClickListener { cells.forEachIndexed { j, c -> mark(c, j == i) }; pick(i); cells.forEach { it.invalidate() } }
            }
            mark(cell, i == chosen); cells += cell
            row.addView(cell, LinearLayout.LayoutParams(Ui.dp(context, 64f).toInt(), Ui.dp(context, 48f).toInt()).apply { rightMargin = Ui.dp(context, 8f).toInt() })
        }
        target.addView(android.widget.HorizontalScrollView(context).apply { addView(row) })
    }

    /** A precise colour mixer (UX-14): hue, strength and lightness; a mixed colour joins the swatch box. */
    private fun mixer() {
        val hsv = FloatArray(3); Color.colorToHSV(draft.argb, hsv)
        val sample = View(context)
        fun paint() { sample.setBackgroundColor(Color.HSVToColor(hsv)) }
        paint()
        val sliders = listOf("Hue" to 360f, "Strength" to 1f, "Lightness" to 1f)
        val box = LinearLayout(context).apply { orientation = LinearLayout.VERTICAL; visibility = GONE }
        sliders.forEachIndexed { i, (n, max) ->
            // Each slider's track shows what it changes: the rainbow, grey to colour, dark to light.
            val track = when (i) {
                0 -> IntArray(7) { h -> Color.HSVToColor(floatArrayOf(h * 60f, 0.7f, 0.95f)) }
                1 -> intArrayOf(0xFFB8B8B8.toInt(), Color.HSVToColor(floatArrayOf(hsv[0], 1f, 0.9f)))
                else -> intArrayOf(0xFF1A1A1A.toInt(), Color.HSVToColor(floatArrayOf(hsv[0], 0.6f, 1f)))
            }
            box.addView(SeekBar(context).apply {
                contentDescription = n
                background = android.graphics.drawable.GradientDrawable(android.graphics.drawable.GradientDrawable.Orientation.LEFT_RIGHT, track).apply { cornerRadius = Ui.dp(context, 8f) }
                this.max = 1000; progress = (hsv[i] / max * 1000).toInt()
                setOnSeekBarChangeListener(object : SeekBar.OnSeekBarChangeListener {
                    override fun onProgressChanged(sb: SeekBar, p: Int, fromUser: Boolean) { if (fromUser) { hsv[i] = p / 1000f * max; paint(); draft = draft.copy(argb = Color.HSVToColor(hsv)); scratch.invalidate(); preview.invalidate() } }
                    override fun onStartTrackingTouch(sb: SeekBar) {}
                    override fun onStopTrackingTouch(sb: SeekBar) {}
                })
            })
        }
        box.addView(LinearLayout(context).apply {
            orientation = LinearLayout.HORIZONTAL; gravity = Gravity.CENTER_VERTICAL
            addView(sample, LinearLayout.LayoutParams(Ui.dp(context, 36f).toInt(), Ui.dp(context, 36f).toInt()))
            addView(View(context), LinearLayout.LayoutParams(Ui.dp(context, 8f).toInt(), 1))
            addView(paper(Ui.iconPill(context, app.gumpaper.app.IconDrawable.Icon.DONE, "Use this colour and keep it in the swatch box") {
                val c = Color.HSVToColor(hsv)
                workshop.addSwatch(c); commit(draft.copy(argb = c)); swatches.requestLayout()
            }).apply { elevation = 0f })
        })
        target.addView(paper(Ui.iconTextPill(context, app.gumpaper.app.IconDrawable.Icon.MIX, "Mix a colour") { box.visibility = if (box.visibility == VISIBLE) GONE else VISIBLE }).apply { elevation = 0f; textSize = 14f },
            LinearLayout.LayoutParams(LinearLayout.LayoutParams.WRAP_CONTENT, LinearLayout.LayoutParams.WRAP_CONTENT).apply { topMargin = Ui.dp(context, 6f).toInt() })
        target.addView(box)
    }
}

/** The bag's swatch box (UX-14) as rows of colour dots; the chosen colour is ringed. */
class SwatchGrid(context: Context, private val colours: () -> List<Int>, private val chosen: () -> Int, private val pick: (Int) -> Unit) : View(context) {
    private val dot = Ui.dp(context, 30f); private val gap = Ui.dp(context, 8f)
    private val fill = Paint(Paint.ANTI_ALIAS_FLAG)
    private val ring = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.STROKE; strokeWidth = Ui.dp(context, 2.5f); color = Ui.ACCENT }
    private val edge = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.STROKE; strokeWidth = Ui.dp(context, 1f); color = Ui.palette.line or 0x22000000 }
    private fun perRow() = ((width + gap) / (dot + gap)).toInt().coerceAtLeast(1)

    override fun onMeasure(w: Int, h: Int) {
        val width = MeasureSpec.getSize(w)
        val per = ((width + gap) / (dot + gap)).toInt().coerceAtLeast(1)
        val rows = (colours().size + per - 1) / per
        setMeasuredDimension(width, (rows * (dot + gap)).toInt())
    }

    override fun onDraw(canvas: Canvas) {
        val per = perRow(); val now = chosen() and 0xFFFFFF
        colours().forEachIndexed { i, c ->
            val cx = (i % per) * (dot + gap) + dot / 2; val cy = (i / per) * (dot + gap) + dot / 2
            fill.color = c or 0xFF000000.toInt(); canvas.drawCircle(cx, cy, dot / 2 - 2, fill); canvas.drawCircle(cx, cy, dot / 2 - 2, edge)
            if ((c and 0xFFFFFF) == now) canvas.drawCircle(cx, cy, dot / 2 + 1, ring)
        }
    }

    override fun onTouchEvent(e: MotionEvent): Boolean {
        if (e.actionMasked == MotionEvent.ACTION_UP) {
            val i = (e.y / (dot + gap)).toInt() * perRow() + (e.x / (dot + gap)).toInt()
            colours().getOrNull(i)?.let { pick(it); invalidate() }
        }
        return true
    }
}
