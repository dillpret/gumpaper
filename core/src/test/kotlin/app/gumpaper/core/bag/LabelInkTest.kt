package app.gumpaper.core.bag

// Spec: TOOL-05, BAG-02

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

class LabelInkTest {
    @Test fun encodesAndErasesWholeStrokes() {
        val a = LabelInk.Stroke(0xFF000000.toInt(), 0.6f, floatArrayOf(2f, 2f, 10f, 2f))
        val b = LabelInk.Stroke(0xFFAA0000.toInt(), 1.0f, floatArrayOf(30f, 10f))
        val ink = LabelInk.EMPTY.plus(a).plus(b)
        val back = LabelInk.decode(ink.encode())
        assertEquals(2, back.strokes.size)
        assertEquals(0xFFAA0000.toInt(), back.strokes[1].argb)
        assertEquals(10f, back.strokes[0].xy[2], 0.01f)
        assertEquals(1, ink.erase(6f, 2.5f, 0.5f).strokes.size, "a stroke under the eraser goes whole")
        assertEquals(2, ink.erase(20f, 15f, 0.5f).strokes.size, "nothing under the eraser stays")
        assertTrue(LabelInk.decode(null).isEmpty)
    }
}
