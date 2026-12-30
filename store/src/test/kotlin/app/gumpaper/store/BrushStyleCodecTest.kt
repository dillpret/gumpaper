package app.gumpaper.store

// Spec: TOOL-06, ENG-12, TOOL-09

import app.gumpaper.core.model.Body
import app.gumpaper.core.model.BrushStyle
import app.gumpaper.core.model.Finish
import app.gumpaper.core.model.InkTexture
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

    /** TOOL-10: a look saved before smoothing smooths lightly. */
    @Test fun smoothingRoundTripsAndDefaultsToLight() {
        val pen = BrushStyle(ToolType.PEN, 0xFF2B3A67.toInt(), 0.5f)
        assertFalse("smoothing" in BrushStyleCodec.encode(pen))
        assertEquals(BrushStyle.LIGHT_SMOOTHING, BrushStyleCodec.decode(BrushStyleCodec.encode(pen)).smoothing)
        for (v in listOf(0f, 0.6f, 1f)) assertEquals(v, BrushStyleCodec.decode(BrushStyleCodec.encode(pen.copy(smoothing = v))).smoothing)
    }

    /** ENG-12: every style snapshot carries a finish (matte in Phase 1); later finishes need no migration. */
    @Test fun finishIsCarriedAndDefaultsToMatte() {
        val pen = BrushStyle(ToolType.PEN, 0xFF2B3A67.toInt(), 0.5f)
        assertEquals(Finish.MATTE, pen.finish)
        for (f in Finish.entries) {
            val s = pen.copy(finish = f)
            assertEquals(f, BrushStyleCodec.decode(BrushStyleCodec.encode(s)).finish)
        }
        val old = BrushStyleCodec.encode(pen).replace("finish=matte;", "")
        assertEquals(Finish.MATTE, BrushStyleCodec.decode(old).finish, "a style saved without the field reads as matte")
    }

    /** Edge texture for pens and highlighters (owner 2026-12-20): the default keeps old styles' text and hash. */
    @Test fun inkTextureRoundTripsAndDefaultKeepsOldText() {
        val pen = BrushStyle(ToolType.PEN, 0xFF2B3A67.toInt(), 0.5f)
        assertFalse("texture" in BrushStyleCodec.encode(pen))
        assertFalse(pen.texturedEdges, "pens stay smooth unless given grain")
        for (t in InkTexture.entries) {
            val s = pen.copy(grain = 0.4f, texture = t)
            assertTrue(s.texturedEdges)
            assertEquals(s, BrushStyleCodec.decode(BrushStyleCodec.encode(s)))
        }
        assertTrue("texture=dry" in BrushStyleCodec.encode(pen.copy(texture = InkTexture.DRY)))
    }
}
