package app.gumpaper.text.paste

import app.gumpaper.text.layout.StyledMeasurer
import app.gumpaper.text.layout.TextStyle
import java.text.Bidi
import java.text.BreakIterator

/** Where words of typed text break and in what order they stand, for pasted text and lettering alike. */
internal class Words(private val m: StyledMeasurer) {
    /**
     * Where a word may break: after dashes, between ideographs, and, when it is wider than the
     * line (a long link), anywhere between whole characters.
     */
    fun pieces(word: String, st: TextStyle, width: Double): List<String> {
        val out = ArrayList<String>()
        var from = 0
        for (i in 1 until word.length) {
            val before = word[i - 1]
            val dash = (before == '—' || before == '–' || (before == '-' && i > 1)) && word[i].isLetterOrDigit()
            if (dash || (ideograph(before) && word[i].isLetterOrDigit()) || (ideograph(word[i]) && before.isLetterOrDigit())) { out += word.substring(from, i); from = i }
        }
        out += word.substring(from)
        return out.flatMap { if (m.width(it, st) <= width) listOf(it) else chop(it, st, width) }
    }

    private fun ideograph(c: Char) = c in '\u3040'..'\u30FF' || c in '\u3400'..'\u9FFF' || c in '\uAC00'..'\uD7AF' || c in '\uF900'..'\uFAFF'

    private fun chop(word: String, st: TextStyle, width: Double): List<String> {
        val it = BreakIterator.getCharacterInstance().apply { setText(word) }
        val out = ArrayList<String>()
        var from = 0; var last = 0
        var next = it.next()
        while (next != BreakIterator.DONE) {
            // Links break after a slash when one is near the edge, else where the line is full.
            if (next - from > 1 && m.width(word.substring(from, next), st) > width * 0.98) {
                val slash = word.lastIndexOf('/', last - 1).takeIf { k -> k >= from + (last - from) * 2 / 3 }?.plus(1)
                val cut = slash ?: last
                out += word.substring(from, cut); from = cut
            }
            last = next; next = it.next()
        }
        out += word.substring(from)
        return out
    }

    companion object {
        class Order(val items: List<Any>, val rtl: Boolean)

        /** A line's words in the order they stand on the paper: Hebrew and Arabic read from the right. */
        fun visual(placed: List<Any>, textOf: (Any) -> String): Order {
            val sb = StringBuilder(); val starts = IntArray(placed.size)
            placed.forEachIndexed { i, p -> starts[i] = sb.length; sb.append(textOf(p)) }
            val chars = sb.toString().toCharArray()
            if (!Bidi.requiresBidi(chars, 0, chars.size)) return Order(placed, false)
            val bidi = Bidi(sb.toString(), Bidi.DIRECTION_DEFAULT_LEFT_TO_RIGHT)
            val levels = ByteArray(placed.size) { bidi.getLevelAt(starts[it]).toByte() }
            val items = arrayOfNulls<Any>(placed.size)
            placed.forEachIndexed { i, p -> items[i] = p }
            Bidi.reorderVisually(levels, 0, items, 0, items.size)
            return Order(items.map { it!! }, !bidi.baseIsLeftToRight())
        }

        /** A piece after which a break is natural: a dash, a slash in a link. */
        fun joins(piece: String): Boolean = piece.last() in "-–—/"
    }
}
