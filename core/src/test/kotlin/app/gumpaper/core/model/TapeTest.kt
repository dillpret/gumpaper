package app.gumpaper.core.model

// Spec: OBJECT-10, OBJECT-11, OBJECT-12, OBJECT-13, OBJECT-14, OBJECT-15, OBJECT-22, OBJECT-23, OBJECT-24, AC-10, AC-11

import app.gumpaper.core.Id
import app.gumpaper.core.MmRect
import app.gumpaper.core.MmSize
import app.gumpaper.core.ink.Placement2D
import app.gumpaper.core.ink.Region
import app.gumpaper.core.ink.StrokeInput
import app.gumpaper.core.ink.StrokeSplitter
import app.gumpaper.core.ink.SurfacePlacement
import app.gumpaper.core.ink.SurfaceStack
import kotlin.math.abs
import kotlin.math.hypot
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

class TapeTest {
    private val page = Id.new(); private val book = Id.new()
    private var clock = 1L

    private fun thing(kind: SurfaceKind, x: Double, y: Double, w: Double, h: Double, look: ObjectLook = ObjectLook()): PlacedObject {
        val t = clock++
        return PlacedObject(Surface(Id.new(), book, kind, parent = page, orderKey = "", size = MmSize(w, h), createdAt = t, modifiedAt = t), look, x, y).looking(look)
    }
    private fun photo(x: Double, y: Double, w: Double = 40.0, h: Double = 30.0) = thing(SurfaceKind.PHOTO, x, y, w, h)
    private val roll = Sheet(ObjectLook(tapeEnd = TapeEnd.JAGGED).madeOf(Material.WASHI), MmSize(50.0, 12.0))
    /** Tape pulled along the middle line from ([x0], [y0]) to ([x1], [y1]). */
    private fun tape(x0: Double, y0: Double, x1: Double, y1: Double) = TapeShape.strip(TapeShape.pull(x0, y0, x1, y1, 12.0), roll, Id.new(), page, book, clock++)!!
    private fun List<Placed>.ids() = map { it.id }.toSet()

    // ---- Pulling a strip ----

    /** RULER-03: tape along a ruler ends where its line leaves the paper, so it never bends off the line. */
    @Test fun aRuledPullStopsWhereItsLineLeavesThePaper() {
        val paper = MmRect(0.0, 0.0, 100.0, 200.0)
        assertEquals(1.0, TapeShape.reach(10.0, 10.0, 90.0, 190.0, paper), 1e-9)
        assertEquals(0.5, TapeShape.reach(50.0, 50.0, 150.0, 60.0, paper), 1e-9)
        assertEquals(0.25, TapeShape.reach(50.0, 50.0, -10.0, -150.0, paper), 1e-9)
    }

    @Test fun aStripRunsAlongThePullWithThePenInItsMiddle() {
        val p = TapeShape.pull(10.0, 20.0, 40.0, 60.0, 12.0)
        assertEquals(50.0, p.lengthMm, 1e-9)
        val o = TapeShape.strip(p, roll, Id.new(), page, book, 1)!!
        for ((t, x, y) in listOf(Triple(0.0, 10.0, 20.0), Triple(50.0, 40.0, 60.0))) {
            val v = o.placement.toView(t, 6.0)
            assertEquals(0.0, hypot(v.x - x, v.y - y), 1e-5, "end at $t")
        }
    }

    @Test fun aNearlyLevelPullLiesLevelWhicheverWayItGoes() {
        assertEquals(0f, TapeShape.pull(0.0, 0.0, 100.0, 3.0, 10.0).rotDeg)
        assertEquals(180f, TapeShape.pull(100.0, 0.0, 0.0, -3.0, 10.0).rotDeg)
        assertEquals(180f, TapeShape.pull(100.0, 0.0, 0.0, 3.0, 10.0).rotDeg)
        assertEquals(-90f, TapeShape.pull(0.0, 100.0, 2.0, 0.0, 10.0).rotDeg)
        assertFalse(TapeShape.pull(0.0, 0.0, 100.0, 12.0, 10.0).square)
    }

    @Test fun aTouchLaysNoTape() = assertNull(TapeShape.strip(TapeShape.pull(5.0, 5.0, 8.0, 5.0, 12.0), roll, Id.new(), page, book, 1))

