package app.gumpaper.core.model

// Spec: OBJECT-22, OBJECT-23, OBJECT-24, SCRAP-01, SCRAP-02

import app.gumpaper.core.MmRect
import app.gumpaper.core.MmSize
import kotlin.math.abs
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNotEquals
import kotlin.test.assertNull
import kotlin.test.assertTrue

class SheetTest {
    private fun grey(p: Int) = p and 255
    private val ink = 0xFF202020.toInt(); private val page = 0xFFF8F8F8.toInt()

    /** A page [w] by [h] pixels with one dark line [thick] pixels across down its middle. */
    private fun line(w: Int, h: Int, thick: Int, dark: Int = ink) = IntArray(w * h) { if (abs(it % w - w / 2) <= thick / 2) dark else page }

    @Test fun aPadReadsBackAsItWasWritten() {
        val sheets = listOf(
            Sheet(ObjectLook(), MmSize(76.0, 76.0)),
            Sheet(ObjectLook(paperArgb = 0xFFFBE58A.toInt(), ruling = SheetRuling.DOTS, rulingMm = 4.5, finish = Finish.GLOSSY), MmSize(38.0, 51.5)),
            Sheet(ObjectLook(picture = "ab12", pattern = SheetPattern.PICTURE, patternMm = 22.0, texture = 0.3f, edge = CutEdge.TORN, seed = 7, frame = FrameStyle.MAT, frameMm = 9.0).madeOf(Material.VELLUM), MmSize(105.0, 148.0)),
            StickerCuts.sheet(StickerCuts.HEART, 0xFFE0607E.toInt(), 1.2),
        )
        for (s in sheets) assertEquals(s, LookCodec.sheet(LookCodec.encode(s)))
        // A pen's stored look is never taken for a pad's.
        assertNull(LookCodec.sheet("tool=pen;argb=ff1f2a44"))
    }

    @Test fun aLargerStickerKeepsItsCutAndCropInProportion() {
        val cut = Outline(listOf(doubleArrayOf(1.0, 1.0, 9.0, 1.0, 5.0, 8.0)))
        val s = Sheet(ObjectLook(picture = "ab", shape = CutShape.FREE, cut = cut, crop = MmRect(1.0, 1.0, 9.0, 8.0)), MmSize(10.0, 10.0)).times(3.0)
        assertEquals(MmSize(30.0, 30.0), s.size)
        assertEquals(MmRect(3.0, 3.0, 27.0, 24.0), s.look.cut!!.bounds)
        assertEquals(MmRect(3.0, 3.0, 27.0, 24.0), s.look.crop)
    }

    @Test fun everyDrawnStickerHasACutInsideItsSheet() {
        for (name in StickerCuts.ALL) {
            val s = StickerCuts.sheet(name, -1); val b = s.look.cut!!.bounds
            assertTrue(b.minX >= -0.01 && b.minY >= -0.01 && b.maxX <= s.size.width + 0.01 && b.maxY <= s.size.height + 0.01, "$name reaches $b on ${s.size}")
            assertTrue(b.width > s.size.width * 0.8 && b.height > s.size.height * 0.8, "$name fills its sheet")
        }
    }

    @Test fun clearFilmTintsLikeGlassAndStaysSharp() {
        val px = line(40, 20, 4)
        SeeThrough.filter(px, 40, 20, ObjectLook(paperArgb = 0xFF80C0FF.toInt()).madeOf(Material.CLEAR), 10.0, page)
        val on = px[10 * 40 + 20]; val off = px[10 * 40 + 2]
        assertTrue(off shr 16 and 255 < (off and 255), "paper seen through blue film is blue")
        assertTrue(grey(on) < 70, "ink stays dark through it")
        assertEquals(off, px[10 * 40 + 16], "and its edge stays sharp")
    }

    @Test fun vellumSoftensAndPalesWhatIsBeneath() {
        val px = line(60, 30, 6)
        val look = ObjectLook(paperArgb = -1).madeOf(Material.VELLUM)
        SeeThrough.filter(px, 60, 30, look, 10.0, page)
        val mid = grey(px[15 * 60 + 30]); val near = grey(px[15 * 60 + 25]); val far = grey(px[15 * 60 + 2])
        assertTrue(mid in 60..215, "the line shows, paler: $mid")
        assertTrue(near in mid + 1 until far, "with a soft edge: $mid, $near, $far")
    }

    @Test fun thinPaperShowsOnlyStrongMarks() {
        val look = ObjectLook(paperArgb = page, seeThrough = 0.6f, cutOff = 0.4f)
        fun through(mark: Int): Int { val px = line(20, 10, 4, mark); SeeThrough.filter(px, 20, 10, look, 10.0, page); return grey(px[5 * 20 + 10]) }
        assertEquals(grey(page), through(0xFFC8C8C8.toInt()), "a faint pencil line does not come through")
        assertNotEquals(grey(page), through(0xFF101010.toInt()), "black print does")
    }

    @Test fun aMaterialSetsTheThreeSliders() {
        val l = ObjectLook().copy(seeThrough = 0.33f, cloud = 0.9f, cutOff = 0.2f).madeOf(Material.FROSTED)
        assertEquals(listOf(Material.FROSTED.seeThrough, Material.FROSTED.cloud, Material.FROSTED.cutOff), listOf(l.seeThrough, l.cloud, l.cutOff))
        assertTrue(ObjectLook().opaque)
    }
}
