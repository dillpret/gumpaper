package app.gumpaper.ink

// Spec: FINISH-01, FINISH-02, FINISH-03, FINISH-04, ENG-12

import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.HardwareRenderer
import android.graphics.Paint
import android.graphics.Path
import android.graphics.PixelFormat
import android.graphics.RenderNode
import android.hardware.HardwareBuffer
import android.media.ImageReader
import androidx.test.ext.junit.runners.AndroidJUnit4
import app.gumpaper.core.Id
import app.gumpaper.core.MmPoint
import app.gumpaper.core.MmRect
import app.gumpaper.core.StrokeCodec
import app.gumpaper.core.StrokePoints
import app.gumpaper.core.cache.CacheBudget
import app.gumpaper.core.model.BrushStyle
import app.gumpaper.core.model.Finish
import app.gumpaper.core.model.InkPortion
import app.gumpaper.core.model.ToolType
import kotlin.math.abs
import kotlin.math.max
import kotlin.math.min
import kotlin.math.sin
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Assume.assumeTrue
import org.junit.Test
import org.junit.runner.RunWith

/**
 * Glossy, metallic and glitter ink and surfaces (WU-32) on a real Android canvas: their flecks
 * stay where they are, only what is shiny catches the light, and the light never makes anything
 * harder to read, wherever it stands.
 */
@RunWith(AndroidJUnit4::class)
class FinishTest {
    private val k = 10.0
    private val all = MmRect(0.0, 0.0, 50.0, 40.0)
    private val w = (all.width * k).toInt(); private val h = (all.height * k).toInt()
    private val meshes = Strokes.MeshCache(CacheBudget(64L shl 20))
    private val shiny = listOf(Finish.GLOSSY, Finish.METALLIC, Finish.GLITTER)

    /** Paper with rows of "print": bars as wide as the strokes of letters. */
    private class Page(val paper: Int, val print: Int) : SurfaceArt {
        override val paperArgb get() = paper
        override fun drawPaper(canvas: Canvas, local: MmRect, pxPerMm: Double) { canvas.drawColor(paper) }
        override fun drawPrinted(canvas: Canvas, local: MmRect, pxPerMm: Double) {
            val p = Paint().apply { color = print }
            for (i in 0 until 20) canvas.drawRect(4f + i * 2, 4f, 4.8f + i * 2, 8f, p)
        }
    }
    private val light = Page(0xFFFBF3E0.toInt(), 0xFF26221C.toInt())
    private val dark = Page(0xFF22252B.toInt(), 0xFFE6E1D6.toInt())

    private fun wave(y: Float, from: Float = 4f, to: Float = 46f): InkPortion {
        val n = ((to - from) / 0.25f).toInt()
        val pts = StrokePoints(FloatArray(n) { from + it * 0.25f }, FloatArray(n) { y + 3f * sin((from + it * 0.25f) * 0.9f) }, FloatArray(n) { 0.6f }, null)
        return InkPortion(Id.new(), Id.new(), Id.new(), MmPoint.ZERO, MmRect(from - 2.0, y - 5.0, to + 2.0, y + 5.0), StrokeCodec.encode(pts))
    }
    private fun pen(finish: Finish, argb: Int = BLUE, sizeMm: Float = 1.6f) = BrushStyle(ToolType.PEN, argb, sizeMm, finish = finish)

    /** A strip of shiny tape over the print, clear enough to read through. */
    private class Tape(val finish: Finish, val argb: Int) : LyingArt {
        private val shape = Path().apply { addRect(2f, 2f, 48f, 10f, Path.Direction.CW) }
        override val area = MmRect(2.0, 2.0, 48.0, 10.0)
        override val shines get() = true
        override fun draw(canvas: Canvas, local: MmRect, pxPerMm: Double, renderer: TileRenderer, beneath: Beneath?) { canvas.drawPath(shape, Paint().apply { color = argb }) }
        override fun drawShine(canvas: Canvas, mapPxPerMm: Double, art: ShineArt) = art.surface(canvas, shape, finish)
    }

