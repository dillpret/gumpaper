package app.gumpaper.app.letters

import android.annotation.SuppressLint
import android.content.Context
import android.graphics.Canvas
import android.widget.FrameLayout
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.TextView
import app.gumpaper.app.IconDrawable.Icon as I
import app.gumpaper.app.Ui
import app.gumpaper.app.bag.BenchLayout
import app.gumpaper.app.bag.BenchRows
import app.gumpaper.app.bag.ScratchSheet
import app.gumpaper.app.bag.SwatchGrid
import app.gumpaper.app.bag.TestPapers
import app.gumpaper.app.pictures.LetterArt
import app.gumpaper.core.Id
import app.gumpaper.core.MmRect
import app.gumpaper.core.model.BrushStyle
import app.gumpaper.core.model.LetterAlign
import app.gumpaper.core.model.LetterStyle
import app.gumpaper.core.model.LetterTreatment
import app.gumpaper.ink.Strokes
import app.gumpaper.store.Workshop
import app.gumpaper.text.layout.BundledFonts

/**
 * The bench for a lettering style (TOOL-02, LETTER-02). Its letters lie on the scratch sheet at
 * their real size, on plain paper and over ink, and change as the controls do. Each change is one
 * workshop step and only alters lettering begun from now on (TOOL-03).
 */
