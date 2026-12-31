package app.gumpaper.core.model

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class LegibleTest {
    private val cream = 0xFFFBF7EC.toInt()
    private val grey = 0xFF808080.toInt()

    @Test fun midTonesClashWithDarkAndLightPrintAlike() {
        assertTrue(Legible.reads(0xFF262320.toInt(), cream, Legible.WORDS))
        assertFalse(Legible.reads(0xFF262320.toInt(), grey, Legible.WORDS))
        assertFalse(Legible.reads(0xFFECE6DA.toInt(), grey, Legible.WORDS))
    }

    @Test fun theFixAlwaysReadsOnEveryPaper() {
        for (r in 0..255 step 51) for (g in 0..255 step 51) for (b in 0..255 step 51) {
            val paper = (0xFF shl 24) or (r shl 16) or (g shl 8) or b
            for (ink in listOf(paper, 0xFF262320.toInt(), 0xFFECE6DA.toInt(), 0xFF9E2B22.toInt())) for (least in listOf(Legible.WORDS, Legible.MARKS))
                assertTrue("%x on %x".format(ink, paper), Legible.reads(Legible.readable(ink, paper, least), paper, least))
            for (rule in listOf((paper and 0xFFFFFF) or 0x55000000, 0x553A6EA5, 0x66E9E2D0))
                assertTrue("ruling %x on %x".format(rule, paper), Legible.reads(Legible.readable(rule, paper, Legible.RULING), paper, Legible.RULING))
        }
    }

    @Test fun theFixKeepsHueAndSeeThrough() {
        val fixed = Legible.readable(0x55A9C2E0, cream, Legible.RULING)
        assertEquals(0x55, fixed ushr 24)
        assertTrue("still blue", (fixed and 255) > ((fixed shr 16) and 255))
    }
}
