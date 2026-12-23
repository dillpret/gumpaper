package app.gumpaper.app

// Spec: TOOL-09

import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Paint
import android.graphics.Typeface
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import app.gumpaper.core.Id
import app.gumpaper.core.MmPoint
import app.gumpaper.core.MmRect
import app.gumpaper.core.StrokeCodec
import app.gumpaper.core.StrokePoints
import app.gumpaper.core.cache.CacheBudget
import app.gumpaper.core.model.BrushStyle
import app.gumpaper.core.model.InkPortion
import app.gumpaper.core.model.InkTexture
import app.gumpaper.core.model.Nib
import app.gumpaper.core.model.ToolType
import app.gumpaper.ink.Strokes
import app.gumpaper.ink.SurfaceArt
import app.gumpaper.ink.TileContent
import app.gumpaper.ink.TileRenderer
import app.gumpaper.ink.TintBlend
import java.io.File
import java.io.FileOutputStream
import kotlin.math.sin
import org.junit.Test
import org.junit.runner.RunWith

/**
 * A sample sheet of every ink look on Bible-cream paper, drawn by the real tile renderer and saved
 * with the other screenshots, so edge textures, pencil edges and wet-versus-dry tints can be
 * judged from CI without a tablet (owner 2026-12-18: screenshots instead of preview builds).
 */
@RunWith(AndroidJUnit4::class)
class InkTextureSheetTest {
    private val k = 10f // px per mm
    private val cream = 0xFFFBF3E0.toInt()

    private fun scribble(x0: Float, y0: Float, w: Float, amp: Float = 1.6f): StrokePoints {
        val n = 90
        val xs = FloatArray(n) { x0 + w * it / (n - 1) + 1.2f * sin(it * 0.55f) }
        val ys = FloatArray(n) { y0 + amp * sin(it * 0.21f) }
        return StrokePoints(xs, ys, FloatArray(n) { 0.45f + 0.4f * sin(it * 0.09f).let { s -> s * s } }, IntArray(n) { it * 8 })
    }

    private fun portion(pts: StrokePoints) = InkPortion(Id.new(), Id.new(), Id.new(), MmPoint.ZERO, pts.bounds().outset(6.0), StrokeCodec.encode(pts))

    @Test fun drawSheet() {
        val wMm = 160f; val hMm = 150f
        val bmp = Bitmap.createBitmap((wMm * k).toInt(), (hMm * k).toInt(), Bitmap.Config.ARGB_8888)
        val c = Canvas(bmp)
        c.scale(k, k)
        val label = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = 0xFF6B6255.toInt(); textSize = 2.6f }
        val text = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = 0xFF202020.toInt(); textSize = 4.2f; typeface = Typeface.SERIF }
        val art = object : SurfaceArt {
            override fun drawPaper(canvas: Canvas, local: MmRect, pxPerMm: Double) { canvas.drawColor(cream) }
            override fun drawPrinted(canvas: Canvas, local: MmRect, pxPerMm: Double) {
                canvas.drawText("The LORD is my shepherd; I shall not want.", 6f, 136f, text)
            }
        }
        val ink = ArrayList<Pair<InkPortion, BrushStyle>>()
        val navy = 0xFF1F2A55.toInt()
        val looks = listOf(
            "smooth" to (0f to InkTexture.TOOTH), "tooth 30%" to (0.3f to InkTexture.TOOTH), "tooth 80%" to (0.8f to InkTexture.TOOTH),
            "splotchy 50%" to (0.5f to InkTexture.SPLOTCHY), "splotchy 100%" to (1f to InkTexture.SPLOTCHY),
            "dry 50%" to (0.5f to InkTexture.DRY), "dry 100%" to (1f to InkTexture.DRY),
        )
        val labels = ArrayList<Triple<String, Float, Float>>()
        // Pens: a fine 0.6 mm pressure pen and a 2 mm marker, in every look.
        looks.forEachIndexed { i, (name, look) ->
            val y = 10f + i * 9f
            labels += Triple(name, 4f, y - 3.2f)
            ink += portion(scribble(30f, y, 45f)) to BrushStyle(ToolType.PEN, navy, 0.6f, pressureWidth = true, grain = look.first, texture = look.second)
            ink += portion(scribble(95f, y, 55f)) to BrushStyle(ToolType.PEN, 0xFFB23A48.toInt(), 2f, grain = look.first, texture = look.second)
        }
        // Highlighters with a flat nib.
        listOf(0, 2, 3, 6).forEachIndexed { j, i ->
            val (name, look) = looks[i]
            val x = 6f + j * 38f
            labels += Triple("highlighter $name", x, 75f)
            ink += portion(StrokePoints(floatArrayOf(x, x + 30f), floatArrayOf(81f, 81f), floatArrayOf(0.6f, 0.6f), intArrayOf(0, 300))) to
                BrushStyle(ToolType.HIGHLIGHTER, 0x80FFD400.toInt(), 6f, nib = Nib.RECTANGLE, grain = look.first, texture = look.second)
        }
        // Pencils and wax: the grain slider now breaks up the edges too.
        listOf(0f, 0.5f, 1f).forEachIndexed { j, g ->
            val x = 6f + j * 52f
            labels += Triple("pencil grain ${(g * 100).toInt()}%", x, 92f)
            ink += portion(scribble(x, 97f, 40f, 1.2f)) to BrushStyle(ToolType.PENCIL, 0xFF3C3C40.toInt(), 0.6f, hardness = 0.5f, grain = g)
            ink += portion(scribble(x, 104f, 40f, 1.2f)) to BrushStyle(ToolType.PENCIL, 0xFF3C3C40.toInt(), 1.4f, hardness = 0.7f, grain = g)
            labels += Triple("wax grain ${(g * 100).toInt()}%", x, 110f)
            ink += portion(scribble(x, 117f, 40f, 1f)) to BrushStyle(ToolType.WAX, 0xFFE98FA8.toInt(), 3f, grain = g)
        }
        // Dry highlighter over printed text (left); the wet one is drawn beside it on top.
        labels += Triple("dry (left) and wet (right) highlighter over print", 6f, 128f)
        ink += portion(StrokePoints(floatArrayOf(6f, 70f), floatArrayOf(134.5f, 134.5f), floatArrayOf(0.6f, 0.6f), intArrayOf(0, 300))) to
            BrushStyle(ToolType.HIGHLIGHTER, 0x80FFD400.toInt(), 5f, nib = Nib.RECTANGLE)
        val renderer = TileRenderer(Strokes.MeshCache(CacheBudget(64L shl 20)))
        renderer.draw(c, MmRect(0.0, 0.0, wMm.toDouble(), hMm.toDouble()), k.toDouble(), TileContent(art, ink))
        val wet = listOf(portion(StrokePoints(floatArrayOf(72f, 140f), floatArrayOf(134.5f, 134.5f), floatArrayOf(0.6f, 0.6f), intArrayOf(0, 300))) to
            BrushStyle(ToolType.HIGHLIGHTER, 0x80FFD400.toInt(), 5f, nib = Nib.RECTANGLE))
        TintBlend(cream).draw(c) { renderer.draw(c, MmRect(0.0, 0.0, wMm.toDouble(), hMm.toDouble()), k.toDouble(), TileContent(null, wet)) }
        for ((s, x, y) in labels) c.drawText(s, x, y, label)
        val dir = File(InstrumentationRegistry.getInstrumentation().targetContext.getExternalFilesDir(null), "screenshots").apply { mkdirs() }
        FileOutputStream(File(dir, "ink-textures.png")).use { bmp.compress(Bitmap.CompressFormat.PNG, 90, it) }
    }
}
