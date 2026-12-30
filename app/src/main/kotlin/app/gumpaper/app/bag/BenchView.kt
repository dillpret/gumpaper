package app.gumpaper.app.bag

import android.content.Context
import android.graphics.Canvas
import android.graphics.Paint
import android.graphics.Path
import android.graphics.drawable.GradientDrawable
import android.view.View
import android.view.ViewGroup
import android.widget.FrameLayout
import android.widget.HorizontalScrollView
import android.widget.LinearLayout
import android.widget.ScrollView
import androidx.ink.rendering.android.canvas.CanvasStrokeRenderer
import app.gumpaper.app.ui.IconDrawable.Icon as I
import app.gumpaper.app.ui.IconDrawable
import app.gumpaper.app.ui.SwatchGrid
import app.gumpaper.app.ui.Ui
import app.gumpaper.core.Id
import app.gumpaper.core.StrokePoints
import app.gumpaper.core.model.Body
import app.gumpaper.core.model.BrushStyle
import app.gumpaper.core.model.Finish
import app.gumpaper.core.model.InkTexture
import app.gumpaper.core.model.Nib
import app.gumpaper.core.model.ToolType
import app.gumpaper.ink.EdgeTexture
import app.gumpaper.ink.FinishInk
import app.gumpaper.ink.Flecks
import app.gumpaper.ink.Grain
import app.gumpaper.ink.Strokes
import app.gumpaper.store.Workshop
import kotlin.math.atan2
import kotlin.math.cos
import kotlin.math.pow
import kotlin.math.sin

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
    private val art: BagArt,
    papers: TestPapers,
    /** Makes the tool a Keepsake after asking (TOOL-06); null when it can't be one. */
    private val onKeepsake: (() -> Unit)? = null,
    private val onDone: () -> Unit,
) : FrameLayout(context) {
    private var draft: BrushStyle = current() ?: BrushStyle(ToolType.PEN, 0xFF1F2A44.toInt(), 0.5f)
    val scratch = ScratchSheet(context, art.meshes, papers = papers) { draft }
    /** The tool lying on the bench under the title, large enough to see its body and colour. */
    private val preview = object : View(context) {
        override fun onDraw(canvas: Canvas) {
            val size = ToolSize.of(draft.tool)
            val k = minOf(width * 0.92f / size.lengthMm, height * 0.8f / size.widthMm)
            canvas.translate((width - size.lengthMm * k) / 2f, height / 2f)
            canvas.scale(k, k)
            canvas.rotate(-90f)
            art.tools.draw(canvas, draft.tool, draft)
        }
    }
    private val controls = LinearLayout(context).apply { orientation = LinearLayout.VERTICAL }
    private val rows = BenchRows(context, controls)
    private val target get() = rows.target
    private val swatches = SwatchGrid(context, { workshop.contents.swatches }, { draft.argb }) { c -> commit(draft.copy(argb = c or 0xFF000000.toInt())) }

    private val controlsScroll = ScrollView(context)

    /** Scrolls the controls to their last group (for checks and screenshots). */
    internal fun scrollControlsToEnd() { controlsScroll.fullScroll(View.FOCUS_DOWN) }

    private fun current(): BrushStyle? = workshop.contents.item(item)?.stationery?.style?.let(art::brushOf)

    init {
        setBackgroundColor(Ui.palette.bench)
        isClickable = true
        controlsScroll.addView(controls)
        addView(BenchLayout.lay(context, draft.tool.title(), "Changes apply at once. Ink already on your pages keeps its old look.", preview, controlsScroll, scratch,
            onUndo = { if (workshop.undo()) reload() }, doneLabel = "Done", extra = listOfNotNull(BenchLayout.keepsakeButton(context, onKeepsake))) { onDone() }, LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.MATCH_PARENT))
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
        (swatches.parent as? ViewGroup)?.removeView(swatches)
        rows.clear()
        val s = draft
        rows.group("Colour") {
            target.addView(swatches, LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT))
            rows.mixer({ draft.argb }, { c -> draft = draft.copy(argb = c); scratch.invalidate(); preview.invalidate() }) { c ->
                workshop.addSwatch(c); commit(draft.copy(argb = c)); swatches.requestLayout()
            }
        }
        rows.group(if (s.tool == ToolType.PEN || s.tool == ToolType.HIGHLIGHTER) "Line and nib" else "Line") {
            val (lo, hi) = when (s.tool) { ToolType.PEN -> 0.2f to 3f; ToolType.PENCIL -> 0.3f to 2f; ToolType.HIGHLIGHTER -> 2f to 8f; else -> 1f to 5f }
            rows.slider(I.SIZE, "Size", lo, hi, s.sizeMm, "%.1f mm") { v, done -> update(draft.copy(sizeMm = v), done) }
            when (s.tool) {
                ToolType.PEN -> {
                    rows.slider(I.OPACITY, "Opacity", 0.2f, 1f, s.opacity, "%.0f%%", 100f) { v, done -> update(draft.copy(opacity = v), done) }
                    choice(I.NIB, "Nib", listOf("Round nib" to Sample.ROUND_NIB, "Chisel nib" to Sample.CHISEL_NIB), if (s.nib == Nib.CHISEL) 1 else 0) { i -> commit(draft.copy(nib = if (i == 1) Nib.CHISEL else Nib.ROUND)); buildControls() }
                    if (s.nib == Nib.CHISEL) rows.slider(I.NIB, "Nib angle", 0f, 180f, s.nibAngleDeg, "%.0f°") { v, done -> update(draft.copy(nibAngleDeg = v), done) }
                    choice(I.PRESSURE, "Pressure", listOf("Fixed width" to Sample.FIXED, "Width follows pressure" to Sample.PRESSURE), if (s.pressureWidth) 1 else 0) { i -> commit(draft.copy(pressureWidth = i == 1)) }
                }
                ToolType.PENCIL -> {
                    rows.slider(I.HARDNESS, "Hardness, H to B", 0f, 1f, s.hardness, "%.0f%%", 100f) { v, done -> update(draft.copy(hardness = v), done) }
                    rows.slider(I.GRAIN, "Grain", 0f, 1f, s.grain, "%.0f%%", 100f) { v, done -> update(draft.copy(grain = v), done) }
                }
                ToolType.HIGHLIGHTER -> choice(I.NIB, "Nib", listOf("Round nib" to Sample.ROUND_NIB, "Flat nib" to Sample.FLAT_NIB), if (s.nib == Nib.RECTANGLE) 1 else 0) { i -> commit(draft.copy(nib = if (i == 1) Nib.RECTANGLE else Nib.ROUND)) }
                ToolType.WAX -> {
                    rows.slider(I.GRAIN, "Grain", 0f, 1f, s.grain, "%.0f%%", 100f) { v, done -> update(draft.copy(grain = v), done) }
                    rows.slider(I.STRENGTH, "Strongest colour", 0.3f, 1f, s.saturationCap, "%.0f%%", 100f) { v, done -> update(draft.copy(saturationCap = v), done) }
                }
                else -> Unit
            }
            smoothing(s)
        }
        if (s.tool == ToolType.PEN || s.tool == ToolType.HIGHLIGHTER) {
            // TOOL-09: the sides and ends can break up, from smooth to scrungly, splotchy or dry.
            rows.group("Texture") {
                rows.slider(I.GRAIN, "Edge texture", 0f, 1f, s.grain, "%.0f%%", 100f) { v, done -> update(draft.copy(grain = v), done) }
                choice(I.GRAIN, "Kind of texture", listOf("Paper tooth" to Sample.TOOTH, "Splotchy" to Sample.SPLOTCHY, "Dry marker" to Sample.DRY), s.texture.ordinal) { i ->
                    commit(draft.copy(texture = InkTexture.entries[i], grain = if (draft.grain > 0.004f) draft.grain else 0.5f)); buildControls()
                }
            }
        }
        if (s.tool in BrushStyle.INK_TOOLS) {
            rows.group(if (s.tool == ToolType.PEN) "Body and finish" else "Body") {
                bodyChoice(s)
                if (s.tool == ToolType.PEN) choice(I.FINISH, "Finish", PadBench.FINISHES.map { (f, name) -> name to Sample.entries.first { it.name == f.name } }, s.finish.ordinal) { i -> commit(draft.copy(finish = Finish.entries[i])) }
            }
        }
    }

    /** TOOL-10: how much the tool calms a shaky line. */
    private fun smoothing(s: BrushStyle) = rows.slider(I.SMOOTH, "Smoothing", 0f, 1f, s.smoothing, "%.0f%%", 100f,
        help = "Calms a shaky line as you write and drops sudden jumps your hand didn't make. At 0% the ink goes exactly where the pen says it is.") { v, done -> update(draft.copy(smoothing = v), done) }

    /**
     * Body looks (TOOL-06): the tool itself drawn lying down in each look, no words. Soft
     * (Japanese and Korean study stationery), Academia and Pop.
     */
    private fun bodyChoice(s: BrushStyle) {
        rows.heading(IconDrawable.Icon.BODY, "Look")
        val row = LinearLayout(context).apply { orientation = LinearLayout.HORIZONTAL }
        val names = mapOf(Body.SOFT to "Soft pastel body", Body.ACADEMIA to "Dark academia body", Body.POP to "Bright pop body")
        val cells = ArrayList<View>()
        Body.entries.forEach { b ->
            val cell = object : View(context) {
                override fun onDraw(canvas: Canvas) {
                    val size = ToolSize.of(s.tool)
                    val k = minOf(width * 0.84f / size.lengthMm, height * 0.7f / size.widthMm)
                    canvas.save(); canvas.translate(width * 0.08f, height / 2f); canvas.scale(k, k); canvas.rotate(-90f)
                    art.tools.draw(canvas, s.tool, draft.copy(body = b)); canvas.restore()
                }
            }.apply {
                contentDescription = names[b]; tooltipText = names[b]; isClickable = true
                background = GradientDrawable().apply { cornerRadius = Ui.dp(context, 14f); setColor(Ui.palette.cell) }
                setOnClickListener {
                    commit(draft.copy(body = b))
                    cells.forEachIndexed { j, c -> rows.mark(c, Body.entries[j] == b) }
                    cells.forEach { it.invalidate() }
                }
            }
            rows.mark(cell, b == s.body); cells += cell
            row.addView(cell, LinearLayout.LayoutParams(Ui.dp(context, 104f).toInt(), Ui.dp(context, 48f).toInt()).apply { rightMargin = Ui.dp(context, 8f).toInt() })
        }
        target.addView(HorizontalScrollView(context).apply { addView(row) })
    }

    private fun update(style: BrushStyle, done: Boolean) {
        if (done) commit(style) else { draft = style; preview.invalidate(); scratch.invalidate() }
    }

    /** Small drawn samples for choices, so a choice shows what it does instead of naming it. */
    enum class Sample { ROUND_NIB, CHISEL_NIB, FLAT_NIB, FIXED, PRESSURE, MATTE, GLOSSY, METALLIC, GLITTER, TOOTH, SPLOTCHY, DRY }

    private val sampleEdges = EdgeTexture()
    private val sampleInk = CanvasStrokeRenderer.create()

    /** A short real stroke in a texture, drawn by the same code as ink on paper (TOOL-09). */
    private fun textureSample(c: Canvas, w: Float, h: Float, t: InkTexture) {
        val k = h / CELL_MM
        val n = 24; val wMm = w / k
        val pts = StrokePoints(
            FloatArray(n) { 1.2f + (wMm - 2.4f) * it / (n - 1) },
            FloatArray(n) { 3.5f + 1.2f * sin(it / (n - 1f) * 6.28f).toFloat() },
            FloatArray(n) { 0.7f }, IntArray(n) { it * 8 },
        )
        val st = BrushStyle(ToolType.PEN, Ui.INK or 0xFF000000.toInt(), 1.4f, grain = maxOf(SAMPLE_GRAIN, draft.grain), texture = t)
        val stroke = Strokes.build(st, pts)
        c.save(); c.scale(k, k)
        sampleEdges.draw(c, stroke, st, pts, 0f, 0f) { k2 -> sampleInk.draw(c, k2, c.matrix) }
        c.restore()
    }

    private val sampleFinish = FinishInk()

    /** A stroke of the pen's own ink in finish [f], drawn as on paper, with light caught on it as it would be there. */
    private fun finishSample(c: Canvas, w: Float, h: Float, f: Finish) {
        val k = h / CELL_MM; val wMm = w / k; val n = 40
        val pts = StrokePoints(FloatArray(n) { 1.6f + (wMm - 3.2f) * it / (n - 1) }, FloatArray(n) { 3.5f + 1.3f * sin(it / (n - 1f) * 9.42f) }, FloatArray(n) { 0.7f }, IntArray(n) { it * 8 })
        val st = BrushStyle(ToolType.PEN, draft.argb or 0xFF000000.toInt(), 1.8f, finish = f)
        val stroke = Strokes.build(st, pts)
        c.save(); c.scale(k, k)
        sampleFinish.draw(c, stroke, st, 0f, 0f, k.toDouble()) { sampleInk.draw(c, stroke, c.matrix) }
        if (f == Finish.GLOSSY || f == Finish.METALLIC) {
            val p = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.STROKE; strokeWidth = 1.7f; strokeCap = Paint.Cap.BUTT }
            for (i in 1 until n) {
                // Brightest where the line runs down to the right.
                val way = atan2(pts.ys[i] - pts.ys[i - 1], pts.xs[i] - pts.xs[i - 1]) - 0.75f
                p.color = ((130 * cos(2 * way).coerceAtLeast(0f).pow(5)).toInt() shl 24) or 0xFFFFFF
                c.drawLine(pts.xs[i - 1], pts.ys[i - 1], pts.xs[i], pts.ys[i], p)
            }
        }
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
            Sample.PRESSURE -> c.drawPath(Path().apply {
                moveTo(cx - 15 * u, cy); cubicTo(cx - 6 * u, cy - 1 * u, cx - 4 * u, cy - 5 * u, cx, cy - 5 * u); cubicTo(cx + 5 * u, cy - 5 * u, cx + 8 * u, cy - 1 * u, cx + 15 * u, cy)
                cubicTo(cx + 8 * u, cy + 1 * u, cx + 5 * u, cy + 5 * u, cx, cy + 5 * u); cubicTo(cx - 4 * u, cy + 5 * u, cx - 6 * u, cy + 1 * u, cx - 15 * u, cy); close()
            }, p)
            Sample.MATTE, Sample.GLOSSY, Sample.METALLIC, Sample.GLITTER -> finishSample(c, w, h, Finish.valueOf(sample.name))
        }
    }

    private fun choice(icon: IconDrawable.Icon, name: String, options: List<Pair<String, Sample>>, chosen: Int, pick: (Int) -> Unit) {
        rows.heading(icon, name)
        val row = LinearLayout(context).apply { orientation = LinearLayout.HORIZONTAL }
        val cells = ArrayList<View>()
        options.forEachIndexed { i, (label, sample) ->
            val cell = object : View(context) { override fun onDraw(canvas: Canvas) = drawSample(canvas, width.toFloat(), height.toFloat(), sample) }.apply {
                contentDescription = label; tooltipText = label; isClickable = true
                background = GradientDrawable().apply { cornerRadius = Ui.dp(context, 14f); setColor(Ui.palette.cell) }
                setOnClickListener { cells.forEachIndexed { j, c -> rows.mark(c, j == i) }; pick(i); cells.forEach { it.invalidate() } }
            }
            rows.mark(cell, i == chosen); cells += cell
            row.addView(cell, LinearLayout.LayoutParams(Ui.dp(context, 64f).toInt(), Ui.dp(context, CELL_DP).toInt()).apply { rightMargin = Ui.dp(context, 8f).toInt() })
        }
        target.addView(HorizontalScrollView(context).apply { addView(row) })
    }
    companion object {
        private const val CELL_DP = 48f
        /** The height of a cell in the millimetres its sample is drawn in. */
        private const val CELL_MM = 7f

        /** Makes what the samples are drawn with, off the UI thread: opening a bench waited a tenth of a second for its glitter. */
        fun warm(context: Context) {
            val k = Ui.dp(context, CELL_DP).toInt() / CELL_MM.toDouble()
            for (f in Finish.entries) FinishInk.fieldOf(f)?.let { Flecks.look(it, k) }
            for (t in InkTexture.entries) Grain.warm(BrushStyle(ToolType.PEN, 0xFF000000.toInt(), 1.4f, grain = SAMPLE_GRAIN, texture = t))
        }
        private const val SAMPLE_GRAIN = 0.6f
    }
}
