package app.gumpaper.store

// Spec: TOOL-06, ENG-12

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

    /** ENG-12: every style snapshot carries a finish (matte in Phase 1); later finishes need no migration. */
    @Test fun finishIsCarriedAndDefaultsToMatte() {
        val pen = BrushStyle(ToolType.PEN, 0xFF2B3A67.toInt(), 0.5f)
        assertEquals(app.gumpaper.core.model.Finish.MATTE, pen.finish)
        for (f in app.gumpaper.core.model.Finish.entries) {
            val s = pen.copy(finish = f)
            assertEquals(f, BrushStyleCodec.decode(BrushStyleCodec.encode(s)).finish)
        }
        val old = BrushStyleCodec.encode(pen).replace("finish=matte;", "")
        assertEquals(app.gumpaper.core.model.Finish.MATTE, BrushStyleCodec.decode(old).finish, "a style saved without the field reads as matte")
    }
}
