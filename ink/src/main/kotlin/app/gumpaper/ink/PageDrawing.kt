package app.gumpaper.ink

import android.graphics.Canvas
import android.graphics.Path
import app.gumpaper.core.MmRect
import app.gumpaper.core.model.Outline

/** An outline as an Android path in the same millimetre units, even-odd filled like [Outline.contains]. */
fun Outline.toPath(): Path = Path().apply {
    fillType = Path.FillType.EVEN_ODD
    for (r in rings) {
        moveTo(r[0].toFloat(), r[1].toFloat())
        for (i in 2 until r.size step 2) lineTo(r[i].toFloat(), r[i + 1].toFloat())
        close()
    }
}

/**
 * Draws a whole region of a page onto any canvas in pixels, at any scale: the same code that
 * fills screen tiles, so PNG and PDF export (WU-30) need no second renderer (ENG-15).
 */
object PageDrawing {
    /**
     * Draws [region] (surface millimetres) with its top-left at the canvas origin, [pxPerMm]
     * canvas pixels per millimetre.
     */
    fun draw(canvas: Canvas, renderer: TileRenderer, region: MmRect, pxPerMm: Double, content: TileContent) {
        canvas.save()
        canvas.scale(pxPerMm.toFloat(), pxPerMm.toFloat())
        canvas.translate(-region.minX.toFloat(), -region.minY.toFloat())
        canvas.clipRect(region.minX.toFloat(), region.minY.toFloat(), region.maxX.toFloat(), region.maxY.toFloat())
        renderer.draw(canvas, region, pxPerMm, content)
        canvas.restore()
    }
}
