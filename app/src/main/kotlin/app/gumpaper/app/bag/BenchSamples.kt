package app.gumpaper.app.bag

import app.gumpaper.core.model.BrushStyle
import app.gumpaper.core.model.Finish
import app.gumpaper.core.model.InkTexture
import app.gumpaper.core.model.ToolType
import app.gumpaper.ink.FinishInk
import app.gumpaper.ink.Flecks
import app.gumpaper.ink.Grain

/** The small strokes on a pen's bench that show each finish and texture. */
internal object BenchSamples {
    const val CELL_DP = 48f
    /** The height of a cell in the millimetres its sample is drawn in. */
    const val CELL_MM = 7f
    /** How strongly a texture shows at least. */
    const val GRAIN = 0.6f

    /**
     * Makes what they are drawn with, for cells [cellPx] high. Off the UI thread: opening a bench
     * waited a tenth of a second for its glitter.
     */
    fun warm(cellPx: Int) {
        val k = cellPx / CELL_MM.toDouble()
        for (f in Finish.entries) FinishInk.fieldOf(f)?.let { Flecks.look(it, k) }
        for (t in InkTexture.entries) Grain.warm(BrushStyle(ToolType.PEN, 0xFF000000.toInt(), 1.4f, grain = GRAIN, texture = t))
    }
}
