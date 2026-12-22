package app.gumpaper.ink.text

import android.graphics.Canvas
import app.gumpaper.core.MmRect
import app.gumpaper.ink.SurfaceArt

/** A bound Bible scroll: its paper colour and texture, and its frozen text. */
class BibleArt(private val printed: PrintedText, private val paperColour: Int, texture: String = "smooth") : SurfaceArt {
    private val grain = PaperTexture.paint(texture)
    override val opaque: Boolean get() = (paperColour ushr 24) == 0xFF

    override val paperArgb: Int get() = paperColour

    override fun drawPaper(canvas: Canvas, local: MmRect, pxPerMm: Double) {
        canvas.drawColor(paperColour)
        grain?.let { canvas.drawRect(local.minX.toFloat(), local.minY.toFloat(), local.maxX.toFloat(), local.maxY.toFloat(), it) }
    }
    override fun drawPrinted(canvas: Canvas, local: MmRect, pxPerMm: Double) = printed.draw(canvas, local)
}
