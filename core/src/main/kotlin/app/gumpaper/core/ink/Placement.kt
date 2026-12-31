package app.gumpaper.core.ink

import app.gumpaper.core.Id
import app.gumpaper.core.MmPoint
import app.gumpaper.core.MmRect
import app.gumpaper.core.model.Outline
import kotlin.math.cos
import kotlin.math.sin

/**
 * A rigid transform with uniform scale from a surface's local millimetres to the view's
 * millimetres: rotate by [rotationDeg], scale by [scale], then translate by ([tx], [ty]).
 * Placed objects scale with their ink (OBJECT-09); paper and margin sections use identity
 * rotation and scale 1.
 */
data class Placement2D(val tx: Double, val ty: Double, val rotationDeg: Double = 0.0, val scale: Double = 1.0) {
    init { require(scale > 0) { "scale must be positive" } }

    private val rad get() = Math.toRadians(rotationDeg)
    private val c get() = cos(rad) * scale
    private val s get() = sin(rad) * scale

    fun toView(x: Double, y: Double) = MmPoint(tx + x * c - y * s, ty + x * s + y * c)

    fun toLocal(x: Double, y: Double): MmPoint {
        val dx = x - tx; val dy = y - ty
        val k = scale * scale
        return MmPoint((dx * c + dy * s) / k, (-dx * s + dy * c) / k)
    }

    /** The upright box round [r] once placed. */
    fun viewBox(r: MmRect): MmRect {
        val pts = listOf(toView(r.minX, r.minY), toView(r.maxX, r.minY), toView(r.maxX, r.maxY), toView(r.minX, r.maxY))
        return MmRect(pts.minOf { it.x }, pts.minOf { it.y }, pts.maxOf { it.x }, pts.maxOf { it.y })
    }

    /** Bounding box in local millimetres of a view-space rectangle. */
    fun viewRectToLocal(r: MmRect): MmRect {
        val pts = listOf(toLocal(r.minX, r.minY), toLocal(r.maxX, r.minY), toLocal(r.maxX, r.maxY), toLocal(r.minX, r.maxY))
        return MmRect(pts.minOf { it.x }, pts.minOf { it.y }, pts.maxOf { it.x }, pts.maxOf { it.y })
    }

    companion object {
        fun at(x: Double, y: Double) = Placement2D(x, y)
    }
}

/** Where on a surface ink may go, in local millimetres. */
fun interface Region {
    fun contains(x: Double, y: Double): Boolean

    /** Both regions at once, e.g. a surface's outline within the part of it on screen. */
    infix fun and(other: Region?): Region = if (other == null) this else Region { x, y -> contains(x, y) && other.contains(x, y) }

    companion object {
        val EVERYWHERE = Region { _, _ -> true }
        fun rect(r: MmRect) = Region { x, y -> r.contains(x, y) }
        /** A surface's shape (ENG-15): shaped objects take ink, and lose it to the eraser, only inside it. */
        fun outline(o: Outline) = Region { x, y -> o.contains(x, y) }
        /** [outer] minus every rectangle in [holes]: a margin section without its ruled line and clipping column (MARGIN-06). */
        fun rectMinus(outer: MmRect, holes: List<MmRect>) = Region { x, y -> outer.contains(x, y) && holes.none { it.contains(x, y) } }
    }
}

/** One surface as it currently sits in a view: which surface, where, and where it takes ink. */
class SurfacePlacement(val surface: Id, val placement: Placement2D, val writable: Region)

/**
 * The surfaces of one view, topmost first. The owner of a point is the topmost surface whose
 * writable region contains it (OBJECT-01); the same rule decides what the eraser can reach
 * (OBJECT-07): only the exposed surface.
 *
 * A covering object that is not writable at a point still covers it, so its [covers] region
 * stops ink and erasing from reaching what lies beneath.
 */
class SurfaceStack(
    private val topFirst: List<Layer>,
    /** The part of the view ink may go in at all, in view millimetres: a panel's stroke never runs on under the next one. */
    private val within: Region = Region.EVERYWHERE,
) {

    /** [covers] is the object's whole outline; [placed.writable] is where it takes ink. */
    class Layer(val placed: SurfacePlacement, val covers: Region = placed.writable)

    val layers: List<Layer> get() = topFirst

    /** The surface that owns view point (x, y), or null where nothing takes ink. */
    fun ownerAt(x: Double, y: Double): SurfacePlacement? {
        if (!within.contains(x, y)) return null
        for (layer in topFirst) {
            val p = layer.placed.placement.toLocal(x, y)
            if (layer.covers.contains(p.x, p.y)) return if (layer.placed.writable.contains(p.x, p.y)) layer.placed else null
        }
        return null
    }

    fun find(surface: Id): SurfacePlacement? = topFirst.firstOrNull { it.placed.surface == surface }?.placed
}
