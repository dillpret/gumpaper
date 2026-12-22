package app.gumpaper.ink

import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import androidx.test.ext.junit.runners.AndroidJUnit4
import app.gumpaper.core.Id
import app.gumpaper.core.MmPoint
import app.gumpaper.core.MmRect
import app.gumpaper.core.StrokeCodec
import app.gumpaper.core.StrokePoints
import app.gumpaper.core.cache.CacheBudget
import app.gumpaper.core.model.BrushStyle
import app.gumpaper.core.model.InkPortion
import app.gumpaper.core.model.Nib
import app.gumpaper.core.model.ToolType
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith

/**
 * Golden-rule checks of the tile renderer on a real Android canvas (ENG-11, ADR 0017):
 * tints sit beneath printed text and ink, wax never passes its cap however often it is layered,
 * the pencil is drawn with grain, and edge textures stay on the edges (TOOL-09).
 */
@RunWith(AndroidJUnit4::class)
class TileRendererTest {
    private val pxPerMm = 8.0
    private val region = MmRect(0.0, 0.0, 40.0, 40.0)

    private val cream = 0xFFFBF3E0.toInt()
    private val textColour = 0xFF202020.toInt()

    /** Cream paper with a black "printed" bar at y 10..14 mm. */
    private val art = object : SurfaceArt {
        val p = Paint()
        override fun drawPaper(canvas: Canvas, local: MmRect, pxPerMm: Double) { canvas.drawColor(cream) }
        override fun drawPrinted(canvas: Canvas, local: MmRect, pxPerMm: Double) {
            p.color = textColour; canvas.drawRect(5f, 10f, 35f, 14f, p)
        }
    }

    private fun line(y: Float, n: Int = 60, back: Boolean = false): StrokePoints {
        val xs = FloatArray(n) { 5f + 30f * it / (n - 1) }
        val all = if (back) xs + xs.reversedArray() + xs else xs
        return StrokePoints(all, FloatArray(all.size) { y }, FloatArray(all.size) { 1f }, null)
    }

    private fun portion(pts: StrokePoints) = InkPortion(Id.new(), Id.new(), Id.new(), MmPoint.ZERO, MmRect(0.0, 0.0, 40.0, 40.0), StrokeCodec.encode(pts))

    private fun render(ink: List<Pair<InkPortion, BrushStyle>>): Bitmap {
        val bmp = Bitmap.createBitmap(320, 320, Bitmap.Config.ARGB_8888)
        val c = Canvas(bmp)
        c.scale(pxPerMm.toFloat(), pxPerMm.toFloat())
        TileRenderer(Strokes.MeshCache(CacheBudget(64L shl 20))).draw(c, region, pxPerMm, TileContent(art, ink))
        return bmp
    }

    private fun px(b: Bitmap, xMm: Double, yMm: Double) = b.getPixel((xMm * pxPerMm).toInt(), (yMm * pxPerMm).toInt())

    @Test fun highlighterSitsBeneathPrintedText() {
        val yellow = 0x80FFE000.toInt()
        val b = render(listOf(portion(line(12f)) to BrushStyle(ToolType.HIGHLIGHTER, yellow, 6f, nib = Nib.RECTANGLE)))
        assertEquals("text stays exactly its own colour over the highlight", textColour, px(b, 20.0, 12.0))
        val beside = px(b, 20.0, 9.5) // highlighted paper just above the text bar
        assertTrue("paper beside the text is tinted", beside != cream && Color.blue(beside) < Color.blue(cream))
    }