    @Test fun everyEndIsCutInsideTheStrip() {
        for (end in TapeEnd.entries) for (l in listOf(5.0, 18.0, 200.0)) for (w in listOf(5.0, 15.0, 48.0)) {
            val o = TapeShape.outline(MmSize(l, w), end)
            if (end == TapeEnd.SQUARE) { assertNull(o); continue }
            val b = assertNotNull(o).bounds
            assertEquals(l, b.width, 1e-6, "$end $l x $w"); assertEquals(w, b.height, 1e-6, "$end $l x $w")
            assertTrue(o.contains(l / 2, w / 2))
        }
    }

    @Test fun aRollReadsBackAsItWasWritten() {
        for (e in TapeEnd.entries) for (m in Material.entries) { val s = Sheet(ObjectLook(tapeEnd = e).madeOf(m), MmSize(50.0, 8.0)); assertEquals(s, LookCodec.sheet(LookCodec.encode(s))) }
    }

    @Test fun aLongerStripKeepsItsStartAndItsInk() {
        val t = tape(0.0, 0.0, 50.0, 0.0)
        val u = TapeShape.lengthened(t, 80.0)
        assertEquals(80.0, u.widthMm); assertEquals(t.xMm, u.xMm); assertEquals(80.0, u.surface.outline!!.bounds.maxX, 1e-9)
    }

    // ---- What holds what ----

    @Test fun tapeAcrossAnEdgeHoldsThePhotoToThePaper() {
        val p = photo(20.0, 20.0); val t = tape(50.0, 35.0, 80.0, 35.0)
        val f = Fastening(listOf(p, t))
        assertEquals(setOf(p.id, null), f.stuckTo(t.id))
        assertTrue(f.grip(p.id).fixed); assertEquals(setOf(p.id), f.held)
        assertEquals(listOf<Placed>(t), f.holding(p.id))
        // The tape itself still lifts, alone.
        f.grip(t.id).let { assertFalse(it.fixed); assertEquals(setOf(t.id), it.with.ids()) }
        // Without it the photo is free again (OBJECT-14).
        assertFalse(Fastening(listOf(p)).grip(p.id).fixed)
    }

    @Test fun tapeWhollyOnAPhotoIsDecorationAndGoesAlong() {
        val p = photo(20.0, 20.0); val t = tape(25.0, 35.0, 55.0, 35.0)
        val f = Fastening(listOf(p, t))
        assertEquals(setOf<Id?>(p.id), f.stuckTo(t.id))
        f.grip(p.id).let { assertFalse(it.fixed); assertEquals(setOf(p.id, t.id), it.with.ids()) }
        assertTrue(f.held.isEmpty())
        assertEquals(setOf(p.id, t.id), f.withRiders(p.id).ids())
    }

    @Test fun tapeOnPaperOrUnderAPhotoHoldsNothing() {
        val t = tape(10.0, 35.0, 80.0, 35.0); val p = photo(20.0, 20.0)
        val f = Fastening(listOf(t, p))
        assertEquals(setOf<Id?>(null), f.stuckTo(t.id))
        f.grip(p.id).let { assertFalse(it.fixed); assertEquals(setOf(p.id), it.with.ids()) }
    }

    @Test fun tapeAcrossTwoPhotosJoinsThemAndLiftingItSplitsThem() {
        // Overlapping, so no paper shows between them.
        val a = photo(20.0, 20.0); val b = photo(58.0, 20.0); val t = tape(50.0, 35.0, 70.0, 35.0)
        val f = Fastening(listOf(a, b, t))
        for (x in listOf(a, b)) f.grip(x.id).let { assertFalse(it.fixed); assertEquals(setOf(a.id, b.id, t.id), it.with.ids()) }
        // Taking one off leaves the other and the strip.
        assertEquals(setOf(a.id), f.withRiders(a.id).ids())
        // Fastening one to the paper holds both.
        val g = Fastening(listOf(a, b, t, tape(10.0, 25.0, 30.0, 25.0)))
        assertTrue(g.grip(b.id).fixed); assertEquals(setOf(a.id, b.id), g.held)
        assertFalse(Fastening(listOf(a, b)).grip(a.id).with.ids().contains(b.id))
    }

    @Test fun aGapBetweenTwoPhotosLetsTheTapeReachThePaper() {
        val a = photo(20.0, 20.0); val b = photo(70.0, 20.0); val t = tape(45.0, 35.0, 85.0, 35.0)
        assertTrue(Fastening(listOf(a, b, t)).grip(a.id).fixed)
    }

