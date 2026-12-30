package app.gumpaper.core.model

// Spec: OBJECT-17, OBJECT-18, OBJECT-19, OBJECT-20, OBJECT-21, OBJECT-24

import app.gumpaper.core.Id
import app.gumpaper.core.MmRect
import app.gumpaper.core.MmSize
import app.gumpaper.core.edit.Edit
import app.gumpaper.core.edit.EditCodec
import app.gumpaper.core.edit.Op
import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.cos
import kotlin.math.hypot
import kotlin.math.sin
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNull
import kotlin.test.assertTrue

class ObjectShapeTest {
    private val size = MmSize(90.0, 60.0)
    private fun area(r: DoubleArray): Double { var a = 0.0; val n = r.size / 2; for (i in 0 until n) { val j = (i + 1) % n; a += r[2 * i] * r[2 * j + 1] - r[2 * j] * r[2 * i + 1] }; return abs(a / 2) }

    @Test fun `a plain sheet needs no stored outline`() = assertNull(ObjectShape.outline(size, ObjectLook()))

    @Test fun `every shape and edge stays inside its straight cut and keeps its middle`() {
        for (shape in listOf(CutShape.RECT, CutShape.ROUNDED, CutShape.OVAL)) for (edge in CutEdge.entries) for (frame in FrameStyle.entries) {
            val look = ObjectLook(shape = shape, edge = edge, frame = frame, frameMm = if (frame == FrameStyle.NONE) 0.0 else 4.0, seed = 5)
            val o = ObjectShape.outline(size, look) ?: continue
            val straight = ObjectShape.outline(size, look.copy(edge = CutEdge.STRAIGHT)) ?: Outline.rect(90.0, 60.0)
            val b = straight.bounds.outset(1e-6)
            assertTrue(o.bounds.minX >= b.minX && o.bounds.maxX <= b.maxX && o.bounds.minY >= b.minY && o.bounds.maxY <= b.maxY, "$shape $edge $frame grew to ${o.bounds}")
            assertTrue(o.contains(45.0, 30.0))
            assertTrue(o.rings[0].size / 2 < 1600, "$shape $edge has ${o.rings[0].size / 2} points")
            assertTrue(area(o.rings[0]) > area(straight.rings[0]) * 0.9, "$shape $edge $frame lost too much paper")
            assertEquals(o, ObjectShape.outline(size, look), "the same every time it is drawn")
        }
    }

    @Test fun `edges already cut never change`() {
        // The third point of each edge: torn and notebook as version 0.4 cut them, the others as 0.1 did. If this fails, everybody's torn paper has moved.
        fun third(e: CutEdge) = ObjectShape.outline(size, ObjectLook(edge = e, seed = 5))!!.rings[0].let { r -> "%.3f %.3f".format(java.util.Locale.ROOT, r[4], r[5]) }
        assertEquals("TORN 2.300 1.020, DECKLED 2.200 0.657, SCALLOPED 2.878 0.371, PINKED 3.728 1.300, NOTEBOOK 0.359 59.328", (CutEdge.entries - CutEdge.STRAIGHT).joinToString { "$it ${third(it)}" })
    }

    @Test fun `a notebook edge has ripped holes down its left side only`() {
        val o = ObjectShape.outline(size, ObjectLook(edge = CutEdge.NOTEBOOK, seed = 5))!!
        val holes = (1..599).map { o.contains(3.0, it / 10.0) }.zipWithNext().count { (a, b) -> a && !b }
        assertEquals(10, holes, "one about every 6 mm of 60")
        assertTrue((1..599).all { o.contains(89.9, it / 10.0) && o.contains(5.0, it / 10.0) }, "the rest of the sheet is whole")
        assertTrue((60..890).all { o.contains(it / 10.0, 0.1) && o.contains(it / 10.0, 59.9) }, "top and foot are clean")
        // Each hole is ripped open to the edge, so nothing of it is left standing as a ring of its own.
        assertEquals(1, o.rings.size)
    }