    @Test fun highlightedPalePrintStaysReadableOnDarkPaper() {
        val dark = 0xFF22252B.toInt(); val pale = 0xFFE6E1D6.toInt()
        val night = object : SurfaceArt {
            override val paperArgb get() = dark
            override fun drawPaper(canvas: Canvas, local: MmRect, pxPerMm: Double) { canvas.drawColor(dark) }
            override fun drawPrinted(canvas: Canvas, local: MmRect, pxPerMm: Double) { canvas.drawRect(5f, 10f, 35f, 14f, Paint().apply { color = pale }) }
        }
        for (ink in listOf(0xFFFFE94D.toInt(), 0xFF9BE58A.toInt(), 0xFFFF9EC4.toInt())) {
            val style = BrushStyle(ToolType.HIGHLIGHTER, ink, 6f, nib = Nib.RECTANGLE)
            val bmp = Bitmap.createBitmap(320, 320, Bitmap.Config.ARGB_8888)
            val c = Canvas(bmp); c.scale(pxPerMm.toFloat(), pxPerMm.toFloat())
            TileRenderer(Strokes.MeshCache(CacheBudget(64L shl 20))).draw(c, region, pxPerMm, TileContent(night, listOf(portion(line(12f)) to style)))
            assertEquals("print keeps its colour", pale, px(bmp, 20.0, 12.0))
            val beside = px(bmp, 20.0, 9.5)
            val contrast = (Color.luminance(pale) + 0.05f) / (Color.luminance(beside) + 0.05f)
            assertTrue("print on ${Integer.toHexString(beside)} is $contrast to 1", contrast >= 4.4f)
            assertTrue("the highlight shows", Color.luminance(beside) > Color.luminance(dark) * 2)
            // Wet ink, laid over the finished page, is the colour it dries to.
            val shown = app.gumpaper.core.model.DarkPaper.on(dark, style)
            val wet = Bitmap.createBitmap(4, 4, Bitmap.Config.ARGB_8888); val w = Canvas(wet); w.drawColor(dark)
            TintBlend(dark).draw(w) { w.drawRect(0f, 0f, 4f, 4f, Paint().apply { color = Brushes.argb(shown) }) }
            val p = wet.getPixel(1, 1)
            val diff = listOf(16, 8, 0).maxOf { sh -> kotlin.math.abs(((p shr sh) and 255) - ((beside shr sh) and 255)) }
            assertTrue("wet ${Integer.toHexString(p)}, dry ${Integer.toHexString(beside)}", diff <= 4)
        }
    }

    @Test fun waxNeverPassesItsCap() {
        val red = 0xFFE03030.toInt()
        val style = BrushStyle(ToolType.WAX, red, 5f, grain = 0f, saturationCap = 0.7f)
        val once = render(listOf(portion(line(25f)) to style))
        val many = render(List(6) { portion(line(25f, back = true)) to style })
        val p1 = px(once, 20.0, 25.0); val pN = px(many, 20.0, 25.0)
        // The most wax can do is the colour at 70% over cream: green channel can't fall below that.
        val floorGreen = (Color.green(cream) * 0.3 + Color.green(red) * 0.7).toInt()
        assertTrue("one pass is tinted ($p1)", Color.green(p1) < Color.green(cream))
        assertTrue("six back-and-forth passes stay at or under the cap (${Color.green(pN)} >= $floorGreen)", Color.green(pN) >= floorGreen - 2)
    }

    @Test fun penInkSitsAboveText() {
        val blue = 0xFF1040C0.toInt()
        val b = render(listOf(portion(line(12f)) to BrushStyle(ToolType.PEN, blue, 1.5f)))
        assertEquals(blue, px(b, 20.0, 12.0))
    }

    @Test fun pencilShowsGrain() {
        val b = render(listOf(portion(line(30f)) to BrushStyle(ToolType.PENCIL, 0xFF404040.toInt(), 2f, grain = 1f)))
        val samples = (0 until 80).map { px(b, 8.0 + it * 0.3, 30.0) }.toSet()
        assertTrue("a pencil line is not one flat colour (${samples.size} distinct)", samples.size > 5)
    }

    // Spec: TOOL-04
    @Test fun aHighlighterStrokeNeverDarkensItselfButSeparateStrokesCompound() {
        val yellow = 0x80FFE000.toInt()
        val style = BrushStyle(ToolType.HIGHLIGHTER, yellow, 4f, nib = Nib.RECTANGLE)
        val once = render(listOf(portion(line(30f)) to style))
        val selfOverlap = render(listOf(portion(line(30f, back = true)) to style))
        val twoStrokes = render(listOf(portion(line(30f)) to style, portion(line(30f)) to style))
        val p1 = px(once, 20.0, 30.0); val pSelf = px(selfOverlap, 20.0, 30.0); val p2 = px(twoStrokes, 20.0, 30.0)
        assertTrue("one stroke going back over itself is one coat ($p1 vs $pSelf)", kotlin.math.abs(Color.blue(p1) - Color.blue(pSelf)) <= 2)
        assertTrue("a second stroke over the first compounds (${Color.blue(p2)} < ${Color.blue(p1)})", Color.blue(p2) < Color.blue(p1) - 4)
    }

