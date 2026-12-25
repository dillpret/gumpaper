package app.gumpaper.core.model

// Spec: TOOL-01

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNull

class EraserStyleTest {
    @Test fun comesBackAsItWasSaved() {
        for (k in EraserKind.entries) for (p in EraserStyle.PATTERNS) {
            val s = EraserStyle(k, 0xFF102030.toInt(), 0xFFABCDEF.toInt(), p, 0xFF112233.toInt())
            assertEquals(s, EraserStyle.decode(s.encode()))
        }
    }

    @Test fun missingPartsTakeTheirDefaults() {
        assertEquals(EraserStyle(EraserKind.BLOCK), EraserStyle.decode("eraser;kind=block"))
        assertNull(EraserStyle.decode(RulerStyle().encode())); assertNull(RulerStyle.decode(EraserStyle().encode()))
    }

    @Test fun anotherKindBringsItsColour() {
        assertEquals(EraserKind.BLOCK.argb, EraserStyle(argb = 0xFF112233.toInt()).ofKind(EraserKind.BLOCK).argb)
        assertEquals(0xFF112233.toInt(), EraserStyle(argb = 0xFF112233.toInt()).ofKind(EraserKind.SLEEVE).argb)
    }
}