    @Test fun `a notebook edge beside words leaves them room on that side only`() {
        val b = ObjectShape.outline(size, ObjectLook(edge = CutEdge.NOTEBOOK, seed = 5).roundWords())!!
        assertTrue(b.bounds.minX < -3.0); assertEquals(90.0, b.bounds.maxX, 1e-9); assertEquals(0.0, b.bounds.minY, 1e-9); assertEquals(60.0, b.bounds.maxY, 1e-9)
        assertTrue((1..599).all { b.contains(1.0, it / 10.0) }, "no hole reaches the words")
        val f = ObjectShape.tornFace(size, ObjectLook(edge = CutEdge.NOTEBOOK, seed = 5).roundWords())
        assertTrue(area(b.rings[0]) - area(f.rings[0]) in 1.0..60.0, "only the ripped ends show the paper's core")
    }

    @Test fun `a torn face lies inside the tear and never crosses it`() {
        for (shape in listOf(CutShape.RECT, CutShape.ROUNDED, CutShape.OVAL)) for (seed in 1..20) {
            val look = ObjectLook(shape = shape, edge = CutEdge.TORN, seed = seed); val o = ObjectShape.outline(size, look)!!; val f = ObjectShape.tornFace(size, look)
            val r = f.rings[0]; val out = (r.indices step 2).count { !o.contains(r[it], r[it + 1]) }
            assertTrue(out < r.size / 2 * 0.03, "$shape $seed: $out of ${r.size / 2} points stand past the tear")
            assertTrue(area(o.rings[0]) - area(r) < 0.05 * area(o.rings[0]), "the core is a thin strip, not a border")
        }
    }

    @Test fun `a frame takes ink and a Polaroid has room for a caption at its foot`() {
        val o = ObjectShape.outline(size, ObjectLook(frame = FrameStyle.POLAROID, frameMm = 5.0))!!
        assertTrue(o.contains(45.0, 60.0 + 12.0), "the strip below the picture is part of the object")
        assertFalse(o.contains(45.0, -6.0))
        assertEquals(MmRect(-5.0, -5.0, 95.0, 60.0 + 5.0 * ObjectLook.POLAROID_FOOT), o.bounds.let { MmRect(Math.round(it.minX * 1e6) / 1e6, Math.round(it.minY * 1e6) / 1e6, Math.round(it.maxX * 1e6) / 1e6, Math.round(it.maxY * 1e6) / 1e6) })
    }

    @Test fun `cropping keeps the whole picture's millimetres`() {
        val o = ObjectShape.outline(size, ObjectLook(crop = MmRect(20.0, 10.0, 50.0, 40.0)))!!
        assertTrue(o.contains(21.0, 11.0)); assertFalse(o.contains(10.0, 11.0))
        assertEquals(MmRect(20.0, 10.0, 50.0, 40.0), o.bounds)
    }

    @Test fun `a border round a freehand cut is even on all sides`() {
        val cut = Outline(listOf(DoubleArray(80) { i -> val a = 2 * PI * (i / 2) / 40; if (i % 2 == 0) 30 + 20 * cos(a) else 30 + 20 * sin(a) }))
        val g = ObjectShape.outline(size, ObjectLook(shape = CutShape.FREE, cut = cut, borderMm = 3.0))!!
        assertEquals(1, g.rings.size)
        for (i in g.rings[0].indices step 2) assertEquals(23.0, hypot(g.rings[0][i] - 30, g.rings[0][i + 1] - 30), 0.25)
    }

    @Test fun `a drawn face is one sticker with paper behind it`() {
        fun box(a: Double, b: Double) = doubleArrayOf(a, a, b, a, b, b, a, b)
        // Its outline has an outside and an inside, a mouth inside that, and a separate dot beside it.
        val dot = doubleArrayOf(50.0, 0.0, 52.0, 0.0, 52.0, 2.0)
        assertEquals(listOf(box(0.0, 40.0).toList(), dot.toList()), Contour.outside(listOf(box(2.0, 38.0), box(0.0, 40.0), box(18.0, 22.0), dot)).map { it.toList() })
    }

