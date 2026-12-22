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
        val b = Bitmap.createBitmap(600, 270, Bitmap.Config.ARGB_8888)
        draw(Canvas(b).apply { drawColor(Color.WHITE); scale(k, k) })
        return IntArray(b.width * b.height).also { b.getPixels(it, 0, b.width, 0, 0, b.width, b.height) }
    }

    @Test fun predictedPointsAreNeverKept() {
        val w = written(style(ToolType.PENCIL, Nib.ROUND), 600, drawEach = false)
        val kept = w.input()
        assertEquals(600, kept.xs.size)
        for (i in 0 until 600) { assertEquals(x(i).toDouble(), kept.xs[i], 1e-4); assertEquals(y(i).toDouble(), kept.ys[i], 1e-4) }
    }

    /** WU-10: a highlight grown point by point ends as the stroke it dries to. */
    @Test fun aGrownHighlightDriesToTheSameShape() {
        val renderer = CanvasStrokeRenderer.create()
        for (nib in listOf(Nib.ROUND, Nib.RECTANGLE)) {
            val style = style(ToolType.HIGHLIGHTER, nib)
            val n = 110
            val wet = written(style, n, drawEach = true).also { it.finish() }
            val pts = StrokePoints(FloatArray(n, ::x), FloatArray(n, ::y), FloatArray(n) { 0.5f }, IntArray(n) { it * 4 })
            val a = picture { wet.draw(it, Color.WHITE) }
            val b = picture { renderer.draw(it, Strokes.build(style, pts), it.matrix) }
            val inked = b.count { it != Color.WHITE }
            val off = a.indices.count { i -> (0..16 step 8).any { s -> abs(((a[i] shr s) and 255) - ((b[i] shr s) and 255)) > 24 } }
            assertTrue("$nib: something was drawn", inked > 5_000)
            assertTrue("$nib: $off of $inked pixels differ", off < inked / 200)
        }
    }

    private fun style(tool: ToolType, nib: Nib) = BrushStyle(tool, 0xFFF5D547.toInt(), if (tool == ToolType.PENCIL) 0.5f else 4f, opacity = 0.5f, nib = nib)
}
