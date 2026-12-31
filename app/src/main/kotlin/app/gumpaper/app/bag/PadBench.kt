package app.gumpaper.app.bag

import android.annotation.SuppressLint
import android.content.Context
import android.widget.FrameLayout
import android.widget.LinearLayout
import android.widget.ScrollView
import app.gumpaper.app.ui.IconDrawable.Icon as I
import app.gumpaper.app.pictures.LookCard
import app.gumpaper.app.pictures.ObjectArt
import app.gumpaper.app.pictures.SheetCell
import app.gumpaper.app.pictures.SidePicker
import app.gumpaper.app.ui.Ui
import app.gumpaper.core.Id
import app.gumpaper.core.MmSize
import app.gumpaper.core.model.BrushStyle
import app.gumpaper.core.model.CutEdge
import app.gumpaper.core.model.CutShape
import app.gumpaper.core.model.Finish
import app.gumpaper.core.model.FrameStyle
import app.gumpaper.core.model.Material
import app.gumpaper.core.model.ObjectLook
import app.gumpaper.core.model.Sheet
import app.gumpaper.core.model.SheetPattern
import app.gumpaper.core.model.SheetRuling
import app.gumpaper.core.model.TapeEnd
import app.gumpaper.core.model.ToolType
import app.gumpaper.ink.Strokes
import app.gumpaper.store.Workshop
import kotlin.math.abs

/**
 * The bench for a sticky pad, a paper pad or a sticker (TOOL-02, Section 9.2). A piece of it lies
 * on the scratch sheet, over print, a photo and ink, and changes as the controls do: a finger
 * drags it about and the pen writes on it. Each change is one workshop step and only alters
 * pieces taken from now on (TOOL-03).
 */
