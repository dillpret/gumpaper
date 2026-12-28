package app.gumpaper.core.bag

import app.gumpaper.core.Id
import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import java.io.DataInputStream
import java.io.DataOutputStream
import kotlin.math.hypot

/**
 * Ink on the bag (TOOL-05, BAG-02, BAG-17): handwriting and drawings on a divider tab or face, a
 * tool's name tape, a book cover or the satchel flap. Never typed text. Erasable stroke by stroke.
 *
 * Two coordinate spaces: [Space.STRIP] labels (written in the old pop-up pad) are in millimetres
 * on a [W] by [H] strip that the wearer scales to fit; [Space.OBJECT] ink is written straight on
 * the thing, in its own millimetres at actual size (owner, 2026-12-19: use stationery on the bag
 * the same way as on a page). Object ink can carry the tool's look ([Stroke.style]) and the
 * pen's pressure and timing, so it draws with the real brush.
 */
class LabelInk(val strokes: List<Stroke>, val space: Space = Space.STRIP) {
    enum class Space(val code: Int) { STRIP(0), OBJECT(1) }

    /**
     * One line: [xy] holds x, y pairs in the label's millimetres. [style] is the interned look of
     * the tool that drew it (null: a plain round line in [argb]); [pressure] (0 to 1) and [timeMs]
     * (from the stroke's start), when present, have one value per point. [keepsake] is the Keepsake
     * that drew it on a book cover (TAG-14); ink elsewhere on the bag never carries one (TAG-15).
     */
    class Stroke(val argb: Int, val widthMm: Float, val xy: FloatArray, val style: Id? = null,
                 val pressure: FloatArray? = null, val timeMs: IntArray? = null, val keepsake: Id? = null) {
        init {
            require(xy.size >= 2 && xy.size % 2 == 0) { "points come in x, y pairs" }
            require(pressure == null || pressure.size == xy.size / 2) { "one pressure per point" }
            require(timeMs == null || timeMs.size == xy.size / 2) { "one time per point" }
        }
        val points get() = xy.size / 2
    }

    /** Nothing to draw and nothing worn: an object label with no strokes is still a blank name tape. */
    val isEmpty get() = strokes.isEmpty() && space == Space.STRIP
    val hasInk get() = strokes.isNotEmpty()

    fun plus(s: Stroke) = LabelInk(strokes + s, space)

    /** The label without every stroke passing within [radiusMm] of ([x], [y]). */
    fun erase(x: Float, y: Float, radiusMm: Float): LabelInk = LabelInk(strokes.filterNot { s -> touches(s, x, y, radiusMm) }, space)

    /**
     * This label as object ink: a strip label is fitted, keeping its proportions, into the box
     * ([left], [top], [right], [bottom]) of the wearer's millimetres where it used to be drawn;
     * [turned] runs it up the box's length, as on a tool's name tape. Object ink is returned as is.
     */
    fun toObject(left: Float, top: Float, right: Float, bottom: Float, turned: Boolean = false): LabelInk {
        if (space == Space.OBJECT) return this
        val cx = (left + right) / 2; val cy = (top + bottom) / 2
        val along = if (turned) bottom - top else right - left
        val across = if (turned) right - left else bottom - top
        val k = minOf(along / W, across / H)
        return LabelInk(strokes.map { st ->
            val xy = FloatArray(st.xy.size)
            for (i in 0 until st.points) {
                val u = (st.xy[i * 2] - W / 2) * k; val v = (st.xy[i * 2 + 1] - H / 2) * k
                if (turned) { xy[i * 2] = cx + v; xy[i * 2 + 1] = cy - u } else { xy[i * 2] = cx + u; xy[i * 2 + 1] = cy + v }
            }
            Stroke(st.argb, st.widthMm * k, xy, st.style, st.pressure, st.timeMs, st.keepsake)
        }, Space.OBJECT)
    }

