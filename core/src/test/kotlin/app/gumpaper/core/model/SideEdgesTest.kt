package app.gumpaper.core.model

// Spec: OBJECT-32, AC-62

import app.gumpaper.core.MmSize
import app.gumpaper.core.model.CutEdge.*
import kotlin.math.abs
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNull
import kotlin.test.assertTrue

class SideEdgesTest {
    private val size = MmSize(90.0, 60.0)
    private fun area(r: DoubleArray): Double { var a = 0.0; val n = r.size / 2; for (i in 0 until n) { val j = (i + 1) % n; a += r[2 * i] * r[2 * j + 1] - r[2 * j] * r[2 * i + 1] }; return abs(a / 2) }
    private fun ObjectLook.cut() = ObjectShape.outline(size, this)!!

    /** Whether any two of [r]'s sides that are not neighbours cross. */
    private fun crosses(r: DoubleArray): Boolean {
        val n = r.size / 2
        fun side(a: Int, b: Int, c: Int): Double { val i = a % n; val j = b % n; val k = c % n; return (r[2 * j] - r[2 * i]) * (r[2 * k + 1] - r[2 * i + 1]) - (r[2 * j + 1] - r[2 * i + 1]) * (r[2 * k] - r[2 * i]) }
        for (i in 0 until n) for (j in i + 2 until n) if (!(i == 0 && j == n - 1) && side(i, i + 1, j) * side(i, i + 1, j + 1) < -1e-9 && side(j, j + 1, i) * side(j, j + 1, i + 1) < -1e-9) return true
        return false
    }

    @Test fun `only the chosen side is torn`() {
        val o = ObjectLook(seed = 5).edged(Side.BOTTOM, TORN).cut()
        assertTrue((1..899).all { o.contains(it / 10.0, 0.05) }, "the top is whole")
        assertTrue((1..570).all { o.contains(0.05, it / 10.0) && o.contains(89.95, it / 10.0) }, "so are the sides, down to the tear")
        assertTrue((1..899).none { o.contains(it / 10.0, 59.99) } || (1..899).count { o.contains(it / 10.0, 59.9) } < 90, "the foot is not")
    }

    @Test fun `holes can run along the top`() {
        val o = ObjectLook(seed = 5).edged(Side.TOP, NOTEBOOK).cut()
        assertEquals(15, (1..899).map { o.contains(it / 10.0, 3.0) }.zipWithNext().count { (a, b) -> a && !b }, "one about every 6 mm of 90")
        assertTrue((60..599).all { o.contains(0.05, it / 10.0) })
    }

    @Test fun `two different edges meet cleanly in every corner`() {
        for (shape in listOf(CutShape.RECT, CutShape.ROUNDED)) for (a in CutEdge.entries) for (b in CutEdge.entries) for (frame in listOf(FrameStyle.NONE, FrameStyle.POLAROID)) {
            val look = ObjectLook(shape = shape, cornerMm = 6.0, sides = EdgeSides(a, b, a, b), seed = 7, frame = frame, frameMm = if (frame == FrameStyle.NONE) 0.0 else 4.0)
            val o = look.cut(); val whole = ObjectShape.outline(size, look.edged(STRAIGHT)) ?: Outline.rect(90.0, 60.0); val r = o.rings.single(); val at = "$shape $a $b $frame"
            assertTrue(area(r) > area(whole.rings[0]) * 0.88, "$at lost too much paper"); assertTrue(!crosses(r), "$at crosses itself")
            val w = whole.bounds.outset(1e-6); assertTrue(o.bounds.let { it.minX >= w.minX && it.minY >= w.minY && it.maxX <= w.maxX && it.maxY <= w.maxY }, "$at grew")
            // No horn: straight in from each corner the paper begins once and goes on.
            for ((x, dx) in listOf(w.minX to 1, w.maxX to -1)) for ((y, dy) in listOf(w.minY to 1, w.maxY to -1)) {
                val on = (0..60).map { o.contains(x + dx * it * 0.1, y + dy * it * 0.1) }
                assertTrue(on.zipWithNext().count { (p, q) -> p != q } <= 1 || NOTEBOOK in listOf(a, b), "$at has a sliver in a corner")
            }
            val f = ObjectShape.tornFace(size, look).rings[0]; val past = (f.indices step 2).count { o.bounds.contains(f[it], f[it + 1]) && !o.contains(f[it], f[it + 1]) }
            assertTrue(shape != CutShape.RECT || NOTEBOOK in listOf(a, b) || past < f.size / 2 * 0.06, "$at: $past of ${f.size / 2} points of the face stand past the tear")
        }
    }

