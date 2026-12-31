package app.gumpaper.core.model

// Spec: CREATE-14

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertSame
import kotlin.test.assertTrue

class InkOnPaperTest {
    private val cream = 0xFFFBF7EC.toInt()
    private val grey = 0xFF2A2D35.toInt()
    private fun pen(argb: Long) = BrushStyle(ToolType.PEN, argb.toInt(), 0.5f)

    @Test fun inkLostOnThePaperIsLightenedAndTheRestLeftAlone() {
        val dark = InkOnPaper(grey, adjusts = true)
        val navy = pen(0xFF1F2A44)
        val shown = dark.of(navy)
        assertTrue(InkOnPaper.isLost(navy, grey) && Legible.contrast(shown.argb, grey) >= Legible.WORDS)
        assertEquals(navy, shown.copy(argb = navy.argb), "only the colour differs")
        // Still a blue.
        assertTrue((shown.argb and 255) > ((shown.argb shr 16) and 255))
        val gold = pen(0xFFE2C28A)
        assertSame(gold, dark.of(gold))
        assertSame(navy, InkOnPaper(cream, adjusts = true).of(navy), "back on light paper it is itself again")
    }

    @Test fun nothingChangesUnlessItWasAskedFor() { val navy = pen(0xFF1F2A44); assertSame(navy, InkOnPaper(grey, adjusts = false).of(navy)) }

    @Test fun tintsKeepTheirOwnRule() {
        val yellow = BrushStyle(ToolType.HIGHLIGHTER, 0xFFFFDA4A.toInt(), 4f)
        assertSame(yellow, InkOnPaper(cream, adjusts = true).of(yellow))
    }

    @Test fun seeThroughInkStaysSeeThrough() = assertEquals(0x80, InkOnPaper(grey, adjusts = true).of(pen(0x801F2A44)).argb ushr 24)
}
