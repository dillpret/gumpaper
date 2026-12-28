package app.gumpaper.text.decor

import app.gumpaper.core.Id
import app.gumpaper.core.MmRect
import app.gumpaper.core.MmSize
import app.gumpaper.core.bag.Kept
import app.gumpaper.core.bag.LabelInk
import app.gumpaper.core.bag.Laid
import app.gumpaper.core.model.LookCodec
import app.gumpaper.core.model.ObjectLook
import app.gumpaper.core.model.Placed
import app.gumpaper.core.model.PlacedObject
import app.gumpaper.core.model.Surface
import app.gumpaper.core.model.SurfaceKind
import app.gumpaper.core.model.codeOf
import app.gumpaper.text.layout.FrozenLayout
import app.gumpaper.text.letter.LetterSetting
import app.gumpaper.text.letter.Lettering
import app.gumpaper.text.paste.TypedText
import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import java.io.DataInputStream
import java.io.DataOutputStream
import java.nio.ByteBuffer
import java.util.UUID

/**
 * Everything laid on one part of the bag: a book's cover or spine, the flap or a divider's face
 * (BAG-14, BAG-17, LETTER-01). Stickers, tape, photos, scraps and lettering share one stack,
 * lowest first, just as on a page, and are the same [PlacedObject]s, in the millimetres of what
 * wears them. The bag is not a book with surfaces, so they are kept whole in one value, each with its
 * words' stored layout (LETTER-07). The ink written on each is kept beside it, stroke by stroke.
 */
class Decor private constructor(val pieces: List<Piece>) {
    /** One thing. Its [item] lies on its wearer; [ink] is in its own millimetres; [lettering] is set for lettering only. */
    class Piece(val item: PlacedObject, val ink: LabelInk = LabelInk.BLANK, val lettering: Lettering? = null) {
        init { require((item.surface.kind == SurfaceKind.LETTERING) == (lettering != null)) { "lettering, and only lettering, has words" } }
        val id: Id get() = item.id
        fun with(item: PlacedObject = this.item, ink: LabelInk = this.ink) = Piece(item, ink, lettering)

        /** Whether [keepsake] put it there or wrote on it (TAG-14). */
        fun uses(keepsake: Id) = item.keepsake == keepsake || ink.strokes.any { it.keepsake == keepsake }

        /** Where [keepsake] shows on it, in its wearer's millimetres; null when it does not. */
        fun useBox(keepsake: Id): MmRect? {
            val boxes = ink.strokes.filter { it.keepsake == keepsake }.map { s ->
                val at = (0 until s.points).map { item.placement.toView(s.xy[it * 2].toDouble(), s.xy[it * 2 + 1].toDouble()) }
                MmRect(at.minOf { it.x }, at.minOf { it.y }, at.maxOf { it.x }, at.maxOf { it.y })
            } + listOfNotNull(item.area().takeIf { item.keepsake == keepsake })
            return boxes.reduceOrNull(MmRect::union)
        }
    }

    /** The pictures its things show. */
    val pictures: Set<String> get() = pieces.mapNotNullTo(HashSet()) { it.item.look.picture }

    fun plus(p: Piece) = Decor(pieces + p)
    /** The same stack with each of [changed] in place of the piece of the same id. */
    fun replacing(changed: Collection<Piece>): Decor { val by = changed.associateBy { it.id }; return Decor(pieces.map { by[it.id] ?: it }) }
    fun without(ids: Set<Id>) = Decor(pieces.filter { it.id !in ids })

    /** Its bytes without the ink on its things, or null when there is nothing to keep. */
    fun encode(): ByteArray? {
        if (pieces.isEmpty()) return null
        val out = ByteArrayOutputStream()
        DataOutputStream(out).run {
            writeByte(MAGIC); writeByte(FORMAT); writeInt(pieces.size)
            fun block(b: ByteArray) { writeInt(b.size); write(b) }
            for (p in pieces) {
                val o = p.item
                write(o.id.toBytes()); block(o.surface.kind.code.toByteArray())
                writeDouble(o.widthMm); writeDouble(o.heightMm); writeDouble(o.xMm); writeDouble(o.yMm); writeFloat(o.rotDeg); writeFloat(o.scale)
                block(LookCodec.encode(o.look.copy(letters = null)).toByteArray())
                block(o.keepsake?.toBytes() ?: NOTHING)
                block(p.lettering?.let(::words) ?: NOTHING)
            }
            flush()
        }
        return out.toByteArray()
    }