    private fun touches(s: Stroke, x: Float, y: Float, r: Float): Boolean {
        val reach = r + s.widthMm / 2
        if (s.points == 1) return hypot(s.xy[0] - x, s.xy[1] - y) <= reach
        for (i in 0 until s.points - 1) {
            val ax = s.xy[i * 2]; val ay = s.xy[i * 2 + 1]; val bx = s.xy[i * 2 + 2]; val by = s.xy[i * 2 + 3]
            val dx = bx - ax; val dy = by - ay
            val len2 = dx * dx + dy * dy
            val t = if (len2 == 0f) 0f else (((x - ax) * dx + (y - ay) * dy) / len2).coerceIn(0f, 1f)
            if (hypot(ax + dx * t - x, ay + dy * t - y) <= reach) return true
        }
        return false
    }

    fun encode(): ByteArray {
        val out = ByteArrayOutputStream()
        DataOutputStream(out).use { o ->
            o.writeByte(FORMAT)
            o.writeByte(space.code)
            o.writeInt(strokes.size)
            for (s in strokes) {
                o.writeInt(s.argb); o.writeFloat(s.widthMm)
                o.writeByte((if (s.style != null) 1 else 0) or (if (s.pressure != null) 2 else 0) or (if (s.timeMs != null) 4 else 0) or (if (s.keepsake != null) 8 else 0))
                s.style?.let { o.writeLong(it.hi); o.writeLong(it.lo) }
                s.keepsake?.let { o.writeLong(it.hi); o.writeLong(it.lo) }
                o.writeInt(s.points)
                // Hundredths of a millimetre are finer than any hand.
                for (v in s.xy) o.writeShort((v * 100f).toInt().coerceIn(Short.MIN_VALUE.toInt(), Short.MAX_VALUE.toInt()))
                s.pressure?.forEach { o.writeByte((it.coerceIn(0f, 1f) * 255f).toInt()) }
                s.timeMs?.forEach { o.writeInt(it) }
            }
        }
        return out.toByteArray()
    }

    companion object {
        /** Format 1: strip labels with plain strokes. Format 2 adds the space, tool looks, pressure and timing. Format 3 adds a stroke's Keepsake. */
        const val FORMAT = 3
        /** The writing strip, in millimetres: about three to one, like a tab or a name tape. */
        const val W = 60f
        const val H = 20f
        val EMPTY = LabelInk(emptyList())
        /** A blank object label: an empty name tape, or a tab or face whose ink was all rubbed out. */
        val BLANK = LabelInk(emptyList(), Space.OBJECT)

        fun decode(b: ByteArray?): LabelInk {
            if (b == null || b.isEmpty()) return EMPTY
            return DataInputStream(ByteArrayInputStream(b)).use { i ->
                when (val format = i.readUnsignedByte()) {
                    1 -> LabelInk(List(i.readInt()) {
                        val argb = i.readInt(); val w = i.readFloat(); val n = i.readInt()
                        Stroke(argb, w, FloatArray(n * 2) { i.readShort() / 100f })
                    })
                    2, 3 -> {
                        val space = i.readUnsignedByte().let { c -> Space.entries.first { it.code == c } }
                        LabelInk(List(i.readInt()) {
                            val argb = i.readInt(); val w = i.readFloat(); val flags = i.readUnsignedByte()
                            val style = if (flags and 1 != 0) Id.of(i.readLong(), i.readLong()) else null
                            val keepsake = if (flags and 8 != 0) Id.of(i.readLong(), i.readLong()) else null
                            val n = i.readInt()
                            val xy = FloatArray(n * 2) { i.readShort() / 100f }
                            val p = if (flags and 2 != 0) FloatArray(n) { i.readUnsignedByte() / 255f } else null
                            val t = if (flags and 4 != 0) IntArray(n) { i.readInt() } else null
                            Stroke(argb, w, xy, style, p, t, keepsake)
                        }, space)
                    }
                    else -> throw IllegalArgumentException("unknown label format $format")
                }
            }
        }
    }
}
