package app.gumpaper.core.model

import app.gumpaper.core.Id
import app.gumpaper.core.MmRect
import app.gumpaper.core.ink.Placement2D

/**
 * Anything laid on a surface that a finger can hold, move, turn and scale (OBJECT-09): scripture
 * clippings, photos, stickers, sticky notes, paper scraps, and later tape. It is a [surface] of
 * its own (so it can take ink, OBJECT-01) lying on its parent surface at ([xMm], [yMm]), turned
 * [rotDeg] about that point and scaled by [scale]. Ink on it is stored in its own millimetres,
 * so moving, turning or scaling it never rewrites ink.
 *
 * Gestures, stacking, drawing into page tiles and export all work on this interface, so a new
 * kind of object behaves like the others from the start.
 */
interface Placed {
    val surface: Surface
    val xMm: Double
    val yMm: Double
    val rotDeg: Float
    val scale: Float
    /** Set once it was taken off: undo brings it back with its ink, and so does the wastebasket if it is [worthKeeping] (SAFE-08). */
    val trashedAt: Long?
    /** Fixed to its paper, so a finger no longer lifts it (OBJECT-10). */
    val taped: Boolean

    /** The same object at another place. */
    fun placedAt(xMm: Double = this.xMm, yMm: Double = this.yMm, rotDeg: Float = this.rotDeg, scale: Float = this.scale): Placed
    /** The same object with its surface changed (another parent, another place in the stack). */
    fun withSurface(surface: Surface): Placed

    val id: Id get() = surface.id
    /** The surface it lies on. */
    val parent: Id get() = surface.parent!!
    /** The book it lies in. */
    val book: Id get() = surface.book
    val widthMm: Double get() = surface.size?.width ?: 0.0
    val heightMm: Double get() = surface.size?.height ?: 0.0
    /** Where it lies on its parent: its own millimetres to the parent's (turned about its origin). */
    val placement: Placement2D get() = Placement2D(xMm, yMm, rotDeg.toDouble(), scale.toDouble())
    /** The box round everything of it that shows, in its own millimetres (a photo's frame may reach past its picture). */
    val visible: MmRect get() = surface.outline?.bounds ?: MmRect(0.0, 0.0, widthMm, heightMm)

    /** Whether its own point ([x], [y]) is on it, or within [slopMm] of its box. */
    fun holds(x: Double, y: Double, slopMm: Double = 0.0): Boolean {
        val b = visible
        if (x < b.minX - slopMm || x > b.maxX + slopMm || y < b.minY - slopMm || y > b.maxY + slopMm) return false
        return slopMm > 0.0 || surface.outline?.contains(x, y) ?: true
    }

    /** The four corners of its visible box on its parent, clockwise from the top left (it may be turned). */
    val corners: List<app.gumpaper.core.MmPoint> get() {
        val b = visible; val p = placement
        return listOf(p.toView(b.minX, b.minY), p.toView(b.maxX, b.minY), p.toView(b.maxX, b.maxY), p.toView(b.minX, b.maxY))
    }

    /** The upright box round it on its parent, with [marginMm] of its own millimetres to spare (shadows, tape). */
    fun area(marginMm: Double = 0.0): MmRect {
        val m = marginMm * scale
        val c = corners
        return MmRect(c.minOf { it.x } - m, c.minOf { it.y } - m, c.maxOf { it.x } + m, c.maxOf { it.y } + m)
    }

    /**
     * SAFE-08: whether it goes to the wastebasket when it is deleted, being something that means
     * something in itself or that has writing on it ([written]) or is a Keepsake's. A blank sticky
     * note or a plain strip of tape comes back only by Undo.
     */
    fun worthKeeping(written: Boolean): Boolean = when (surface.kind) {
        SurfaceKind.PHOTO, SurfaceKind.SCRIPTURE_CLIPPING, SurfaceKind.TEXT_CLIPPING, SurfaceKind.LETTERING -> true
        else -> written || (this as? PlacedObject)?.keepsake != null
    }

    /** The middle of what shows of it, on its parent. */
    val centre: app.gumpaper.core.MmPoint get() = visible.let { placement.toView((it.minX + it.maxX) / 2, (it.minY + it.maxY) / 2) }

    /**
     * Its place in the stack of things on its parent, lowest first (OBJECT-09): the surface's
     * order key once it was moved or sent to the back, else its creation time, so the last placed
     * or moved one lies on top.
     */
    val stackKey: String get() = surface.orderKey.ifEmpty { stackKeyOf(surface.createdAt) }

    companion object {
        private const val STACK_OFFSET = 1_000_000_000_000_000L
        /** A sortable stack key for [v] (a time in ms, or less for "beneath everything"). */
        fun stackKeyOf(v: Long): String = "%019d".format(v + STACK_OFFSET)
        /** The number a stack key stands for. */
        fun stackValue(key: String): Long = key.toLong() - STACK_OFFSET
        /** Lowest in the stack first. */
        val STACK: Comparator<Placed> = compareBy<Placed>({ it.stackKey }, { it.id.toString() })
    }
}

/**
 * A photo, sticker, sticky note or paper scrap lying on a page (WU-26). [surface] is its own
 * surface (kind PHOTO, STICKER, STICKY_NOTE or SCRAP); its size is the whole picture or sheet in
 * millimetres and its outline the shape that shows ([ObjectShape.outline] of its [look]), so a
 * crop hides ink but never moves it (OBJECT-20, OBJECT-21).
 */
data class PlacedObject(
    override val surface: Surface,
    val look: ObjectLook,
    override val xMm: Double,
    override val yMm: Double,
    override val rotDeg: Float = 0f,
    override val scale: Float = 1f,
    override val trashedAt: Long? = null,
    override val taped: Boolean = false,
    /** The Keepsake it came from (TAG-04), or null: a sticker, a strip of tape or a sticky note can be a use too. */
    val keepsake: Id? = null,
) : Placed {
    init {
        require(surface.kind in KINDS && surface.parent != null && surface.size != null) { "a placed object is a sized object surface on a parent" }
    }

    override fun placedAt(xMm: Double, yMm: Double, rotDeg: Float, scale: Float) = copy(xMm = xMm, yMm = yMm, rotDeg = rotDeg, scale = scale)
    override fun withSurface(surface: Surface) = copy(surface = surface)

    /** The same object looking like [look]: its outline follows, its ink and place stay (OBJECT-20). */
    fun looking(look: ObjectLook) = copy(look = look, surface = surface.copy(outline = ObjectShape.outline(surface.size!!, look)))

    /** Its words' id when it is lettering (LETTER-04), else null. */
    val letters: Id? get() = look.letters

    companion object {
        /** Tape is placed by its own rules (WU-27) but is the same kind of thing. */
        val KINDS = setOf(SurfaceKind.PHOTO, SurfaceKind.STICKER, SurfaceKind.STICKY_NOTE, SurfaceKind.SCRAP, SurfaceKind.TAPE, SurfaceKind.LETTERING)
    }
}
