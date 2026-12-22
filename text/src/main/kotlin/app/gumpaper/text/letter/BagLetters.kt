package app.gumpaper.text.letter

import app.gumpaper.core.Id
import app.gumpaper.text.layout.FrozenLayout
import app.gumpaper.text.paste.TypedText
import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import java.io.DataInputStream
import java.io.DataOutputStream

/**
 * The lettering on one part of the bag: a book's cover or spine, the flap or a divider's face
 * (LETTER-01, BAG-17), bottom to top. The bag is not paper with a stack of things on it, so its
 * pieces are kept together with the ink of whatever wears them, each with its stored layout
 * (LETTER-07).
 */
class BagLetters(val pieces: List<Piece>) {
    /** One piece: [lettering] with its top-left at ([xMm], [yMm]) of what wears it, turned and scaled about there. */
    class Piece(val id: Id, val xMm: Double, val yMm: Double, val rotDeg: Float, val scale: Float, val lettering: Lettering)

    /** Its bytes, or null when there is nothing to keep. */
    fun encode(): ByteArray? {
        if (pieces.isEmpty()) return null
        val out = ByteArrayOutputStream()
        DataOutputStream(out).run {
            writeByte(FORMAT); writeInt(pieces.size)
            for (p in pieces) {
                write(p.id.toBytes()); writeDouble(p.xMm); writeDouble(p.yMm); writeFloat(p.rotDeg); writeFloat(p.scale)
                for (b in listOf(p.lettering.text.encode(), p.lettering.setting.encode().toByteArray(), p.lettering.layout.encode())) { writeInt(b.size); write(b) }
            }
            flush()
        }
        return out.toByteArray()
    }

    companion object {
        private const val FORMAT = 1
        val NONE = BagLetters(emptyList())

        fun decode(bytes: ByteArray?): BagLetters {
            if (bytes == null) return NONE
            val i = DataInputStream(ByteArrayInputStream(bytes))
            val format = i.readUnsignedByte()
            require(format == FORMAT) { "bag lettering format $format is newer than this app" }
            fun block() = ByteArray(i.readInt()).also(i::readFully)
            return BagLetters(List(i.readInt()) {
                Piece(Id.fromBytes(ByteArray(16).also(i::readFully)), i.readDouble(), i.readDouble(), i.readFloat(), i.readFloat(),
                    Lettering(TypedText.decode(block()), LetterSetting.decode(String(block())), FrozenLayout.decode(block())))
            })
        }
    }
}
