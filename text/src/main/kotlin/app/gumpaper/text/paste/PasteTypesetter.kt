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

/**
 * Typesets [TypedText] into a [FrozenLayout] as wide as its scrap (PASTE-01, ENG-16): ragged
 * right, evenly broken lines, headings, hanging lists and the source line. Runs only until the
 * clipping is finished; the layout is stored with it and never made again after that, so an
 * upgraded typesetter cannot move a letter (PASTE-03, PASTE-05).
 */
class PasteTypesetter(measurer: TextMeasurer) {
    private val m = StyledMeasurer(measurer)
    private val words = Words(m)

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
            text.paragraphs.forEachIndexed { i, p ->
                val before = text.paragraphs.getOrNull(i - 1)
                if (before != null) y += gapMm(before.kind, p.kind, s.sizeMm)
                paragraph(p)
                base += p.plain.length + 1
            }
            if (s.source.isNotBlank()) {
                if (lines.isNotEmpty()) y += sourceGapMm(s.sizeMm)
                val st = TextStyle(font(bold = false, italic = true), s.sizeMm * SOURCE_SCALE, ColorRole.VERSE_NUMBER)
                set(listOf(TypedText.Run(s.source.trim().replace(Regex("\\s+"), " ")))) { _ -> st }
            }
            y += ClipText.PAD_MM
            val fonts = BundledFonts.identities(s.family)
            // The stored form, so a fresh layout and a reloaded one are the same to the micrometre.
            return FrozenLayout.decode(FrozenLayout(s.widthMm, y, fonts, styles, runs, lines, emptyList(), emptyList()).encode())
        }

        private fun paragraph(p: TypedText.Paragraph) {
            val size = sizeMm(p.kind, p.level, s.sizeMm)
            val role = if (p.kind == Kind.HEADING) ColorRole.HEADING else ColorRole.BODY
            val styleOf = { r: TypedText.Run -> TextStyle(font(r.bold || p.kind == Kind.HEADING, r.italic), size, role) }
            when (p.kind) {
                Kind.BODY, Kind.HEADING -> set(p.runs, styleOf = styleOf)
                Kind.BULLET, Kind.NUMBERED -> {
                    val mark = if (p.kind == Kind.BULLET) "•" else "${p.number}."
                    val st = TextStyle(font(false, false), size, ColorRole.BODY)
                    val indent = indentMm(p.level, m.width(mark, st), size, column)
                    val first = lines.size
                    set(p.runs, indent, styleOf = styleOf)
                    lines.getOrNull(first)?.let { ln ->
                        // The mark is the line's first run, hung in the indent.
                        val w = m.width(mark, st)
                        runs.add(ln.firstRun, FrozenLayout.PlacedRun(left + indent - size * MARK_GAP - w, ln.baseline, w, index(st), mark, 0, 0, 0, 0))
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
                val pieces = words.pieces(t, st, column - indent)
                pieces.forEachIndexed { i, piece ->
                    if (i > 0) items += LineBreaker.Penalty(0.0, if (Words.joins(pieces[i - 1])) 50.0 else 200.0, false)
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
                val order = Words.visual(placed) { (it as? Bit)?.text ?: " " }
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

    companion object {
        /** Line height over type size, as bound scripture has. */
        const val LINE = 1.38
        private val HEADING_SCALE = floatArrayOf(1.5f, 1.25f, 1.08f)
        /** The source line's size over the text's. */
        const val SOURCE_SCALE = 0.76f
        /** Between a list's mark and its words, over the type size. */
        const val MARK_GAP = 0.4f

        // The paste box shows words as they will be set, so it spaces them by the same rules (PASTE-01).

        /** The type size of a [kind] of paragraph in text set at [size]. */
        fun sizeMm(kind: Kind, level: Int, size: Float): Float = if (kind == Kind.HEADING) size * HEADING_SCALE[(level - 1).coerceIn(0, 2)] else size

        /** Space between a paragraph of kind [before] and the [kind] under it. */
        fun gapMm(before: Kind, kind: Kind, size: Float): Double {
            fun listed(k: Kind) = k == Kind.BULLET || k == Kind.NUMBERED
            return size * LINE * 0.5 * when {
                kind == Kind.HEADING -> 1.8
                before == Kind.HEADING -> 0.5
                listed(kind) && listed(before) -> 0.4
                else -> 1.0
            }
        }
        fun sourceGapMm(size: Float): Double = size * LINE * 0.6

        /** How far a list item nested [level] deep stands in; nesting never leaves less than half the scrap for the words. */
        fun indentMm(level: Int, markWidth: Double, size: Float, column: Double): Double {
            val room = maxOf(size * 1.5, markWidth + size * MARK_GAP)
            return (level * (size * 1.5) + room).coerceAtMost(maxOf(column / 2, room))
        }
    }
}