    @Test fun `a clear picture's edge is found round its solid part, holes kept`() {
        val w = 60; val h = 50
        val a = IntArray(w * h) { i -> val d = hypot(i % w - 30.0, i / w - 25.0); if (d < 18 && d > 7) 255 else 0 }
        val rings = Contour.ofAlpha(a, w, h, 0f)
        assertEquals(2, rings.size)
        assertEquals(PI * 18 * 18, area(rings[0]), 40.0); assertEquals(PI * 49, area(rings[1]), 20.0)
        assertTrue(Outline(rings).contains(30.0, 12.0)); assertFalse(Outline(rings).contains(30.0, 25.0))
        assertEquals(1, Contour.ofAlpha(a, w, h, 8f).size, "a border wider than the hole closes it")
        assertTrue(Contour.ofAlpha(IntArray(w * h), w, h, 3f).isEmpty())
    }

    private fun obj(look: ObjectLook) = PlacedObject(
        Surface(Id.new(), Id.new(), SurfaceKind.PHOTO, parent = Id.new(), orderKey = "", size = size, createdAt = 1, modifiedAt = 1), look, 12.5, -3.0, rotDeg = 30f, scale = 1.5f,
    )

    @Test fun `looks and placed objects survive storage`() {
        val look = ObjectLook(
            picture = "ab".repeat(32), crop = MmRect(1.0, 2.0, 30.0, 40.5), shape = CutShape.FREE, cut = Outline.rect(MmRect(3.0, 3.0, 20.0, 20.0)), edge = CutEdge.TORN,
            frame = FrameStyle.PRINT, frameMm = 3.0, frameArgb = 0xFF102030.toInt(), paperArgb = 0x80FFEEDD.toInt(), ruling = SheetRuling.GRID, rulingMm = 5.0,
            pattern = SheetPattern.GINGHAM, material = Material.VELLUM, seeThrough = 0.6f, finish = Finish.GLOSSY, crinkled = true, borderMm = 2.0, seed = 9,
        )
        assertEquals(look, LookCodec.decode(LookCodec.encode(look)))
        assertEquals("", LookCodec.encode(ObjectLook())); assertEquals(ObjectLook(), LookCodec.decode(""))
        assertTrue("see=0.9" in LookCodec.encode(ObjectLook(material = Material.CLEAR)), "a placed piece keeps its values when presets are retuned")
        val a = obj(look).looking(look); val b = a.placedAt(xMm = 40.0).looking(look.copy(crop = null))
        val e = Edit(Id.new(), Id.new(), listOf(Op.AddObject(a), Op.SetObject(a, b), Op.RemoveObject(b)))
        val back = EditCodec.decode(EditCodec.encode(e))
        assertEquals(a, (back.ops[0] as Op.AddObject).item); assertEquals(b, (back.ops[1] as Op.SetObject).to); assertEquals(b, (back.ops[2] as Op.RemoveObject).item)
        assertEquals(setOf(a.book to look.picture!!), e.pictures())
        assertEquals(a, ((back.inverse().ops[1] as Op.SetObject).to))
    }

    @Test fun `a turned and scaled object knows what is on it`() {
        val o = obj(ObjectLook(crop = MmRect(20.0, 10.0, 50.0, 40.0))).let { it.looking(it.look) }
        val p = o.placement.toView(35.0, 25.0)
        val l = o.placement.toLocal(p.x, p.y)
        assertTrue(o.holds(l.x, l.y)); assertFalse(o.holds(5.0, 5.0)); assertTrue(o.holds(18.0, 20.0, slopMm = 3.0))
        assertEquals(p.x, o.centre.x, 1e-9)
        assertTrue(o.corners.all { o.area().outset(1e-9).contains(it.x, it.y) })
    }
}
