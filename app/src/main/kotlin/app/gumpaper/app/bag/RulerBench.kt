package app.gumpaper.app.bag

import android.annotation.SuppressLint
import android.content.Context
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Paint
import android.graphics.RectF
import android.view.View
import android.widget.FrameLayout
import android.widget.LinearLayout
import android.widget.ScrollView
import app.gumpaper.app.surface.RulerArt
import app.gumpaper.app.surface.RulerOverlay
import app.gumpaper.app.ui.SwatchGrid
import app.gumpaper.app.ui.Ui
import app.gumpaper.core.Id
import app.gumpaper.core.model.BrushStyle
import app.gumpaper.core.model.RulerMaterial
import app.gumpaper.core.model.RulerStyle
import app.gumpaper.core.model.SheetPattern
import app.gumpaper.ink.Strokes
import app.gumpaper.store.Workshop

/**
 * The bench for a ruler (TOOL-02, RULER-05). It lies on the scratch sheet at its real size and works
 * there as it does over a page: it is slid and turned with fingers, and test lines run along it.
 */
@SuppressLint("ViewConstructor")
class RulerBench(
    context: Context,
    private val workshop: Workshop,
    private val item: Id,
    meshes: Strokes.MeshCache,
    private val styleOf: (Id) -> RulerStyle?,
    pen: BrushStyle,
    papers: TestPapers,
    private val onDone: () -> Unit,
) : FrameLayout(context) {
    private var draft = current()
    /** The ruler as it is being made (test hook). */
    internal val made get() = draft
    val scratch = ScratchSheet(context, meshes, papers = papers) { pen }
    internal val ruler = RulerOverlay(context).apply {
        fingersDraw = { true }
        clearance = { _, _ -> pen.sizeMm / 2 * scratch.pxPerMm }
    }
    private val controls = LinearLayout(context).apply { orientation = LinearLayout.VERTICAL; setPadding(0, 0, Ui.dp(context, 10f).toInt(), 0) }
    private val scroll = ScrollView(context).apply { addView(controls); isScrollbarFadingEnabled = false }
    private val rows = BenchRows(context, controls)
    private val samples = ArrayList<Sample>()

    private fun current() = workshop.contents.item(item)?.stationery?.style?.let(styleOf) ?: RulerStyle()

    init {
        setBackgroundColor(Ui.palette.bench)
        isClickable = true
        scratch.setOnTouchListener { v, e -> ruler.touch(v, e) { p, at -> p.onTouchEvent(at) } }
        scratch.setOnHoverListener { _, e -> ruler.hover(e); false }
        addView(BenchLayout.lay(context, "Ruler", "It shows at its real size. Slide it with a finger, turn it with two, and draw along it.", null, scroll, scratch,
            onUndo = { if (workshop.undo()) { draft = current(); build(); changed() } }, doneLabel = "Done", over = ruler) { onDone() }, LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.MATCH_PARENT))
        build(); ruler.bringOut(draft)
    }

    /** Applies a new look as one workshop step. */
    internal fun commit(next: RulerStyle) {
        draft = next
        if (styleOf(workshop.contents.item(item)?.stationery?.style ?: return) != next) workshop.setStyle(item, next)
        changed()
    }
    private fun slide(next: RulerStyle) { draft = next; changed() }
    private fun changed() { samples.forEach { it.invalidate() }; ruler.bringOut(draft) }

    // ---- Controls ----

    private fun <T> choices(options: List<Pair<T, String>>, per: Int, chosen: (RulerStyle) -> T, change: (RulerStyle, T) -> RulerStyle) {
        var show = {}
        show = rows.cells(options.map { (v, name) ->
            v to Sample(context, name, { change(draft, v) }) { commit(change(draft, v)); show(); build() }.also { samples += it }
        }, per, { chosen(draft) }) { c, on -> (c as Sample).on = on }
    }

    private fun colours(presets: List<Int>, now: () -> Int, with: (Int) -> RulerStyle) {
        val grid = SwatchGrid(context, { (presets + workshop.contents.swatches.map { it or OPAQUE }).distinct() }, now) { c -> commit(with(c or OPAQUE)) }
        rows.target.addView(grid, LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT))
        rows.mixer(now, { c -> slide(with(c or OPAQUE)) }) { c -> workshop.addSwatch(c); commit(with(c or OPAQUE)); grid.requestLayout(); grid.invalidate() }
    }

    private fun build() {
        val at = scroll.scrollY
        rows.clear(); samples.clear()
        val s = draft
        rows.group("Made of") {
            choices(listOf(RulerMaterial.WOOD to "Wood", RulerMaterial.ACRYLIC to "Clear acrylic", RulerMaterial.BRASS to "Brass", RulerMaterial.PATTERN to "Printed"), 2, { it.material }, RulerStyle::madeOf)
        }
        if (s.material == RulerMaterial.PATTERN) rows.group("Pattern") {
            choices(RulerStyle.PATTERNS.map { it to it.title() }, 3, { it.pattern }) { r, p -> r.copy(pattern = p) }
            rows.heading(null, "Pattern colour")
            colours(listOf(0xFFC46A7A.toInt()), { draft.patternArgb }) { draft.copy(patternArgb = it) }
        }
        rows.group(when (s.material) { RulerMaterial.WOOD -> "Wood colour"; RulerMaterial.ACRYLIC -> "Tint"; RulerMaterial.BRASS -> "Metal colour"; RulerMaterial.PATTERN -> "Colour behind it" }) {
            colours(PRESETS.getValue(s.material), { draft.argb }) { draft.copy(argb = it) }
        }
        rows.group("Length") {
            choices(listOf(RulerStyle.SHORT_MM to "15 cm", RulerStyle.LONG_MM to "30 cm"), 2, { it.lengthMm }) { r, l -> r.copy(lengthMm = l) }
        }
        rows.group("Millimetre marks") {
            choices(listOf(true to "Marked", false to "Plain"), 2, { it.ticks }) { r, t -> r.copy(ticks = t) }
        }
        rows.group("Finish") {
            choices(PadBench.FINISHES, 2, { it.finish }) { r, f -> r.copy(finish = f) }
        }
        scroll.post { scroll.scrollTo(0, at) }
    }

    /** Scrolls the controls by a share of their length (for checks and screenshots). */
    internal fun scrollControls(share: Float) { scroll.scrollTo(0, (controls.height * share).toInt()) }

    /** A ruler lying across a cell, small enough that its whole length shows, so long and short ones differ. */
    @SuppressLint("ViewConstructor")
    private class Sample(context: Context, private val caption: String, private val style: () -> RulerStyle, onPick: () -> Unit) : View(context) {
        var on = false
            set(v) { if (field != v) { field = v; isSelected = v; invalidate() } }
        private val edge = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.STROKE }
        private val fill = Paint(Paint.ANTI_ALIAS_FLAG)
        private val blit = Paint(Paint.ANTI_ALIAS_FLAG or Paint.FILTER_BITMAP_FLAG)
        private val text = Paint(Paint.ANTI_ALIAS_FLAG).apply { typeface = Ui.font(context); textSize = Ui.dp(context, 12f); textAlign = Paint.Align.CENTER; color = Ui.INK }
        private var drawn: Triple<RulerStyle, Float, Bitmap>? = null

        init { contentDescription = caption; tooltipText = caption; isClickable = true; setOnClickListener { onPick() } }

        override fun onDraw(c: Canvas) {
            val m = Ui.dp(context, 3f); val r = Ui.dp(context, 12f); val foot = height - Ui.dp(context, 22f)
            fill.color = PAPER; c.drawRoundRect(m, m, width - m, foot, r, r, fill)
            val st = style()
            // As much of it as shows its marks and its print; a long one runs on past the edge.
            val k = (foot - m) * 0.52f / RulerArt.W
            val b = drawn?.takeIf { it.first == st && it.second == k }?.third ?: RulerArt.picture(st, k).also { drawn = Triple(st, k, it) }
            c.save(); c.clipRect(RectF(m, m, width - m, foot)); c.drawBitmap(b, m * 4, m + (foot - m) * 0.24f, blit); c.restore()
            edge.color = if (on) Ui.ACCENT else Ui.palette.line; edge.strokeWidth = Ui.dp(context, if (on) 2.5f else 1f)
            c.drawRoundRect(m, m, width - m, foot, r, r, edge)
            text.textScaleX = 1f; text.textScaleX = minOf(1f, (width - 2f) / text.measureText(caption))
            c.drawText(caption, width / 2f, height - Ui.dp(context, 6f), text)
        }

        private companion object { const val PAPER = 0xFFF6F0E2.toInt() }
    }

    companion object {
        private const val OPAQUE = 0xFF000000.toInt()

        /** Colours each material really comes in, the one it starts with first. */
        private val PRESETS = mapOf(
            RulerMaterial.WOOD to listOf(RulerMaterial.WOOD.argb, 0xFFC08A56.toInt(), 0xFF8A5A3B.toInt(), 0xFF5A3A28.toInt(), 0xFFEAD7B5.toInt()),
            RulerMaterial.ACRYLIC to listOf(RulerMaterial.ACRYLIC.argb, 0xFFF2B8C6.toInt(), 0xFFF3D27A.toInt(), 0xFFB5DDBE.toInt(), 0xFFC9B6F0.toInt(), 0xFF9AA3AD.toInt()),
            RulerMaterial.BRASS to listOf(RulerMaterial.BRASS.argb, 0xFFB8734A.toInt(), 0xFFB9BDC4.toInt(), 0xFFD9A58F.toInt()),
            RulerMaterial.PATTERN to listOf(RulerMaterial.PATTERN.argb, 0xFFFDFCF8.toInt(), 0xFFE3EDF2.toInt(), 0xFF2F3B52.toInt()),
        )
    }
}

/** What a printed pattern is called on a bench. */
internal fun SheetPattern.title() = when (this) {
    SheetPattern.STRIPES -> "Stripes"; SheetPattern.DOTS -> "Dots"; SheetPattern.GINGHAM -> "Gingham"; SheetPattern.GRID -> "Grid"
    SheetPattern.FLORAL -> "Flowers"; SheetPattern.PLAIN -> "Plain"; SheetPattern.PICTURE -> ""
}
