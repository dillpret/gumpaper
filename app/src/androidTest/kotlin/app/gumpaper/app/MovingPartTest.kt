package app.gumpaper.app

// Spec: CREATE-11, TOOL-04, PERF-04

import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.HardwareRenderer
import android.graphics.Paint
import android.graphics.PixelFormat
import android.graphics.RenderNode
import android.hardware.HardwareBuffer
import android.media.ImageReader
import androidx.test.ext.junit.runners.AndroidJUnit4
import app.gumpaper.app.surface.MovingPart
import app.gumpaper.app.surface.StillScene
import app.gumpaper.ink.saveWholeLayer
import org.junit.Assert.assertEquals
import org.junit.Test
import org.junit.runner.RunWith

/** The ink under the pen on a cover, drawn on the GPU as the screen draws it. */
@RunWith(AndroidJUnit4::class)
class MovingPartTest {
    private val w = 300; private val h = 200

    private fun onGpu(draw: (Canvas) -> Unit): Bitmap {
        val reader = ImageReader.newInstance(w, h, PixelFormat.RGBA_8888, 1, HardwareBuffer.USAGE_GPU_COLOR_OUTPUT or HardwareBuffer.USAGE_GPU_SAMPLED_IMAGE)
        val renderer = HardwareRenderer()
        try {
            val node = RenderNode("view").apply { setPosition(0, 0, w, h) }
            draw(node.beginRecording(w, h)); node.endRecording()
            renderer.setContentRoot(node); renderer.setSurface(reader.surface)
            renderer.createRenderRequest().setWaitForPresent(true).syncAndDraw()
            return reader.acquireNextImage().use { img -> img.hardwareBuffer!!.use { hb -> Bitmap.wrapHardwareBuffer(hb, null)!!.copy(Bitmap.Config.ARGB_8888, false) } }
        } finally { renderer.destroy(); reader.close() }
    }

    /** Owner, 2026-12-27: highlighter and wax on a cover went away for as long as a pen was writing on it. */
    @Test fun inkThatIsMixedInALayerShowsWhileThePenIsDown() {
        val scene = StillScene("scene", picture = false); val moving = MovingPart()
        val pen = Paint().apply { color = Color.BLUE }; val tint = Paint().apply { color = Color.RED }
        var reach = 60f
        fun frame() = onGpu { c ->
            c.drawColor(Color.WHITE)
            scene.draw(c, w, h) { still ->
                still.save(); still.translate(40f, 20f); still.scale(2f, 2f)
                moving.place(still) { m ->
                    // As highlighter and wax are drawn (TintBlend), and the pen over them.
                    m.saveWholeLayer(null); m.drawRect(10f, 10f, 60f, 30f, tint); m.restore()
                    m.drawRect(10f, 50f, reach, 60f, pen)
                }
                still.restore()
            }
        }
        fun check(b: Bitmap, what: String) {
            assertEquals("$what: the highlighter", Color.RED, b.getPixel(40 + 2 * 30, 20 + 2 * 20))
            assertEquals("$what: the pen", Color.BLUE, b.getPixel(40 + 2 * 30, 20 + 2 * 55))
            assertEquals("$what: the paper", Color.WHITE, b.getPixel(5, 5))
        }
        check(frame(), "first frame")
        reach = 90f; moving.again()
        val next = frame()
        check(next, "as the pen moves")
        assertEquals("the pen went on", Color.BLUE, next.getPixel(40 + 2 * 80, 20 + 2 * 55))
        moving.release(); scene.release()
    }
}
