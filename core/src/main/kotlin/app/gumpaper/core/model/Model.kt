package app.gumpaper.core.model

import app.gumpaper.core.Id
import app.gumpaper.core.MmPoint
import app.gumpaper.core.MmRect
import app.gumpaper.core.MmSize

/*
 * The saved data model (spec Section 18, ENG-13, ADR 0019). Every enum is stored by its `code`,
 * never by ordinal or name, so entries can be added and renamed safely. Codes never change.
 */

/** Something stored by a stable code. */
interface Coded { val code: String }

inline fun <reified E> codeOf(code: String): E where E : Enum<E>, E : Coded =
    enumValues<E>().firstOrNull { it.code == code } ?: error("unknown ${E::class.simpleName} code '$code'")

/** A bag is a separate world: it owns books, stationery, Keepsakes, quick slots, history and its wastebasket. */
data class Bag(val id: Id, val createdAt: Long)

enum class BookKind(override val code: String) : Coded {
    BIBLE("bible"),
    REFLOWABLE("reflow"),
    PDF("pdf"),
    NOTEBOOK("notebook"),
    POSTER("poster"),
    CARD_DECK("cards"),
}

/**
 * A bound book. [textSource] is the imported text it was bound from (Bible, later Markdown,
 * EPUB or PDF); notebooks have none. [trashedAt] is set while it is in the wastebasket.
 */
data class Book(
    val id: Id,
    val bag: Id,
    val kind: BookKind,
    val textSource: Id?,
    val createdAt: Long,
    val trashedAt: Long? = null,
)

enum class SurfaceKind(override val code: String) : Coded {
    /** One bound scroll of text: a whole book, or one chapter when bound chapter-per-page. */
    BOUND_SCROLL("scroll"),
    /** A notebook page, a poster sheet or one PDF page bound on its own. */
    PAGE("page"),
    /** One annotation's writing area in the magic margin (ADR 0016). */
    MARGIN_SECTION("margin-section"),
    CARD("card"),
    // Placed objects (Phase 2 and 3). Listed now so codes are reserved.
    SCRIPTURE_CLIPPING("clipping"),
    PHOTO("photo"),
    STICKY_NOTE("sticky"),
    STICKER("sticker"),
    TAPE("tape"),
    /** A paper scrap placed in a notebook (SCRAP-01, ADR 0025). */
    SCRAP("scrap"),
    /** Typed lettering (LETTER-01, ADR 0026): covers only its letter shapes and takes no ink. */
    LETTERING("lettering"),
    /** Pasted text fixed at placing, writable like a scripture clipping (PASTE-01, ADR 0026). */
    TEXT_CLIPPING("text-clipping"),
    /** A heading area placed on a notebook page (NOTE-06, NOTE-07): its title is the ink inside. */
    HEADING("heading"),
}

enum class Face(override val code: String) : Coded { FRONT("front"), BACK("back") }

/**
 * Anything that can own ink. [parent] is the surface or book it belongs to; [orderKey] orders
 * siblings (pages, scrolls, cards) and is a sortable string so inserting never renumbers others.
 * [size] is null for surfaces whose extent is derived (an infinite canvas, a margin section,
 * whose height follows its content). Margin section positions are never stored (MARGIN-10).
 */
data class Surface(
    val id: Id,
    val book: Id,
    val kind: SurfaceKind,
    val face: Face = Face.FRONT,
    val parent: Id? = null,
    val orderKey: String,
    val size: MmSize?,
    val createdAt: Long,
    val modifiedAt: Long,
    /** For a bound scroll or page: the text division it holds, encoded (e.g. "bible:PSA"). */
    val division: String? = null,
    /**
     * The shape that takes ink, in local millimetres (ENG-15); null means the [size] rectangle.
     * Ink coordinates are independent of it: for a photo they are relative to the whole picture.
     */
    val outline: Outline? = null,
) {
    /** The shape ink is clipped to and the eraser reaches: [outline], else the [size] rectangle, else everywhere (null). */
    val effectiveOutline: Outline? get() = outline ?: size?.let { Outline.rect(it.width, it.height) }
}

enum class ToolType(override val code: String) : Coded {
    PEN("pen"),
    PENCIL("pencil"),
    HIGHLIGHTER("highlighter"),
    WAX("wax"),
    ERASER("eraser"),
    TAPE("tape"),
    STICKY_NOTE("sticky"),
    STICKER("sticker"),
    RULER("ruler"),
    /** A type case of lettering styles (Section 9.4, Phase 3). Code reserved now (ENG-16). */
    LETTERING("lettering"),
    /** A heading stencil: draws heading areas on notebook pages (NOTE-07). Takes no ink. */
    HEADING("heading"),
    /** A pad of loose paper pieces (Section 9.2, SCRAP-01). Takes no ink itself: its pieces do. */
    SCRAP("scrap"),
    /** Tweezers: the arrange tool (OBJECT-06). The stylus picks up, moves, sizes and turns what lies on the paper. Takes no ink. */
    TWEEZERS("tweezers"),
}