@SuppressLint("ViewConstructor")
class LetterBench(
    context: Context,
    private val workshop: Workshop,
    private val item: Id,
    meshes: Strokes.MeshCache,
    private val art: LetterArt,
    private val styleOf: (Id) -> LetterStyle?,
    pen: BrushStyle,
    papers: TestPapers,
    private val onDone: () -> Unit,
) : FrameLayout(context) {
    private var draft = current()
    /** The style as it is being made (test hook). */
    internal val made get() = draft
    val scratch = ScratchSheet(context, meshes, papers = papers) { pen }
    private val controls = LinearLayout(context).apply { orientation = LinearLayout.VERTICAL; setPadding(0, 0, Ui.dp(context, 10f).toInt(), 0) }
    private val scroll = ScrollView(context).apply { addView(controls); isScrollbarFadingEnabled = false }
    private val rows = BenchRows(context, controls)
    private val samples = ArrayList<StyleSample>()

    /** Scrolls the controls by a share of their length (for checks and screenshots). */
    internal fun scrollControls(share: Float) { scroll.scrollTo(0, (controls.height * share).toInt()) }

    private fun current() = workshop.contents.item(item)?.stationery?.style?.let(styleOf) ?: LetterStyle()

    init {
        setBackgroundColor(Ui.palette.bench)
        isClickable = true
        scratch.letters = { c, k, wMm, stripMm -> onSheet(c, k, wMm, stripMm) }
        addView(BenchLayout.lay(context, "Lettering style", "The letters show at their real size. Lettering already on your pages stays as it is.", null, scroll, scratch,
            onUndo = { if (workshop.undo()) { draft = current(); build(); scratch.invalidate() } }, doneLabel = "Done") { onDone() }, LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.MATCH_PARENT))
        setOnApplyWindowInsetsListener { v, insets ->
            @Suppress("DEPRECATION") v.setPadding(insets.systemWindowInsetLeft, insets.systemWindowInsetTop, insets.systemWindowInsetRight, insets.systemWindowInsetBottom)
            insets
        }
        build()
    }

    /** Applies a new style as one workshop step. */
    internal fun commit(next: LetterStyle) {
        draft = next
        if (styleOf(workshop.contents.item(item)?.stationery?.style ?: return) != next) workshop.setStyle(item, next)
        changed()
    }
    private fun slide(done: Boolean, next: LetterStyle) { if (done) commit(next) else { draft = next; scratch.invalidate() } }
    private fun changed() { samples.forEach { it.invalidate() }; scratch.invalidate() }

    /** On the plain strip, and over the inked line at the foot of the sheet when there is room for both. */
    private fun onSheet(c: Canvas, k: Double, wMm: Double, stripMm: Double) {
        val p = art.sample(draft, WORD); val l = p.lettering; val x = (wMm - l.widthMm) / 2
        for (mid in if (draft.sizeMm > stripMm) listOf(stripMm * 1.2) else listOf(stripMm * 0.5, stripMm * 4.5)) {
            c.save(); c.translate(x.toFloat().coerceAtLeast(3f), (mid - l.heightMm / 2).toFloat())
            art.draw(c, p, k, MmRect(-1e3, -1e3, 1e3, 1e3), null, scratch.paper.dark)
            c.restore()
        }
    }

    // ---- Controls ----

    private fun <T> choices(options: List<Pair<T, String>>, per: Int, word: String, chosen: (LetterStyle) -> T, change: (LetterStyle, T) -> LetterStyle) {
        var show = {}
        show = rows.cells(options.map { (v, name) ->
            v to StyleSample(context, art, { change(draft, v) }, word, name) { commit(change(draft, v)); show(); build() }.also { samples += it }
        }, per, { chosen(draft) }) { c, on -> (c as StyleSample).on = on }
    }

    private fun build() {
        val at = scroll.scrollY
        rows.clear(); samples.clear()
        val s = draft
        rows.group("Typeface") {
            choices(BundledFonts.lettering.map { it.id to it.displayName }, 3, "Aa", { it.family }) { st, f -> st.copy(family = f) }
        }
        rows.group("Made as") {
            choices(LetterTreatment.entries.map { it to StyleSample.name(it) }, 3, "Aa", { it.treatment }, ::treated)
        }
        if (s.treatment.coloured) {
            rows.group(if (s.treatment == LetterTreatment.STITCHED) "Thread" else "Colour") {
                val grid = SwatchGrid(context, { ((if (draft.treatment == LetterTreatment.FOIL) LetterEditor.METALS else listOf(LetterStyle.INK)) + workshop.contents.swatches.map { it or OPAQUE }).distinct() }, { draft.argb }) { c -> commit(draft.copy(argb = c or OPAQUE)) }
                rows.target.addView(grid, LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT))
                rows.mixer({ draft.argb }, { c -> slide(false, draft.copy(argb = c or OPAQUE)) }) { c -> workshop.addSwatch(c); commit(draft.copy(argb = c or OPAQUE)); grid.requestLayout(); grid.invalidate() }
            }
        }
        rows.group("Size and weight") {
            rows.slider(I.SIZE, "Size", 6f, 84f, s.sizeMm / LetterEditor.PT_MM, "%.0f pt") { v, done -> slide(done, draft.copy(sizeMm = (v * LetterEditor.PT_MM).coerceIn(LetterStyle.MIN_SIZE_MM, LetterStyle.MAX_SIZE_MM))) }
            val face = BundledFonts.face(s.family)
            // The typewriter has two weights cast; the others any in between.
            rows.slider(null, "Weight", 400f, 800f, s.weight.toFloat(), "%.0f") { v, done ->
                val w = if (face.variable) (v / 50).toInt() * 50 else if (v >= 600) 700 else 400
                slide(done, draft.copy(weight = w))
            }
            rows.slider(null, "Room between letters", 0f, 0.4f, s.spacing.coerceAtLeast(0f), "%.0f%%", 100f) { v, done -> slide(done, draft.copy(spacing = v)) }
            rows.heading(null, "Slant")
            choices(listOf(false to "Upright", true to "Italic"), 2, "Aa", { it.italic }) { st, i -> st.copy(italic = i) }
        }
        rows.group("Lines") {
            rows.cells(listOf(LetterAlign.LEFT to I.ALIGN_LEFT, LetterAlign.CENTRE to I.ALIGN_CENTRE, LetterAlign.RIGHT to I.ALIGN_RIGHT).map { (a, i) ->
                a to Ui.iconTextPill(context, i, when (a) { LetterAlign.LEFT -> "Left"; LetterAlign.CENTRE -> "Centred"; LetterAlign.RIGHT -> "Right" }) { commit(draft.copy(align = a)); build() }.apply { elevation = 0f }
            }, 3, { draft.align }) { v, on -> Ui.selected(v as TextView, on) }
        }
        scroll.post { scroll.scrollTo(0, at) }
    }

    companion object {
        private const val OPAQUE = 0xFF000000.toInt()
        private const val WORD = "Lettering"

        /** [st] made another way: foil starts as gold, and leaves its metal behind when it is no longer foil. */
        fun treated(st: LetterStyle, t: LetterTreatment): LetterStyle = st.copy(treatment = t, argb = when {
            t == LetterTreatment.FOIL && st.treatment != LetterTreatment.FOIL -> LetterStyle.GOLD
            t != LetterTreatment.FOIL && st.argb in LetterEditor.METALS -> LetterStyle.INK
            else -> st.argb
        })
    }
}
