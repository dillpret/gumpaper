package app.gumpaper.text.paste

import app.gumpaper.text.layout.BundledFonts
import app.gumpaper.text.layout.ClipText
import app.gumpaper.text.layout.ColorRole
import app.gumpaper.text.layout.FontRef
import app.gumpaper.text.layout.FrozenLayout
import app.gumpaper.text.layout.LineBreaker
import app.gumpaper.text.layout.StyledMeasurer
import app.gumpaper.text.layout.TextMeasurer
import app.gumpaper.text.layout.TextStyle
import app.gumpaper.text.paste.TypedText.Kind
import java.text.Bidi

/**
 * Typesets [TypedText] into a [FrozenLayout] as wide as its scrap (PASTE-01, ENG-16): ragged
 * right, evenly broken lines, headings, hanging lists and the source line. Runs only while a
 * paste is being previewed; the layout is stored with the clipping and never made again, so an
 * upgraded typesetter cannot move a letter (PASTE-02, PASTE-05).
 */
class PasteTypesetter(measurer: TextMeasurer) {
    private val m = StyledMeasurer(measurer)

    fun typeset(text: TypedText, style: PasteStyle): FrozenLayout = Job(style).run(text)

    private inner class Job(private val s: PasteStyle) {
        private val styles = ArrayList<TextStyle>()
        private val styleIndex = HashMap<TextStyle, Int>()
        private val runs = ArrayList<FrozenLayout.PlacedRun>()
        private val lines = ArrayList<FrozenLayout.PlacedLine>()
        private val left = ClipText.PAD_MM
        private val column = (s.widthMm - 2 * ClipText.PAD_MM).coerceAtLeast(10.0)
        private var y = ClipText.PAD_MM
        /** Characters set before this paragraph, so a run knows its place in [TypedText.plain]. */
        private var base = 0

        private fun font(bold: Boolean, italic: Boolean) = FontRef(s.family, if (bold) 700 else 400, italic)

        fun run(text: TypedText): FrozenLayout {
            val gap = s.sizeMm * LINE * 0.5
            text.paragraphs.forEachIndexed { i, p ->
                val before = text.paragraphs.getOrNull(i - 1)
                val listed = p.kind == Kind.BULLET || p.kind == Kind.NUMBERED
                if (before != null) y += when {
                    p.kind == Kind.HEADING -> gap * 1.8
                    before.kind == Kind.HEADING -> gap * 0.5
                    listed && (before.kind == Kind.BULLET || before.kind == Kind.NUMBERED) -> gap * 0.4
                    else -> gap
                }
                paragraph(p)
                base += p.plain.length + 1
            }
            if (s.source.isNotBlank()) {
                if (lines.isNotEmpty()) y += gap * 1.2
                val st = TextStyle(font(bold = false, italic = true), s.sizeMm * 0.76f, ColorRole.VERSE_NUMBER)
                set(listOf(TypedText.Run(s.source.trim().replace(Regex("\\s+"), " ")))) { _ -> st }
            }
            y += ClipText.PAD_MM
            val fonts = BundledFonts.identities(s.family)
            // The stored form, so a fresh layout and a reloaded one are the same to the micrometre.
            return FrozenLayout.decode(FrozenLayout(s.widthMm, y, fonts, styles, runs, lines, emptyList(), emptyList()).encode())
        }

        private fun paragraph(p: TypedText.Paragraph) {
            val size = if (p.kind == Kind.HEADING) s.sizeMm * HEADING_SCALE[(p.level - 1).coerceIn(0, 2)] else s.sizeMm
            val role = if (p.kind == Kind.HEADING) ColorRole.HEADING else ColorRole.BODY
            val styleOf = { r: TypedText.Run -> TextStyle(font(r.bold || p.kind == Kind.HEADING, r.italic), size, role) }
            when (p.kind) {
                Kind.BODY, Kind.HEADING -> set(p.runs, styleOf = styleOf)
                Kind.BULLET, Kind.NUMBERED -> {
                    val mark = if (p.kind == Kind.BULLET) "•" else "${p.number}."
                    val st = TextStyle(font(false, false), size, ColorRole.BODY)
                    val step = size * 1.5
                    val room = maxOf(step, m.width(mark, st) + size * 0.4)
                    // Nesting never leaves less than half the scrap for the words.
                    val indent = (p.level * step + room).coerceAtMost(maxOf(column / 2, room))
                    val first = lines.size
                    set(p.runs, indent, styleOf = styleOf)
                    lines.getOrNull(first)?.let { ln ->
                        // The mark is the line's first run, hung in the indent.
                        val w = m.width(mark, st)
                        runs.add(ln.firstRun, FrozenLayout.PlacedRun(left + indent - size * 0.4 - w, ln.baseline, w, index(st), mark, 0, 0, 0, 0))
                        for (k in first until lines.size) lines[k].let {
                            lines[k] = FrozenLayout.PlacedLine(it.top, it.baseline, it.bottom, it.firstRun + if (k > first) 1 else 0, it.runCount + if (k == first) 1 else 0)
                        }
                    }
                }
            }
        }

        /** Sets one paragraph's runs, [indent] in from the left; a '\n' starts a new line. */
        private fun set(rs: List<TypedText.Run>, indent: Double = 0.0, styleOf: (TypedText.Run) -> TextStyle) {
            var items = ArrayList<LineBreaker.Item>()
            val height = styleOf(rs.first()).sizeMm.toDouble()
            var at = base
            var space = false
            fun word(t: String, st: TextStyle) {
                if (space && items.isNotEmpty()) items += LineBreaker.Glue(m.width(" ", st), 0.0, 0.0)
                space = false
                val pieces = pieces(t, st, column - indent)
                pieces.forEachIndexed { i, piece ->
                    if (i > 0) items += LineBreaker.Penalty(0.0, if (joins(pieces[i - 1])) 50.0 else 200.0, false)
                    items += LineBreaker.Box(m.width(piece, st), Bit(piece, st, at)); at += piece.length
                }
            }
            for (r in rs) {
                val st = styleOf(r)
                var from = 0
                for (i in 0..r.text.length) {
                    val c = r.text.getOrNull(i)
                    if (c != null && c != ' ' && c != '\n') continue
                    if (i > from) word(r.text.substring(from, i), st)
                    if (c == ' ') space = true
                    if (c == '\n') { flush(items, indent, height); items = ArrayList(); space = false }
                    if (c != null) at++
                    from = i + 1
                }
            }
            flush(items, indent, height)
        }

        private fun flush(items: ArrayList<LineBreaker.Item>, indent: Double, size: Double) {
            if (items.isEmpty()) return
            items += LineBreaker.Penalty(0.0, LineBreaker.FORCE, false)
            val width = column - indent
            val lh = size * LINE
            for (line in LineBreaker.breakLines(items, { width }, LineBreaker.Options(justify = false, raggedAllowance = size * 3))) {
                val baseline = y + (lh - size) / 2 + size * 0.8
                val firstRun = runs.size
                // Pieces of one word and style print as one run.
                val placed = ArrayList<Any>() // Bit or Glue
                for (i in line.start until line.end) when (val it = items[i]) {
                    is LineBreaker.Box -> {
                        val bit = it.tag as Bit; val last = placed.lastOrNull() as? Bit
                        if (last != null && last.style == bit.style && last.at + last.text.length == bit.at) last.text += bit.text
                        else placed += Bit(bit.text, bit.style, bit.at)
                    }
                    is LineBreaker.Glue -> placed += it
                    is LineBreaker.Penalty -> Unit
                }
                val order = visual(placed)
                fun widthOf(p: Any) = if (p is Bit) m.width(p.text, p.style) else (p as LineBreaker.Glue).width
                var x = left + indent
                if (order.rtl) x += width - placed.sumOf(::widthOf)
                for (p in order.items) {
                    val w = widthOf(p)
                    if (p is Bit) runs += FrozenLayout.PlacedRun(x, baseline, w, index(p.style), p.text, 0, 0, p.at, p.text.length)
                    x += w
                }
                lines += FrozenLayout.PlacedLine(y, baseline, y + lh, firstRun, runs.size - firstRun)
                y += lh
            }
        }

        private fun index(st: TextStyle): Int = styleIndex.getOrPut(st) { styles += st; styles.size - 1 }
    }

    /** A word or part of one, [at] characters into the text. */
    private class Bit(var text: String, val style: TextStyle, val at: Int)

    private class Order(val items: List<Any>, val rtl: Boolean)

    /** A line's words in the order they stand on the paper: Hebrew and Arabic read from the right. */
    private fun visual(placed: List<Any>): Order {
        val sb = StringBuilder(); val starts = IntArray(placed.size)
        placed.forEachIndexed { i, p -> starts[i] = sb.length; sb.append((p as? Bit)?.text ?: " ") }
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
    private fun joins(piece: String): Boolean = piece.last() in "-–—/"

    /**
     * Where a word may break: after dashes, between ideographs, and, when it is wider than the
     * line (a long link), anywhere between whole characters.
     */
    private fun pieces(word: String, st: TextStyle, width: Double): List<String> {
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
        val it = java.text.BreakIterator.getCharacterInstance().apply { setText(word) }
        val out = ArrayList<String>()
        var from = 0; var last = 0
        var next = it.next()
        while (next != java.text.BreakIterator.DONE) {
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
        /** Line height over type size, as bound scripture has. */
        const val LINE = 1.38
        private val HEADING_SCALE = floatArrayOf(1.5f, 1.25f, 1.08f)
    }
}
