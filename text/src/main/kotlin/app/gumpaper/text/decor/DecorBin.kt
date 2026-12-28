package app.gumpaper.text.decor

import app.gumpaper.core.Id
import app.gumpaper.core.bag.Laid
import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import java.io.DataInputStream
import java.io.DataOutputStream

/**
 * What was taken off one part of the bag and waits in the wastebasket (SAFE-08), each thing as it
 * lay, and when it went. Like the [Decor] it came from it is one value kept
 * for its wearer, so taking something off and undoing that change both in one step (ADR 0029).
 */
class DecorBin private constructor(val things: List<Thing>) {
    class Thing(val piece: Decor.Piece, val at: Long)

    /** The pictures its things show. */
    val pictures: Set<String> get() = things.mapNotNullTo(HashSet()) { it.piece.item.look.picture }

    fun plus(pieces: List<Decor.Piece>, at: Long) = if (pieces.isEmpty()) this else DecorBin(things + pieces.map { Thing(it, at) })
    fun without(ids: Set<Id>) = DecorBin(things.filter { it.piece.id !in ids })

    /** Its bytes, or null when nothing is in it. The ink on its things stays where it was kept. */
    fun encode(): ByteArray? {
        if (things.isEmpty()) return null
        val out = ByteArrayOutputStream()
        DataOutputStream(out).run {
            writeByte(MAGIC); writeByte(FORMAT); writeInt(things.size)
            for (t in things) { val b = Decor.NONE.plus(t.piece).encode()!!; writeLong(t.at); writeInt(b.size); write(b) }
            flush()
        }
        return out.toByteArray()
    }

    companion object {
        /** What its bytes start with. */
        private const val MAGIC = 0x57
        private const val FORMAT = 1
        val NONE = DecorBin(emptyList())

        fun decode(laid: Laid?, wearer: Id): DecorBin {
            if (laid == null) return NONE
            val i = DataInputStream(ByteArrayInputStream(laid.bytes))
            require(i.readUnsignedByte() == MAGIC && i.readUnsignedByte() == FORMAT) { "what was taken off this part of the bag was saved by a newer app" }
            return DecorBin(List(i.readInt()) {
                val at = i.readLong()
                Thing(Decor.decode(ByteArray(i.readInt()).also(i::readFully), wearer, laid::inkOn).pieces.single(), at)
            })
        }
    }
}
