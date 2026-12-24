package app.gumpaper.core.model

// Spec: RULER-05

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNull

class RulerStyleTest {
    @Test fun comesBackAsItWasSaved() {
        for (m in RulerMaterial.entries) for (p in RulerStyle.PATTERNS) for (f in Finish.entries) {
            val s = RulerStyle(m, 0xFF102030.toInt(), p, 0xFFABCDEF.toInt(), ticks = m == RulerMaterial.BRASS, lengthMm = 300, finish = f)
            assertEquals(s, RulerStyle.decode(s.encode()))
        }
    }

    @Test fun missingPartsTakeTheirDefaults() {
        assertEquals(RulerStyle(RulerMaterial.BRASS), RulerStyle.decode("ruler;material=brass"))
        assertNull(RulerStyle.decode(LetterStyle().encode()))
    }

    @Test fun aNewMaterialBringsItsColour() {
        assertEquals(RulerMaterial.BRASS.argb, RulerStyle(argb = 0xFF112233.toInt()).madeOf(RulerMaterial.BRASS).argb)
        assertEquals(0xFF112233.toInt(), RulerStyle(argb = 0xFF112233.toInt()).madeOf(RulerMaterial.WOOD).argb)
    }
}
