package app.gumpaper.core.model

import app.gumpaper.core.Id
import app.gumpaper.core.MmRect
import app.gumpaper.core.MmSize
import app.gumpaper.core.ink.Placement2D
import app.gumpaper.core.ink.Region
import app.gumpaper.core.ink.SurfacePlacement
import app.gumpaper.core.ink.SurfaceStack
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNull
import kotlin.test.assertTrue

/** Things hanging off a page's edge (OBJECT-27). */
class OverhangTest {
    private val paper = MmRect(0.0, 0.0, 148.0, 210.0)

    private fun note(x: Double, y: Double, rot: Float = 0f, size: Double = 76.0) = PlacedObject(
        Surface(Id.new(), Id.new(), SurfaceKind.STICKY_NOTE, parent = Id.new(), orderKey = "", size = MmSize(size, size), createdAt = 1, modifiedAt = 1),
        ObjectLook(), x, y, rot)

    @Test fun hangsOnlyPastTheEdge() {
        assertFalse(Overhang.hangs(note(10.0, 10.0), paper))
        assertFalse(Overhang.hangs(note(72.0, 134.0), paper), "flush with the corner")
        assertTrue(Overhang.hangs(note(100.0, 10.0), paper))
        assertTrue(Overhang.hangs(note(10.0, -5.0), paper))
        // A turned note's corners reach further than its sides.
        assertTrue(Overhang.hangs(note(20.0, 20.0, rot = 45f), paper))
    }

    @Test fun shareIsMeasuredAsItLies() {
        assertEquals(1.0, Overhang.shareOn(note(10.0, 10.0), paper), 1e-9)
        assertEquals(0.5, Overhang.shareOn(note(110.0, 10.0), paper), 1e-9)
        assertEquals(0.25, Overhang.shareOn(note(110.0, 172.0), paper), 1e-9)
        assertEquals(0.0, Overhang.shareOn(note(150.0, 10.0), paper), 1e-9)
        // Turned a quarter about its corner it lies wholly on the other side.
        assertEquals(0.5, Overhang.shareOn(note(38.0, 10.0, rot = 90f), paper), 1e-9)
    }

    @Test fun mostOfANoteMayHangOver() {
        // 12 of 76 mm stuck down is enough.
        val n = note(136.0, 40.0)
        assertEquals(n, Overhang.settled(n, paper))
    }

    @Test fun aNoteHardlyOnThePaperIsDrawnInJustEnough() {
        val n = note(145.0, 40.0)
        val s = Overhang.settled(n, paper)!!
        assertEquals(Overhang.LEAST_SHARE, Overhang.shareOn(s, paper), 1e-3)
        assertEquals(148.0 - 76.0 / 8, s.xMm, 0.05)
        assertEquals(40.0, s.yMm, 1e-9)
    }

    @Test fun besideThePaperItCannotStayButCanBeDrawnIn() {
        val n = note(400.0, 500.0, rot = 20f)
        assertNull(Overhang.settled(n, paper))
        assertTrue(Overhang.shareOn(Overhang.drawnIn(n, paper), paper) >= Overhang.LEAST_SHARE)
    }

    @Test fun anExportedSheetGrowsOnlyAtThePapersOwnEdges() {
        val n = note(100.0, 20.0)
        assertEquals(MmRect(0.0, 0.0, 177.0, 210.0), Overhang.sheet(paper, paper, listOf(n)))
        assertEquals(paper, Overhang.sheet(paper, paper, listOf(note(10.0, 10.0))))
        // A scroll cut above the note's foot: the cut stays, the side grows.
        val scroll = MmRect(0.0, 0.0, 148.0, 2000.0)
        assertEquals(MmRect(0.0, 0.0, 177.0, 60.0), Overhang.sheet(MmRect(0.0, 0.0, 148.0, 60.0), scroll, listOf(n)))
        assertEquals(MmRect(0.0, 200.0, 148.0, 400.0), Overhang.sheet(MmRect(0.0, 200.0, 148.0, 400.0), scroll, listOf(n)))
    }

    @Test fun theViewPansToWhatHangsOver() {
        // A page that just fits, centred, with a note 50 mm past its right edge.
        val (lo, hi) = Overhang.pan(-6.0, -6.0, listOf(MmRect(100.0, 0.0, 198.0, 70.0)), viewW = 160.0)
        assertEquals(-6.0, lo); assertEquals(198.0 + Overhang.ROOM_MM - 160.0, hi)
        // Enough desk shows already: nothing changes.
        assertEquals(-76.0 to -76.0, Overhang.pan(-76.0, -76.0, listOf(MmRect(100.0, 0.0, 198.0, 70.0)), viewW = 300.0))
        assertEquals(-6.0 to -6.0, Overhang.pan(-6.0, -6.0, emptyList(), viewW = 160.0))
    }

    @Test fun inkStaysWithinThePanel() {
        val page = Id.new()
        val s = SurfaceStack(listOf(SurfaceStack.Layer(SurfacePlacement(page, Placement2D.at(0.0, 0.0), Region.EVERYWHERE))), within = Region.rect(MmRect(0.0, 0.0, 50.0, 50.0)))
        assertEquals(page, s.ownerAt(20.0, 20.0)?.surface)
        assertNull(s.ownerAt(60.0, 20.0))
    }

    @Test fun aFrameByTheCornerPushesThePieceClear() {
        val was = note(1.0, 20.0); val framed = was.looking(ObjectLook(frame = FrameStyle.PRINT, frameMm = 4.0))
        val now = Overhang.clearOfCorner(was, framed)
        assertEquals(Overhang.CLEAR_MM, now.area().minX, 1e-9, "the frame shows beside the divider")
        assertEquals(framed.yMm, now.yMm, 1e-9, "only as far as it must")
        // With room to spare, and where it hung over already, nothing moves that need not.
        val free = note(20.0, 20.0); assertEquals(20.0, Overhang.clearOfCorner(free, free.looking(framed.look)).xMm, 1e-9)
        val over = note(-9.0, 20.0); assertEquals(over, Overhang.clearOfCorner(over, over))
    }

    @Test fun anEdgeCutRoundWordsLeavesThemWhole() {
        for (e in CutEdge.entries) for (seed in 1..20) {
            val o = ObjectShape.outline(MmSize(60.0, 30.0), ObjectLook(edge = e, seed = seed).roundWords()) ?: continue
            // A millimetre in from the clipping's side is still short of its print.
            for (i in 0..58) for ((x, y) in listOf(1.0 + i to 1.0, 1.0 + i to 29.0)) assertTrue(o.contains(x, y), "$e $seed cuts at $x, $y")
            for (i in 0..28) for ((x, y) in listOf(1.0 to 1.0 + i, 59.0 to 1.0 + i)) assertTrue(o.contains(x, y), "$e $seed cuts at $x, $y")
        }
    }
}
