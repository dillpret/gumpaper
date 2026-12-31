package app.gumpaper.core.bag

import app.gumpaper.core.Id
import app.gumpaper.core.MmPoint
import app.gumpaper.core.StrokeCodec
import app.gumpaper.core.StrokePoints
import app.gumpaper.core.ink.PortionSource
import app.gumpaper.core.model.InkPortion

/**
 * Bag ink as ink portions, so the bag's Decorate mode erases with the very same [EraseSession]
 * as Bible pages and margin sections (owner 2026-12-20: writing on the Bible, margin and bag
 * should work the same; the eraser rubbed out whole strokes on the bag but cut them on a page).
 *
 * Bag ink stays stored as [LabelInk] (object ink in the wearer's millimetres): one portion per
 * stroke on surface [owner]; each portion's mark is its stroke's id here, so pieces left by the
 * eraser keep their stroke's colour, width and tool look when turned back into strokes.
 */
class BagInkPortions(val owner: Id, val ink: LabelInk) {
    private val byMark = HashMap<Id, LabelInk.Stroke>()
    /** Pieces as strokes: one the eraser leaves alone stays the same stroke, so it isn't shaped again for every frame. */
    private val cut = HashMap<Id, LabelInk.Stroke?>()
    val portions: List<InkPortion> = ink.strokes.mapIndexed { i, s ->
        val id = Id.of(owner.hi xor SALT, owner.lo + i + 1)
        byMark[id] = s
        val x0 = s.xy[0]; val y0 = s.xy[1]
        val n = s.points
        val pts = StrokePoints(FloatArray(n) { s.xy[it * 2] - x0 }, FloatArray(n) { s.xy[it * 2 + 1] - y0 }, s.pressure, s.timeMs)
        InkPortion(id, id, owner, MmPoint(x0.toDouble(), y0.toDouble()), pts.bounds().offset(x0.toDouble(), y0.toDouble()).outset(s.widthMm.toDouble()), StrokeCodec.encode(pts))
    }

    /** The stroke a portion (or a piece of one) came from. */
    fun strokeOf(p: InkPortion): LabelInk.Stroke? = byMark[p.mark]

    /** Half the widest line a portion draws, for the eraser's reach. */
    fun halfWidth(p: InkPortion): Double = ((strokeOf(p)?.widthMm ?: 1f) * 0.75).toDouble()

    val source = PortionSource { s, r -> if (s != owner) emptyList() else portions.filter { it.bounds.intersects(r) } }

    /** The ink with [removed] portions gone and [added] pieces in their place. */
    fun replaced(removed: Collection<InkPortion>, added: Collection<InkPortion>): LabelInk {
        // Asked every frame while the eraser is down, so a line costs a look at its place and no more.
        val gone = BooleanArray(portions.size)
        for (p in removed) { val i = (p.id.lo - owner.lo - 1).toInt(); if (portions.getOrNull(i)?.id == p.id) gone[i] = true }
        val left = ArrayList<LabelInk.Stroke>(portions.size + added.size)
        for (i in gone.indices) if (!gone[i]) left += ink.strokes[i]
        for (p in added) cut.getOrPut(p.id) { strokeOf(p)?.let { toStroke(p, it) } }?.let { left += it }
        return LabelInk(left, LabelInk.Space.OBJECT)
    }

    companion object {
        private const val SALT = 0x6261_6749_6E6BL

        /** Portion [p] as a bag stroke drawn like [like]; null when it has no points. */
        fun toStroke(p: InkPortion, like: LabelInk.Stroke): LabelInk.Stroke? {
            val pts = StrokeCodec.decode(p.points)
            if (pts.size < 1) return null
            val ox = p.origin.x.toFloat(); val oy = p.origin.y.toFloat()
            val xy = FloatArray(pts.size * 2) { i -> if (i % 2 == 0) pts.xs[i / 2] + ox else pts.ys[i / 2] + oy }
            return LabelInk.Stroke(like.argb, like.widthMm, xy, like.style, if (like.pressure != null) pts.pressure else null, if (like.timeMs != null) pts.timeMs else null, like.keepsake)
        }
    }
}
