package app.gumpaper.core.bag

import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import java.io.DataInputStream
import java.io.DataOutputStream
import kotlin.math.hypot

/**
 * A drawn label (TOOL-05, BAG-02, BAG-17): handwriting on a divider tab, a tool's name strip or
 * the satchel flap. Never typed text. Points are in label millimetres on a [W] by [H] strip; the
 * thing that wears the label scales the strip to fit. Erasable stroke by stroke.
 */
class LabelInk(val strokes: List<Stroke>) {
    /** One pen line: [xy] holds x, y pairs in label millimetres. */
    class Stroke(val argb: Int, val widthMm: Float, val xy: FloatArray) {
        init { require(xy.size >= 2 && xy.size % 2 == 0) { "points come in x, y pairs" } }
        val points get() = xy.size / 2
    }

    val isEmpty get() = strokes.isEmpty()

    fun plus(s: Stroke) = LabelInk(strokes + s)

    /** The label without every stroke passing within [radiusMm] of ([x], [y]). */
    fun erase(x: Float, y: Float, radiusMm: Float): LabelInk = LabelInk(strokes.filterNot { s -> touches(s, x, y, radiusMm) })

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
            o.writeInt(strokes.size)
            for (s in strokes) {
                o.writeInt(s.argb); o.writeFloat(s.widthMm); o.writeInt(s.points)
                // Hundredths of a millimetre are finer than any hand on a 60 mm strip.
                for (v in s.xy) o.writeShort((v * 100f).toInt().coerceIn(Short.MIN_VALUE.toInt(), Short.MAX_VALUE.toInt()))
            }
        }
        return out.toByteArray()
    }

    companion object {
        const val FORMAT = 1
        /** The writing strip, in millimetres: about three to one, like a tab or a name tape. */
        const val W = 60f
        const val H = 20f
        val EMPTY = LabelInk(emptyList())

        fun decode(b: ByteArray?): LabelInk {
            if (b == null || b.isEmpty()) return EMPTY
            return DataInputStream(ByteArrayInputStream(b)).use { i ->
                val format = i.readUnsignedByte()
                require(format == FORMAT) { "unknown label format $format" }
                LabelInk(List(i.readInt()) {
                    val argb = i.readInt(); val w = i.readFloat(); val n = i.readInt()
                    Stroke(argb, w, FloatArray(n * 2) { i.readShort() / 100f })
                })
            }
        }
    }
}
