package app.gumpaper.app

// Spec: BAG-19, TOOL-05, OBJECT-08

import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.HardwareRenderer
import android.graphics.PixelFormat
import android.graphics.RenderNode
import android.hardware.HardwareBuffer
import android.media.ImageReader
import androidx.test.ext.junit.runners.AndroidJUnit4
import app.gumpaper.app.bag.BagInkArt
import app.gumpaper.core.Id
import app.gumpaper.core.bag.BagInkPortions
import app.gumpaper.core.bag.LabelInk
import app.gumpaper.core.cache.CacheBudget
import app.gumpaper.core.ink.EraseSession
import app.gumpaper.core.ink.Placement2D
import app.gumpaper.core.ink.Region
import app.gumpaper.core.ink.SurfacePlacement
import app.gumpaper.core.ink.SurfaceStack
import app.gumpaper.core.model.BrushStyle
import app.gumpaper.core.model.ToolType
import app.gumpaper.ink.Strokes
import kotlin.math.abs
import kotlin.math.sin
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith

/**
 * While the eraser is on the bag, only what it changed is put together anew, however much is
 * written there. It must look the same as all of it drawn again.
 */
@RunWith(AndroidJUnit4::class)
class RubbedInkTest {
    private val styles = listOf(
        BrushStyle(ToolType.PEN, 0xFF1F2A44.toInt(), 0.5f), BrushStyle(ToolType.PENCIL, 0xFF444444.toInt(), 0.7f),
        BrushStyle(ToolType.HIGHLIGHTER, 0xFFFFE066.toInt(), 4f), BrushStyle(ToolType.WAX, 0xFFCC4433.toInt(), 3f),
        BrushStyle(ToolType.WAX, 0xFF3366CC.toInt(), 3f).copy(saturationCap = 0.4f),
    ).associateBy { Id.new() }
    /** How often a line's look was asked for: once for each line that is drawn anew. */
    private var asked = 0
    private val art get() = BagInkArt(Strokes.MeshCache(CacheBudget(32L shl 20))) { asked++; styles[it] }

    /** Two hundred lines, each crossing those beside it, of every tool and of none. */
    private val ink = LabelInk(List(200) { i ->
        val x0 = 6f + (i % 20) * 6f; val y0 = 8f + i / 20 * 7f
        LabelInk.Stroke(0xFF1F2A44.toInt(), 0.5f, FloatArray(80) { n -> if (n % 2 == 0) x0 + n * 0.2f else y0 + 3f * sin(n * 0.2f + i) }, (styles.keys.toList() + null)[i % 6], FloatArray(40) { 0.5f }, IntArray(40) { it * 8 })
    }, LabelInk.Space.OBJECT)

    /**
     * What the graphics chip makes of a drawing: the layers and blends are its own there. What it was
     * given stays with it from one picture to the next, as in a window, until it is closed.
     */
    private class Screen : AutoCloseable {
        private val out = ImageReader.newInstance(W, H, PixelFormat.RGBA_8888, 2, HardwareBuffer.USAGE_GPU_COLOR_OUTPUT or HardwareBuffer.USAGE_CPU_READ_OFTEN)
        private val node = RenderNode("picture").apply { setPosition(0, 0, W, H) }
        private val renderer = HardwareRenderer().apply { setSurface(out.surface); setContentRoot(node) }

        fun picture(draw: (Canvas) -> Unit): Bitmap {
            val c = node.beginRecording(W, H)
            try { c.drawColor(Color.WHITE); c.scale(PX, PX); draw(c) } finally { node.endRecording() }
            renderer.createRenderRequest().setWaitForPresent(true).syncAndDraw()
            return out.acquireLatestImage()!!.use { image ->
                val plane = image.planes[0]; val wide = plane.rowStride / plane.pixelStride
                Bitmap.createBitmap(wide, H, Bitmap.Config.ARGB_8888).apply { copyPixelsFromBuffer(plane.buffer) }
            }
        }

        override fun close() { renderer.destroy(); out.close() }
    }

    /** All of [ink] drawn at once. */
    private fun again(ink: LabelInk): Bitmap = Screen().use { s -> s.picture { art.draw(it, ink, PX) } }

    private fun different(a: Bitmap, b: Bitmap): Int {
        var n = 0; val p = IntArray(W); val q = IntArray(W)
        for (y in 0 until H) {
            a.getPixels(p, 0, W, 0, y, W, 1); b.getPixels(q, 0, W, 0, y, W, 1)
            for (x in 0 until W) if (abs(Color.red(p[x]) - Color.red(q[x])) > 24 || abs(Color.blue(p[x]) - Color.blue(q[x])) > 24) n++
        }
        return n
    }

    @Test fun whatIsLeftLooksAsIfAllOfItWereDrawnAgain() {
        val owner = Id.new(); val on = BagInkPortions(owner, ink)
        val erasing = EraseSession(SurfaceStack(listOf(SurfaceStack.Layer(SurfacePlacement(owner, Placement2D.at(0.0, 0.0), Region.EVERYWHERE)))), 1.5, on.source, on::halfWidth, Id::new)
        val going = art; var left = ink; val known = ink.strokes.mapTo(HashSet()) { it.id }
        Screen().use { screen ->
            val whole = screen.picture { going.drawRubbed(it, ink, PX) }
            assertTrue("before the eraser moves", different(whole, again(ink)) < A_FEW)
            // Back and forth over the same lines, and on to others, a few of them in one frame.
            for ((i, sweep) in listOf(10.0 to 20.0, 12.0 to 20.0, 40.0 to 34.0, 90.0 to 60.0, 11.0 to 48.0, 60.0 to 20.0).withIndex()) {
                val (x, y) = sweep; erasing.sweep(x, y, x + 25, y + 9)
                left = on.replaced(erasing.removedSoFar, erasing.addedSoFar)
                val fresh = left.strokes.count { it.id !in known }; known += left.strokes.map { it.id }
                asked = 0; val now = screen.picture { going.drawRubbed(it, left, PX) }
                assertTrue("sweep $i left $fresh new pieces, and $asked lines were looked at", asked <= fresh)
                assertTrue("something went at sweep $i", different(whole, now) > 500)
                val off = different(now, again(left)); assertTrue("sweep $i: $off pixels differ", off < A_FEW)
            }
        }
        // Android lets go of what was recorded when a window goes; and the next time the eraser comes down, there is other ink.
        Screen().use { screen ->
            assertTrue("in another window", different(screen.picture { going.drawRubbed(it, left, PX) }, again(left)) < A_FEW)
            going.release(); val few = LabelInk(ink.strokes.take(12).reversed(), LabelInk.Space.OBJECT)
            assertTrue("after the eraser was lifted", different(screen.picture { going.drawRubbed(it, few, PX) }, again(few)) < A_FEW)
        }
    }

    private companion object {
        const val W = 1200; const val H = 640; const val PX = 8f
        /** The two may round the edge of a line another way here and there. */
        const val A_FEW = 200
    }
}