    /** Owner, 2026-12-30: a gap or overhang so small that it is clearly an accident is ignored. */
    @Test fun aSliverOfPaperBetweenTwoPhotosDoesNotHoldThem() {
        // Square on, turned and scaled; the gap runs straight across the strip or aslant.
        for (turn in listOf(0f, 33f, 90f)) for (scale in listOf(1f, 2f)) for (slant in listOf(0.0, 8.0)) for (gap in listOf(0.3, 0.7, 1.0, 1.3, 1.8, 2.2, 3.0)) {
            val a = photo(20.0, 20.0); val b = photo(60.0 + gap, 20.0); val t = tape(45.0, 35.0 - slant, 75.0, 35.0 + slant)
            val base = photo(0.0, 0.0); val to = base.placedAt(60.0, 40.0, turn, scale)
            // Scaled up, the same gap is wider on the paper.
            val all = listOf(a, b, t).map { Fastening.carried(it, base, to) }
            val g = Fastening(all).grip(a.id)
            assertEquals(gap * scale > 1.5, g.fixed, "gap $gap, turned $turn, scale $scale, slant $slant")
            assertEquals(setOf(a.id, b.id, t.id), g.with.ids())
        }
    }

    @Test fun tapeStickingOutASliverPastAPhotoDoesNotHoldIt() {
        for (past in listOf(0.4, 1.0, 1.3, 1.8, 2.5, 6.0)) {
            val p = photo(20.0, 20.0)
            // Past its end, and along its whole side.
            fun strip(x: Double, y: Double, w: Double) = thing(SurfaceKind.TAPE, x, y, w, 12.0)
            for (t in listOf(strip(40.0, 30.0, 20.0 + past), strip(25.0, 38.0 + past, 30.0))) {
                val f = Fastening(listOf(p, t))
                assertEquals(past > 1.5, f.grip(p.id).fixed, "$past past")
                assertEquals(if (past > 1.5) setOf(p.id) else emptySet(), f.held)
            }
        }
    }

    @Test fun narrowTapeStillHolds() {
        val p = photo(20.0, 20.0)
        for (w in listOf(1.0, 2.0, 3.0)) assertTrue(Fastening(listOf(p, thing(SurfaceKind.TAPE, 50.0, 30.0, 20.0, w))).grip(p.id).fixed, "$w wide")
    }

    @Test fun aJoinedPairSetDownOnAnotherPhotoDoesNotStickToIt() {
        val c = photo(0.0, 0.0, 150.0, 120.0)
        val a = photo(20.0, 20.0); val b = photo(58.0, 20.0); val t = tape(50.0, 35.0, 70.0, 35.0)
        assertEquals(setOf(a.id, b.id, t.id), Fastening(listOf(c, a, b, t)).grip(a.id).with.ids())
    }

    @Test fun aPhotoCornerHoldsLikeTapeUntilItIsLifted() {
        val p = photo(20.0, 20.0)
        val corner = thing(SurfaceKind.STICKER, 15.0, 15.0, 14.0, 14.0)
        assertTrue(Fastening(listOf(p, corner)).grip(p.id).fixed)
        assertFalse(Fastening(listOf(p, corner)).grip(corner.id).fixed)
    }

    @Test fun aCornerThatOnlyBrushesAPhotoDoesNotHoldIt() {
        val p = photo(20.0, 20.0)
        val s = thing(SurfaceKind.STICKER, 59.8, 25.0, 20.0, 20.0)
        assertFalse(Fastening(listOf(p, s)).grip(p.id).fixed)
    }

    @Test fun aNoteTravelsWithWhatItIsOnButJoinsNothing() {
        val a = photo(20.0, 20.0); val b = photo(20.0, 50.0)
        // Gummed onto a, hanging over b.
        val n = thing(SurfaceKind.STICKY_NOTE, 25.0, 25.0, 30.0, 40.0)
        val f = Fastening(listOf(a, b, n))
        assertEquals(setOf(a.id, n.id), f.grip(a.id).with.ids())
        assertEquals(setOf(b.id), f.grip(b.id).with.ids())
        assertEquals(setOf(n.id), f.grip(n.id).with.ids())
        // Tape across it and the paper fixes it, though a note alone always peels (OBJECT-05).
        val t = tape(40.0, 60.0, 90.0, 60.0)
        assertTrue(Fastening(listOf(n, t)).grip(n.id).fixed)
    }

    @Test fun tapeOverTapeHoldsTheLowerStrip() {
        val t = tape(10.0, 20.0, 60.0, 20.0); val u = tape(30.0, 5.0, 30.0, 40.0)
        val f = Fastening(listOf(t, u))
        assertTrue(f.grip(t.id).fixed); assertFalse(f.grip(u.id).fixed)
    }

