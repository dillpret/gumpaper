package app.gumpaper.core

import java.security.SecureRandom

/**
 * Stable identity for every saved entity (spec Section 18). A UUIDv7-style 128-bit value:
 * 48 bits of Unix milliseconds, then random bits, so ids sort roughly by creation time
 * (good for SQLite B-tree locality) while never depending on names, order or colour.
 */
class Id private constructor(val hi: Long, val lo: Long) : Comparable<Id> {

    /** Creation time encoded in the id, in Unix milliseconds. */
    val millis: Long get() = hi ushr 16

    fun toBytes(): ByteArray {
        val b = ByteArray(16)
        for (i in 0 until 8) b[i] = (hi ushr (56 - 8 * i)).toByte()
        for (i in 0 until 8) b[8 + i] = (lo ushr (56 - 8 * i)).toByte()
        return b
    }

    override fun compareTo(other: Id): Int {
        val c = java.lang.Long.compareUnsigned(hi, other.hi)
        return if (c != 0) c else java.lang.Long.compareUnsigned(lo, other.lo)
    }

    override fun equals(other: Any?) = other is Id && other.hi == hi && other.lo == lo
    override fun hashCode() = (hi xor lo).hashCode()
    override fun toString(): String = "%016x%016x".format(hi, lo)

    companion object {
        private val random = SecureRandom()

        fun of(hi: Long, lo: Long) = Id(hi, lo)

        fun new(nowMillis: Long = System.currentTimeMillis()): Id {
            require(nowMillis in 0..0xFFFF_FFFF_FFFFL) { "time out of range" }
            val randA = random.nextInt() and 0x0FFF
            val hi = (nowMillis shl 16) or (0x7L shl 12) or randA.toLong()
            val lo = (random.nextLong() and 0x3FFF_FFFF_FFFF_FFFFL) or Long.MIN_VALUE // variant 10
            return Id(hi, lo)
        }

        fun fromBytes(b: ByteArray): Id {
            require(b.size == 16) { "an id is 16 bytes, got ${b.size}" }
            var hi = 0L
            var lo = 0L
            for (i in 0 until 8) hi = (hi shl 8) or (b[i].toLong() and 0xFF)
            for (i in 0 until 8) lo = (lo shl 8) or (b[8 + i].toLong() and 0xFF)
            return Id(hi, lo)
        }

        fun parse(s: String): Id {
            require(s.length == 32) { "an id is 32 hex digits" }
            return Id(java.lang.Long.parseUnsignedLong(s.substring(0, 16), 16), java.lang.Long.parseUnsignedLong(s.substring(16), 16))
        }
    }
}