    private fun tile(c: TileContent): Bitmap {
        val b = Bitmap.createBitmap(w, h, Bitmap.Config.ARGB_8888)
        val canvas = Canvas(b); canvas.scale(k.toFloat(), k.toFloat())
        TileRenderer(meshes).draw(canvas, all, k, c)
        return b
    }
    private fun ink(vararg i: Pair<InkPortion, BrushStyle>, page: Page = light, lying: List<LyingArt> = emptyList()) = TileContent(page, i.toList(), lying = lying)
    private fun shine(c: TileContent, pxPerMm: Double = k) = ShineArt(meshes).of(c, all, pxPerMm)
    private fun Shine.pixels(): Bitmap = map.copy(Bitmap.Config.ARGB_8888, false)

    @Test fun aPartRubbedOutLeavesTheOtherFlecksAlone() {
        for (f in listOf(Finish.METALLIC, Finish.GLITTER)) {
            val whole = tile(ink(wave(22f) to pen(f)))
            val cut = tile(ink(wave(22f, to = 20f) to pen(f), wave(22f, from = 30f) to pen(f)))
            fun inside(x: Int, y: Int) = (-2..2).all { dx -> (-2..2).all { dy -> whole.getPixel(x + dx, y + dy) != light.paper && cut.getPixel(x + dx, y + dy) != light.paper } }
            var within = 0; var worstWithin = 0; var worst = 0
            for (x in (5 * k).toInt() until (18 * k).toInt()) for (y in (16 * k).toInt() until (28 * k).toInt()) {
                val p = whole.getPixel(x, y); val q = cut.getPixel(x, y)
                val off = listOf(16, 8, 0).maxOf { sh -> abs((p shr sh and 255) - (q shr sh and 255)) }
                worst = max(worst, off)
                if (inside(x, y)) { within++; worstWithin = max(worstWithin, off) }
            }
            // Inside the ink every fleck is where it was; only its soft edge may come out a shade different.
            assertTrue("$f: only $within pixels inside", within > 500)
            assertTrue("$f: $worstWithin off inside the ink", worstWithin <= 12)
            assertTrue("$f: $worst off at the edge", worst <= 60)
        }
    }

    @Test fun matteInkHasNoFlecksAndNoShine() {
        assertNull(shine(ink(wave(22f) to pen(Finish.MATTE))))
        val b = tile(ink(wave(22f) to pen(Finish.MATTE)))
        // Straight above the middle of the line there is only its own colour.
        assertEquals(BLUE, b.getPixel(200, ((22f + 3f * sin(20f * 0.9f)) * k).toInt()))
    }

    @Test fun onlyTheInkCatchesTheLight() {
        for (f in shiny) for (swells in listOf(false, true)) for (y0mm in listOf(22f, 22.03f, 22.07f)) for (size in listOf(0.8f, 1.6f)) {
            val c = ink(wave(y0mm) to pen(f, sizeMm = size).copy(pressureWidth = swells)); val b = tile(c); val s = shine(c)!!; val m = s.pixels()
            val x0 = Math.round(s.area.minX * k).toInt(); val y0 = Math.round(s.area.minY * k).toInt()
            var lit = 0; var paper = 0
            // How much of the four spots of the map nearest to a pixel shine, weighed as in Gleam, which lights nothing up to 0.6.
            fun shines(x: Int, y: Int) = if (Color.red(m.getPixel(x.coerceIn(0, m.width - 1), y.coerceIn(0, m.height - 1))) > 0) 1 else 0
            for (y in 0 until m.height * 2) for (x in 0 until m.width * 2) {
                if (x0 + x >= w || y0 + y >= h) continue
                val nx = x / 2; val ny = y / 2; val sx = if (x % 2 == 0) -1 else 1; val sy = if (y % 2 == 0) -1 else 1
                if (shines(nx, ny) * 9 + shines(nx + sx, ny) * 3 + shines(nx, ny + sy) * 3 + shines(nx + sx, ny + sy) <= 9.6) continue
                lit++
                if (b.getPixel(x0 + x, y0 + y) == light.paper) paper++
            }
            assertTrue("$f: it shines ($lit)", lit > 500)
            assertEquals("$f, $size mm, swells $swells: bare paper that would light up", 0, paper)
        }
    }

