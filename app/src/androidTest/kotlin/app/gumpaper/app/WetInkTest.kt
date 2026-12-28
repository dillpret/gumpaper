package app.gumpaper.app

import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.util.Log
import android.view.View
import androidx.ink.rendering.android.canvas.CanvasStrokeRenderer
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import app.gumpaper.app.surface.LiveInk
import app.gumpaper.app.surface.WetInk
import app.gumpaper.core.Id
import app.gumpaper.core.MmPoint
import app.gumpaper.core.MmRect
import app.gumpaper.core.StrokeCodec
import app.gumpaper.core.StrokePoints
import app.gumpaper.core.cache.CacheBudget
import app.gumpaper.core.model.BrushStyle
import app.gumpaper.core.model.Finish
import app.gumpaper.core.model.InkPortion
import app.gumpaper.core.model.InkTexture
import app.gumpaper.core.model.Nib
import app.gumpaper.core.model.ToolType
import app.gumpaper.ink.Strokes
import app.gumpaper.ink.TileContent
import app.gumpaper.ink.TileRenderer
import app.gumpaper.ink.WetGrain
import kotlin.math.abs
import kotlin.math.sin
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith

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

    /** WU-10: a wet highlight is exactly the stroke it dries to, whatever was predicted on the way. */
    @Test fun aWetHighlightIsTheStrokeItDriesTo() {
        val renderer = CanvasStrokeRenderer.create()
        for (nib in listOf(Nib.ROUND, Nib.RECTANGLE)) {
            val style = style(ToolType.HIGHLIGHTER, nib)
            val n = 110
            val wet = written(style, n, drawEach = true).also { it.finish() }
            val pts = StrokePoints(FloatArray(n, ::x), FloatArray(n, ::y), FloatArray(n) { 0.5f }, IntArray(n) { it * 4 })
            val a = picture { wet.draw(it, Color.WHITE) }
            val b = picture { renderer.draw(it, Strokes.build(style, pts), it.matrix) }
            assertTrue("$nib: something was drawn", b.count { it != Color.WHITE } > 5_000)
            assertEquals("$nib: pixels that change as it dries", 0, a.indices.count { a[it] != b[it] })
        }
    }

    /** FINISH-02: the flecks in wet ink are the ones it dries with, in the same places. */
    @Test fun wetFlecksAreTheOnesItDriesWith() {
        val n = 110
        for (finish in listOf(Finish.METALLIC, Finish.GLITTER)) for (edge in listOf(0f, 0.6f)) {
            val style = BrushStyle(ToolType.PEN, 0xFF1F5FA8.toInt(), 1.2f, grain = edge, finish = finish)
            assertTrue(WetInk.drawnByPage(style))
            val wet = written(style, n, drawEach = true).also { it.finish() }
            val pts = StrokePoints(FloatArray(n, ::x), FloatArray(n, ::y), FloatArray(n) { 0.5f }, IntArray(n) { it * 4 })
            val ink = InkPortion(Id.new(), Id.new(), Id.new(), MmPoint.ZERO, MmRect(0.0, 0.0, 60.0, 30.0), StrokeCodec.encode(pts))
            val a = picture { wet.draw(it, pxPerMm = k.toDouble()) }
            val b = picture { TileRenderer(Strokes.MeshCache(CacheBudget(1L shl 20))).draw(it, MmRect(0.0, 0.0, 60.0, 30.0), k.toDouble(), TileContent(null, listOf(ink to style))) }
            assertTrue("$finish: flecks show", b.toSet().size > 20)
            // Stored points are rounded, so a pixel on the edge may differ a little.
            val far = a.indices.count { i -> listOf(16, 8, 0).any { sh -> abs((a[i] shr sh and 255) - (b[i] shr sh and 255)) > 40 } }
            assertTrue("$finish, edge $edge: $far pixels change as it dries", far <= b.count { it != Color.WHITE } / 200)
        }
    }

    /** Long shading keeps its settled passes as pictures: it must look as it would drawn afresh, whatever the pen does next. */
    @Test fun longShadingLooksTheSameKeptOrDrawnAfresh() {
        for (tool in listOf(ToolType.PENCIL, ToolType.WAX)) {
            val style = style(tool, Nib.ROUND)
            val a = WetInk(Id.new(), style); val b = WetInk(Id.new(), style)
            val grid = WetGrain.Grid.of(k, 0.0, 0.0)
            for (i in 0 until 1200) {
                // Back and forth, 20 points each way, creeping across.
                val turn = i / 20; val along = (i % 20) / 20f
                val px = 6f + turn * 0.4f + 14f * (if (turn % 2 == 0) along else 1 - along); val py = 6f + turn * 0.25f
                for (w in listOf(a, b)) w.add(px, py, 0.4f + 0.3f * along, 1000L + i * 4)
                if (i % 50 != 49) continue
                for (w in listOf(a, b)) for (s in 1..3) w.addPredicted(px + s * 0.5f, py - s * 0.4f, 0.5f, 1000L + (i + s) * 4)
                val kept = picture { a.draw(it, Color.WHITE, k.toDouble(), grid) }; val afresh = picture { b.draw(it, Color.WHITE, k.toDouble()) }
                val far = kept.indices.count { p -> listOf(16, 8, 0).any { sh -> abs((kept[p] shr sh and 255) - (afresh[p] shr sh and 255)) > 6 } }
                assertTrue("$tool after ${i + 1} points: $far pixels differ", far <= afresh.count { it != Color.WHITE } / 500)
                WetGrain.settle()
            }
            assertTrue("$tool: most passes were drawn once, ${a.grained.reused} of 60", a.grained.reused >= 45)
        }
    }

    /** A long stroke is built in pieces while it is wet: nobody may see where they join, or the stroke move as it dries. */
    @Test fun aLongStrokeInPiecesLooksLikeTheWholeOfIt() {
        val pen = BrushStyle(ToolType.PEN, 0xFF1F5FA8.toInt(), 0.8f)
        val styles = mapOf(
            "highlighter" to style(ToolType.HIGHLIGHTER, Nib.ROUND), "square highlighter" to style(ToolType.HIGHLIGHTER, Nib.RECTANGLE),
            "glitter" to pen.copy(finish = Finish.GLITTER), "toothy pen" to pen.copy(grain = 0.6f), "splotchy pen" to pen.copy(grain = 0.6f, texture = InkTexture.SPLOTCHY),
            "see-through glitter" to pen.copy(finish = Finish.GLITTER, opacity = 0.5f),
        )
        fun lx(i: Int) = 4f + i * 0.042f
        fun ly(i: Int) = 12f + 5f * sin(i / 22f)
        for ((name, style) in styles) {
            val n = 1100; val wet = WetInk(Id.new(), style); val scratch = Canvas(Bitmap.createBitmap(8, 8, Bitmap.Config.ARGB_8888))
            for (i in 0 until n) { wet.add(lx(i), ly(i), 0.5f, 1000L + i * 4); if (i % 6 == 0) wet.draw(scratch, Color.WHITE) }
            wet.finish()
            val pts = StrokePoints(FloatArray(n, ::lx), FloatArray(n, ::ly), FloatArray(n) { 0.5f }, IntArray(n) { it * 4 })
            val ink = InkPortion(Id.new(), Id.new(), Id.new(), MmPoint.ZERO, MmRect(0.0, 0.0, 60.0, 30.0), StrokeCodec.encode(pts))
            val a = picture { wet.draw(it, Color.WHITE, k.toDouble()) }
            val b = picture { TileRenderer(Strokes.MeshCache(CacheBudget(1L shl 20))).draw(it, MmRect(0.0, 0.0, 60.0, 30.0), k.toDouble(), TileContent(null, listOf(ink to style))) }
            val inked = b.count { it != Color.WHITE }
            val far = a.indices.count { i -> listOf(16, 8, 0).any { sh -> abs((a[i] shr sh and 255) - (b[i] shr sh and 255)) > 40 } }
            Log.i("GumPaperTest", "$name in pieces: $far of $inked pixels differ")
            assertTrue("$name: something was drawn", inked > 3_000)
            assertTrue("$name: $far of $inked pixels change as it dries", far <= inked / (if (style.texturedEdges) 50 else 100))
        }
    }

    @Test fun aPageTheStrokeHasNotReachedDoesNotDrawIt() {
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        val page = Id.new()
        for (tool in listOf(ToolType.PENCIL, ToolType.WAX, ToolType.HIGHLIGHTER)) {
            val live = LiveInk(View(context), Strokes.MeshCache(CacheBudget(1L shl 20)), null)
            try {
                live.startWet(page, style(tool, Nib.ROUND))
                for (i in 0 until 40) live.addWet(x(i), y(i), 0.5f, 1000L + i * 4)
                fun drawn(top: Float, bottom: Float): Int {
                    val before = live.wet!!.timesDrawn
                    val c = Canvas(Bitmap.createBitmap(W, H, Bitmap.Config.ARGB_8888)); c.clipRect(0f, top * k, W.toFloat(), bottom * k)
                    live.drawWet(c, page, k, 0.0, 0.0)
                    return live.wet!!.timesDrawn - before
                }
                assertEquals("$tool on its own page", 1, drawn(0f, 20f))
                assertEquals("$tool run a little way onto the next page", 1, drawn(16f, 20f))
                assertEquals("$tool on a page it is nowhere near", 0, drawn(24f, H / k))
            } finally { live.release() }
        }
    }

    private fun style(tool: ToolType, nib: Nib) = BrushStyle(tool, 0xFFF5D547.toInt(), if (tool == ToolType.PENCIL) 0.5f else 4f, opacity = 0.5f, nib = nib)

    private companion object { const val W = 600; const val H = 270 }
}
