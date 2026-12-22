package app.gumpaper.core.model

// Spec: TOOL-04

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertSame
import kotlin.test.assertTrue

class DarkPaperTest {
    private val dark = 0xFF20222B.toInt()
    private val cream = 0xFFFBF7EC.toInt()
    private val palePrint = 0xFFE6E1D6.toInt()
    private fun contrast(a: Int, b: Int): Double { val x = DarkPaper.luminance(a) + 0.05; val y = DarkPaper.luminance(b) + 0.05; return if (x > y) x / y else y / x }

    @Test fun palePrintStaysReadableOverEveryHighlighter() {
        for (argb in listOf(0xFFFFE94D, 0xFF9BE58A, 0xFFFF9EC4, 0xFFFFFFFF, 0xFF8FD3FF, 0xFFFFB347).map { it.toInt() }) {
            val shown = DarkPaper.on(dark, BrushStyle(ToolType.HIGHLIGHTER, argb, 4f)).argb
            assertTrue(contrast(palePrint, shown) >= 4.5, "print on %08x is %.1f to 1".format(shown, contrast(palePrint, shown)))
            assertTrue(contrast(dark, shown) >= 1.5, "%08x still shows on the paper".format(shown))
        }
    }

    @Test fun theHueIsKept() {
        val y = DarkPaper.dimmed(0x80FFE94D.toInt())
        assertEquals(0x80, y ushr 24)
        val r = (y shr 16) and 255; val g = (y shr 8) and 255; val b = y and 255
        assertTrue(r > g && g > b, "yellow stays yellow: %08x".format(y))
    }

    @Test fun nothingElseChanges() {
        val yellow = BrushStyle(ToolType.HIGHLIGHTER, 0xFFFFE94D.toInt(), 4f)
        assertSame(yellow, DarkPaper.on(cream, yellow)); assertSame(yellow, DarkPaper.on(null, yellow))
        val pen = BrushStyle(ToolType.PEN, 0xFFFFFFFF.toInt(), 0.5f)
        assertSame(pen, DarkPaper.on(dark, pen))
        val deep = BrushStyle(ToolType.WAX, 0xFF402010.toInt(), 3f)
        assertSame(deep, DarkPaper.on(dark, deep))
    }
}