/** The tools that lay a piece of paper, a sticker or a strip of tape down instead of leaving ink (WU-26, WU-27). */
val SHEET_TOOLS = setOf(ToolType.STICKY_NOTE, ToolType.SCRAP, ToolType.STICKER, ToolType.TAPE)

/** The tools a bag has exactly one of (TOOL-01): their looks change, but they are never made, copied or thrown away. */
val ONE_OF_EACH = setOf(ToolType.ERASER, ToolType.RULER)

/** The tools that can be made a Keepsake (TOOL-06). */
val KEEPSAKE_TOOLS = setOf(ToolType.PEN, ToolType.PENCIL, ToolType.HIGHLIGHTER, ToolType.WAX, ToolType.STICKER, ToolType.TAPE, ToolType.STICKY_NOTE)

/**
 * What a stationery item looks like and gives (TOOL-03): the ink of a pen ([BrushStyle]), or the
 * pieces of a pad or sticker ([Sheet]). An immutable snapshot, stored once per distinct content.
 */
sealed interface ToolLook

/** What a pen's ink or a thing's surface is like in the light (FINISH-01). */
enum class Finish(override val code: String) : Coded {
    MATTE("matte"), GLOSSY("glossy"), METALLIC("metallic"), GLITTER("glitter");

    /** Has flecks in it that show on a still page too (FINISH-02); gloss is only seen in the light. */
    val flecked get() = this == METALLIC || this == GLITTER
}

/**
 * How a tool's body looks in the bag and on the bench (TOOL-06 body look). It never changes the
 * ink. SOFT is Japanese and Korean study stationery (frosted pastels, rounded ends), the default;
 * ACADEMIA is dark lacquer, wood and brass; POP is bright colour blocks, stripes and sparkle.
 */
enum class Body(override val code: String) : Coded {
    SOFT("soft"), ACADEMIA("academia"), POP("pop"),
}

enum class Nib(override val code: String) : Coded {
    ROUND("round"),
    /** Pen calligraphy nib at a fixed angle. */
    CHISEL("chisel"),
    /** Highlighter: a thin horizontal rectangle that stays horizontal to the paper. */
    RECTANGLE("rect"),
}

/**
 * How a pen's or highlighter's [BrushStyle.grain] breaks up the sides and ends of its strokes
 * (owner 2026-12-20: smooth is nice, but sometimes a tiny bit of texture, or for scrapbooks extra
 * scrungly, splotchy or dry-marker ink). Only the edges and ends change: the middle stays solid,
 * except that splotchy ink also lies unevenly. Pencils and wax always use [TOOTH].
 */
enum class InkTexture(override val code: String) : Coded {
    /** Paper tooth: the edge catches the paper's grain like crayon, bitten and speckled. */
    TOOTH("tooth"),
    /** Wobbly, blotchy edges and uneven ink, like a soaked felt tip or fountain pen on cheap paper. */
    SPLOTCHY("splotchy"),
    /** A dried-out marker: streaks running along the stroke and broken edges. */
    DRY("dry"),
}

/**
 * An immutable snapshot of how ink looks (ENG-04, TOOL-03). Strokes reference a snapshot, so
 * editing a tool makes a new snapshot and old ink never changes. Equal snapshots are stored once.
 */
