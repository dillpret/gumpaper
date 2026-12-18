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
import app.gumpaper.core.Id
import app.gumpaper.core.model.Body
import app.gumpaper.core.model.BrushStyle
import app.gumpaper.core.model.Finish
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
    private val preview = object : View(context) {
        override fun onDraw(canvas: Canvas) {
            val k = height / (ToolArt.size(draft.tool).lengthMm + 10f)
            canvas.translate(width / 2f, 5f * k)
            canvas.scale(k, k)
            ToolArt.draw(canvas, draft.tool, draft)
        }
    }
    private val controls = LinearLayout(context).apply { orientation = LinearLayout.VERTICAL }
    private val swatches = SwatchGrid(context, { workshop.contents.swatches }, { draft.argb }) { c -> commit(draft.copy(argb = c or 0xFF000000.toInt())) }

    private fun current(): BrushStyle? = workshop.contents.item(item)?.stationery?.style?.let(styleOf)

    init {
        setBackgroundColor(0xFFD9CBB2.toInt())
        isClickable = true
        val gap = Ui.dp(context, 12f).toInt()
        val left = LinearLayout(context).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(gap, gap, gap, gap)
            addView(preview, LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, Ui.dp(context, 120f).toInt()))
            addView(ScrollView(context).apply { addView(controls) }, LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, 0, 1f))
            addView(LinearLayout(context).apply {
                orientation = LinearLayout.HORIZONTAL; gravity = Gravity.CENTER_VERTICAL
                addView(Ui.iconPill(context, app.gumpaper.app.IconDrawable.Icon.UNDO, "Undo") { if (workshop.undo()) reload() })
                addView(View(context), LinearLayout.LayoutParams(gap, 1))
                addView(Ui.iconPill(context, app.gumpaper.app.IconDrawable.Icon.DONE, "Done") { onDone() })
            })
        }
        val sheetSide = LinearLayout(context).apply {
            orientation = LinearLayout.VERTICAL
            addView(scratch, LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, 0, 1f))
            addView(LinearLayout(context).apply {
                orientation = LinearLayout.HORIZONTAL; gravity = Gravity.END; setPadding(gap, gap / 2, gap, gap / 2)
                addView(Ui.iconPill(context, app.gumpaper.app.IconDrawable.Icon.UNDO, "Undo on sheet") { scratch.undo() })
                addView(View(context), LinearLayout.LayoutParams(gap, 1))
                addView(Ui.iconPill(context, app.gumpaper.app.IconDrawable.Icon.SPONGE, "Sponge the sheet clean") { scratch.sponge() })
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
        controls.removeAllViews()
        val s = draft
        heading("Colour")
        controls.addView(swatches, LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT))
        mixer()
        val (lo, hi) = when (s.tool) { ToolType.PEN -> 0.2f to 3f; ToolType.PENCIL -> 0.3f to 2f; ToolType.HIGHLIGHTER -> 2f to 8f; else -> 1f to 5f }
        slider("Size", lo, hi, s.sizeMm, "%.1f mm") { v, done -> update(draft.copy(sizeMm = v), done) }
        if (s.tool in BrushStyle.INK_TOOLS) bodyChoice(s)
        when (s.tool) {
            ToolType.PEN -> {
                slider("Opacity", 0.2f, 1f, s.opacity, "%.0f%%", 100f) { v, done -> update(draft.copy(opacity = v), done) }
                choice("Nib", listOf("Round", "Chisel"), if (s.nib == Nib.CHISEL) 1 else 0) { i -> commit(draft.copy(nib = if (i == 1) Nib.CHISEL else Nib.ROUND)); buildControls() }
                if (s.nib == Nib.CHISEL) slider("Nib angle", 0f, 180f, s.nibAngleDeg, "%.0f°") { v, done -> update(draft.copy(nibAngleDeg = v), done) }
                choice("Pressure", listOf("Fixed width", "Pressure width"), if (s.pressureWidth) 1 else 0) { i -> commit(draft.copy(pressureWidth = i == 1)) }
                choice("Finish", Finish.entries.map { it.code.replaceFirstChar(Char::uppercase) }, s.finish.ordinal) { i -> commit(draft.copy(finish = Finish.entries[i])) }
            }
            ToolType.PENCIL -> {
                slider("Hardness (H to B)", 0f, 1f, s.hardness, "%.0f%%", 100f) { v, done -> update(draft.copy(hardness = v), done) }
                slider("Grain", 0f, 1f, s.grain, "%.0f%%", 100f) { v, done -> update(draft.copy(grain = v), done) }
            }
            ToolType.HIGHLIGHTER -> choice("Nib", listOf("Round", "Rectangle"), if (s.nib == Nib.RECTANGLE) 1 else 0) { i -> commit(draft.copy(nib = if (i == 1) Nib.RECTANGLE else Nib.ROUND)) }
            ToolType.WAX -> {
                slider("Grain", 0f, 1f, s.grain, "%.0f%%", 100f) { v, done -> update(draft.copy(grain = v), done) }
                slider("Strongest colour", 0.3f, 1f, s.saturationCap, "%.0f%%", 100f) { v, done -> update(draft.copy(saturationCap = v), done) }
            }
            else -> Unit
        }
    }

    /**
     * Body looks (TOOL-06): the tool itself drawn lying down in each look, no words. Soft
     * (Japanese and Korean study stationery), Academia and Pop.
     */
    private fun bodyChoice(s: BrushStyle) {
        heading("Body")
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
                background = android.graphics.drawable.GradientDrawable().apply { cornerRadius = Ui.dp(context, 14f); setColor(0xFFFFFDF6.toInt()) }
                setOnClickListener {
                    commit(draft.copy(body = b))
                    cells.forEachIndexed { j, c -> mark(c, Body.entries[j] == b) }
                    cells.forEach { it.invalidate() }
                }
            }
            mark(cell, b == s.body); cells += cell
            row.addView(cell, LinearLayout.LayoutParams(Ui.dp(context, 104f).toInt(), Ui.dp(context, 48f).toInt()).apply { rightMargin = Ui.dp(context, 8f).toInt() })
        }
        controls.addView(android.widget.HorizontalScrollView(context).apply { addView(row) })
    }

    private fun mark(v: View, on: Boolean) {
        (v.background as? android.graphics.drawable.GradientDrawable)?.setStroke(Ui.dp(context, if (on) 2.5f else 1f).toInt(), if (on) Ui.ACCENT else 0x33000000)
        v.isSelected = on
    }

    private fun update(style: BrushStyle, done: Boolean) {
        if (done) commit(style) else { draft = style; preview.invalidate(); scratch.invalidate() }
    }

    private fun heading(t: String) = controls.addView(TextView(context).apply { typeface = app.gumpaper.app.Ui.font(context);
        text = t; setTextColor(Ui.PAPER_INK); textSize = 14f; setPadding(0, Ui.dp(context, 10f).toInt(), 0, Ui.dp(context, 4f).toInt())
    })

    private fun slider(name: String, lo: Float, hi: Float, value: Float, fmt: String, scale: Float = 1f, change: (Float, Boolean) -> Unit) {
        val label = TextView(context).apply { typeface = app.gumpaper.app.Ui.font(context); setTextColor(Ui.PAPER_INK); textSize = 14f; setPadding(0, Ui.dp(context, 10f).toInt(), 0, 0) }
        fun v(p: Int) = lo + (hi - lo) * p / 1000f
        fun show(x: Float) { label.text = "$name  " + fmt.format(x * scale) }
        show(value)
        controls.addView(label)
        controls.addView(SeekBar(context).apply {
            max = 1000; progress = (((value - lo) / (hi - lo)) * 1000).toInt().coerceIn(0, 1000)
            setOnSeekBarChangeListener(object : SeekBar.OnSeekBarChangeListener {
                override fun onProgressChanged(sb: SeekBar, p: Int, fromUser: Boolean) { if (fromUser) { show(v(p)); change(v(p), false) } }
                override fun onStartTrackingTouch(sb: SeekBar) {}
                override fun onStopTrackingTouch(sb: SeekBar) { change(v(sb.progress), true) }
            })
        })
    }

    private fun choice(name: String, options: List<String>, chosen: Int, pick: (Int) -> Unit) {
        heading(name)
        val row = LinearLayout(context).apply { orientation = LinearLayout.HORIZONTAL }
        val pills = ArrayList<TextView>()
        options.forEachIndexed { i, o ->
            val p = Ui.pill(context, o) { pills.forEachIndexed { j, q -> Ui.selected(q, j == i) }; pick(i) }.apply { textSize = 13f; elevation = 0f }
            Ui.selected(p, i == chosen); pills += p
            row.addView(p, LinearLayout.LayoutParams(LinearLayout.LayoutParams.WRAP_CONTENT, LinearLayout.LayoutParams.WRAP_CONTENT).apply { rightMargin = Ui.dp(context, 6f).toInt() })
        }
        controls.addView(android.widget.HorizontalScrollView(context).apply { addView(row) })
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
            box.addView(TextView(context).apply { typeface = app.gumpaper.app.Ui.font(context); text = n; setTextColor(Ui.PAPER_INK); textSize = 12f })
            box.addView(SeekBar(context).apply {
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
            addView(Ui.pill(context, "Use and keep in box") {
                val c = Color.HSVToColor(hsv)
                workshop.addSwatch(c); commit(draft.copy(argb = c)); swatches.requestLayout()
            }.apply { textSize = 13f; elevation = 0f })
        })
        controls.addView(Ui.pill(context, "Mix a colour") { box.visibility = if (box.visibility == VISIBLE) GONE else VISIBLE }.apply { textSize = 13f; elevation = 0f },
            LinearLayout.LayoutParams(LinearLayout.LayoutParams.WRAP_CONTENT, LinearLayout.LayoutParams.WRAP_CONTENT).apply { topMargin = Ui.dp(context, 6f).toInt() })
        controls.addView(box)
    }
}

/** The bag's swatch box (UX-14) as rows of colour dots; the chosen colour is ringed. */
class SwatchGrid(context: Context, private val colours: () -> List<Int>, private val chosen: () -> Int, private val pick: (Int) -> Unit) : View(context) {
    private val dot = Ui.dp(context, 30f); private val gap = Ui.dp(context, 8f)
    private val fill = Paint(Paint.ANTI_ALIAS_FLAG)
    private val ring = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.STROKE; strokeWidth = Ui.dp(context, 2.5f); color = Ui.ACCENT }
    private val edge = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.STROKE; strokeWidth = Ui.dp(context, 1f); color = 0x33000000 }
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
