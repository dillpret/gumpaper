package app.gumpaper.core.ink

// Spec: OBJECT-01, OBJECT-07, OBJECT-08, ENG-11

import app.gumpaper.core.Id
import app.gumpaper.core.MmRect
import app.gumpaper.core.StrokeCodec
import app.gumpaper.core.model.InkPortion
import kotlin.math.abs
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNull
import kotlin.test.assertTrue

class InkRulesTest {
    private val paper = Id.new()
    private val photo = Id.new()

    /** A 200 x 300 mm page with a 40 x 30 mm photo at (50, 50), rotated 0. */
    private fun stack(photoAt: Placement2D = Placement2D.at(50.0, 50.0)) = SurfaceStack(
        listOf(
            SurfaceStack.Layer(SurfacePlacement(photo, photoAt, Region.rect(MmRect(0.0, 0.0, 40.0, 30.0)))),
            SurfaceStack.Layer(SurfacePlacement(paper, Placement2D.at(0.0, 0.0), Region.rect(MmRect(0.0, 0.0, 200.0, 300.0)))),
        ),
    )

    private fun line(x0: Double, y0: Double, x1: Double, y1: Double, n: Int = 40) = StrokeInput(
        DoubleArray(n) { x0 + (x1 - x0) * it / (n - 1) }, DoubleArray(n) { y0 + (y1 - y0) * it / (n - 1) },
        FloatArray(n) { 0.5f }, null,
    )

    private fun localXs(p: InkPortion) = StrokeCodec.decode(p.points).let { pts -> pts.xs.map { p.origin.x + it } }

    @Test fun arrowAcrossPaperAndPhotoSplitsAtTheEdge() {
        val mark = Id.new()
        val parts = StrokeSplitter.split(stack(), line(10.0, 60.0, 120.0, 60.0), mark, 0.5, Id::new)
        assertEquals(listOf(paper, photo, paper), parts.map { it.surface })
        assertTrue(parts.all { it.mark == mark })
        // Paper part ends at the photo's left edge (x = 50); photo part starts at its local 0.
        assertTrue(abs(localXs(parts[0]).last() - 50.0) < 0.02, "edge ${localXs(parts[0]).last()}")
        assertTrue(abs(localXs(parts[1]).first() - 0.0) < 0.02)
        assertTrue(abs(localXs(parts[1]).last() - 40.0) < 0.02)
    }

    @Test fun portionsLiveInTheirSurfacesLocalSpace() {
        // Photo rotated 90 degrees: a horizontal view stroke runs along the photo's local y.
        val rotated = Placement2D(80.0, 40.0, rotationDeg = 90.0)
        val parts = StrokeSplitter.split(stack(rotated), line(60.0, 50.0, 75.0, 50.0), Id.new(), 0.5, Id::new)
        val onPhoto = parts.single { it.surface == photo }
        val pts = StrokeCodec.decode(onPhoto.points)
        val ys = pts.ys.map { onPhoto.origin.y + it }
        assertTrue(ys.max() - ys.min() > 4, "runs along local y")
    }

    @Test fun inkStopsWhereNothingIsWritable() {
        // A margin section with its clipping column (0..30 mm) not writable (MARGIN-06).
        val section = Id.new()
        val s = SurfaceStack(listOf(SurfaceStack.Layer(SurfacePlacement(section, Placement2D.at(0.0, 0.0),
            Region.rectMinus(MmRect(0.0, 0.0, 300.0, 80.0), listOf(MmRect(0.0, 0.0, 30.0, 25.0)))))))
        val parts = StrokeSplitter.split(s, line(10.0, 10.0, 60.0, 10.0), Id.new(), 0.5, Id::new)
        assertTrue(localXs(parts.single()).first() >= 29.98, "nothing under the clipping")
    }

    @Test fun aTapIsADot() {
        val parts = StrokeSplitter.split(stack(), StrokeInput(doubleArrayOf(5.0), doubleArrayOf(5.0), null, null), Id.new(), 0.5, Id::new)
        assertEquals(1, parts.size)
    }

    private class Memory(val all: MutableList<InkPortion>) : PortionSource {
        override fun near(surface: Id, local: MmRect) = all.filter { it.surface == surface && it.bounds.intersects(local) }
    }