data class BrushStyle(
    val tool: ToolType,
    val argb: Int,
    val sizeMm: Float,
    val opacity: Float = 1f,
    val nib: Nib = Nib.ROUND,
    val nibAngleDeg: Float = 0f,
    val pressureWidth: Boolean = false,
    /** Pencil: how dark full pressure goes, 0 (H) to 1 (B). */
    val hardness: Float = 0.5f,
    /**
     * Grain amount, 0..1. Pencil and wax: how much paper tooth shows, inside the stroke and at its
     * edges. Pens and highlighters: how much the sides and ends break up (0 = smooth, as before).
     */
    val grain: Float = 0f,
    /** Wax: the hard saturation cap (ADR 0017), 0.7 by default. */
    val saturationCap: Float = 0.7f,
    val finish: Finish = Finish.MATTE,
    /** The tool's body look; never affects the ink. */
    val body: Body = Body.SOFT,
    /** Pens and highlighters: how their [grain] looks at the edges. */
    val texture: InkTexture = InkTexture.TOOTH,
    /** How much the tool calms a trembling line while it is written, 0 (none) to 1 (strong); see PenSteady (TOOL-10). */
    val smoothing: Float = LIGHT_SMOOTHING,
) : ToolLook {
    init {
        require(tool in INK_TOOLS) { "${tool.code} does not leave ink" }
        require(sizeMm > 0) { "size must be positive" }
        require(opacity in 0f..1f && hardness in 0f..1f && grain in 0f..1f && saturationCap in 0f..1f && smoothing in 0f..1f)
        require(finish == Finish.MATTE || tool == ToolType.PEN) { "only pens take a finish (FINISH-01)" }
    }

    /** Highlighters and wax tint beneath printed text and ink (ADR 0017). */
    val isTint get() = tool == ToolType.HIGHLIGHTER || tool == ToolType.WAX

    /** A pen or highlighter whose edges break up ([grain] above zero): drawn with texture, wet and dry. */
    val texturedEdges get() = (tool == ToolType.PEN || tool == ToolType.HIGHLIGHTER) && grain > 0.004f

    companion object {
        val INK_TOOLS = setOf(ToolType.PEN, ToolType.PENCIL, ToolType.HIGHLIGHTER, ToolType.WAX)
        /** What every new tool smooths by. */
        const val LIGHT_SMOOTHING = 0.25f
    }
}

/**
 * A stationery item in a bag. [style] is its current look for new ink. [keepsake] is set once it
 * has been made a Keepsake: it is then locked and is its own category (TAG-01, TOOL-06).
 */
data class Stationery(
    val id: Id,
    val bag: Id,
    val tool: ToolType,
    val style: Id?,
    val keepsake: Id? = null,
    val createdAt: Long,
    val trashedAt: Long? = null,
)

/**
 * A stiff divider in the open bag (BAG-03): one face, never scrolls, with a tab (a colour and a
 * drawn icon name) slid to [tabX] (0..1 along the top edge). [orderKey] sorts dividers.
 */
data class Divider(
    val id: Id,
    val bag: Id,
    val orderKey: String,
    val argb: Int,
    val icon: String,
    val tabX: Float,
    val createdAt: Long,
    val trashedAt: Long? = null,
)

enum class ContainerKind(override val code: String, val capacity: Int = Int.MAX_VALUE, val alwaysOpen: Boolean = false) : Coded {
    /** A zip pencil case or pouch (canvas, leather or clear mesh). */
    POUCH("pouch"),
    /** A strip that unrolls along the panel into one row of loops (BAG-16). */
    PEN_ROLL("penroll"),
    /**
     * A patch pocket sewn onto the face, open at the top: tools stand in it with their upper ends
     * showing (owner, 2026-12-20: holders so pens look properly held). A tap brings them up and
     * spreads them out in front of it, so their tips can be seen (owner, 2026-12-30).
     */
    POCKET("pocket", alwaysOpen = true),
    /** One elastic loop stitched to the face, holding a single tool upright (owner, 2026-12-20). */
    LOOP("loop", capacity = 1, alwaysOpen = true),
    /** A little book of stickers, leafed through (BAG-16). It holds nothing else. */
    STICKER_BOOK("stickerbook"),
    /** Rolls of tape on a ring, fanned out when it is tapped (BAG-16). It holds nothing else. */
    TAPE_RING("tapering"),
    /**
     * A Keepsake's clipping pocket (TAG-05): a paper pouch with its one tool clipped to the front
     * and clippings peeking out of the top. Its id is the Keepsake's. It stays with its tool for
     * good, so nothing else goes in; tapping it opens the collection.
     */
    KEEPSAKE("keepsake", capacity = 1, alwaysOpen = true),
    /** A printer's tray of lettering styles (LETTER-02, BAG-16). It holds nothing else. */
    TYPE_CASE("typecase"),
    ;

    /** Whether a tap opens and closes it. A pocket shows its tools either way. */
    val opens: Boolean get() = !alwaysOpen || this == POCKET
    /** Whether a quick slot takes it (BAG-21). Pockets and loops are sewn to their divider, and a clipping pocket stays with its Keepsake. */
    val fitsSlot: Boolean get() = !alwaysOpen

    /** Whether [tool] fits in here: stickers go in books, tape on rings, and pads are too wide for pen holders. */
    fun holds(tool: ToolType): Boolean = when (this) {
        STICKER_BOOK -> tool == ToolType.STICKER
        TAPE_RING -> tool == ToolType.TAPE
        KEEPSAKE -> tool in KEEPSAKE_TOOLS
        TYPE_CASE -> tool == ToolType.LETTERING
        else -> tool !in SHEET_TOOLS && tool != ToolType.LETTERING
    }
}