    @Test fun joinedThingsKeepTheirPlacesWhenTurnedAndScaledTogether() {
        val a = photo(20.0, 20.0); val t = tape(25.0, 35.0, 55.0, 41.0)
        val to = a.placedAt(90.0, 70.0, 30f, 1.5f).let { it.withSurface(it.surface.copy(parent = book)) }
        val u = Fastening.carried(t, a, to)
        assertEquals(book, u.parent)
        for (x in listOf(0.0, 12.0)) {
            val v = t.placement.toView(x, 3.0); val l = a.placement.toLocal(v.x, v.y)
            val want = to.placement.toView(l.x, l.y); val got = u.placement.toView(x, 3.0)
            assertEquals(0.0, hypot(want.x - got.x, want.y - got.y), 1e-4)
        }
        val up = Fastening.restacked(listOf(t, a), 9_000)
        assertEquals(listOf(a.id, t.id), up.sortedWith(Placed.STACK).map { it.id })
    }

    // ---- One stroke over paper, photo and tape (AC-10) ----

    @Test fun oneArrowSplitsAcrossPaperPhotoAndTapeWithNothingDoubled() {
        val p = photo(20.0, 20.0); val t = tape(50.0, 35.0, 80.0, 35.0)
        fun layer(o: Placed) = SurfaceStack.Layer(SurfacePlacement(o.id, o.placement, o.surface.outline?.let(Region::outline) ?: Region.rect(o.visible)))
        val stack = SurfaceStack(listOf(layer(t), layer(p), SurfaceStack.Layer(SurfacePlacement(page, Placement2D.at(0.0, 0.0), Region.EVERYWHERE))))
        val xs = DoubleArray(101) { it.toDouble() }
        val parts = StrokeSplitter.split(stack, StrokeInput(xs, DoubleArray(101) { 35.0 }, null, null), Id.new(), 0.0, Id::new)
        // Paper, photo, tape (over the photo and past it), paper.
        assertEquals(listOf(page, p.id, t.id, page), parts.map { it.surface })
        assertEquals(1, parts.map { it.mark }.toSet().size)
        assertEquals(100.0, parts.sumOf { it.bounds.width }, 0.2)
    }

    // ---- Materials ----

    private val cream = 0xFFF6F1E4.toInt()
    private fun seen(m: Material, tape: Int, mark: Int, thick: Int = 200): Int {
        val w = 40; val px = IntArray(w * w) { if (abs(it % w - w / 2) <= thick / 2) mark else cream }
        SeeThrough.filter(px, w, w, ObjectLook(paperArgb = tape).madeOf(m), 8.0, cream, cream)
        return px[w * w / 2 + w / 2]
    }
    private fun far(a: Int, b: Int) = listOf(16, 8, 0).maxOf { abs((a shr it and 255) - (b shr it and 255)) }

    @Test fun thinPaperTapeLetsOnlyBoldMarksGhostThrough() {
        val teal = 0xFF9ECCBD.toInt(); val yellow = 0xFFF6E878.toInt(); val pencil = 0xFFB0ACA2.toInt(); val bold = 0xFF1A2440.toInt()
        for (m in listOf(Material.WASHI, Material.MASKING)) {
            assertTrue(far(seen(m, teal, yellow), teal) < 6, "$m hides highlighter")
            assertTrue(far(seen(m, teal, pencil), teal) < 25, "$m nearly hides pencil")
            assertTrue(far(seen(m, teal, bold), teal) > 40, "$m shows bold ink")
        }
        assertTrue(far(seen(Material.MASKING, teal, bold), teal) < far(seen(Material.WASHI, teal, bold), teal), "masking tape hides more than washi")
    }

    @Test fun darkWashiHidesAPalePageToo() {
        val navy = 0xFF2B3A5C.toInt()
        assertTrue(far(seen(Material.WASHI, navy, cream), navy) < 4)
    }

    @Test fun clearShowsEverythingAndClothAndVinylNothing() {
        val pink = 0xFFF27A8C.toInt(); val bold = 0xFF1A2440.toInt()
        assertTrue(seen(Material.CLEAR, pink, bold) shr 16 and 255 < 70)
        for (m in listOf(Material.FABRIC, Material.VINYL)) assertTrue(ObjectLook().madeOf(m).opaque)
    }
}