    /** Paper-coloured pixels along a row [dy] mm off a horizontal line at y [y] (x 10..30 mm). */
    private fun paperAlong(b: Bitmap, y: Double): Int = (0 until 160).count { px(b, 10.0 + it * 0.125, y) == cream }

    // Spec: TOOL-09 (owner 2026-12-20: pencil edges break up like crayon, as much as the grain says)
    @Test fun pencilEdgesBreakUpWithGrain() {
        val pencil = BrushStyle(ToolType.PENCIL, 0xFF404040.toInt(), 2f, grain = 0f)
        val smooth = render(listOf(portion(line(30f)) to pencil))
        val rough = render(listOf(portion(line(30f)) to pencil.copy(grain = 1f)))
        // In the outer rim of a 2 mm line (full pressure is about 2.3 mm wide; the rim runs
        // from about 1.15 to 1.23 mm off the middle).
        val edge = 30.0 + 1.19
        val s = paperAlong(smooth, edge); val r = paperAlong(rough, edge)
        assertTrue("grain leaves gaps along the edge ($r paper pixels rough vs $s smooth)", r > s + 10)
    }

    // Spec: TOOL-09
    @Test fun penEdgeTextureBitesTheEdgesButNotTheMiddle() {
        val blue = 0xFF1040C0.toInt()
        for (t in app.gumpaper.core.model.InkTexture.entries) {
            val pen = BrushStyle(ToolType.PEN, blue, 2f, texture = t)
            val smooth = render(listOf(portion(line(30f)) to pen))
            val rough = render(listOf(portion(line(30f)) to pen.copy(grain = 1f)))
            fun ink(c: Int) = kotlin.math.abs(Color.red(c) - Color.red(blue)) <= 3 && kotlin.math.abs(Color.green(c) - Color.green(blue)) <= 3 && kotlin.math.abs(Color.blue(c) - Color.blue(blue)) <= 3
            val edge = 30.0 + 0.9 // just inside the edge, where the bites are densest
            val sEdge = (0 until 160).count { !ink(px(smooth, 10.0 + it * 0.125, edge)) }
            val rEdge = (0 until 160).count { !ink(px(rough, 10.0 + it * 0.125, edge)) }
            assertTrue("$t: the edge breaks up ($rEdge vs $sEdge not full ink)", rEdge > sEdge + 15)
            if (t == app.gumpaper.core.model.InkTexture.TOOTH) {
                // Only faint fibre flecks inside, never a gap through to the paper.
                val middleGaps = (0 until 160).count { Color.red(px(rough, 10.0 + it * 0.125, 30.0)) > 0xA0 }
                assertTrue("$t: the middle has no gaps ($middleGaps of 160)", middleGaps <= 2)
            }
        }
    }

    // Spec: TOOL-09 (owner 2026-12-21: where one stroke crosses itself the texture went spotty)
    @Test fun penTextureStaysSolidWhereAStrokeCrossesItself() {
        val blue = 0xFF1040C0.toInt()
        // Right along y 30, then back left along y 30.5: the second pass's edge runs through the
        // first pass's middle.
        val xs = FloatArray(60) { 5f + 30f * it / 59 }
        val pts = StrokePoints(xs + xs.reversedArray(), FloatArray(120) { if (it < 60) 30f else 30.5f }, FloatArray(120) { 1f }, null)
        val b = render(listOf(portion(pts) to BrushStyle(ToolType.PEN, blue, 3f, grain = 1f)))
        // The first pass covers y 28.5..31.5 and the second 29..32, so the second's top edge (29)
        // lies inside the first and the first's bottom edge (31.5) inside the second.
        for (y in listOf(29.1, 31.4)) {
            val gaps = (0 until 160).count { Color.red(px(b, 10.0 + it * 0.125, y)) > 0xA0 }
            assertTrue("no gaps where one pass's edge crosses the other's middle at y $y ($gaps of 160)", gaps <= 2)
        }
    }