@SuppressLint("ViewConstructor")
class PadBench(
    context: Context,
    private val workshop: Workshop,
    private val item: Id,
    meshes: Strokes.MeshCache,
    private val pictures: PictureDesk,
    private val sheetOf: (Id) -> Sheet?,
    pen: BrushStyle,
    papers: TestPapers,
    /** The bag to try other tools from. */
    bag: BenchBag,
    /** Makes the pad a Keepsake after asking (TOOL-06); null when it can't be one. */
    private val onKeepsake: (() -> Unit)? = null,
    private val onDone: () -> Unit,
) : FrameLayout(context) {
    val tool: ToolType = workshop.contents.item(item)!!.stationery.tool
    private val kind = ObjectArt.kindOf(tool)
    private var draft: Sheet = current()
    /** The piece as it is being made (test hook). */
    internal val made get() = draft
    val scratch = ScratchSheet(context, meshes, papers = papers) { pen }
    private val controls = LinearLayout(context).apply { orientation = LinearLayout.VERTICAL; setPadding(0, 0, Ui.dp(context, 10f).toInt(), 0) }
    private val scroll = ScrollView(context).apply { addView(controls); isScrollbarFadingEnabled = false }
    private val rows = BenchRows(context, controls)

    /** The little pieces take the colour and pattern of the thing being made, so they follow it. */
    private val samples = ArrayList<SheetCell>()

    /** Scrolls the controls by a share of their length (for checks and screenshots). */
    internal fun scrollControls(share: Float) { scroll.scrollTo(0, (controls.height * share).toInt()) }

    private fun current() = workshop.contents.item(item)?.stationery?.style?.let(sheetOf) ?: Sheet(ObjectLook(), MmSize(76.0, 76.0))

    init {
        setBackgroundColor(Ui.palette.bench)
        isClickable = true
        scratch.piece = ScratchSheet.Piece(pictures.art, pictures.bag, kind) { draft }
        val title = when (tool) { ToolType.STICKY_NOTE -> "Sticky notes"; ToolType.SCRAP -> "Paper pad"; ToolType.TAPE -> "Roll of tape"; else -> "Sticker" }
        val note = if (tool == ToolType.TAPE) "Drag the strip about with a finger, turn it with two, and write on it with the pen. Tape already on your pages stays as it is."
            else "Drag it about with a finger, turn it with two, and write on it with the pen. Pieces already on your pages stay as they are."
        addView(BenchLayout.lay(context, title, note, null, scroll, scratch,
            onUndo = { if (workshop.undo()) { draft = current(); build(); scratch.invalidate() } }, doneLabel = "Done", bag = bag, extra = listOfNotNull(BenchLayout.keepsakeButton(context, onKeepsake))) { onDone() }, LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.MATCH_PARENT))
        build()
    }

    /** Applies a new look as one workshop step. */
    internal fun commit(next: Sheet) {
        draft = next
        if (sheetOf(workshop.contents.item(item)?.stationery?.style ?: return) != next) workshop.setStyle(item, next)
        scratch.invalidate()
    }
    private fun look(f: (ObjectLook) -> ObjectLook) = commit(draft.copy(look = f(draft.look)))
    private fun slide(done: Boolean, next: Sheet) { if (done) commit(next) else { draft = next; scratch.invalidate() } }

    // ---- Controls ----

    private fun build() {
        val at = scroll.scrollY
        rows.clear(); samples.clear()
        val s = draft; val l = s.look
        if (l.picture == null || l.pattern == SheetPattern.PICTURE) colour("Colour", { draft.look.paperArgb }) { c, done -> slide(done, draft.copy(look = draft.look.copy(paperArgb = c))) }
        size(s)
        when (tool) {
            ToolType.STICKY_NOTE -> { ruling(); finish(); rows.group("Paper") { crinkle() } }
            ToolType.SCRAP -> { material(listOf(Material.PAPER to "Paper", Material.VELLUM to "Vellum")); pattern(); paper(); ruling(); cut() }
            ToolType.TAPE -> { material(TAPES); pattern(); if (!l.material.plastic) paper(); ends(); finish() }
            else -> { material(listOf(Material.PAPER to "Paper", Material.CLEAR to "Clear", Material.FROSTED to "Frosted")); border(); finish() }
        }
        scroll.post { scroll.scrollTo(0, at) }
    }

    private fun colour(name: String, now: () -> Int, set: (Int, Boolean) -> Unit) {
        rows.group(name) {
            rows.colours(name, workshop.swatchBox(), { emptyList() }, now) { c, done -> set(c, done); if (done) touch() }
        }
    }

    private fun touch() = samples.forEach { it.invalidate() }

    /** Choices as little pieces of what is being made, each with [change] made to it. */
    private fun <T> choices(options: List<Pair<T, String>>, per: Int, chosen: () -> T, change: (ObjectLook, T) -> ObjectLook, base: (ObjectLook) -> ObjectLook = ::solid, pick: (T) -> Unit): () -> Unit {
        var show = {}
        show = rows.cells(options.map { (v, name) ->
            v to SheetCell(context, name, pictures.art, pictures.bag, kind, { Sheet(change(base(draft.look), v), sample) }) { pick(v); show(); touch() }.also { samples += it }
        }, per, chosen) { c, on -> (c as SheetCell).on(on) }
        return show
    }

    /** The look of a sample: this paper, uncut and unframed, with nothing of a picture or a drawing on it. */
    private fun plain(l: ObjectLook) = ObjectLook(
        paperArgb = l.paperArgb, texture = l.texture, crinkled = l.crinkled, pattern = l.pattern, patternArgb = l.patternArgb, patternMm = l.patternMm.coerceAtMost(7.0),
        picture = l.picture.takeIf { l.pattern == SheetPattern.PICTURE }, material = l.material, seeThrough = l.seeThrough, cloud = l.cloud, cutOff = l.cutOff, seed = 3, tapeEnd = l.tapeEnd)

    /** The same on solid paper, for choices that are about something else than what shows through. */
    private fun solid(l: ObjectLook) = plain(l).madeOf(Material.PAPER)
    private val sample get() = if (tool == ToolType.TAPE) TAPE_SAMPLE else SAMPLE

    private fun size(s: Sheet) {
        rows.group("Size") {
            if (tool == ToolType.STICKER) {
                // A sticker keeps its proportions.
                val long = maxOf(s.size.width, s.size.height)
                rows.slider(I.SIZE, "Longest side", 10f, 150f, long.toFloat(), "%.0f mm") { v, done -> slide(done, sized(s, v / long)) }
                return@group
            }
            if (tool == ToolType.TAPE) {
                rows.slider(I.SIZE, "Tape width", 5f, 50f, s.size.height.toFloat(), "%.0f mm") { v, done -> slide(done, draft.copy(size = MmSize(draft.size.width, v.toDouble()))) }
                return@group
            }
            val presets = (if (tool == ToolType.STICKY_NOTE) NOTES else PAPERS)
            val now = { presets.firstOrNull { near(it.first, draft.size) }?.first }
            rows.cells(presets.map { (z, name) ->
                val big = MmSize(presets.maxOf { it.first.width }, presets.maxOf { it.first.height }); val k = 24.0 / maxOf(big.width, big.height)
                z to SheetCell(context, name, pictures.art, pictures.bag, kind, {
                    Sheet(solid(draft.look).let { it.copy(patternMm = it.patternMm * 0.5) }, MmSize(maxOf(5.0, z.width * k), maxOf(5.0, z.height * k)))
                }, MmSize(big.width * k, big.height * k)) { commit(draft.copy(size = z)); build() }.also { samples += it }
            }, presets.size, now) { c, on -> (c as SheetCell).on(on) }
            rows.slider(null, "Width", 20f, 210f, s.size.width.toFloat(), "%.0f mm") { v, done -> slide(done, draft.copy(size = MmSize(v.toDouble(), draft.size.height))) }
            rows.slider(null, "Height", 20f, 300f, s.size.height.toFloat(), "%.0f mm") { v, done -> slide(done, draft.copy(size = MmSize(draft.size.width, v.toDouble()))) }
        }
    }

    /** [s] made [k] times as large, never past what a sheet may be. */
    private fun sized(s: Sheet, k: Double): Sheet {
        val least = Sheet.MIN_MM / minOf(s.size.width, s.size.height); val most = Sheet.MAX_MM / maxOf(s.size.width, s.size.height)
        return s.times(k.coerceIn(least, maxOf(least, most))).let { n -> n.copy(look = n.look.copy(borderMm = draft.look.borderMm)) }
    }
    private fun sized(s: Sheet, k: Float) = sized(s, k.toDouble())

    private fun ruling() {
        rows.group("Ruling") {
            choices(RULINGS, 4, { draft.look.ruling }, { l, r -> l.copy(pattern = SheetPattern.PLAIN, picture = null, ruling = r, rulingMm = if (r == SheetRuling.LINES) 5.0 else 4.0) }) { r -> look { it.copy(ruling = r) }; build() }
            if (draft.look.ruling != SheetRuling.BLANK) rows.slider(null, "Spacing", 3f, 12f, draft.look.rulingMm.toFloat(), "%.1f mm") { v, done -> slide(done, draft.copy(look = draft.look.copy(rulingMm = v.toDouble()))) }
        }
    }

    /** How the roll cuts both ends of a strip (Section 9.2). */
    private fun ends() {
        rows.group("Ends") {
            choices(ENDS, 3, { draft.look.tapeEnd }, { l, e -> l.copy(tapeEnd = e) }) { e -> look { it.copy(tapeEnd = e) } }
        }
    }

    private fun finish() {
        rows.group("Finish") {
            choices(if (tool == ToolType.STICKY_NOTE) FINISHES.take(2) else FINISHES, 4, { draft.look.finish }, { l, f -> l.copy(finish = f) }) { f -> look { it.copy(finish = f) } }
        }
    }

    private fun material(options: List<Pair<Material, String>>) {
        rows.group("Material") {
            choices(options, if (options.size > 4) 3 else 4, { draft.look.material }, { l, m -> l.madeOf(m) }, ::plain) { m -> look { it.madeOf(m) }; build() }
            val l = draft.look
            // OBJECT-24: a material sets these three, and each can be changed after.
            fun set(done: Boolean, f: (ObjectLook) -> ObjectLook) { slide(done, draft.copy(look = f(draft.look))); if (done) touch() }
            rows.slider(I.OPACITY, "See-through", 0f, 1f, l.seeThrough, "%.0f%%", 100f, help = "How much of what is underneath shows. At 0% it is solid.") { v, done -> set(done) { it.copy(seeThrough = v) } }
            rows.slider(null, "Cloudiness", 0f, 1f, l.cloud, "%.0f%%", 100f, help = "How soft and blurred things underneath look. Your writing on top always stays sharp.") { v, done -> set(done) { it.copy(cloud = v) } }
            rows.slider(null, "Only strong marks", 0f, 1f, l.cutOff, "%.0f%%", 100f, help = "How dark something underneath must be before it shows, like thin paper laid over print.") { v, done -> set(done) { it.copy(cutOff = v) } }
        }
    }

    private fun pattern() {
        rows.group("Pattern") {
            choices(PATTERNS, 4, { draft.look.pattern }, { l, p -> l.copy(pattern = p, picture = l.picture.takeIf { p == SheetPattern.PICTURE }, patternMm = 6.0) }) { p ->
                if (p != SheetPattern.PICTURE) { look { it.copy(pattern = p, picture = null) }; build() }
                else pictures.pick { got -> look { it.copy(pattern = SheetPattern.PICTURE, picture = got.hash, patternMm = 20.0) }; build() }
            }
            val l = draft.look
            if (l.pattern == SheetPattern.PLAIN) return@group
            rows.slider(null, "Pattern size", 2f, 60f, l.patternMm.toFloat(), "%.0f mm") { v, done -> slide(done, draft.copy(look = draft.look.copy(patternMm = v.toDouble()))) }
        }
        if (draft.look.pattern != SheetPattern.PLAIN && draft.look.pattern != SheetPattern.PICTURE) colour("Pattern colour", { draft.look.patternArgb }) { c, done -> slide(done, draft.copy(look = draft.look.copy(patternArgb = c))) }
    }

    private fun paper() {
        rows.group(if (tool == ToolType.TAPE) "Surface" else "Paper") {
            rows.slider(I.GRAIN, "Texture", 0f, 1f, draft.look.texture, "%.0f%%", 100f) { v, done -> slide(done, draft.copy(look = draft.look.copy(texture = v))); if (done) touch() }
            if (tool == ToolType.SCRAP) crinkle()
        }
    }

    private fun crinkle() = choices(LookCard.CRINKLES, 4, { draft.look.crinkled }, { l, v -> l.copy(crinkled = v) }) { v -> look { it.copy(crinkled = v) } }

    private var sides: SidePicker? = null
    /** The shape, edge and frame a new piece starts with; each piece can change its own after (OBJECT-17). */
    private fun cut() {
        rows.group("Shape, edge and frame") {
            rows.heading(null, "Shape")
            choices(SHAPES, 3, { draft.look.shape }, { l, v -> l.copy(shape = v, cornerMm = 5.0) }) { v -> look { it.copy(shape = v) }; sides?.refresh() }
            rows.heading(null, "Edge")
            val edges = choices(EDGES, 3, { draft.look.edge.takeIf { draft.look.cutSides == null } }, { l, v -> l.edged(v!!) }) { v -> look { it.edged(v!!) }; sides?.refresh() }
            sides = SidePicker(context, { draft.look }, { draft.size }) { side, e -> look { it.edged(side, e) }; edges() }.also { rows.target.addView(it) }
            rows.heading(null, "Frame")
            choices(FRAMES, 4, { draft.look.frame }, { l, v -> framed(l, v, 0.36) }) { v -> look { framed(it, v, 1.0) } }
        }
    }

    private fun framed(l: ObjectLook, f: FrameStyle, k: Double) = l.copy(
        frame = f, frameArgb = if (f == FrameStyle.MAT) 0xFFE9DFCB.toInt() else ObjectLook.WHITE,
        frameMm = when (f) { FrameStyle.NONE -> 0.0; FrameStyle.PRINT -> ObjectLook.PRINT_MM * k; FrameStyle.POLAROID -> ObjectLook.POLAROID_MM * k; FrameStyle.MAT -> ObjectLook.MAT_MM * k })

    /** A sticker's border, and what fills it where its picture is clear (TOOL-15). */
    private fun border() {
        fun set(done: Boolean, f: (ObjectLook) -> ObjectLook) = slide(done, draft.copy(look = f(draft.look)))
        if (pictures.art.clearInPlaces(draft.look, pictures.bag)) StickerRows.inside(context, rows, workshop.swatchBox(), { draft.look.insideNow }, { draft.look.borderArgb }, { draft.look.insideArgb },
            { i -> look { it.copy(inside = i) }; build() }) { c, done -> set(done) { it.copy(insideArgb = c) } }
        StickerRows.border(rows, workshop.swatchBox(), { draft.look.borderMm }, { draft.look.borderArgb }, { mm, done -> set(done) { it.copy(borderMm = mm) } }) { c, done -> set(done) { it.copy(borderArgb = c) } }
    }

    companion object {
        /** What a surface can be like in the light (FINISH-01); paper notes stop at glossy. */
        internal val FINISHES = listOf(Finish.MATTE to "Matte", Finish.GLOSSY to "Glossy", Finish.METALLIC to "Metallic", Finish.GLITTER to "Glitter")
        private val SAMPLE = MmSize(26.0, 18.0)
        private val TAPE_SAMPLE = MmSize(34.0, 15.0)
        private val TAPES = listOf(Material.WASHI to "Washi", Material.MASKING to "Masking", Material.CLEAR to "Clear", Material.FROSTED to "Frosted", Material.FABRIC to "Cloth", Material.VINYL to "Vinyl")
        private val ENDS = listOf(TapeEnd.JAGGED to "Jagged", TapeEnd.TORN to "Torn", TapeEnd.SQUARE to "Straight", TapeEnd.SKEW to "Slanted", TapeEnd.ROUND to "Round")
        private fun near(a: MmSize, b: MmSize) = abs(a.width - b.width) < 0.5 && abs(a.height - b.height) < 0.5
        private val NOTES = listOf(MmSize(76.0, 76.0) to "76 \u00D7 76", MmSize(76.0, 127.0) to "76 \u00D7 127", MmSize(38.0, 51.0) to "38 \u00D7 51")
        private val PAPERS = listOf(MmSize(50.0, 50.0) to "Small", MmSize(70.0, 95.0) to "Card", MmSize(105.0, 148.0) to "Postcard", MmSize(148.0, 210.0) to "Half page")
        private val RULINGS = listOf(SheetRuling.BLANK to "Blank", SheetRuling.LINES to "Lines", SheetRuling.GRID to "Grid", SheetRuling.DOTS to "Dots")
        private val PATTERNS = listOf(SheetPattern.PLAIN to "Plain", SheetPattern.STRIPES to "Stripes", SheetPattern.DOTS to "Dots", SheetPattern.GINGHAM to "Gingham",
            SheetPattern.GRID to "Grid", SheetPattern.FLORAL to "Floral", SheetPattern.PICTURE to "Picture\u2026")
        // The same words as the card that changes one piece (LookCard).
        private val SHAPES = listOf(CutShape.RECT, CutShape.ROUNDED, CutShape.OVAL).map { it to LookCard.SHAPE_NAMES.getValue(it) }
        private val EDGES: List<Pair<CutEdge?, String>> = CutEdge.entries.map { it to LookCard.EDGE_NAMES.getValue(it) }
        private val FRAMES = FrameStyle.entries.map { it to LookCard.FRAME_NAMES.getValue(it) }
    }
}
