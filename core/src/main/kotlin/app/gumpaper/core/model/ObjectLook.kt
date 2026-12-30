package app.gumpaper.core.model

import app.gumpaper.core.Id
import app.gumpaper.core.MmRect
import app.gumpaper.core.MmSize

/** The shapes a photo, scrap or clipping can be cut to (OBJECT-17). */
enum class CutShape(override val code: String) : Coded {
    RECT("rect"), ROUNDED("rounded"), OVAL("oval"),
    /** Traced with the stylus, or round a picture's own see-through edge: [ObjectLook.cut]. */
    FREE("free"),
}

/** How the edge is cut, chosen apart from the shape (OBJECT-18). */
enum class CutEdge(override val code: String) : Coded {
    STRAIGHT("straight"), TORN("torn"), DECKLED("deckled"), SCALLOPED("scalloped"), PINKED("pinked"),
    /** Pulled out of a ring-bound notebook: ripped punch holes down the left side ([NotebookEdge]). */
    NOTEBOOK("notebook"),
}

/** What surrounds the picture (OBJECT-19). A frame belongs to its object and takes its ink. */
enum class FrameStyle(override val code: String) : Coded {
    NONE("none"), PRINT("print"), POLAROID("polaroid"), MAT("mat"),
}

/** Ruling printed on a sticky note or paper scrap (Section 9.2). */
enum class SheetRuling(override val code: String) : Coded { BLANK("blank"), LINES("lines"), GRID("grid"), DOTS("dots") }

/** Patterns printed on scraps and tape (Section 9.2): ink on the material, never see-through (OBJECT-23). */
enum class SheetPattern(override val code: String) : Coded {
    PLAIN("plain"), STRIPES("stripes"), DOTS("dots"), GINGHAM("gingham"), GRID("grid"), FLORAL("floral"),
    /** Tiled from [ObjectLook.picture]. */
    PICTURE("picture"),
}

/** What a placed thing is made of; each is a preset for how much shows through (OBJECT-24). */
enum class Material(
    override val code: String,
    /** How much of what is beneath gets through, how much that is blurred, and how dark a mark must be to show (OBJECT-22). */
    val seeThrough: Float, val cloud: Float, val cutOff: Float,
    /** Plastic tints what is beneath like coloured glass; paper scatters it towards its own colour (OBJECT-23). */
    val plastic: Boolean,
    /** How much of its own fibres or weave it starts with; null keeps the texture already set. */
    val grain: Float? = null,
) : Coded {
    PAPER("paper", 0f, 0f, 0f, false),
    VELLUM("vellum", 0.70f, 0.55f, 0f, false),
    CLEAR("clear", 0.90f, 0f, 0f, true, grain = 0f),
    FROSTED("frosted", 0.80f, 0.5f, 0f, true, grain = 0f),
    // What only tape is made of (Section 9.2).
    WASHI("washi", 0.55f, 0.08f, 0.16f, false, grain = 0.7f),
    MASKING("masking", 0.42f, 0.10f, 0.24f, false, grain = 0.6f),
    FABRIC("fabric", 0f, 0f, 0f, false, grain = 0.7f),
    VINYL("vinyl", 0f, 0f, 0f, true, grain = 0f),
}

/** How both ends of a strip of tape are cut (Section 9.2). */
enum class TapeEnd(override val code: String) : Coded {
    ROUND("round"),
    /** The little teeth of a tape dispenser. */
    JAGGED("jagged"),
    SQUARE("square"),
    SKEW("skew"),
}

/**
 * Everything about how one placed object looks (WU-26). It is copied whole into each placed
 * piece, so editing the pad or sticker it came from never changes it (TOOL-03, OBJECT-24).
 * Lengths are the object's own millimetres; [crop] and [cut] are in the whole picture's.
 */
