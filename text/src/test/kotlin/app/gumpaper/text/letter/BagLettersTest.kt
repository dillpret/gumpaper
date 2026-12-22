package app.gumpaper.text.letter

import app.gumpaper.core.Id
import app.gumpaper.core.model.LetterStyle
import app.gumpaper.text.layout.FixedMeasurer
import app.gumpaper.text.paste.TypedText
import kotlin.test.Test
import kotlin.test.assertContentEquals
import kotlin.test.assertEquals
import kotlin.test.assertFails
import kotlin.test.assertNull

/** LETTER-01, LETTER-07: the lettering a cover, spine, flap or divider wears, as it is kept. */
class BagLettersTest {
    private fun set(t: String, s: LetterSetting) = LetterTypesetter(FixedMeasurer).set(TypedText(listOf(TypedText.Paragraph(listOf(TypedText.Run(t, bold = true))))), s)

    @Test fun piecesReadBackAsTheyWere() {
        val one = BagLetters.Piece(Id.new(), 3.5, 20.25, 90f, 1.5f, set("Holy Bible", LetterSetting(LetterStyle(sizeMm = 8f), stacked = true)))
        val two = BagLetters.Piece(Id.new(), 1.0, 2.0, 0f, 1f, set("Dillon", LetterSetting(LetterStyle())))
        val bytes = BagLetters(listOf(one, two)).encode()
        val back = BagLetters.decode(bytes).pieces
        assertEquals(listOf(one.id, two.id), back.map { it.id })
        val b = back[0]
        assertEquals(listOf(3.5, 20.25, 90f, 1.5f), listOf(b.xMm, b.yMm, b.rotDeg, b.scale))
        assertEquals(one.lettering.text, b.lettering.text); assertEquals(one.lettering.setting, b.lettering.setting)
        assertContentEquals(one.lettering.layout.encode(), b.lettering.layout.encode())
        assertContentEquals(bytes, BagLetters(back).encode())
    }

    @Test fun nothingIsKeptOfNothing() {
        assertNull(BagLetters.NONE.encode()); assertEquals(emptyList(), BagLetters.decode(null).pieces)
        assertFails("a later format is not guessed at") { BagLetters.decode(byteArrayOf(9, 0, 0, 0, 0)) }
    }
}