    companion object {
        /** What its bytes start with, unlike those of [LETTERS_ONLY]. */
        private const val MAGIC = 0x42
        /** Until format 2 each thing was followed by the ink on it, all of it at once (LabelInk). */
        private const val FORMAT = 2
        /** Before stickers and tape could be put there, only lettering was kept, starting with this. */
        private const val LETTERS_ONLY = 1
        private val NOTHING = ByteArray(0)
        val NONE = Decor(emptyList())

        /** A stack of [pieces], by their stack keys. */
        fun of(pieces: List<Piece>) = Decor(pieces.sortedWith { a, b -> Placed.STACK.compare(a.item, b.item) })

        /** The pictures shown by the things in [bytes], kept as [what] for some part of the bag. */
        fun picturesIn(what: Kept, bytes: ByteArray?): Set<String> = when (what) {
            Kept.LAID -> decode(bytes?.let(::Laid), NOBODY).pictures
            Kept.TAKEN_OFF -> DecorBin.decode(bytes?.let(::Laid), NOBODY).pictures
            Kept.LABEL, Kept.SPINE_OUT, Kept.PLACE -> emptySet()
        }
        private val NOBODY = Id.of(0, 0)

        /** A thing of [kind] lying on [wearer]. */
        fun item(id: Id, wearer: Id, kind: SurfaceKind, look: ObjectLook, size: MmSize, xMm: Double, yMm: Double, rotDeg: Float = 0f, scale: Float = 1f, keepsake: Id? = null, stackKey: String = ""): PlacedObject {
            val o = PlacedObject(Surface(id, wearer, kind, parent = wearer, orderKey = stackKey, size = size, createdAt = 0, modifiedAt = 0), look, xMm, yMm, rotDeg, scale, keepsake = keepsake)
            return if (kind == SurfaceKind.LETTERING) o else o.looking(look)
        }

        /** Lettering lying on [wearer]. Its look names its words by what they are, so the same words are never read or shaped twice. */
        fun lettering(id: Id, wearer: Id, l: Lettering, xMm: Double, yMm: Double, rotDeg: Float, scale: Float, stackKey: String = ""): Piece = lettering(id, wearer, l, words(l), xMm, yMm, rotDeg, scale, stackKey)

        private fun lettering(id: Id, wearer: Id, l: Lettering, words: ByteArray, xMm: Double, yMm: Double, rotDeg: Float, scale: Float, stackKey: String): Piece {
            val name = UUID.nameUUIDFromBytes(words)
            return Piece(item(id, wearer, SurfaceKind.LETTERING, ObjectLook(letters = Id.of(name.mostSignificantBits, name.leastSignificantBits)), MmSize(l.widthMm, l.heightMm), xMm, yMm, rotDeg, scale, stackKey = stackKey), lettering = l)
        }

        private fun words(l: Lettering): ByteArray {
            val parts = listOf(l.text.encode(), l.setting.encode().toByteArray(), l.layout.encode())
            return ByteBuffer.allocate(parts.sumOf { it.size + 4 }).apply { for (b in parts) { putInt(b.size); put(b) } }.array()
        }

        private fun wordsOf(b: ByteArray): Lettering {
            val i = ByteBuffer.wrap(b)
            fun part() = ByteArray(i.getInt()).also { i.get(it) }
            return Lettering(TypedText.decode(part()), LetterSetting.decode(String(part())), FrozenLayout.decode(part()))
        }

        /** [laid] on [wearer], each thing with its ink. */
        fun decode(laid: Laid?, wearer: Id): Decor = if (laid == null) NONE else decode(laid.bytes, wearer, laid::inkOn)

        internal fun decode(bytes: ByteArray, wearer: Id, inkOn: (Id) -> LabelInk): Decor {
            val i = DataInputStream(ByteArrayInputStream(bytes))
            fun block() = ByteArray(i.readInt()).also(i::readFully)
            fun id() = Id.fromBytes(ByteArray(16).also(i::readFully))
            val first = i.readUnsignedByte()
            if (first == LETTERS_ONLY) return Decor(List(i.readInt()) { n ->
                val id = id(); val x = i.readDouble(); val y = i.readDouble(); val rot = i.readFloat(); val scale = i.readFloat()
                lettering(id, wearer, Lettering(TypedText.decode(block()), LetterSetting.decode(String(block())), FrozenLayout.decode(block())), x, y, rot, scale, Placed.stackKeyOf(n.toLong()))
            })
            val format = if (first == MAGIC) i.readUnsignedByte() else 0
            require(format in 1..FORMAT) { "what lies on this part of the bag was saved by a newer app" }
            return Decor(List(i.readInt()) { n ->
                val id = id(); val kind = codeOf<SurfaceKind>(String(block()))
                val size = MmSize(i.readDouble(), i.readDouble()); val x = i.readDouble(); val y = i.readDouble(); val rot = i.readFloat(); val scale = i.readFloat()
                val look = LookCodec.decode(String(block()))
                val keepsake = block().takeIf { it.isNotEmpty() }?.let(Id::fromBytes)
                val ink = if (format >= 2) inkOn(id) else block().takeIf { it.isNotEmpty() }?.let(LabelInk::decode) ?: LabelInk.BLANK
                val words = block(); val key = Placed.stackKeyOf(n.toLong())
                if (words.isNotEmpty()) lettering(id, wearer, wordsOf(words), words, x, y, rot, scale, key)
                else Piece(item(id, wearer, kind, look, size, x, y, rot, scale, keepsake, key), ink)
            })
        }
    }
}