    @Test fun eraserCutsOnlyTheTouchedPartAndNeverThroughThePhoto() {
        val mark = Id.new()
        val st = stack()
        // A paper stroke that runs under the photo is stored whole (drawn before the photo was placed).
        val under = StrokeSplitter.split(SurfaceStack(listOf(st.layers[1])), line(10.0, 60.0, 120.0, 60.0, 200), mark, 0.5, Id::new).single()
        val session = EraseSession(st, 2.0, Memory(mutableListOf(under)), { 0.5 }, Id::new)
        // Erase down through x = 30 (exposed paper) and x = 70 (under the photo).
        session.sweep(30.0, 40.0, 30.0, 80.0)
        session.sweep(70.0, 40.0, 70.0, 80.0)
        val op = session.finish()!!
        assertEquals(listOf(under.id), op.removed.map { it.id })
        val pieces = op.added.sortedBy { it.origin.x }
        assertEquals(2, pieces.size, "cut once, at x = 30 only")
        assertTrue(localXs(pieces[0]).last() < 28.0 && localXs(pieces[1]).first() > 32.0)
        assertTrue(localXs(pieces[1]).any { abs(it - 70.0) < 0.5 }, "ink under the photo survives")
        assertTrue(pieces.all { it.mark == mark }, "pieces keep the mark")
    }

    @Test fun oneDragIsOneOpEvenAcrossItsOwnFragments() {
        val p = StrokeSplitter.split(stack(), line(10.0, 200.0, 190.0, 200.0, 300), Id.new(), 0.5, Id::new).single()
        val session = EraseSession(stack(), 1.5, Memory(mutableListOf(p)), { 0.5 }, Id::new)
        for (x in listOf(40.0, 80.0, 120.0)) session.sweep(x, 190.0, x, 210.0)
        val op = session.finish()!!
        assertEquals(1, op.removed.size, "fragments made during the drag are not 'removed originals'")
        assertEquals(4, op.added.size)
    }

    @Test fun missingTheInkChangesNothing() {
        val p = StrokeSplitter.split(stack(), line(10.0, 200.0, 190.0, 200.0), Id.new(), 0.5, Id::new).single()
        val session = EraseSession(stack(), 1.0, Memory(mutableListOf(p)), { 0.5 }, Id::new)
        session.sweep(10.0, 250.0, 190.0, 250.0)
        assertNull(session.finish())
    }

    @Test fun changesTellOnlyWhatIsNewAndWhere() {
        val p = StrokeSplitter.split(stack(), line(10.0, 200.0, 190.0, 200.0, 300), Id.new(), 0.5, Id::new).single()
        var reads = 0
        val ink = Memory(mutableListOf(p))
        val session = EraseSession(stack(), 1.5, { s, r -> reads++; ink.near(s, r) }, { 0.5 }, Id::new)
        assertNull(session.changes())
        session.sweep(40.0, 190.0, 40.0, 210.0)
        val first = session.changes()!!
        assertEquals(listOf(p.id), first.removed.map { it.id }); assertEquals(2, first.added.size); assertTrue(first.dropped.isEmpty())
        first.areas.getValue(paper).let { assertTrue(it.minX > 35 && it.maxX < 45, "only round the cut: $it") }
        assertNull(session.changes(), "told once")
        val left = first.added.minBy { it.origin.x }; val right = first.added.maxBy { it.origin.x }
        session.sweep(120.0, 190.0, 120.0, 210.0)
        val second = session.changes()!!
        assertTrue(second.removed.isEmpty())
        assertEquals(listOf(right.id), second.dropped.map { it.id }, "the piece not touched again stays the same")
        assertEquals(2, second.added.size)
        val op = session.finish()!!
        assertEquals((second.added + left).map { it.id }.toSet(), op.added.map { it.id }.toSet())
        val soFar = reads
        repeat(50) { session.sweep(120.0 + it * 0.1, 200.0, 120.1 + it * 0.1, 200.0) }
        assertEquals(soFar, reads, "short movements need no read")
    }

    @Test fun cuttingAStrokeAddsPointsOnlyAtTheCuts() {
        val p = StrokeSplitter.split(stack(), line(10.0, 200.0, 190.0, 200.0, 19), Id.new(), 0.5, Id::new).single()
        val session = EraseSession(stack(), 1.0, Memory(mutableListOf(p)), { 0.5 }, Id::new)
        session.sweep(95.0, 190.0, 95.0, 210.0)
        val pieces = session.finish()!!.added.sortedBy { it.origin.x }
        assertEquals(listOf(9 + 1, 10 + 1), pieces.map { StrokeCodec.decode(it.points).size }, "its own points and the cut end")
        assertTrue(abs(localXs(pieces[0]).last() - 93.5) < 0.4 && abs(localXs(pieces[1]).first() - 96.5) < 0.4)
    }

    @Test fun crumbsTooShortToSeeGoToo() {
        val p = StrokeSplitter.split(stack(), line(10.0, 200.0, 50.0, 200.0, 100), Id.new(), 0.5, Id::new).single()
        val session = EraseSession(stack(), 1.0, Memory(mutableListOf(p)), { 0.5 }, Id::new)
        session.sweep(11.6, 190.0, 11.6, 210.0)
        val change = session.changes()!!
        assertEquals(1, change.added.size)
        assertTrue(change.areas.getValue(paper).minX <= 9.5, "and are drawn over")
    }
}
