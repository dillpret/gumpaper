package app.gumpaper.app.bible

import android.graphics.Canvas
import android.graphics.Paint
import app.gumpaper.core.MmRect
import app.gumpaper.ink.SurfaceArt
import app.gumpaper.ink.text.PaperTexture
import app.gumpaper.text.layout.BibleBinding
import kotlin.math.floor

/** The magic margin's own paper and ruling, as its sections show them (MARGIN-15). */
class MarginPaper(private val argb: Int, private val ruling: String, texture: String) : SurfaceArt {
    private val grain = PaperTexture.paint(texture)
    private val line = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = line(argb); strokeWidth = 0.15f }
    private val dot = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = dot(argb) }
    override val opaque get() = true
    override val paperArgb get() = argb
    override fun drawPaper(canvas: Canvas, local: MmRect, pxPerMm: Double) {
        canvas.drawColor(argb)
        grain?.let { canvas.drawRect(local.minX.toFloat(), local.minY.toFloat(), local.maxX.toFloat(), local.maxY.toFloat(), it) }
        if (ruling == "blank") return
        var y = (floor(local.minY / MarginView.RULING_PITCH_MM).coerceAtLeast(0.0) + 1) * MarginView.RULING_PITCH_MM
        while (y < local.maxY) {
            if (ruling == "lines") canvas.drawLine(local.minX.toFloat(), y.toFloat(), local.maxX.toFloat(), y.toFloat(), line)
            else { var x = floor(local.minX / 5) * 5 + 2; while (x < local.maxX) { canvas.drawCircle(x.toFloat(), y.toFloat(), 0.25f, dot); x += 5.0 } }
            y += MarginView.RULING_PITCH_MM
        }
    }

    companion object {
        /** The faint writing lines and dots on margin paper [paper], light on a dark one. */
        fun line(paper: Int): Int = if (BibleBinding.dark(paper)) 0x26FFFFFF else 0x22000000
        fun dot(paper: Int): Int = if (BibleBinding.dark(paper)) 0x40FFFFFF else 0x33000000
    }
}
