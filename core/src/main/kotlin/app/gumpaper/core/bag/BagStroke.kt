package app.gumpaper.core.bag

import app.gumpaper.core.Id
import app.gumpaper.core.MmPoint
import app.gumpaper.core.StrokeCodec
import app.gumpaper.core.StrokePoints

/** What a stroke on the bag is written on: a part of the bag, or a [thing] laid on it, such as a sticker. */
data class InkOn(val wearer: Id, val thing: Id? = null)

/**
 * One stroke on the bag as it is kept and as undo remembers it (TOOL-05, BAG-17): the same
 * [points] as a page's ink (StrokeCodec), from [origin] in the millimetres of what it is on.
 * [order] is its place among the strokes there, lowest first; one that undo brings back is where it was.
 */
class BagStroke(
    val id: Id, val order: Long, val argb: Int, val widthMm: Float, val style: Id?, val keepsake: Id?,
    val origin: MmPoint, val points: ByteArray,
) {
    /** To draw: made once, so whatever is worked out from it stays good while the stroke does. */
    val stroke: LabelInk.Stroke by lazy {
        val p = StrokeCodec.decode(points)
        val xy = FloatArray(p.size * 2) { i -> if (i % 2 == 0) (origin.x + p.xs[i / 2]).toFloat() else (origin.y + p.ys[i / 2]).toFloat() }
        LabelInk.Stroke(argb, widthMm, xy, style, p.pressure, p.timeMs, keepsake, id)
    }

    companion object {
        fun of(s: LabelInk.Stroke, order: Long): BagStroke {
            val x0 = s.xy[0]; val y0 = s.xy[1]
            val points = StrokePoints(FloatArray(s.points) { s.xy[it * 2] - x0 }, FloatArray(s.points) { s.xy[it * 2 + 1] - y0 }, s.pressure, s.timeMs)
            return BagStroke(s.id, order, s.argb, s.widthMm, s.style, s.keepsake, MmPoint(x0.toDouble(), y0.toDouble()), StrokeCodec.encode(points))
        }
    }
}