    @Test fun onlyWhatIsOnTopShines() {
        val both = shine(ink(wave(22f) to pen(Finish.GLOSSY), wave(22f) to pen(Finish.MATTE, sizeMm = 2.6f)))!!.pixels()
        for (y in 0 until both.height step 3) for (x in 0 until both.width step 3) assertEquals(0, Color.red(both.getPixel(x, y)))
        // A line across the page has one direction from side to side, right up to its edges.
        val n = 100; val pts = StrokePoints(FloatArray(n) { 5f + it * 0.4f }, FloatArray(n) { 22f }, FloatArray(n) { 0.6f }, null)
        val level = InkPortion(Id.new(), Id.new(), Id.new(), MmPoint.ZERO, MmRect(3.0, 20.0, 47.0, 24.0), StrokeCodec.encode(pts))
        for (swells in listOf(false, true)) shine(ink(level to pen(Finish.GLOSSY).copy(pressureWidth = swells)))!!.pixels().let { b ->
            assertEquals(setOf(0, 1), (0 until b.height).flatMap { y -> (0 until b.width).map { x -> Color.green(b.getPixel(x, y)) } }.toSet())
        }
        // The same for something matte lying on it.
        val note = object : LyingArt {
            override val area = MmRect(0.0, 14.0, 50.0, 30.0)
            override fun draw(canvas: Canvas, local: MmRect, pxPerMm: Double, renderer: TileRenderer, beneath: Beneath?) {}
            override fun drawShine(canvas: Canvas, mapPxPerMm: Double, art: ShineArt) = art.surface(canvas, Path().apply { addRect(0f, 14f, 50f, 30f, Path.Direction.CW) }, Finish.MATTE)
        }
        val under = shine(ink(wave(22f) to pen(Finish.GLITTER), lying = listOf(note)))!!.pixels()
        for (y in 0 until under.height step 3) for (x in 0 until under.width step 3) assertEquals(Color.BLACK, under.getPixel(x, y))
    }

    @Test fun seenFromFarOffNothingIsLit() {
        assertNotNull(shine(ink(wave(22f) to pen(Finish.GLOSSY)), pxPerMm = 8.0))
        assertNull(shine(ink(wave(22f) to pen(Finish.GLOSSY)), pxPerMm = 4.0))
        assertNull(shine(ink(lying = listOf(Tape(Finish.GLOSSY, 0x60D98BA0))), pxPerMm = 2.0))
    }

    /** Draws [draw] as the screen would, on the GPU. */
    private fun onGpu(draw: (Canvas) -> Unit): IntArray {
        val reader = ImageReader.newInstance(w, h, PixelFormat.RGBA_8888, 1, HardwareBuffer.USAGE_GPU_COLOR_OUTPUT or HardwareBuffer.USAGE_GPU_SAMPLED_IMAGE)
        val renderer = HardwareRenderer()
        try {
            val node = RenderNode("page").apply { setPosition(0, 0, w, h) }
            draw(node.beginRecording(w, h)); node.endRecording()
            renderer.setContentRoot(node); renderer.setSurface(reader.surface)
            renderer.createRenderRequest().setWaitForPresent(true).syncAndDraw()
            return reader.acquireNextImage().use { img ->
                img.hardwareBuffer!!.use { hb -> Bitmap.wrapHardwareBuffer(hb, null)!!.copy(Bitmap.Config.ARGB_8888, false) }.let { b -> IntArray(w * h).also { b.getPixels(it, 0, w, 0, 0, w, h) } }
            }
        } finally { renderer.destroy(); reader.close() }
    }

    private fun lit(c: TileContent, angle: Float?): IntArray {
        val b = tile(c).copy(Bitmap.Config.HARDWARE, false); val s = shine(c)!!
        return onGpu { canvas ->
            canvas.drawBitmap(b, 0f, 0f, null)
            if (angle != null) Gleam().draw(canvas, s, b, all, k.toFloat(), 0.0, 0.0, Light().apply { this.angle = angle })
        }
    }

    /** Mean luminance where [at], as an eye sees a stroke. */
    private fun mean(p: IntArray, at: List<Int>) = at.sumOf { Color.luminance(p[it]).toDouble() } / at.size
    private fun contrast(a: Double, b: Double) = (max(a, b) + 0.05) / (min(a, b) + 0.05)

