package app.gumpaper.text.decor

// Spec: OBJECT-01, OBJECT-07, LETTER-04, BAG-17, BAG-19

import app.gumpaper.core.Id
import app.gumpaper.core.MmSize
import app.gumpaper.core.bag.LabelInk
import app.gumpaper.core.ink.EraseSession
import app.gumpaper.core.ink.Region
import app.gumpaper.core.ink.StrokeInput
import app.gumpaper.core.model.LetterStyle
import app.gumpaper.core.model.ObjectLook
import app.gumpaper.core.model.SurfaceKind
import app.gumpaper.text.layout.FixedMeasurer
import app.gumpaper.text.letter.LetterSetting
import app.gumpaper.text.letter.LetterTypesetter
import app.gumpaper.text.paste.TypedText
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertSame
import kotlin.test.assertTrue

class DecorInkTest {
    private val cover = Id.new()
    private val like = LabelInk.Stroke(0xFF102030.toInt(), 0.5f, floatArrayOf(0f, 0f), keepsake = Id.new())
    private fun across(y: Double) = StrokeInput(DoubleArray(31) { it.toDouble() }, DoubleArray(31) { y }, null, null)
    private fun span(ink: LabelInk) = ink.strokes.map { s -> (0 until s.points).map { s.xy[it * 2] }.let { it.min() to it.max() } }
    /** A sticker twice its size, over 10 to 20 mm across and 0 to 10 down. */
    private val sticker = Decor.Piece(Decor.item(Id.new(), cover, SurfaceKind.STICKER, ObjectLook(), MmSize(5.0, 5.0), 10.0, 0.0, scale = 2f))
    private fun near(want: List<Pair<Float, Float>>, got: List<Pair<Float, Float>>) {
        assertEquals(want.size, got.size, "$got")
        for ((w, g) in want.zip(got)) { assertEquals(w.first, g.first, 0.05f); assertEquals(w.second, g.second, 0.05f) }
    }

    @Test fun aStrokeOverAStickerBelongsToIt() {
        val w = DecorInk(cover, LabelInk.BLANK, Decor.NONE.plus(sticker)) { Region.EVERYWHERE }.written(across(4.0), like)
        near(listOf(0f to 10f, 20f to 30f), span(w.base))
        near(listOf(0f to 5f), span(w.decor.pieces.single().ink)); assertEquals(like.keepsake, w.decor.pieces.single().ink.strokes[0].keepsake)
        assertEquals(0.25f, w.decor.pieces.single().ink.strokes[0].widthMm, "as wide on the sticker, which is twice its size, as beside it")
        // Beside it nothing of the sticker changes.
        val beside = DecorInk(cover, w.base, w.decor) { Region.EVERYWHERE }.written(across(15.0), like)
        assertEquals(3, beside.base.strokes.size); assertEquals(1, beside.decor.pieces.single().ink.strokes.size)
    }

    @Test fun aStrokeOnlyOnAStickerLeavesWhatWearsItAlone() {
        val under = LabelInk.BLANK.plus(LabelInk.Stroke(0, 0.5f, floatArrayOf(0f, 4f, 30f, 4f)))
        val dot = StrokeInput(DoubleArray(5) { 12.0 + it }, DoubleArray(5) { 4.0 }, null, null)
        val w = DecorInk(cover, under, Decor.NONE.plus(sticker)) { Region.EVERYWHERE }.written(dot, like)
        assertSame(under, w.base); assertEquals(1, w.decor.pieces.single().ink.strokes.size)
    }

    @Test fun theEraserOnlyReachesWhatIsOnTop() {
        val under = LabelInk.BLANK.plus(LabelInk.Stroke(0, 0.5f, floatArrayOf(0f, 4f, 30f, 4f)))
        val on = sticker.with(ink = LabelInk.BLANK.plus(LabelInk.Stroke(0, 0.5f, floatArrayOf(0f, 2f, 5f, 2f))))
        val d = DecorInk(cover, under, Decor.NONE.plus(on)) { Region.EVERYWHERE }
        val rub = EraseSession(d.stack(erasing = true), 1.0, d.source, d::halfWidth, Id::new)
        assertTrue(rub.sweep(14.0, 4.0, 16.0, 4.0))
        val left = rub.finish()!!.let { d.erased(it.removed, it.added) }
        assertEquals(span(under), span(left.base), "the line beneath is safe")
        assertEquals(2, left.decor.pieces.single().ink.strokes.size, "the middle of the line on it is gone")
    }

    @Test fun inkRunsUnderLettersAndTheEraserStopsAtThem() {
        val words = LetterTypesetter(FixedMeasurer).set(TypedText(listOf(TypedText.Paragraph(listOf(TypedText.Run("Bible"))))), LetterSetting(LetterStyle(sizeMm = 8f)))
        val piece = Decor.lettering(Id.new(), cover, words, 10.0, 0.0, 0f, 1f)
        val d = DecorInk(cover, LabelInk.BLANK, Decor.NONE.plus(piece)) { Region { x, _ -> x in 0.0..4.0 } }
        val w = d.written(across(4.0), like)
        near(listOf(0f to 30f), span(w.base)); assertTrue(!w.decor.pieces.single().ink.hasInk)
        val e = DecorInk(cover, w.base, w.decor) { Region { x, _ -> x in 0.0..4.0 } }
        assertNull(EraseSession(e.stack(erasing = true), 0.5, e.source, e::halfWidth, Id::new).also { it.sweep(12.0, 4.0, 12.5, 4.0) }.finish(), "beneath a letter")
        assertNotNull(EraseSession(e.stack(erasing = true), 0.5, e.source, e::halfWidth, Id::new).also { it.sweep(17.0, 4.0, 18.0, 4.0) }.finish(), "beside it")
    }
}
