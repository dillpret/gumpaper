package app.gumpaper.core

import kotlin.math.roundToInt

/**
 * Raw input samples of one ink portion, relative to the portion's origin (ADR 0005, ADR 0008).
 * [pressure] is 0..1. [timeMs] is milliseconds since the first sample; it is optional because
 * ordinary strokes need no time (ENG-04) and brushes are rebuilt from geometry and pressure.
 */
class StrokePoints(
    val xs: FloatArray,
    val ys: FloatArray,
    val pressure: FloatArray?,
    val timeMs: IntArray?,
) {
    val size get() = xs.size

    init {
        require(xs.size == ys.size) { "x and y counts differ" }
        require(pressure == null || pressure.size == xs.size) { "pressure count differs" }
        require(timeMs == null || timeMs.size == xs.size) { "time count differs" }
    }

    /** Bounds of the sample centres in portion-local millimetres; callers pad by brush size. */
    fun bounds(): MmRect {
        if (size == 0) return MmRect.EMPTY
        var a = Float.MAX_VALUE; var b = Float.MAX_VALUE; var c = -Float.MAX_VALUE; var d = -Float.MAX_VALUE
        for (i in 0 until size) {
            if (xs[i] < a) a = xs[i]; if (xs[i] > c) c = xs[i]
            if (ys[i] < b) b = ys[i]; if (ys[i] > d) d = ys[i]
        }
        return MmRect(a.toDouble(), b.toDouble(), c.toDouble(), d.toDouble())
    }
}

/**
 * GumPaper's own durable stroke encoding (proposed ADR 0022). Stored ink must outlive any
 * library, and Jetpack Ink is still alpha, so its codec is not used for storage.
 *
 * Format 1:
 * - byte: format version (1)
 * - byte: flags (bit 0 pressure present, bit 1 time present)
 * - varint: sample count
 * - per sample: zigzag varint delta of x and of y in 0.01 mm steps; if pressure, zigzag varint
 *   delta of pressure in 1/1023 steps; if time, varint delta of milliseconds (never negative).
 *
 * Deltas are taken between quantised values, so rounding never accumulates drift.
 * Never change format 1: add a new version and keep decoding the old one.
 */
object StrokeCodec {
    const val FORMAT = 1
    /** Quantisation step in millimetres. */
    const val STEP_MM = 0.01f
    private const val PRESSURE_STEPS = 1023

    fun encode(p: StrokePoints): ByteArray {
        val out = ByteSink(8 + p.size * 5)
        out.byte(FORMAT)
        out.byte((if (p.pressure != null) 1 else 0) or (if (p.timeMs != null) 2 else 0))
        out.varint(p.size.toLong())
        var px = 0; var py = 0; var pp = 0; var pt = 0
        for (i in 0 until p.size) {
            val qx = q(p.xs[i]); val qy = q(p.ys[i])
            out.zigzag(qx - px); out.zigzag(qy - py); px = qx; py = qy
            p.pressure?.let {
                val qp = (it[i].coerceIn(0f, 1f) * PRESSURE_STEPS).roundToInt()
                out.zigzag(qp - pp); pp = qp
            }
            p.timeMs?.let {
                val t = maxOf(it[i], pt)
                out.varint((t - pt).toLong()); pt = t
            }
        }
        return out.toByteArray()
    }

    fun decode(bytes: ByteArray): StrokePoints {
        val src = ByteSource(bytes)
        val version = src.byte()
        require(version == FORMAT) { "unknown stroke format $version" }
        val flags = src.byte()
        val n = src.varint().toInt()
        require(n >= 0 && n <= bytes.size) { "corrupt sample count" }
        val xs = FloatArray(n); val ys = FloatArray(n)
        val ps = if (flags and 1 != 0) FloatArray(n) else null
        val ts = if (flags and 2 != 0) IntArray(n) else null
        var qx = 0; var qy = 0; var qp = 0; var t = 0
        for (i in 0 until n) {
            qx += src.zigzag(); qy += src.zigzag()
            xs[i] = qx * STEP_MM; ys[i] = qy * STEP_MM
            if (ps != null) { qp += src.zigzag(); ps[i] = qp.toFloat() / PRESSURE_STEPS }
            if (ts != null) { t += src.varint().toInt(); ts[i] = t }
        }
        require(src.atEnd) { "trailing bytes in stroke" }
        return StrokePoints(xs, ys, ps, ts)
    }

    private fun q(mm: Float): Int = (mm / STEP_MM).roundToInt()
}

internal class ByteSink(capacity: Int) {
    private var buf = ByteArray(maxOf(16, capacity))
    private var n = 0

    fun byte(v: Int) {
        if (n == buf.size) buf = buf.copyOf(buf.size * 2)
        buf[n++] = v.toByte()
    }

    fun varint(v: Long) {
        require(v >= 0) { "varint must not be negative" }
        var x = v
        while (x >= 0x80) { byte(((x and 0x7F) or 0x80).toInt()); x = x ushr 7 }
        byte(x.toInt())
    }

    fun zigzag(v: Int) = varint(((v shl 1) xor (v shr 31)).toLong() and 0xFFFF_FFFFL)

    fun toByteArray(): ByteArray = buf.copyOf(n)
}

internal class ByteSource(private val buf: ByteArray) {
    private var i = 0
    val atEnd get() = i == buf.size

    fun byte(): Int {
        require(i < buf.size) { "stroke data ends early" }
        return buf[i++].toInt() and 0xFF
    }

    fun varint(): Long {
        var shift = 0
        var result = 0L
        while (true) {
            val b = byte()
            result = result or ((b and 0x7F).toLong() shl shift)
            if (b and 0x80 == 0) return result
            shift += 7
            require(shift < 64) { "varint too long" }
        }
    }

    fun zigzag(): Int {
        val u = varint().toInt()
        return (u ushr 1) xor -(u and 1)
    }
}
