package app.gumpaper.app

import android.content.Context
import android.graphics.Canvas
import android.graphics.RectF
import android.util.Log
import android.view.View
import androidx.test.core.app.ActivityScenario
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import app.gumpaper.app.bag.KeepsakeArt
import app.gumpaper.app.bag.ToolArt
import app.gumpaper.core.model.ToolType
import org.junit.Test
import org.junit.runner.RunWith

/** Temporary: finds the drawing step that takes the emulator down. */
@RunWith(AndroidJUnit4::class)
class PocketProbeTest {
    private class V(c: Context) : View(c) {
        var scale = 3f; var step = 0; var tool = 0
        override fun onDraw(canvas: Canvas) {
            val (w, h) = KeepsakeArt.size(ToolType.HIGHLIGHTER)
            canvas.drawColor(0xFFE8DCC5.toInt()); canvas.translate(200f, 200f); canvas.scale(scale, scale)
            when (tool) {
                0 -> { KeepsakeArt.only = step; KeepsakeArt.draw(canvas, RectF(0f, 0f, w, h), 0xFFF0E0B0.toInt(), ToolType.HIGHLIGHTER, 3) { ToolArt.draw(canvas, ToolType.HIGHLIGHTER, null) }; KeepsakeArt.only = 0 }
                1 -> KeepsakeArt.ribbon(canvas, ToolType.HIGHLIGHTER)
                2 -> { canvas.saveLayerAlpha(null, 60); canvas.drawRect(0f, 0f, 30f, 30f, android.graphics.Paint()); canvas.restore() }
            }
        }
    }

    @Test fun probe() {
        InstrumentationRegistry.getInstrumentation()
        ActivityScenario.launch(MainActivity::class.java).use { s ->
            lateinit var v: V
            s.onActivity { v = V(it); it.setContentView(v) }
            for (k in listOf(1.3f, 3f, 8f)) {
                for ((tool, step) in listOf(1 to 0, 2 to 0) + (1..STEPS).map { 0 to it } + listOf(0 to 99, 0 to 0)) {
                    Log.i("GumPaperTest", "PROBE scale $k tool $tool step $step")
                    Thread.sleep(300)
                    s.onActivity { v.scale = k; v.tool = tool; v.step = step; v.invalidate() }
                    Thread.sleep(900)
                }
            }
            Log.i("GumPaperTest", "PROBE survived the pocket")
        }
    }
    private companion object { const val STEPS = 8 }
}
