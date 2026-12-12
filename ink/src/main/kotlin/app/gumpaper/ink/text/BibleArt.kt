package app.gumpaper.ink.text

import android.graphics.Canvas
import app.gumpaper.core.MmRect
import app.gumpaper.ink.SurfaceArt

/** A bound Bible scroll: plain paper colour (textures and ruling come later) and its frozen text. */
class BibleArt(private val printed: PrintedText, private val paperColour: Int) : SurfaceArt {
    override fun drawPaper(canvas: Canvas, local: MmRect, pxPerMm: Double) = canvas.drawColor(paperColour)
    override fun drawPrinted(canvas: Canvas, local: MmRect, pxPerMm: Double) = printed.draw(canvas, local)
}