/**
 * A container placed on a divider (BAG-16): it holds items but never another container. Its
 * [material] is a drawn look ("canvas", "leather", "mesh"); its size is natural, never scaled.
 */
data class Container(
    val id: Id,
    val bag: Id,
    val kind: ContainerKind,
    val material: String,
    val argb: Int,
    val createdAt: Long,
    val trashedAt: Long? = null,
)

/**
 * Where an item sits in the bag (BAG-03): on [divider] at ([xMm], [yMm]) from the divider's
 * top-left, turned [rotDeg]; inside [container] when it is in a pouch or roll (one level, BAG-16).
 * Items keep their natural size, so a place has no scale.
 */
data class Place(val divider: Id, val xMm: Double, val yMm: Double, val rotDeg: Float = 0f, val container: Id? = null)

/**
 * One stroke, pen-down to pen-up (SAFE-03). Erasing splits its portions but keeps the mark, so
 * note membership and Keepsake category survive. [action] groups the marks and edits of one
 * undo step. Ordinary marks record no tool and no time (ENG-04).
 */
data class Mark(
    val id: Id,
    val action: Id,
    val style: Id,
    val annotation: Id? = null,
    val keepsake: Id? = null,
)

/**
 * The part of a mark on one surface (ADR 0006). [origin] is in surface millimetres; [points]
 * is the StrokeCodec encoding relative to it. [bounds] is in surface millimetres, padded for the
 * brush, and is what visible-region loading queries.
 */
class InkPortion(
    val id: Id,
    val mark: Id,
    val surface: Id,
    val origin: MmPoint,
    val bounds: MmRect,
    val points: ByteArray,
)

/**
 * A note (Section 6): a deliberate group of marks on one bound scroll with exactly one margin
 * section. [start] is the encoded TextLocator where its text starts, used to order sections
 * (MARGIN-11); null until the first mark sets it.
 */
data class Annotation(
    val id: Id,
    val book: Id,
    val scroll: Id,
    val section: Id,
    val start: String?,
    val argb: Int,
    val createdAt: Long,
    val trashedAt: Long? = null,
)

/**
 * The words of a pasted text clipping: [content] is the text with its styles, [look] the choices
 * it was set with and [layout] its frozen layout (ENG-16), which alone decides how it is drawn.
 * Never changed: rewrapping or rewording an unfinished clipping (PASTE-02) stores a new one and
 * points the clipping at it, so undo still finds the old. Copies of a clipping share it. [book]
 * is the notebook it belongs to, and it goes when that notebook is disposed of.
 */
class PastedText(val id: Id, val book: Id, val content: ByteArray, val layout: ByteArray, val look: String)

/**
 * The lines of a finished scripture clipping exactly as they were set (ENG-01, ENG-16): [layout]
 * alone decides where its words stand, so writing on them stays on them whatever later versions
 * make of fonts and line breaks. Never changed. [book] is the book the clipping lies in.
 */
class PrintedClip(val id: Id, val book: Id, val layout: ByteArray)

/**
 * A scripture clipping placed on a surface (CLIP-01, XREF-05). [surface] is its own surface of
 * kind SCRIPTURE_CLIPPING (so it can take handwriting later, CLIP-05, CLIP-07); its parent is the
 * surface it lies on (a Bible scroll, a margin section, later a notebook page) and its size is
 * the clipping's width and typeset height. [sourceBook] is the Bible copy whose text and style it
 * shows (XREF-06); [bookCode] and the chapter and verse numbers say which verses (CLIP-06: within
 * one book). [xMm], [yMm] are its top-left on the parent; [rotDeg] (about its top-left) and
 * [scale] come from moving it (OBJECT-09). While it is loose it is typeset from
 * the source Bible at the surface's width, so a clipping rewraps only by changing that width,
 * which stops once it is finished (CLIP-07, CLIP-14): from then on it shows the lines kept in
 * [printed]. [taped] pins it to its paper (CLIP-05). The
 * surface's book is the book it lies in (a Bible or a notebook), so a backlink
 * knows where to go (CLIP-08).
 *
 * A pasted text clipping (PASTE-01) is the same thing with [pasted] set to its [PastedText] and a
 * surface of kind TEXT_CLIPPING: it lies, moves, takes ink and is saved like any clipping, but it
 * is not scripture (PASTE-05). Its [sourceBook] is the notebook itself and its verses are 0, so no
 * Bible ever links to it. Make one with [ofPasted].
 *
 * Both kinds land [unfinished] (PASTE-02, CLIP-14): a loose piece whose width, words or verses can
 * still change, and which takes no ink. Finishing it is one undoable step, after which only its
 * place, scale, turn, look and tape change.
 */