    // Spec: TOOL-09 (textured specks never darken the ink they overlap)
    @Test fun texturedHighlighterIsNeverDarkerThanItsInk() {
        val yellow = 0x80FFE000.toInt()
        val hl = BrushStyle(ToolType.HIGHLIGHTER, yellow, 6f, nib = Nib.RECTANGLE)
        val plain = px(render(listOf(portion(line(30f)) to hl)), 20.0, 30.0)
        val rough = render(listOf(portion(line(30f)) to hl.copy(grain = 1f)))
        val darkest = (0 until 160).minOf { Color.blue(px(rough, 10.0 + it * 0.125, 30.0 + (it % 40) * 0.07)) }
        assertTrue("no pixel is darker than one coat (${darkest} >= ${Color.blue(plain)})", darkest >= Color.blue(plain) - 2)
    }

    /**
     * Wet tints are drawn on top of what is already on screen; [TintBlend] must make them exactly
     * the colour the tile gives when it paints them onto the paper (owner 2026-12-20).
     */
    @Test fun wetTintMatchesDryOnAnyPaper() {
        val black = 0xFF202020.toInt(); val white = 0xFFEDEDED.toInt()
        val cases = listOf(cream, 0xFFFFFFFF.toInt(), 0xFFE8D9F0.toInt()).flatMap { p -> listOf(0x80FFE000.toInt(), 0x6640C0FF, 0x99FF5080.toInt(), 0x80F0F0F0.toInt()).map { p to it } } +
            listOf(0xFF22252B.toInt() to 0x80FFE040.toInt(), 0xFF22252B.toInt() to 0x6680D0FF.toInt())
        for ((paper, ink) in cases) {
            val p = Paint().apply { color = ink }
            val dry = Bitmap.createBitmap(4, 4, Bitmap.Config.ARGB_8888).also { Canvas(it).apply { drawColor(paper); drawRect(0f, 0f, 4f, 4f, p) } }
            val wet = Bitmap.createBitmap(4, 4, Bitmap.Config.ARGB_8888)
            val c = Canvas(wet); c.drawColor(paper)
            // Print on the right half, the colour the paper's print would be.
            val print = if (Color.luminance(paper) < 0.5f) white else black
            c.drawRect(2f, 0f, 4f, 4f, Paint().apply { color = print })
            TintBlend(paper).draw(c) { c.drawRect(0f, 0f, 4f, 4f, p) }
            val d = dry.getPixel(0, 2); val w = wet.getPixel(0, 2)
            val diff = maxOf(kotlin.math.abs(Color.red(d) - Color.red(w)), kotlin.math.abs(Color.green(d) - Color.green(w)), kotlin.math.abs(Color.blue(d) - Color.blue(w)))
            // Exact but for a channel on the far side of the paper (TintBlend), within a(c - P).
            val a = (ink ushr 24) / 255f
            val dark = Color.luminance(paper) < 0.5f
            val far = listOf(16, 8, 0).maxOf { sh -> val cc = (ink shr sh) and 255; val pp = (paper shr sh) and 255; if (dark) maxOf(0, pp - cc) else maxOf(0, cc - pp) }
            assertTrue("paper ${Integer.toHexString(paper)} ink ${Integer.toHexString(ink)}: wet ${Integer.toHexString(w)} vs dry ${Integer.toHexString(d)}", diff <= 4 + a * far)
            // The print under a wet tint keeps its own colour, never takes the tint's.
            val t = wet.getPixel(3, 2)
            val spread = maxOf(Color.red(t), Color.green(t), Color.blue(t)) - minOf(Color.red(t), Color.green(t), Color.blue(t))
            assertTrue("print stays neutral under ink ${Integer.toHexString(ink)} (${Integer.toHexString(t)})", spread <= 24)
        }
    }
}
