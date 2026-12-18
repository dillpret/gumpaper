package app.gumpaper.core

// Spec: ENG-03, ENG-04

import kotlin.math.abs
import kotlin.random.Random
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertNull
import kotlin.test.assertTrue

class StrokeCodecTest {
    private fun stroke(n: Int, seed: Int, pressure: Boolean, time: Boolean): StrokePoints {
        val r = Random(seed)
        var x = r.nextDouble(-500.0, 500.0); var y = r.nextDouble(0.0, 30_000.0)
        val xs = FloatArray(n); val ys = FloatArray(n)
        for (i in 0 until n) { x += r.nextDouble(-0.4, 0.6); y += r.nextDouble(-0.3, 0.3); xs[i] = x.toFloat(); ys[i] = y.toFloat() }
        return StrokePoints(
            xs, ys,
            if (pressure) FloatArray(n) { r.nextFloat() } else null,
            if (time) IntArray(n) { it * 4 } else null,
        )
    }

    @Test fun roundTripWithinQuantisation() {
        val s = stroke(300, 1, pressure = true, time = true)
        val d = StrokeCodec.decode(StrokeCodec.encode(s))
        assertEquals(s.size, d.size)
        for (i in 0 until s.size) {
            assertTrue(abs(s.xs[i] - d.xs[i]) <= 0.006f, "x $i")
            assertTrue(abs(s.ys[i] - d.ys[i]) <= 0.006f, "y $i")
            assertTrue(abs(s.pressure!![i] - d.pressure!![i]) <= 0.001f, "p $i")
            assertEquals(s.timeMs!![i], d.timeMs!![i])
        }
    }

    @Test fun reEncodingIsStable() {
        val once = StrokeCodec.encode(stroke(200, 2, pressure = true, time = false))
        val twice = StrokeCodec.encode(StrokeCodec.decode(once))
        assertTrue(once.contentEquals(twice))
    }

    @Test fun optionalChannelsStayAbsent() {
        val d = StrokeCodec.decode(StrokeCodec.encode(stroke(10, 3, pressure = false, time = false)))
        assertNull(d.pressure); assertNull(d.timeMs)
    }

    @Test fun isCompact() {
        // Typical handwriting: points about 0.3 mm apart. Should be far below 4 floats per point.
        val bytes = StrokeCodec.encode(stroke(1000, 4, pressure = true, time = false))
        assertTrue(bytes.size < 1000 * 6, "size ${bytes.size}")
    }

    @Test fun rejectsCorruptData() {
        val bytes = StrokeCodec.encode(stroke(20, 5, pressure = true, time = true))
        assertFailsWith<IllegalArgumentException> { StrokeCodec.decode(bytes.copyOf(bytes.size - 3)) }
        assertFailsWith<IllegalArgumentException> { StrokeCodec.decode(byteArrayOf(9, 0, 0)) }
    }

    @Test fun formatOneIsFrozen() {
        // Golden bytes: if this changes, stored ink would decode differently. Add format 2 instead.
        val s = StrokePoints(floatArrayOf(0f, 1.25f, 1.2f), floatArrayOf(10f, 10f, 9.99f), floatArrayOf(0.5f, 1f, 0f), intArrayOf(0, 5, 9))
        val hex = StrokeCodec.encode(s).joinToString("") { "%02x".format(it) }
        assertEquals("01030300d00f800800fa0100fe07050901fd0f04", hex)
    }
}