    @Test fun `words get room only beside the sides that bite`() {
        val b = ObjectLook(seed = 5).edged(Side.LEFT, TORN).roundWords().cut()
        assertTrue(b.bounds.minX in -1.8..-0.3); assertEquals(90.0, b.bounds.maxX, 1e-9); assertEquals(0.0, b.bounds.minY, 1e-9); assertEquals(60.0, b.bounds.maxY, 1e-9)
        assertTrue((1..599).all { b.contains(1.0, it / 10.0) }, "no word is cut")
    }

    @Test fun `an oval keeps one edge all round and a rectangle gets its sides back`() {
        val look = ObjectLook(seed = 5).edged(Side.BOTTOM, TORN); val oval = look.copy(shape = CutShape.OVAL)
        assertNull(oval.cutSides); assertEquals(ObjectLook(shape = CutShape.OVAL, edge = TORN, seed = 5).cut(), oval.cut())
        assertEquals(look.cut(), oval.copy(shape = CutShape.RECT).cut())
    }

    @Test fun `picking sides one by one and all at once agree`() {
        var l = ObjectLook().edged(Side.TOP, NOTEBOOK); assertEquals(EdgeSides(NOTEBOOK, STRAIGHT, STRAIGHT, STRAIGHT), l.sides)
        l = l.edged(Side.TOP, STRAIGHT); assertNull(l.sides); assertEquals(STRAIGHT, l.edge)
        assertEquals(ObjectLook().edged(NOTEBOOK), ObjectLook().edged(Side.LEFT, NOTEBOOK), "holes on the left are the plain notebook edge")
        assertEquals(EdgeSides(TORN, STRAIGHT, TORN, TORN), ObjectLook(edge = TORN).edged(Side.RIGHT, STRAIGHT).sides)
        assertEquals(ObjectLook(edge = DECKLED), ObjectLook().edged(Side.TOP, TORN).edged(DECKLED))
        val all = Side.entries.fold(ObjectLook()) { x, s -> x.edged(s, TORN) }; assertEquals(ObjectLook(edge = TORN), all)
    }

    @Test fun `new choices survive storage and old looks are stored as they were`() {
        val look = ObjectLook(borderMm = 2.0, borderArgb = 0xFF102030.toInt(), inside = Inside.COLOUR, insideArgb = 0xFFFFE040.toInt()).edged(Side.TOP, NOTEBOOK).edged(Side.RIGHT, TORN)
        assertEquals(look, LookCodec.decode(LookCodec.encode(look)))
        val old = "border=2.0;edge=torn;seed=9"; assertEquals(old, LookCodec.encode(LookCodec.decode(old)))
        // What version 1.0 showed inside a drawn sticker.
        assertEquals(Inside.BORDER, LookCodec.decode(old).insideNow); assertEquals(Inside.CLEAR, ObjectLook().insideNow)
    }

    @Test fun `torn tape is different at each end and on every strip and never changes`() {
        val s = MmSize(60.0, 15.0)
        fun end(seed: Int, right: Boolean) = TapeShape.outline(s, TapeEnd.TORN, seed)!!.rings[0].let { r -> (r.indices step 2).filter { (r[it] > 30) == right }.sortedBy { r[it + 1] }.map { if (right) 60 - r[it] else r[it] } }
        val ends = (1..3).flatMap { listOf(end(it, true), end(it, false)) }
        for (i in ends.indices) for (j in 0 until i) assertTrue(ends[i].zip(ends[j]).maxOf { (a, b) -> abs(a - b) } > 0.4, "ends $i and $j are alike")
        assertEquals(TapeShape.outline(s, TapeEnd.TORN, 3), TapeShape.outline(s, TapeEnd.TORN, 3))
        assertEquals(end(3, false), TapeShape.outline(MmSize(90.0, 15.0), TapeEnd.TORN, 3)!!.rings[0].let { r -> (r.indices step 2).filter { r[it] < 45 }.sortedBy { r[it + 1] }.map { r[it] } }, "pulling it longer leaves the other end")
        assertTrue(TapeShape.outline(s, TapeEnd.TORN, 3)!!.bounds.let { it.minX >= 0 && it.maxX <= 60 && it.maxY <= 15.0 && it.width > 52 })
    }

    @Test fun `a line that almost closes goes round its inside and a wide opening does not`() {
        val w = 80; val h = 80
        fun ring(open: Double) = IntArray(w * h) { i -> val x = i % w - 40.0; val y = i / w - 40.0; val d = Math.hypot(x, y); if (d in 24.0..28.0 && !(x > 0 && abs(y) < open / 2)) 255 else 0 }
        fun inside(a: IntArray) = Contour.around(a, w, h, 10f).any { Outline(listOf(it)).contains(40.0, 40.0) }
        assertTrue(inside(ring(0.0))); assertTrue(inside(ring(7.0))); assertTrue(!inside(ring(20.0)))
        assertEquals(area(Contour.ofAlpha(ring(20.0), w, h, 0f)[0]), area(Contour.around(ring(20.0), w, h, 10f)[0]), 1.0, "an open line is cut as it was drawn")
    }
}
