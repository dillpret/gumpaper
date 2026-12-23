package app.gumpaper.core.model

import app.gumpaper.core.Id
import app.gumpaper.core.MmRect
import app.gumpaper.core.ink.Region
import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import java.io.DataInputStream
import java.io.DataOutputStream

/**
 * The shape of a writable surface in its own local millimetres (ENG-15, ADR 0025): one or more
 * closed rings, filled even-odd so a ring inside another is a hole. Curved edges (scallops, torn
 * paper, a rounded crop) are stored already flattened to points. Ink coordinates never depend on
 * the outline: changing it hides or reveals ink, it never moves or deletes any.
 *
 * Phase 1 surfaces are rectangles; a surface with no stored outline uses its size as one.
 */
class Outline(rings: List<DoubleArray>) {
    /** Each ring as x0, y0, x1, y1, ...; at least three points. */
    val rings: List<DoubleArray> = rings.map { it.copyOf() }

    init {
        require(this.rings.isNotEmpty()) { "an outline needs a ring" }
        require(this.rings.all { it.size >= 6 && it.size % 2 == 0 }) { "each ring needs at least three points" }
    }

    val bounds: MmRect by lazy {
        var minX = Double.MAX_VALUE; var minY = Double.MAX_VALUE; var maxX = -Double.MAX_VALUE; var maxY = -Double.MAX_VALUE
        for (r in rings) for (i in r.indices step 2) {
            minX = minOf(minX, r[i]); maxX = maxOf(maxX, r[i]); minY = minOf(minY, r[i + 1]); maxY = maxOf(maxY, r[i + 1])
        }
        MmRect(minX, minY, maxX, maxY)
    }

    /** Even-odd point-in-outline test; points on an edge may fall either way. */
    fun contains(x: Double, y: Double): Boolean {
        if (!bounds.contains(x, y)) return false
        var inside = false
        for (r in rings) {
            val n = r.size / 2
            var j = n - 1
            for (i in 0 until n) {
                val xi = r[2 * i]; val yi = r[2 * i + 1]; val xj = r[2 * j]; val yj = r[2 * j + 1]
                if ((yi > y) != (yj > y) && x < (xj - xi) * (y - yi) / (yj - yi) + xi) inside = !inside
                j = i
            }
        }
        return inside
    }

    /** Where this surface takes ink, for the stroke splitter and the eraser (OBJECT-01, OBJECT-07). */
    fun toRegion(): Region = Region { x, y -> contains(x, y) }

    val isRectangle: Boolean get() = rings.size == 1 && rings[0].size == 8 && rings[0].let { r ->
        val b = bounds
        (0 until 4).all { i -> (r[2 * i] == b.minX || r[2 * i] == b.maxX) && (r[2 * i + 1] == b.minY || r[2 * i + 1] == b.maxY) }
    }

    override fun equals(other: Any?) = other is Outline && rings.size == other.rings.size && rings.indices.all { rings[it].contentEquals(other.rings[it]) }
    override fun hashCode() = rings.fold(1) { h, r -> 31 * h + r.contentHashCode() }
    override fun toString() = "Outline(${rings.size} ring(s), $bounds)"

    fun encode(): ByteArray = ByteArrayOutputStream().also { b ->
        DataOutputStream(b).use { o ->
            o.writeByte(FORMAT); o.writeShort(rings.size)
            for (r in rings) { o.writeInt(r.size / 2); r.forEach(o::writeDouble) }
        }
    }.toByteArray()

    companion object {
        /** Stored format of [encode]; a new layout gets a new number and old ones keep decoding. */
        const val FORMAT = 1

        fun rect(r: MmRect) = Outline(listOf(doubleArrayOf(r.minX, r.minY, r.maxX, r.minY, r.maxX, r.maxY, r.minX, r.maxY)))
        fun rect(widthMm: Double, heightMm: Double) = rect(MmRect(0.0, 0.0, widthMm, heightMm))

        fun decode(b: ByteArray): Outline = DataInputStream(ByteArrayInputStream(b)).use { i ->
            val format = i.readUnsignedByte()
            require(format == FORMAT) { "unknown outline format $format" }
            Outline(List(i.readUnsignedShort()) { DoubleArray(i.readInt() * 2) { i.readDouble() } })
        }
    }
}

/**
 * A picture file owned by a bag (ENG-14, ADR 0025): immutable, stored once outside the database
 * under its content [hash] (lowercase hex SHA-256), however many things use it.
 */
data class Picture(val bag: Id, val hash: String, val mime: String, val widthPx: Int, val heightPx: Int, val bytes: Long, val addedAt: Long) {
    /** Where the file lives, relative to the app's files folder. */
    val relativePath: String get() = "pictures/$bag/$hash"
}

/** What can hold on to a picture; a picture with any use is never freed. */
enum class PictureUse(override val code: String) : Coded {
    PLACED("placed"), STICKER("sticker"), TAPE_PATTERN("tape-pattern"), DECORATION("decoration"),
    HISTORY("history"), WASTEBASKET("wastebasket"),
}