data class ObjectLook(
    /** Content hash of the picture it shows (IMPORT-02), or null for plain paper. */
    val picture: String? = null,
    /** Name of a drawn sticker that ships with the app (SCRAP-02), or null. */
    val art: String? = null,
    /** The part of the whole picture that shows (OBJECT-20); null is all of it. */
    val crop: MmRect? = null,
    val shape: CutShape = CutShape.RECT,
    val cornerMm: Double = DEFAULT_CORNER_MM,
    /** The traced cut when [shape] is FREE. */
    val cut: Outline? = null,
    val edge: CutEdge = CutEdge.STRAIGHT,
    val frame: FrameStyle = FrameStyle.NONE,
    val frameMm: Double = 0.0,
    val frameArgb: Int = WHITE,
    val paperArgb: Int = WHITE,
    /** Paper texture strength, 0 (smooth) to 1. */
    val texture: Float = 0f,
    /** Crumpled once and smoothed out again: soft creases over the whole piece (OBJECT-31). */
    val crinkled: Boolean = false,
    val ruling: SheetRuling = SheetRuling.BLANK,
    val rulingMm: Double = 7.0,
    val pattern: SheetPattern = SheetPattern.PLAIN,
    val patternArgb: Int = 0xFF9FB4C7.toInt(),
    /** How far the pattern goes before it repeats. */
    val patternMm: Double = 8.0,
    val material: Material = Material.PAPER,
    val seeThrough: Float = material.seeThrough,
    val cloud: Float = material.cloud,
    val cutOff: Float = material.cutOff,
    val finish: Finish = Finish.MATTE,
    /** A sticker's optional white die-cut border (Section 9.2); 0 is none. */
    val borderMm: Double = 0.0,
    /** Makes each torn or deckled edge its own, and the same every time it is drawn. */
    val seed: Int = 0,
    /** Set on tape only: how a strip's ends are cut. It then takes no other shape, edge or frame. */
    val tapeEnd: TapeEnd? = null,
    /**
     * Set on lettering only (LETTER-04): the id of its words and their stored layout. It has no
     * paper, takes no ink and covers only its letters.
     */
    val letters: Id? = null,
) {
    init {
        require(shape != CutShape.FREE || cut != null) { "a freehand shape has its cut" }
        require(frameMm >= 0 && borderMm >= 0 && cornerMm >= 0 && rulingMm > 0 && patternMm > 0)
        require(seeThrough in 0f..1f && cloud in 0f..1f && cutOff in 0f..1f && texture in 0f..1f)
    }

    /** The same cut and frame on the paper [p] is made of (PASTE-02). */
    fun onPaper(p: ObjectLook) = copy(paperArgb = p.paperArgb, texture = p.texture, crinkled = p.crinkled, ruling = p.ruling, rulingMm = p.rulingMm,
        pattern = p.pattern, patternArgb = p.patternArgb, patternMm = p.patternMm, seed = p.seed)

    /**
     * This look round printed words (OBJECT-18): an edge that bites into the paper is cut a little
     * further out, so it never takes a verse number or the reference with it.
     */
    fun roundWords() = copy(borderMm = if (frame != FrameStyle.NONE && frameMm > 0) 0.0 else when (edge) {
        CutEdge.STRAIGHT -> 0.0
        CutEdge.DECKLED -> 0.6
        CutEdge.PINKED -> 0.8
        CutEdge.SCALLOPED -> 1.2
        CutEdge.TORN -> 1.8
        CutEdge.NOTEBOOK -> 3.6
    })

    /** Whether [borderMm] is room for a notebook edge's holes beside words, so it is on that side only. */
    internal val holesBesideWords: Boolean get() = edge == CutEdge.NOTEBOOK && borderMm > 0 && shape != CutShape.FREE && picture == null && art == null

    val opaque: Boolean get() = seeThrough <= 0.004f

    /** The picture it shows as itself, rather than one its paper is only patterned with. */
    val shownPicture: String? get() = picture.takeIf { pattern != SheetPattern.PICTURE }

    /** Made of [m], with that material's preset see-through values (OBJECT-24). */
    fun madeOf(m: Material) = copy(material = m, seeThrough = m.seeThrough, cloud = m.cloud, cutOff = m.cutOff, texture = m.grain ?: texture)

    /** The same look on a sheet [k] times as large: what is measured on its picture grows with it. */
    fun onSheet(k: Double) = if (k == 1.0) this else copy(
        crop = crop?.let { MmRect(it.minX * k, it.minY * k, it.maxX * k, it.maxY * k) },
        cut = cut?.let { c -> Outline(c.rings.map { r -> DoubleArray(r.size) { r[it] * k } }) },
    )

    companion object {
        const val WHITE = 0xFFFDFCF8.toInt()
        const val DEFAULT_CORNER_MM = 4.0
        const val PRINT_MM = 3.0
        const val POLAROID_MM = 5.0
        const val MAT_MM = 9.0
        /** The Polaroid's bottom strip, as a multiple of its side width (room for a caption, OBJECT-19). */
        const val POLAROID_FOOT = 3.4
    }
}

/**
 * What a sticky pad, a paper pad or a sticker in the bag gives: pieces that look like [look], cut
 * from a sheet of [size] (Section 9.2). Placed pieces copy it, so editing it changes only new ones.
 */
data class Sheet(val look: ObjectLook, val size: MmSize) : ToolLook {
    init { require(size.width in MIN_MM..MAX_MM && size.height in MIN_MM..MAX_MM) { "a sheet is $MIN_MM mm to $MAX_MM mm a side" } }
    /** The same piece made [k] times as large. */
    fun times(k: Double) = Sheet(look.onSheet(k), MmSize(size.width * k, size.height * k))

    companion object { const val MIN_MM = 5.0; const val MAX_MM = 400.0 }
}
