package app.gumpaper.app.bag

import android.annotation.SuppressLint
import android.content.Context
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Paint
import android.view.View
import android.widget.FrameLayout
import android.widget.LinearLayout
import android.widget.ScrollView
import app.gumpaper.app.ui.SwatchGrid
import app.gumpaper.app.ui.Ui
import app.gumpaper.core.Id
import app.gumpaper.core.model.BrushStyle
import app.gumpaper.core.model.EraserKind
import app.gumpaper.core.model.EraserStyle
import app.gumpaper.core.model.SheetPattern
import app.gumpaper.core.model.ToolType
import app.gumpaper.ink.Strokes
import app.gumpaper.store.Workshop

/**
 * The bench for the eraser (TOOL-01, TOOL-02): only its looks are chosen here, and its size stays
 * with it while studying (BAG-11). It lies on the scratch sheet at its real size beside a few
 * lines, which it rubs out as it would on a page.
 */
@SuppressLint("ViewConstructor")
class EraserBench(
    context: Context,
    private val workshop: Workshop,
    private val item: Id,
    meshes: Strokes.MeshCache,
    private val styleOf: (Id) -> EraserStyle?,
    pen: BrushStyle,
    papers: TestPapers,
    eraserPx: () -> Float,
    onDone: () -> Unit,
) : FrameLayout(context) {
    private var draft = current()
    /** The eraser as it is being made (test hook). */
    internal val made get() = draft
    val scratch = ScratchSheet(context, meshes, papers = papers) { pen }.apply { erasing = true; this.eraserPx = eraserPx; scribbled = true }
    private val lying = Lying(context)
    private val controls = LinearLayout(context).apply { orientation = LinearLayout.VERTICAL; setPadding(0, 0, Ui.dp(context, 10f).toInt(), 0) }
    private val scroll = ScrollView(context).apply { addView(controls); isScrollbarFadingEnabled = false }
    private val rows = BenchRows(context, controls)
    private val samples = ArrayList<View>()

    private fun current() = workshop.contents.item(item)?.stationery?.style?.let(styleOf) ?: EraserStyle()

    init {
        setBackgroundColor(Ui.palette.bench)
        isClickable = true
        addView(BenchLayout.lay(context, "Eraser", "It shows at its real size. Try it on the lines. To change how wide it rubs, tap it again while you are using it.", null, scroll, scratch,
            onUndo = { if (workshop.undo()) { draft = current(); build(); changed() } }, doneLabel = "Done", over = lying) { onDone() }, LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.MATCH_PARENT))
        build()
    }

    /** Applies a new look as one workshop step. */
    internal fun commit(next: EraserStyle) {
        draft = next
        if (current() != next) workshop.setStyle(item, next)
        changed()
    }
    private fun slide(next: EraserStyle) { draft = next; changed() }
    private fun changed() { samples.forEach { it.invalidate() }; lying.invalidate() }

    // ---- Controls ----

    private fun <T> choices(options: List<Pair<T, String>>, per: Int, chosen: (EraserStyle) -> T, change: (EraserStyle, T) -> EraserStyle) {
        var show = {}
        show = rows.cells(options.map { (v, name) ->
            v to Sample(context, name, { change(draft, v) }) { commit(change(draft, v)); show(); build() }.also { samples += it }
        }, per, { chosen(draft) }) { c, on -> (c as Sample).on = on }
    }

    private fun colours(presets: List<Int>, now: () -> Int, with: (Int) -> EraserStyle) {
        val grid = SwatchGrid(context, { (presets + workshop.contents.swatches.map { it or OPAQUE }).distinct() }, now) { c -> commit(with(c or OPAQUE)) }
        rows.target.addView(grid, LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT))
        rows.mixer(now, { c -> slide(with(c or OPAQUE)) }) { c -> workshop.addSwatch(c); commit(with(c or OPAQUE)); grid.requestLayout(); grid.invalidate() }
    }

    private fun build() {
        val at = scroll.scrollY
        rows.clear(); samples.clear()
        rows.group("Kind") {
            choices(listOf(EraserKind.SLEEVE to "Block in a sleeve", EraserKind.BLOCK to "Bare block", EraserKind.PENCIL_TOP to "Pencil top"), 3, { it.kind }, EraserStyle::ofKind)
        }
        rows.group("Rubber colour") {
            colours(RUBBERS, { draft.argb }) { draft.copy(argb = it) }
        }
        if (draft.kind == EraserKind.SLEEVE) {
            rows.group("Sleeve colour") { colours(SLEEVES, { draft.sleeveArgb }) { draft.copy(sleeveArgb = it) } }
            rows.group("Printed on the sleeve") {
                choices(EraserStyle.PATTERNS.map { it to it.title() }, 3, { it.pattern }) { e, p -> e.copy(pattern = p) }
                if (draft.pattern != SheetPattern.PLAIN) {
                    rows.heading(null, "Pattern colour")
                    colours(listOf(EraserStyle().patternArgb, 0xFFC46A7A.toInt()), { draft.patternArgb }) { draft.copy(patternArgb = it) }
                }
            }
        }
        scroll.post { scroll.scrollTo(0, at) }
    }

    /** Scrolls the controls by a share of their length (for checks and screenshots). */
    internal fun scrollControls(share: Float) { scroll.scrollTo(0, (controls.height * share).toInt()) }

    /** The eraser at its real size, a little turned, on the clear right side of the sheet; touches go through to the lines. */
    private inner class Lying(context: Context) : View(context) {
        private val blit = Paint(Paint.ANTI_ALIAS_FLAG or Paint.FILTER_BITMAP_FLAG)
        private var drawn: Triple<EraserStyle, Float, Bitmap>? = null
        override fun onDraw(c: Canvas) {
            val s = ToolSize.of(ToolType.ERASER); val k = scratch.actual
            val b = drawn?.takeIf { it.first == draft && it.second == k }?.third ?: EraserArt.picture(draft, k).also { drawn = Triple(draft, k, it) }
            c.save()
            c.translate(width - s.widthMm * k * 1.5f, height * 0.5f); c.rotate(14f)
            c.drawBitmap(b, -b.width / 2f, -b.height / 2f, blit)
            c.restore()
        }
    }

    /** An eraser standing in a cell. */
    @SuppressLint("ViewConstructor")
    private class Sample(context: Context, private val caption: String, private val style: () -> EraserStyle, onPick: () -> Unit) : View(context) {
        var on = false
            set(v) { if (field != v) { field = v; isSelected = v; invalidate() } }
        private val edge = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.STROKE }
        private val fill = Paint(Paint.ANTI_ALIAS_FLAG)
        private val blit = Paint(Paint.ANTI_ALIAS_FLAG or Paint.FILTER_BITMAP_FLAG)
        private val text = Paint(Paint.ANTI_ALIAS_FLAG).apply { typeface = Ui.font(context); textSize = Ui.dp(context, 12f); textAlign = Paint.Align.CENTER; color = Ui.INK }
        private var drawn: Triple<EraserStyle, Float, Bitmap>? = null

        init { contentDescription = caption; tooltipText = caption; isClickable = true; setOnClickListener { onPick() } }

        override fun onDraw(c: Canvas) {
            val m = Ui.dp(context, 3f); val r = Ui.dp(context, 12f); val foot = height - Ui.dp(context, 22f)
            fill.color = PAPER; c.drawRoundRect(m, m, width - m, foot, r, r, fill)
            val st = style(); val s = ToolSize.of(ToolType.ERASER)
            // Lying on its side, so it is as large as the cell allows.
            val k = minOf((foot - m) * 0.92f / (s.widthMm + 2 * EraserArt.PAD_MM), (width - 2 * m) * 0.94f / (s.lengthMm + 2 * EraserArt.PAD_MM))
            val b = drawn?.takeIf { it.first == st && it.second == k }?.third ?: EraserArt.picture(st, k).also { drawn = Triple(st, k, it) }
            c.save(); c.translate(width / 2f, (m + foot) / 2); c.rotate(-90f); c.drawBitmap(b, -b.width / 2f, -b.height / 2f, blit); c.restore()
            edge.color = if (on) Ui.ACCENT else Ui.palette.line; edge.strokeWidth = Ui.dp(context, if (on) 2.5f else 1f)
            c.drawRoundRect(m, m, width - m, foot, r, r, edge)
            text.textScaleX = 1f; text.textScaleX = minOf(1f, (width - 2f) / text.measureText(caption))
            c.drawText(caption, width / 2f, height - Ui.dp(context, 6f), text)
        }

        private companion object { const val PAPER = 0xFFF6F0E2.toInt() }
    }

    private companion object {
        const val OPAQUE = 0xFF000000.toInt()
        val RUBBERS = listOf(EraserKind.SLEEVE.argb, EraserKind.BLOCK.argb, EraserKind.PENCIL_TOP.argb, 0xFFB5DDBE.toInt(), 0xFFC9B6F0.toInt(), 0xFFF3D27A.toInt(), 0xFF3A3D42.toInt())
        val SLEEVES = listOf(EraserStyle().sleeveArgb, 0xFFF2B8C6.toInt(), 0xFFB5DDBE.toInt(), 0xFFF6EEDD.toInt(), 0xFF2F3B52.toInt(), 0xFF7A3B45.toInt())
    }
}
