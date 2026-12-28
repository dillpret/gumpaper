package app.gumpaper.text.letter

import app.gumpaper.core.finiteDouble
import app.gumpaper.core.model.LetterStyle
import app.gumpaper.text.layout.FrozenLayout
import app.gumpaper.text.paste.TypedText

/**
 * How one piece of lettering is set (LETTER-01, LETTER-03): its [style] as it was when typed, its
 * wrap width once a side handle was dragged (null: as wide as its longest line), and whether it
 * stands [stacked] word by word, as on the spine of an old Bible.
 */
data class LetterSetting(val style: LetterStyle, val wrapMm: Double? = null, val stacked: Boolean = false) {
    fun encode(): String = "wrap=${wrapMm ?: ""},stacked=$stacked|${style.encode()}"

    companion object {
        const val MIN_WRAP_MM = 8.0
        const val MAX_WRAP_MM = 400.0

        fun decode(text: String): LetterSetting {
            val m = text.substringBefore('|').split(',').associate { it.substringBefore('=') to it.substringAfter('=') }
            return LetterSetting(LetterStyle.decode(text.substringAfter('|')) ?: LetterStyle(), m["wrap"]?.finiteDouble(), m["stacked"] == "true")
        }
    }
}

/**
 * Everything one piece of lettering is made of (ENG-16): its words, how they are set, and the
 * layout that came of it, which alone decides how it is drawn (LETTER-07). Only the owner's own
 * edits make a new one.
 */
class Lettering(val text: TypedText, val setting: LetterSetting, val layout: FrozenLayout) {
    val widthMm: Double get() = layout.widthMm
    val heightMm: Double get() = layout.heightMm
}
