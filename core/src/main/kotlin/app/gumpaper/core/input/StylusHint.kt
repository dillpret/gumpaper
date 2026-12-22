package app.gumpaper.core.input

import app.gumpaper.core.model.ToolType

/**
 * CTRL-05: whether to say that writing needs a stylus. Said once ever, when someone picks a tool
 * that only the stylus can use and then drags a finger on paper, and never once a stylus has been
 * used. [save] keeps both facts for the next start.
 */
class StylusHint(stylusUsed: Boolean, shown: Boolean, private val save: (stylusUsed: Boolean, shown: Boolean) -> Unit) {
    var stylusUsed = stylusUsed
        private set
    private var shown = shown
    private var picked = false

    /** A tool was picked by hand; the one in hand when the app opens doesn't count. */
    fun picked(tool: ToolType) { picked = tool in STYLUS_ONLY }

    fun usedStylus() { if (!stylusUsed) { stylusUsed = true; save(true, shown) } }

    /** A finger began to drag on paper: true when the hint is to be shown now. */
    fun fingerDragged(): Boolean {
        if (stylusUsed || shown || !picked) return false
        shown = true; save(stylusUsed, true)
        return true
    }

    private companion object {
        /** Lettering, tweezers, pads and stickers are left out: fingers can do what they do. */
        val STYLUS_ONLY = setOf(ToolType.PEN, ToolType.PENCIL, ToolType.HIGHLIGHTER, ToolType.WAX, ToolType.ERASER, ToolType.TAPE, ToolType.HEADING)
    }
}
