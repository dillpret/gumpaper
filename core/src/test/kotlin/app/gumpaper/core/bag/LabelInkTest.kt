package app.gumpaper.core.bag

// Spec: TOOL-05, BAG-02

import app.gumpaper.core.Id
import java.io.ByteArrayOutputStream
import java.io.DataOutputStream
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

    @Test fun objectInkKeepsLookPressureAndTiming() {
        val style = Id.new()
        val s = LabelInk.Stroke(0xFF112233.toInt(), 0.5f, floatArrayOf(1f, 2f, 3f, 4f, 5f, 6f), style, floatArrayOf(0.2f, 0.6f, 1f), intArrayOf(0, 8, 16))
        val back = LabelInk.decode(LabelInk.BLANK.plus(s).encode())
        assertEquals(LabelInk.Space.OBJECT, back.space)
        assertEquals(style, back.strokes[0].style)
        assertEquals(0.6f, back.strokes[0].pressure!![1], 0.01f)
        assertEquals(16, back.strokes[0].timeMs!![2])
        // A rubbed-out object label stays a blank tape, not "no label".
        assertTrue(!LabelInk.decode(back.erase(3f, 4f, 1f).encode()).isEmpty)
    }

    @Test fun whereItIsDrawnHasAFixedNumber() {
        assertEquals(listOf(0, 1), listOf(LabelInk.Space.STRIP, LabelInk.Space.OBJECT).map { it.code })
        for (s in LabelInk.Space.entries) assertEquals(s.code, LabelInk(listOf(LabelInk.Stroke(-1, 1f, floatArrayOf(1f, 1f))), s).encode()[1].toInt())
    }

    @Test fun readsFormatOneLabels() {
        val bytes = ByteArrayOutputStream().also { out ->
            DataOutputStream(out).use { o -> o.writeByte(1); o.writeInt(1); o.writeInt(-1); o.writeFloat(0.6f); o.writeInt(2); for (v in listOf(100, 200, 300, 400)) o.writeShort(v) }
        }.toByteArray()
        val l = LabelInk.decode(bytes)
        assertEquals(LabelInk.Space.STRIP, l.space)
        assertEquals(3f, l.strokes[0].xy[2], 0.001f)
    }

    // Spec: BAG-03
    @Test fun starterTabPicturesAreInkInsideTheTab() {
        for (icon in listOf("book", "notebook", "pen", "pencil", "highlighter", "wax", "tape", "sticker", "star", "heart", "leaf")) {
            val ink = TabInk.starter(icon, 28f, 11f)
            assertTrue(ink.hasInk, icon)
            assertEquals(LabelInk.Space.OBJECT, ink.space)
            for (st in ink.strokes) for (i in 0 until st.points) {
                assertTrue(st.xy[i * 2] in 0f..28f && st.xy[i * 2 + 1] in 0f..11f, "$icon stays on the tab")
            }
        }
    }

    @Test fun stripLabelsBecomeObjectInkWhereTheyWereDrawn() {
        val strip = LabelInk.EMPTY.plus(LabelInk.Stroke(-1, 1f, floatArrayOf(0f, 10f, 60f, 10f)))
        val flat = strip.toObject(0f, 0f, 30f, 10f)
        assertEquals(LabelInk.Space.OBJECT, flat.space)
        assertEquals(30f, flat.strokes[0].xy[2], 0.01f)
        assertEquals(0.5f, flat.strokes[0].widthMm, 0.01f)
        // Turned: the strip runs up the box, its start at the bottom.
        val up = strip.toObject(-5f, 0f, 5f, 30f, turned = true)
        assertEquals(30f, up.strokes[0].xy[1], 0.01f)
        assertEquals(0f, up.strokes[0].xy[3], 0.01f)
    }
}
