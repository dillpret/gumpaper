package app.gumpaper.text.decor

// Spec: BAG-14, BAG-17, TAG-14, LETTER-01, LETTER-07

import app.gumpaper.core.Id
import app.gumpaper.core.MmSize
import app.gumpaper.core.bag.Kept
import app.gumpaper.core.bag.LabelInk
import app.gumpaper.core.bag.Laid
import app.gumpaper.core.model.LetterStyle
import app.gumpaper.core.model.Material
import app.gumpaper.core.model.ObjectLook
import app.gumpaper.core.model.Placed
import app.gumpaper.core.model.SurfaceKind
import app.gumpaper.core.model.TapeEnd
import app.gumpaper.text.layout.FixedMeasurer
import app.gumpaper.text.letter.LetterSetting
import app.gumpaper.text.letter.LetterTypesetter
import app.gumpaper.text.letter.Lettering
import app.gumpaper.text.paste.TypedText
import java.io.ByteArrayOutputStream
import java.io.DataOutputStream
import kotlin.test.Test
import kotlin.test.assertContentEquals
import kotlin.test.assertEquals
import kotlin.test.assertFails
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

/** What a cover, spine, flap or divider wears, as it is kept. */
class DecorTest {
    private val wearer = Id.new()
    private fun set(t: String, s: LetterSetting = LetterSetting(LetterStyle())) = LetterTypesetter(FixedMeasurer).set(TypedText(listOf(TypedText.Paragraph(listOf(TypedText.Run(t, bold = true))))), s)
    private fun line(keepsake: Id? = null) = LabelInk.BLANK.plus(LabelInk.Stroke(0xFF102030.toInt(), 0.5f, floatArrayOf(1f, 2f, 5f, 2f), keepsake = keepsake))

    @Test fun thingsReadBackAsTheyWere() {
        val k = Id.new()
        val sticker = Decor.Piece(Decor.item(Id.new(), wearer, SurfaceKind.STICKER, ObjectLook(picture = "ab12", borderMm = 1.0), MmSize(20.0, 10.0), 3.5, 20.25, 90f, 1.5f, k), line(k))
        val tape = Decor.Piece(Decor.item(Id.new(), wearer, SurfaceKind.TAPE, ObjectLook(tapeEnd = TapeEnd.JAGGED, seed = 7).madeOf(Material.WASHI), MmSize(40.0, 12.0), 1.0, 2.0))
        val words = Decor.lettering(Id.new(), wearer, set("Holy Bible", LetterSetting(LetterStyle(sizeMm = 8f), stacked = true)), 4.0, 5.0, 0f, 1f)
        val bytes = Decor.NONE.plus(sticker).plus(tape).plus(words).encode()
        val back = Decor.decode(Laid(bytes!!, mapOf(sticker.id to sticker.ink)), wearer)
        assertEquals(listOf(sticker.id, tape.id, words.id), back.pieces.map { it.id })
        for ((was, now) in listOf(sticker, tape, words).zip(back.pieces)) {
            assertEquals(was.item.copy(surface = was.item.surface.copy(orderKey = now.item.surface.orderKey)), now.item)
            assertEquals(was.ink.strokes, now.ink.strokes, "the ink beside it"); assertEquals(LabelInk.Space.OBJECT, now.ink.space)
        }
        assertEquals(words.lettering!!.text, back.pieces[2].lettering!!.text); assertContentEquals(words.lettering!!.layout.encode(), back.pieces[2].lettering!!.layout.encode())
        assertContentEquals(bytes, back.encode())
        assertEquals(setOf("ab12"), Decor.picturesIn(Kept.LAID, bytes))
    }

    /** Lettering kept before anything else could lie there is still read, at its place, whole. */
    @Test fun letteringSavedEarlierIsStillThere() {
        val l = set("Dillon", LetterSetting(LetterStyle(sizeMm = 6f))); val id = Id.new()
        val old = ByteArrayOutputStream().also { out ->
            DataOutputStream(out).run {
                writeByte(1); writeInt(1); write(id.toBytes()); writeDouble(3.5); writeDouble(20.25); writeFloat(90f); writeFloat(1.5f)
                for (b in listOf(l.text.encode(), l.setting.encode().toByteArray(), l.layout.encode())) { writeInt(b.size); write(b) }
            }
        }.toByteArray()
        val p = Decor.decode(Laid(old), wearer).pieces.single()
        assertEquals(id, p.id); assertEquals(l.text, p.lettering!!.text); assertEquals(l.setting, p.lettering!!.setting)
        assertEquals(listOf(3.5, 20.25, l.widthMm, l.heightMm), listOf(p.item.xMm, p.item.yMm, p.item.widthMm, p.item.heightMm))
        assertEquals(emptySet(), Decor.picturesIn(Kept.LAID, old))
    }

    @Test fun nothingIsKeptOfNothing() {
        assertNull(Decor.NONE.encode()); assertEquals(emptyList(), Decor.decode(null, wearer).pieces)
        assertFails("a later format is not guessed at") { Decor.decode(Laid(byteArrayOf(9, 0, 0, 0, 0)), wearer) }
        for (what in Kept.entries) assertEquals(emptySet(), Decor.picturesIn(what, null))
        for (what in listOf(Kept.LABEL, Kept.SPINE_OUT, Kept.PLACE)) assertEquals(emptySet(), Decor.picturesIn(what, byteArrayOf(1)), "ink and marks have no pictures")
    }

    @Test fun theStackFollowsItsKeys() {
        fun at(v: Long) = Decor.Piece(Decor.item(Id.new(), wearer, SurfaceKind.SCRAP, ObjectLook(), MmSize(10.0, 10.0), 0.0, 0.0, stackKey = Placed.stackKeyOf(v)))
        val top = at(9); val low = at(-3); val mid = at(1)
        val back = Decor.decode(Laid(Decor.of(listOf(top, low, mid)).encode()!!), wearer).pieces
        assertEquals(listOf(low.id, mid.id, top.id), back.map { it.id })
        assertEquals(back.map { it.id }, back.shuffled().sortedWith { a, b -> Placed.STACK.compare(a.item, b.item) }.map { it.id }, "a read stack has keys of its own")
    }

    /** TAG-14: a thing is a use where it lies, and so is ink on it, wherever the thing was moved to. */
    @Test fun aKeepsakeIsFoundWhereItShows() {
        val k = Id.new(); val plain = ObjectLook()
        fun thing(keepsake: Id?, ink: LabelInk) = Decor.Piece(Decor.item(Id.new(), wearer, SurfaceKind.STICKER, plain, MmSize(10.0, 8.0), 20.0, 30.0, scale = 2f, keepsake = keepsake), ink)
        assertNull(thing(null, line()).useBox(k)); assertTrue(!thing(null, line(Id.new())).uses(k))
        assertEquals(listOf(20.0, 30.0, 40.0, 46.0), thing(k, line()).useBox(k)!!.let { listOf(it.minX, it.minY, it.maxX, it.maxY) })
        assertEquals(listOf(22.0, 34.0, 30.0, 34.0), assertNotNull(thing(null, line(k)).useBox(k)).let { listOf(it.minX, it.minY, it.maxX, it.maxY) })
    }
}
