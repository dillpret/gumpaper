package app.gumpaper.app.bag

import android.graphics.RectF
import app.gumpaper.core.model.ToolType

/** How big a tool lies in the bag, in millimetres. */
class ToolSize(val widthMm: Float, val lengthMm: Float) {
    /** Its name tape in its own millimetres (tip at the top), wrapping a little past the barrel. */
    fun nameTape(out: RectF = RectF()): RectF {
        val w = widthMm * 1.04f; val top = lengthMm * 0.46f
        return out.apply { set(-w / 2, top, w / 2, top + lengthMm * 0.34f) }
    }

    companion object {
        fun of(tool: ToolType): ToolSize = when (tool) {
            ToolType.PEN -> ToolSize(10f, 100f)
            ToolType.PENCIL -> ToolSize(8f, 100f)
            ToolType.HIGHLIGHTER -> ToolSize(15f, 92f)
            ToolType.WAX -> ToolSize(9f, 88f)
            ToolType.ERASER -> ToolSize(22f, 46f)
            ToolType.HEADING -> ToolSize(24f, 66f)
            ToolType.TWEEZERS -> ToolSize(9f, 72f)
            // Pads and stickers lie flat in the bag, smaller than life so a few fit side by side.
            ToolType.STICKY_NOTE -> ToolSize(34f, 38f)
            ToolType.SCRAP -> ToolSize(38f, 50f)
            ToolType.STICKER -> ToolSize(20f, 24f)
            ToolType.TAPE -> ToolSize(30f, 26f)
            ToolType.LETTERING -> ToolSize(22f, 25f)
            ToolType.RULER -> ToolSize(15f, 96f)
            else -> ToolSize(12f, 60f)
        }
    }
}
