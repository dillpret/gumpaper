package app.gumpaper.store

// Spec: TOOL-06

import app.gumpaper.core.model.Body
import app.gumpaper.core.model.BrushStyle
import app.gumpaper.core.model.ToolType
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

class BrushStyleCodecTest {
    @Test fun bodyLookRoundTripsAndDefaultKeepsOldText() {
        val soft = BrushStyle(ToolType.PEN, 0xFF2B3A67.toInt(), 0.5f)
        assertFalse("body" in BrushStyleCodec.encode(soft), "default body must not change saved styles")
        assertEquals(
            "argb=ff2b3a67;cap=0.7;finish=matte;grain=0.0;hardness=0.5;nib=round;nibAngle=0.0;opacity=1.0;pressureWidth=false;size=0.5;tool=pen",
            BrushStyleCodec.encode(soft),
        )
        for (b in Body.entries) {
            val s = soft.copy(body = b)
            assertEquals(s, BrushStyleCodec.decode(BrushStyleCodec.encode(s)))
        }
        assertTrue("body=pop" in BrushStyleCodec.encode(soft.copy(body = Body.POP)))
    }
}
