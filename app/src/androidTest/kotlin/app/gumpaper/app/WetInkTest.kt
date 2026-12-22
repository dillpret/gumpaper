package app.gumpaper.app

import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import androidx.ink.rendering.android.canvas.CanvasStrokeRenderer
import androidx.test.ext.junit.runners.AndroidJUnit4
import app.gumpaper.app.surface.WetInk
import app.gumpaper.core.Id
import app.gumpaper.core.StrokePoints
import app.gumpaper.core.model.BrushStyle
import app.gumpaper.core.model.Nib
import app.gumpaper.core.model.ToolType
import app.gumpaper.ink.Strokes
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import kotlin.math.abs
import kotlin.math.sin

/** The stroke under the pen when the page draws it itself: predicted points show, but never stay. */
@RunWith(AndroidJUnit4::class)
class WetInkTest {
    private val k = 11f
    private fun x(i: Int) = 5f + i * 0.4f
    private fun y(i: Int) = 12f + 4f * sin(i / 9f)

    private fun written(style: BrushStyle, n: Int, drawEach: Boolean): WetInk {
        val w = WetInk(Id.new(), style)
        val scratch = Canvas(Bitmap.createBitmap(8, 8, Bitmap.Config.ARGB_8888))
        for (i in 0 until n) {
            w.add(x(i), y(i), 0.5f, 1000L + i * 4)
            // Where a predictor that overshoots would put the pen.
            for (a in 1..3) w.addPredicted(x(i) + a * 0.9f, y(i) - a, 0.5f, 1000L + (i + a) * 4)
            if (drawEach) w.draw(scratch, Color.WHITE)
        }
        return w
    }

    private fun picture(draw: (Canvas) -> Unit): IntArray {
        val b = Bitmap.createBitmap(W, H, Bitmap.Config.ARGB_8888)
        draw(Canvas(b).apply { drawColor(Color.WHITE); scale(k, k) })
        return IntArray(b.width * b.height).also { b.getPixels(it, 0, b.width, 0, 0, b.width, b.height) }
    }

    @Test fun predictedPointsAreNeverKept() {
        val w = written(style(ToolType.PENCIL, Nib.ROUND), 600, drawEach = false)
        val kept = w.input()
        assertEquals(600, kept.xs.size)
        for (i in 0 until 600) { assertEquals(x(i).toDouble(), kept.xs[i], 1e-4); assertEquals(y(i).toDouble(), kept.ys[i], 1e-4) }
    }

    /** WU-10: a highlight stays within a pixel of its dry stroke while it grows, and lifts as exactly that stroke. */
    @Test fun aGrownHighlightDriesToTheSameShape() {
        val renderer = CanvasStrokeRenderer.create()
        for (nib in listOf(Nib.ROUND, Nib.RECTANGLE)) {
            val style = style(ToolType.HIGHLIGHTER, nib)
            val n = 110
            val wet = written(style, n, drawEach = true)
            val pts = StrokePoints(FloatArray(n, ::x), FloatArray(n, ::y), FloatArray(n) { 0.5f }, IntArray(n) { it * 4 })
            val dry = picture { renderer.draw(it, Strokes.build(style, pts), it.matrix) }
            assertTrue("$nib: something was drawn", dry.count { it != Color.WHITE } > 5_000)

            // The last point again, now with nothing predicted after it.
            wet.add(x(n - 1), y(n - 1), 0.5f, 1000L + n * 4)
            val growing = picture { wet.draw(it, Color.WHITE) }
            val off = growing.indices.count { i -> differs(growing[i], dry[i]) && !onEdge(dry, i) }
            assertEquals("$nib: pixels off by more than one, of ${growing.indices.count { differs(growing[it], dry[it]) }} that differ", 0, off)

            wet.finish()
            val lifted = picture { wet.draw(it, Color.WHITE) }
            assertEquals("$nib: pixels that change as it dries", 0, lifted.indices.count { lifted[it] != dry[it] })
        }
    }

    private fun differs(a: Int, b: Int) = (0..16 step 8).any { s -> abs(((a shr s) and 255) - ((b shr s) and 255)) > 24 }

    /** Whether the edge of what [p] shows runs through pixel [i] or one beside it. */
    private fun onEdge(p: IntArray, i: Int): Boolean {
        val x = i % W; val y = i / W
        val around = (-1..1).flatMap { dy -> (-1..1).map { dx -> p[(y + dy).coerceIn(0, H - 1) * W + (x + dx).coerceIn(0, W - 1)] } }
        return around.any { differs(it, around[0]) }
    }

    private fun style(tool: ToolType, nib: Nib) = BrushStyle(tool, 0xFFF5D547.toInt(), if (tool == ToolType.PENCIL) 0.5f else 4f, opacity = 0.5f, nib = nib)

    private companion object { const val W = 600; const val H = 270 }
}
