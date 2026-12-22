package app.gumpaper.text.letter

import app.gumpaper.core.model.LetterAlign
import app.gumpaper.core.model.LetterStyle
import app.gumpaper.text.layout.BundledFonts
import app.gumpaper.text.layout.ColorRole
import app.gumpaper.text.layout.FontRef
import app.gumpaper.text.layout.FrozenLayout
import app.gumpaper.text.layout.StyledMeasurer
import app.gumpaper.text.layout.TextMeasurer
import app.gumpaper.text.layout.TextStyle
import app.gumpaper.text.paste.TypedText
import app.gumpaper.text.paste.Words

/**
 * Sets lettering (LETTER-03, ENG-16). Each line takes as many words as fit, as the typing box
 * does, so nothing jumps when typing ends and words already set stay put while more are typed.
 * Runs only when the owner edits: the layout is stored and drawn as it is ever after (LETTER-07).
 */
class LetterTypesetter(measurer: TextMeasurer) {
    private val m = StyledMeasurer(measurer)
    private val words = Words(m)

    fun set(text: TypedText, setting: LetterSetting): Lettering = Lettering(text, setting, Job(setting).run(text))

    private class Bit(val text: String, val style: TextStyle, val at: Int, val width: Double)
    /** What stays on one line: pieces of one word in one or more styles, and the room before it. */
    private class Chunk(val bits: ArrayList<Bit>, val before: Double) { val width: Double get() = bits.sumOf { it.width } }
    private class Line(val chunks: List<Chunk>, val align: LetterAlign, val size: Float) {
        val width = chunks.withIndex().sumOf { (i, c) -> c.width + if (i > 0) c.before else 0.0 }
    }

    private inner class Job(private val s: LetterSetting) {
        private val styles = ArrayList<TextStyle>()
        private val styleIndex = HashMap<TextStyle, Int>()
        private val wrap = s.wrapMm?.coerceIn(LetterSetting.MIN_WRAP_MM, LetterSetting.MAX_WRAP_MM)?.takeIf { !s.stacked }

        private fun styleOf(r: TypedText.Run) = styleOf(r, s.style)

        fun run(text: TypedText): FrozenLayout {
            val lines = ArrayList<Line>()
            var base = 0
            for (p in text.paragraphs) {
                val align = if (s.stacked) LetterAlign.CENTRE else p.align ?: s.style.align
                lines += broken(chunks(p, base), align, p)
                base += p.plain.length + 1
            }
            val width = wrap ?: lines.maxOfOrNull { it.width }?.coerceAtLeast(1.0) ?: 1.0
            val runs = ArrayList<FrozenLayout.PlacedRun>(); val placed = ArrayList<FrozenLayout.PlacedLine>()
            var y = 0.0
            for (ln in lines) {
                val h = ln.size * LINE
                val baseline = y + baselineOf(ln.size)
                val first = runs.size
                place(ln, width, baseline, runs)
                placed += FrozenLayout.PlacedLine(y, baseline, y + h, first, runs.size - first)
                y += h
            }
            // The stored form, so fresh lettering and lettering read back are the same to the micrometre.
            return FrozenLayout.decode(FrozenLayout(width, y, BundledFonts.identities(*(styles.map { it.font.family } + s.style.family).toTypedArray()), styles, runs, placed, emptyList(), emptyList()).encode())
        }

        private fun chunks(p: TypedText.Paragraph, base: Int): List<Chunk> {
            val out = ArrayList<Chunk>()
            var at = base; var space = 0.0; var open = false
            for (r in p.runs) {
                val st = styleOf(r)
                var i = 0
                while (i < r.text.length) {
                    if (r.text[i].let { it == ' ' || it == '\t' }) { space += m.width(" ", st); open = false; i++; continue }
                    var to = i; while (to < r.text.length && r.text[to] != ' ' && r.text[to] != '\t') to++
                    words.pieces(r.text.substring(i, to), st, wrap ?: Double.MAX_VALUE).forEachIndexed { k, piece ->
                        val bit = Bit(piece, st, at + i, m.width(piece, st)); i += piece.length
                        // A word that changes style half way is still one word.
                        if (open && k == 0 && (wrap == null || out.last().width + bit.width <= wrap)) out.last().bits += bit
                        else { out += Chunk(arrayListOf(bit), space); space = 0.0 }
                        open = true
                    }
                }
                at += r.text.length
            }
            return out
        }

        private fun broken(chunks: List<Chunk>, align: LetterAlign, p: TypedText.Paragraph): List<Line> {
            // An empty line is as high as what was last typed there would be.
            if (chunks.isEmpty()) return listOf(Line(emptyList(), align, p.runs.firstOrNull()?.sizeMm ?: s.style.sizeMm))
            val out = ArrayList<Line>()
            var line = ArrayList<Chunk>(); var w = 0.0
            fun flush() { out += Line(line, align, line.maxOf { c -> c.bits.maxOf { it.style.sizeMm } }); line = ArrayList(); w = 0.0 }
            for (c in chunks) {
                val stack = s.stacked && c.before > 0
                if (line.isNotEmpty() && (stack || wrap != null && w + c.before + c.width > wrap + EPS)) flush()
                w += c.width + if (line.isEmpty()) 0.0 else c.before
                line += c
            }
            flush()
            return out
        }

        private fun place(ln: Line, width: Double, baseline: Double, runs: MutableList<FrozenLayout.PlacedRun>) {
            // Pieces of one word and style print as one run; gaps are plain numbers.
            val items = ArrayList<Any>()
            ln.chunks.forEachIndexed { i, c ->
                if (i > 0 && c.before > 0) items += c.before
                for (b in c.bits) {
                    val last = items.lastOrNull() as? Bit
                    if (last != null && last.style == b.style && last.at + last.text.length == b.at) { items.removeAt(items.lastIndex); val t = last.text + b.text; items += Bit(t, b.style, last.at, m.width(t, b.style)) }
                    else items += b
                }
            }
            val order = Words.visual(items) { (it as? Bit)?.text ?: " " }
            val free = width - items.sumOf { (it as? Bit)?.width ?: it as Double }
            var x = when (ln.align) { LetterAlign.LEFT -> if (order.rtl) free else 0.0; LetterAlign.CENTRE -> free / 2; LetterAlign.RIGHT -> if (order.rtl) 0.0 else free }
            for (it in order.items) {
                if (it is Bit) { runs += FrozenLayout.PlacedRun(x, baseline, it.width, index(it.style), it.text, 0, 0, it.at, it.text.length); x += it.width } else x += it as Double
            }
        }

        private fun index(st: TextStyle): Int = styleIndex.getOrPut(st) { styles += st; styles.size - 1 }
    }

    companion object {
        /** Line height over type size: closer than a page of reading, as lettering is set. */
        const val LINE = 1.25
        private const val EPS = 1e-6
        const val BOLD = 700

        /** How far below its top a line of [sizeMm] type stands. */
        fun baselineOf(sizeMm: Float): Double = sizeMm * ((LINE - 1) / 2 + 0.8)

        /** How [r] looks in lettering of [style]. Bold on an already bold style lets go of it, as italic does. */
        fun styleOf(r: TypedText.Run, style: LetterStyle): TextStyle = TextStyle(
            FontRef(style.family, if (r.bold) (if (style.weight >= BOLD) 400 else BOLD) else style.weight, r.italic != style.italic),
            r.sizeMm ?: style.sizeMm, ColorRole.BODY, argb = r.argb ?: style.argb, spacing = style.spacing,
        )
    }
}
