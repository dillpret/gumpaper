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
 * and the pencil is drawn with grain.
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
}
