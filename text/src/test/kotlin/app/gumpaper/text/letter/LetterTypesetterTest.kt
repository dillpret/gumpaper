package app.gumpaper.text.letter

import app.gumpaper.core.model.LetterAlign
import app.gumpaper.core.model.LetterStyle
import app.gumpaper.core.model.LetterTreatment
import app.gumpaper.text.layout.AwtMeasurer
import app.gumpaper.text.layout.FixedMeasurer
import app.gumpaper.text.layout.FrozenLayout
import app.gumpaper.text.paste.TypedText
import app.gumpaper.text.paste.TypedText.Paragraph
import app.gumpaper.text.paste.TypedText.Run
import kotlin.system.measureNanoTime
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNull
import kotlin.test.assertTrue

/** LETTER-03, LETTER-07, ENG-16: setting lettering, and storing what came of it. */
class LetterTypesetterTest {
    private val setter = LetterTypesetter(FixedMeasurer)
    private val style = LetterStyle(sizeMm = 10f)
    private fun words(t: String, align: LetterAlign? = null) = TypedText(t.split('\n').map { Paragraph(if (it.isEmpty()) emptyList() else listOf(Run(it)), align = align) })
    private fun lines(l: FrozenLayout) = l.lines.map { ln -> (ln.firstRun until ln.firstRun + ln.runCount).joinToString(" ") { l.runs[it].text } }

    @Test fun aTitleIsAsWideAsItsWords() {
        val l = setter.set(words("Holy Bible"), LetterSetting(style)).layout
        assertEquals(50.0, l.widthMm); assertEquals(12.5, l.heightMm)
        assertEquals(listOf("Holy Bible"), lines(l))
    }

    @Test fun aWrapWidthBreaksLinesAsTheyAreTypedAndEarlierOnesStay() {
        val s = LetterSetting(style, wrapMm = 40.0)
        val a = setter.set(words("In the beginning God"), s).layout
        val b = setter.set(words("In the beginning God created"), s).layout
        assertEquals(listOf("In the", "beginni", "ng God"), lines(a)) // a word too long for a line is cut just short of its edge
        assertEquals(lines(a), lines(b).take(3)); assertEquals(40.0, a.widthMm)
    }

    @Test fun aStackedSpinePutsEachWordOnItsOwnLineInTheMiddle() {
        val l = setter.set(words("The Holy Bible"), LetterSetting(style, wrapMm = 200.0, stacked = true)).layout
        assertEquals(listOf("The", "Holy", "Bible"), lines(l))
        assertEquals(25.0, l.widthMm); assertEquals(5.0, l.runs[0].x)
    }

    @Test fun runsKeepTheirOwnSizeColourAndWeight() {
        val t = TypedText(listOf(Paragraph(listOf(Run("Ho"), Run("ly", bold = true, sizeMm = 20f, argb = 0xFFAA0000.toInt()))), Paragraph(emptyList()), Paragraph(listOf(Run("x")), align = LetterAlign.RIGHT)))
        val l = setter.set(t, LetterSetting(style)).layout
        assertEquals(30.0, l.widthMm); assertEquals(10.0, l.runs[1].x)
        assertEquals(700, l.styles[l.runs[1].style].font.weight); assertEquals(0xFFAA0000.toInt(), l.styles[l.runs[1].style].argb)
        assertEquals(l.runs[0].baseline, l.runs[1].baseline)
        assertEquals(25.0 + 12.5 + 12.5, l.heightMm); assertEquals(25.0, l.runs[2].x)
        assertEquals(t, TypedText.decode(t.encode()))
    }

    @Test fun letterSpacingWidensEveryLetter() {
        val l = setter.set(words("abcd"), LetterSetting(style.copy(spacing = 0.1f))).layout
        assertEquals(24.0, l.widthMm, 0.001); assertEquals(0.1f, FrozenLayout.decode(l.encode()).styles[0].spacing)
    }

    @Test fun stylesAndSettingsReadBack() {
        val st = LetterStyle("courier-prime", 7.5f, LetterStyle.GOLD, 700, true, 0.08f, LetterAlign.CENTRE, LetterTreatment.FOIL)
        assertEquals(st, LetterStyle.decode(st.encode())); assertNull(LetterStyle.decode("argb=ff000000;tool=pen"))
        for (s in listOf(LetterSetting(st), LetterSetting(st, 62.0), LetterSetting(st, stacked = true))) assertEquals(s, LetterSetting.decode(s.encode()))
    }

    /** Stored lettering is decoded exactly: a changed typesetter or codec must never move a letter (LETTER-07). */
    @Test fun storedLetteringNeverMoves() {
        val l = setter.set(TypedText(listOf(Paragraph(listOf(Run("Holy "), Run("Bible", italic = true, argb = 0xFF2D5D8A.toInt()))))), LetterSetting(style.copy(spacing = 0.05f))).layout
        assertEquals(GOLDEN, l.encode().joinToString("") { "%02x".format(it) })
        val back = FrozenLayout.decode(GOLDEN.chunked(2).map { it.toInt(16).toByte() }.toByteArray())
        assertEquals("Bible", back.runs[1].text); assertEquals(0xFF2D5D8A.toInt(), back.styles[1].argb); assertEquals(27.5, back.runs[1].x)
    }

    @Test fun aThousandWordsSetQuickly() {
        val t = words(List(1000) { "word$it" }.joinToString(" "))
        val s = LetterSetting(LetterStyle(sizeMm = 4f), wrapMm = 150.0)
        val warm = LetterTypesetter(AwtMeasurer); warm.set(t, s)
        val ms = measureNanoTime { warm.set(t, s) } / 1e6
        assertTrue(ms < 500, "took $ms ms")
    }

    private companion object { const val GOLDEN = "02b0db06a8c301010b65622d676172616d6f6e648101656639353132663932663664353739653564633735616635396135613462316238623437643265646138396530306239353464343435323065353336393032372c62626132633434393963393363393631326239306239383235643332623037646135326663653266653537353632613165623662383333353533663933633465020b65622d676172616d6f6e64900300a09c0104626f647901a0c698f90f640b65622d676172616d6f6e64900301a09c0104626f6479018abbb5f90f640200c49001e0d7020004486f6c7900000004d8ad0300d8ad0301054269626c65000005050100c49001a8c30100020000" }
}