    /** FINISH-04, WU-32: wherever the light stands, writing and print stay nearly as clear as without it. */
    @Test fun theLightNeverMakesItHarderToRead() {
        assumeTrue(Gleam.supported)
        val angles = (0 until 16).map { it * 0.3927f }
        for ((page, colours) in listOf(light to listOf(BLACK, BLUE, GOLD), dark to listOf(PALE, PINK))) for (f in shiny) {
            for (argb in colours) {
                val matte = ink(wave(22f) to pen(Finish.MATTE, argb), page = page); val c = ink(wave(22f) to pen(f, argb), page = page)
                val plain = tile(matte).let { b -> IntArray(w * h).also { b.getPixels(it, 0, w, 0, 0, w, h) } }
                val on = plain.indices.filter { plain[it] == argb }; val off = plain.indices.filter { plain[it] == page.paper }
                val was = contrast(mean(plain, on), mean(plain, off))
                val still = lit(c, null)
                for (a in angles) {
                    val now = lit(c, a)
                    val stray = off.count { now[it] != still[it] }
                    assertEquals("$f ${hex(argb)} at $a lightens the paper", 0, stray)
                    val r = contrast(mean(now, on), mean(now, off))
                    // Dark ink may be lightened, but it has contrast to spare; pale ink on dark only gains.
                    assertTrue("$f ${hex(argb)} at $a: contrast $r, matte $was", r >= min(was * LEAST_SHARE, 4.5))
                }
            }
            val tape = if (page === light) 0x60D98BA0 else 0x50D98BA0
            val c = ink(page = page, lying = listOf(Tape(f, tape)))
            val still = lit(c, null)
            val rows = (4 * k).toInt() + 5 until (8 * k).toInt() - 5
            fun cells(from: Double, to: Double) = rows.flatMap { y -> (0 until 20).flatMap { i -> (((from + i * 2) * k).toInt() + 1 until ((to + i * 2) * k).toInt() - 1).map { x -> y * w + x } } }
            val print = cells(4.0, 4.8); val beside = cells(4.8, 6.0)
            val was = contrast(mean(still, print), mean(still, beside))
            for (a in angles) lit(c, a).let { now ->
                val r = contrast(mean(now, print), mean(now, beside))
                assertTrue("print under $f tape at $a: contrast $r, unlit $was", r >= was * 0.9)
                for (y in 0 until h step 7) for (x in 0 until w step 7) if (y >= 101 || x >= 481) assertEquals("beside the tape", still[y * w + x], now[y * w + x])
            }
        }
    }

    @Test fun aLitLineIsNeverLightenedPastTheCap() {
        assumeTrue(Gleam.supported)
        for (argb in listOf(BLACK, BLUE)) {
            val c = ink(wave(22f) to pen(Finish.GLOSSY, argb)); val still = lit(c, null); var most = 0
            for (i in 0 until 8) lit(c, i * 0.7854f).forEachIndexed { n, p ->
                for (sh in listOf(16, 8, 0)) {
                    val was = still[n] shr sh and 255; val now = p shr sh and 255
                    most = max(most, now - was)
                    assertTrue("$was became $now", now <= was + (255 - was) * Gleam.INK_CAP + 2)
                }
            }
            assertTrue("it does light up ($most)", most > 60)
        }
    }

    @Test fun theSameLightIsTheSamePicture() {
        assumeTrue(Gleam.supported)
        val c = ink(wave(22f) to pen(Finish.GLITTER), lying = listOf(Tape(Finish.METALLIC, 0x60D98BA0)))
        val a = lit(c, 1f)
        assertArrayEquals("nothing moves on a still page", a, lit(c, 1f))
        assertTrue("the light has moved", lit(c, 1.4f).let { b -> a.indices.count { abs(Color.green(a[it]) - Color.green(b[it])) > 20 } } > 100)
    }

    private fun hex(argb: Int) = Integer.toHexString(argb)

    private companion object {
        const val BLACK = 0xFF000000.toInt()
        const val BLUE = 0xFF1F5FA8.toInt()
        const val GOLD = 0xFFB8862B.toInt()
        const val PALE = 0xFFE6E1D6.toInt()
        const val PINK = 0xFFF08BB0.toInt()
        /** What flecks and light together leave of the contrast matte ink has, at the least (FINISH-04). */
        const val LEAST_SHARE = 0.55
    }
}