data class ScriptureClip(
    override val surface: Surface,
    val sourceBook: Id,
    val bookCode: String,
    val fromChapter: Int,
    val fromVerse: Int,
    val toChapter: Int,
    val toVerse: Int,
    override val xMm: Double,
    override val yMm: Double,
    override val rotDeg: Float = 0f,
    override val scale: Float = 1f,
    override val trashedAt: Long? = null,
    override val taped: Boolean = false,
    val pasted: Id? = null,
    /** Its shape, edge and frame (OBJECT-17: rectangle or rounded corners); plain is the scissor-cut scrap. */
    val look: ObjectLook = ObjectLook(),
    val unfinished: Boolean = false,
    /** Its [PrintedClip], from when it is finished. Pasted text keeps its lines in [pasted]. */
    val printed: Id? = null,
) : Placed {
    init {
        val kind = if (pasted != null) SurfaceKind.TEXT_CLIPPING else SurfaceKind.SCRIPTURE_CLIPPING
        require(surface.kind == kind && surface.parent != null) { "a clipping is a $kind surface on a parent" }
        require(printed == null || !unfinished) { "a loose clipping's lines can still change" }
        require(toChapter > fromChapter || (toChapter == fromChapter && toVerse >= fromVerse)) { "a clipping's range runs forwards" }
    }
    override fun placedAt(xMm: Double, yMm: Double, rotDeg: Float, scale: Float) = copy(xMm = xMm, yMm = yMm, rotDeg = rotDeg, scale = scale)
    override fun withSurface(surface: Surface) = copy(surface = surface)

    /** What it says, apart from how wide it is set: whatever is typeset for a clipping is kept by this. */
    val words: Any get() = pasted ?: listOf(sourceBook, bookCode, fromChapter, fromVerse, toChapter, toVerse)

    /** The same clipping looking like [look]: only its outline changes, never its words or ink (OBJECT-20). */
    fun looking(look: ObjectLook) = look.roundWords().let { l -> copy(look = l, surface = surface.copy(outline = surface.size?.let { ObjectShape.outline(it, l) })) }
    /** The same clipping at another size (its text was set again), still in its shape and frame. */
    fun sized(size: MmSize) = copy(surface = surface.copy(size = size)).looking(look)

    companion object {
        /** A pasted text clipping showing [text], lying on [surface]'s parent (PASTE-01). */
        fun ofPasted(surface: Surface, text: Id, xMm: Double, yMm: Double) =
            ScriptureClip(surface, surface.book, "", 0, 0, 0, 0, xMm, yMm, pasted = text)

        /** Clippings lowest in the stack first (see [Placed.STACK]). */
        val STACK: Comparator<ScriptureClip> = Comparator { a, b -> Placed.STACK.compare(a, b) }
        fun stackKeyOf(v: Long): String = Placed.stackKeyOf(v)
        fun stackValue(key: String): Long = Placed.stackValue(key)
    }
}

/**
 * A heading area on a notebook page (NOTE-06, NOTE-07): a placed rectangle whose title is
 * whatever is handwritten inside it (NOTE-09: no typed titles, no OCR). [surface] is its own
 * surface of kind HEADING, so the title ink belongs to it and moves with it (OBJECT-01); its
 * parent is the page and its size is the area. [level] is 1, 2 or 3 (H1 to H3). [xMm], [yMm]
 * are its top-left on the page.
 */
data class Heading(
    val surface: Surface,
    val level: Int,
    val xMm: Double,
    val yMm: Double,
    val trashedAt: Long? = null,
) {
    init {
        require(surface.kind == SurfaceKind.HEADING && surface.parent != null && surface.size != null) { "a heading is a sized HEADING surface on a page" }
        require(level in 1..3) { "heading levels are 1 to 3" }
    }
    val id get() = surface.id
    val page get() = surface.parent!!
    val widthMm get() = surface.size!!.width
    val heightMm get() = surface.size!!.height
    /** The area on its page. */
    val rect get() = MmRect(xMm, yMm, xMm + widthMm, yMm + heightMm)

    /** The same heading moved to ([x], [y]) on its page and sized [w] by [h]. */
    fun placed(x: Double, y: Double, w: Double, h: Double) = copy(surface = surface.copy(size = MmSize(w, h)), xMm = x, yMm = y)
}
