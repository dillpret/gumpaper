package app.gumpaper.app.surface

import android.graphics.HardwareRenderer
import android.graphics.PixelFormat
import android.graphics.RenderNode
import android.hardware.HardwareBuffer
import android.media.ImageReader
import android.util.Log
import app.gumpaper.core.Id
import app.gumpaper.core.model.BrushStyle
import java.util.concurrent.Executors
import kotlin.math.sin

/**
 * Draws a few strokes of a tool out of sight as it is picked up. The first time an ink is drawn in
 * some way, Android's drawing thread stops to prepare the graphics chip for it, and with the pen
 * down that showed as a pause in the line. Android remembers most of it until GumPaper is updated.
 *
 * It draws by [LiveInk], as the pen will, so whatever a kind of ink needs is what is made ready.
 */
class Rehearsal(private val live: LiveInk) {
    private val played = HashSet<Any>()
    private val worker = Executors.newSingleThreadExecutor { r -> Thread(r, "gumpaper-rehearsal").apply { priority = Thread.MIN_PRIORITY; isDaemon = true } }

    /** UI thread. Costs it a moment for each kind of ink, once. */
    fun play(style: BrushStyle, pxPerMm: Float) {
        if (!on || pxPerMm <= 0f || worker.isShutdown || !WetInk.drawnByPage(style)) return
        if (!played.add(listOf(style.tool, style.nib, style.texturedEdges, style.texture, style.finish, live.paperArgb))) return
        val scenes = LENGTHS.map { n ->
            val w = WetInk(Id.new(), style)
            for (i in 0 until n) w.add(6f + i * 0.35f, 12f + 5f * sin(i / 7f), 0.3f + 0.4f * (i % 20) / 20f, i * 4L)
            RenderNode("rehearsal").apply {
                setPosition(0, 0, W, H)
                val c = beginRecording(W, H)
                try { live.rehearse(c, w, pxPerMm) } finally { endRecording() }
            }
        }
        worker.execute { try { show(scenes) } catch (e: RuntimeException) { Log.w("GumPaper", "ink was not drawn ahead", e) } }
    }

    private fun show(scenes: List<RenderNode>) {
        ImageReader.newInstance(W, H, PixelFormat.RGBA_8888, 2, HardwareBuffer.USAGE_GPU_COLOR_OUTPUT or HardwareBuffer.USAGE_GPU_SAMPLED_IMAGE).use { out ->
            val r = HardwareRenderer()
            try {
                r.setSurface(out.surface)
                for (s in scenes) {
                    r.setContentRoot(s)
                    r.createRenderRequest().setWaitForPresent(true).syncAndDraw()
                    out.acquireLatestImage()?.close()
                    Thread.sleep(REST_MS)
                }
            } finally { r.destroy() }
        }
    }

    fun release() { worker.shutdown() }

    companion object {
        /** For the test that compares with and without. */
        @Volatile var on = true
        private const val W = 1024
        private const val H = 512
        /** Android draws short and long lines in different ways. */
        private val LENGTHS = listOf(6, 50, 180)
        /** Between two, so that the screen's own frames get their turn. */
        private const val REST_MS = 30L
    }
}
