package app.gumpaper.text.layout

import app.gumpaper.text.ScriptureItem
import app.gumpaper.text.ScriptureItem.Align
import app.gumpaper.text.ScriptureItem.Break
import app.gumpaper.text.ScriptureItem.HeadingKind
import app.gumpaper.text.layout.BibleBinding.VerseLayout
import app.gumpaper.text.layout.BibleBinding.VerseNumbers
import app.gumpaper.text.layout.LineBreaker.Box
import app.gumpaper.text.layout.LineBreaker.Glue
import app.gumpaper.text.layout.LineBreaker.Item
import app.gumpaper.text.layout.LineBreaker.Penalty

/**
 * Typesets Bible chapters into one [FrozenLayout] (one scroll, or one chapter page when bound
 * by chapter). Runs once, at binding; the result is stored and never recomputed (ENG-01).
 *
 * Structure follows the package: a run with a paragraph break starts a prose paragraph (or a
 * poetry stanza when indented), a line break starts a poetry line, a right-aligned run (Selah)
 * sits on its own line at the right. Verse-per-line binding ignores the poetry structure.
 */
class BibleTypesetter(
    private val b: BibleBinding,
    measurer: TextMeasurer,
    private val hyphenator: Hyphenator? = Hyphenator.ENGLISH,
    /** Font id -> SHA-256 of its file, recorded in the layout as the font identity. */
    private val fontHashes: Map<String, String> = emptyMap(),
) {
    class Chapter(val number: Int, val items: List<ScriptureItem>)

    private val m = StyledMeasurer(measurer)
    private val styles = ArrayList<TextStyle>()
    private val styleIndex = HashMap<TextStyle, Int>()
    private val runs = ArrayList<FrozenLayout.PlacedRun>()
    private val lines = ArrayList<FrozenLayout.PlacedLine>()
    private val verses = ArrayList<FrozenLayout.VerseAnchor>()
    private val chapterAnchors = ArrayList<FrozenLayout.ChapterAnchor>()

    private val left = b.marginLeftMm
    private val column = b.columnWidthMm
    private val size = b.bodySizeMm
    private val lineHeight = size * b.lineSpacing
    private val body = FontRef(b.bodyFamily)
    private val bodyStyle = TextStyle(body, size, ColorRole.BODY)
    private val space = m.width(" ", bodyStyle)
    private val verseNumStyle = TextStyle(FontRef(b.bodyFamily, 400), size * 0.62f, ColorRole.VERSE_NUMBER, superscript = b.verseNumbers == VerseNumbers.SUPERSCRIPT)
    private val markerStyle = TextStyle(FontRef(b.bodyFamily, 400, italic = true), size * 0.6f, ColorRole.VERSE_NUMBER, superscript = true)
    private val chapterInlineStyle = TextStyle(FontRef(b.headingFamily, 700), size * 1.25f, ColorRole.CHAPTER_NUMBER)
    private val dropStyle: TextStyle = run {
        // Cap height spans from the first line's cap line to the second line's baseline.
        val probe = TextStyle(FontRef(b.headingFamily, 500), 1f, ColorRole.CHAPTER_NUMBER)
        val want = lineHeight + m.capHeight(bodyStyle)
        probe.copy(sizeMm = (want / m.capHeight(probe)).toFloat())
    }

    private var y = b.topMm
    private var pendingGap = 0.0
    private var chapter = 0
    private var atChapterStart = false
    private var afterHeading = false

    // Drop numeral state: lines still to be indented, the indent, the numeral waiting to be placed.
    private var dropLines = 0
    private var dropIndent = 0.0
    private var dropText: String? = null

    // ---- Paragraph assembly ----

    private enum class Kind { PROSE, POETRY, END, VERSE, HEADING }

    /** How a word joins what precedes it: a space, a breakable join after a closed dash, or never apart. */
    private enum class Join { SPACE, DASH, STICK }

    /** Tags on boxes, read back when placing a line. */
    private class Frag(val text: String, val style: TextStyle, val chapter: Int, val verse: Int, val charStart: Int, val charLength: Int)
    private class VerseMark(val chapter: Int, val verse: Int, val text: String?, val style: TextStyle, val margin: Boolean)

    private inner class Block(val kind: Kind, val indentLevel: Int, val align: Align, val lineStyle: TextStyle, val firstIndent: Double) {
        val items = ArrayList<Item>()
        var lastWasBox = false

        fun glue(style: TextStyle) {
            if (items.isEmpty()) return
            val w = if (style == bodyStyle) space else m.width(" ", style)
            items += Glue(w, w * 0.5, w * 0.33)
            lastWasBox = false
        }

        fun box(width: Double, tag: Any?) { items += Box(width, tag); lastWasBox = true }

        /** Adds one word, with hyphenation points, joined to what comes before as [join] says. */
        fun word(text: String, style: TextStyle, verse: Int, charStart: Int, hyphenate: Boolean, join: Join) {
            when (join) {
                Join.SPACE -> glue(style)
                Join.DASH -> if (lastWasBox) items += Penalty(0.0, 50.0, false)
                Join.STICK -> {}
            }
            val pieces = pieces(text, hyphenate && b.hyphenate)
            var off = 0
            for ((i, p) in pieces.withIndex()) {
                if (i > 0) {
                    val prevEndsHyphen = pieces[i - 1].last() == '-' || pieces[i - 1].last() == '–'
                    if (prevEndsHyphen) items += Penalty(0.0, 50.0, true)
                    else items += Penalty(m.width("-", style), if (b.justify) 50.0 else 150.0, true)
                }
                box(m.width(p, style), Frag(p, style, chapter, verse, charStart + off, p.length))
                off += p.length
            }
        }

        fun widthOf(line: Int, dropAtStart: Int): Pair<Double, Double> {
            var indent = when (kind) {
                Kind.PROSE -> if (line == 0) firstIndent else 0.0
                Kind.POETRY -> (indentLevel - 1).coerceAtLeast(0) * b.poetryIndentMm + if (line > 0) 2 * b.poetryIndentMm else 0.0
                else -> 0.0
            }
            if (line < dropAtStart) indent += dropIndent
            return indent to (column - indent)
        }
    }

    private fun pieces(word: String, hyphenate: Boolean): List<String> {
        // Existing hyphens and dashes always allow a break after them.
        val out = ArrayList<String>()
        var start = 0
        for (i in word.indices) if ((word[i] == '-' || word[i] == '–') && i in 1 until word.length - 1) { out += word.substring(start, i + 1); start = i + 1 }
        out += word.substring(start)
        if (!hyphenate || hyphenator == null || out.size > 1) return out
        var s = 0; var e = word.length
        while (s < e && !word[s].isLetter()) s++
        while (e > s && !word[e - 1].isLetter()) e--
        val core = word.substring(s, e)
        val pts = hyphenator.points(core)
        if (pts.isEmpty()) return out
        val res = ArrayList<String>()
        var last = 0
        for (p in pts) { res += word.substring(last, s + p); last = s + p }
        res += word.substring(last)
        return res
    }

    private var block: Block? = null

    private fun begin(kind: Kind, indentLevel: Int = 0, align: Align = Align.START, style: TextStyle = bodyStyle, gapBefore: Double = 0.0) {
        flush()
        val firstIndent = if (kind == Kind.PROSE && b.paragraphIndent && !atChapterStart && !afterHeading && dropLines == 0) b.indentMm else 0.0
        pendingGap = maxOf(pendingGap, if (atChapterStart || afterHeading) 0.0 else gapBefore)
        block = Block(kind, indentLevel, align, style, firstIndent)
    }

    private fun flush() {
        val blk = block ?: return
        block = null
        if (blk.items.isEmpty()) return
        blk.items += Penalty(0.0, LineBreaker.FORCE, false)
        y += pendingGap; pendingGap = 0.0
        val dropAtStart = dropLines
        val justify = b.justify && (blk.kind == Kind.PROSE || blk.kind == Kind.VERSE)
        val opt = LineBreaker.Options(justify = justify, raggedAllowance = size * 3.0)
        val broken = LineBreaker.breakLines(blk.items, { blk.widthOf(it, dropAtStart).second }, opt)
        val lh = blk.lineStyle.sizeMm * b.lineSpacing
        for ((li, line) in broken.withIndex()) {
            val (indent, width) = blk.widthOf(li, dropAtStart)
            placeLine(blk, line, li == broken.lastIndex, indent, width, lh, li < dropAtStart)
        }
        atChapterStart = false
        afterHeading = blk.kind == Kind.HEADING
    }

    private class Piece(var text: String, val style: TextStyle?, val frag: Frag?, val mark: VerseMark?, var width: Double, var charLength: Int)

    private fun placeLine(blk: Block, line: LineBreaker.Line, last: Boolean, indent: Double, width: Double, lh: Double, dropLine: Boolean) {
        val top = y
        val baseline = top + (lh - blk.lineStyle.sizeMm) / 2 + blk.lineStyle.sizeMm * 0.8
        // Merge word fragments back into words; hyphenated line ends get their hyphen.
        val pieces = ArrayList<Any>() // Piece or Glue
        for (i in line.start until line.end) {
            when (val it = blk.items[i]) {
                is Box -> when (val t = it.tag) {
                    is Frag -> {
                        val prev = pieces.lastOrNull() as? Piece
                        if (prev?.frag != null && prev.style == t.style && prev.frag.verse == t.verse && prev.frag.charStart + prev.charLength == t.charStart) {
                            prev.text += t.text; prev.charLength += t.charLength
                        } else pieces += Piece(t.text, t.style, t, null, 0.0, t.charLength)
                    }
                    is VerseMark -> pieces += Piece(t.text ?: "", t.style, null, t, 0.0, 0)
                    else -> pieces += Piece("", null, null, null, it.width, 0)
                }
                is Glue -> pieces += it
                is Penalty -> {}
            }
        }
        if (line.hyphenated) {
            val br = blk.items[line.end] as Penalty
            (pieces.lastOrNull { it is Piece && it.frag != null } as? Piece)?.let { if (br.width > 0) it.text += "-" }
        }
        var natural = 0.0; var stretch = 0.0; var shrink = 0.0
        for (p in pieces) when (p) {
            is Piece -> {
                if (p.style != null) p.width = if (p.mark?.margin == true || p.text.isEmpty()) 0.0 else m.width(p.text, p.style)
                natural += p.width
            }
            is Glue -> { natural += p.width; stretch += p.stretch; shrink += p.shrink }
        }
        val extra = width - natural
        // Last lines keep natural spacing unless the breaker squeezed them to fit.
        val justify = b.justify && (!last || extra < 0) && (blk.kind == Kind.PROSE || blk.kind == Kind.VERSE)
        var x = left + indent + when {
            blk.align == Align.END || blk.kind == Kind.END -> extra
            blk.align == Align.CENTRE -> extra / 2
            else -> 0.0
        }
        val firstRun = runs.size
        for (p in pieces) when (p) {
            is Glue -> x += p.width + if (!justify) 0.0 else if (extra > 0 && stretch > 0) extra * p.stretch / stretch else if (extra < 0 && shrink > 0) extra * p.shrink / shrink else 0.0
            is Piece -> {
                val st = p.style
                if (p.mark != null) {
                    verses += FrozenLayout.VerseAnchor(p.mark.chapter, p.mark.verse, runs.size, top)
                    if (!p.text.isEmpty()) {
                        if (p.mark.margin) {
                            val w = m.width(p.text, st!!)
                            runs += run(left - ClipText.MARGIN_NUMBER_GAP_MM - w, baseline, w, st, p.text, p.mark.chapter, p.mark.verse, 0, 0)
                        } else runs += run(x, baseline, p.width, st!!, p.text, p.mark.chapter, p.mark.verse, 0, 0)
                    }
                } else if (p.frag != null) {
                    runs += run(x, baseline, p.width, st!!, p.text, p.frag.chapter, p.frag.verse, p.frag.charStart, p.charLength)
                }
                x += p.width
            }
        }
        if (dropLine) {
            dropLines--
            if (dropLines == 0) placeDrop(baseline)
        }
        lines += FrozenLayout.PlacedLine(top, baseline, top + lh, firstRun, runs.size - firstRun)
        y = top + lh
    }

    private fun placeDrop(baseline: Double) {
        val t = dropText ?: return
        dropText = null
        runs += run(left, baseline, m.width(t, dropStyle), dropStyle, t, chapter, 0, 0, 0)
    }

    private fun run(x: Double, baseline: Double, w: Double, st: TextStyle, text: String, ch: Int, v: Int, cs: Int, cl: Int): FrozenLayout.PlacedRun {
        val idx = styleIndex.getOrPut(st) { styles += st; styles.size - 1 }
        val bl = if (st.superscript) baseline - size * 0.36 else baseline
        return FrozenLayout.PlacedRun(x, bl, w, idx, text, ch, v, cs, cl)
    }

    // ---- Items ----

    private fun heading(h: ScriptureItem.Heading) {
        val (style, before, after) = when (h.kind) {
            HeadingKind.SECTION -> Triple(TextStyle(FontRef(b.headingFamily, 600), size * 1.04f, ColorRole.HEADING), lineHeight * 0.9, lineHeight * 0.2)
            HeadingKind.SUPERSCRIPTION -> Triple(TextStyle(FontRef(b.bodyFamily, 400, italic = true), size * 0.94f, ColorRole.HEADING), lineHeight * 0.3, lineHeight * 0.15)
            HeadingKind.ACROSTIC -> Triple(TextStyle(FontRef(b.headingFamily, 600), size, ColorRole.HEADING, smallCaps = true), lineHeight * 0.6, lineHeight * 0.1)
            HeadingKind.PSALM_BOOK -> Triple(TextStyle(FontRef(b.headingFamily, 600), size * 1.3f, ColorRole.HEADING), lineHeight * 1.2, lineHeight * 0.3)
        }
        flush()
        val wasStart = atChapterStart
        val keepAfter = afterHeading
        begin(Kind.HEADING, align = if (h.kind == HeadingKind.PSALM_BOOK) Align.CENTRE else Align.START, style = style)
        pendingGap = if (wasStart) lineHeight * 0.2 else if (keepAfter) lineHeight * 0.15 else maxOf(pendingGap, before)
        val blk = block!!
        for (w in h.text.split(' ').filter { it.isNotEmpty() }) blk.word(w, style, 0, 0, hyphenate = false, join = Join.SPACE)
        flush()
        pendingGap = after
    }

    private fun verse(v: ScriptureItem.Verse, charBase: Int) {
        val perLine = b.verseLayout == VerseLayout.VERSE_PER_LINE
        var pos = charBase
        var wordIndex = 0
        val notesAfter = if (b.footnoteMarkers) v.notes.groupBy { it.word } else emptyMap()
        val xrefsBefore = if (b.xrefLetters) v.xrefs.groupBy { it.word } else emptyMap()
        for ((ri, r) in v.runs.withIndex()) {
            // The plain text is the reference for offsets: it holds a space between runs except
            // after a closed dash, whether or not the run is flagged.
            val spaced = ri > 0 && v.plain.getOrNull(pos - charBase) == ' '
            if (spaced) pos += 1
            when {
                // A verse continued after a heading (part 2 and on) still needs a line to start on.
                perLine -> if (ri == 0 && v.part <= 1 || block == null || block!!.kind == Kind.HEADING) begin(Kind.VERSE, gapBefore = b.verseGapMm)
                r.align == Align.END -> begin(Kind.END, align = Align.END)
                r.br == Break.PARAGRAPH && r.indent > 0 -> begin(Kind.POETRY, r.indent, gapBefore = lineHeight * 0.5)
                r.br == Break.PARAGRAPH -> begin(Kind.PROSE, gapBefore = if (b.paragraphIndent) 0.0 else b.paragraphGapMm)
                r.br == Break.LINE -> begin(Kind.POETRY, r.indent.coerceAtLeast(1))
                block == null || block!!.kind == Kind.END || block!!.kind == Kind.HEADING -> begin(Kind.PROSE)
            }
            val blk = block!!
            if (ri == 0 && v.part <= 1) verseNumber(blk, v.verse)
            val style = runStyle(r)
            for ((wi, raw) in r.text.split(' ').withIndex()) {
                if (raw.isEmpty()) { pos += 1; continue }
                val text = if (r.smallCaps && !b.smallCapsLord) raw.uppercase() else raw
                val first = wi == 0 && ri == 0 && v.part <= 1
                var join = when { first -> Join.STICK; wi == 0 && ri > 0 && !spaced -> Join.DASH; else -> Join.SPACE }
                xrefsBefore[wordIndex]?.let { xs ->
                    if (join == Join.SPACE) blk.glue(style)
                    for (x in xs) blk.box(m.width(x.letter, markerStyle), Frag(x.letter, markerStyle, chapter, v.verse, pos, 0))
                    join = Join.STICK
                }
                blk.word(text, style, v.verse, pos, hyphenate = !r.smallCaps, join = join)
                notesAfter[wordIndex]?.forEach { blk.box(m.width(it.letter, markerStyle), Frag(it.letter, markerStyle, chapter, v.verse, pos + raw.length, 0)) }
                pos += raw.length + 1
                wordIndex++
            }
            pos -= 1
            if (r.align == Align.END) flush()
        }
    }

    private fun verseNumber(blk: Block, verse: Int) {
        if (verse == 1 && b.dropChapterNumeral) {
            // Anchor only; the drop numeral stands in for the verse number.
            blk.box(0.0, VerseMark(chapter, 1, null, verseNumStyle, false))
            if (dropText == null && dropLines == 0) {
                dropText = chapter.toString()
                dropIndent = m.width(dropText!!, dropStyle) + size * 0.5
                dropLines = 2
            }
            return
        }
        if (blk.items.isNotEmpty()) blk.glue(bodyStyle)
        if (verse == 1) {
            val t = chapter.toString()
            blk.box(m.width(t, chapterInlineStyle), VerseMark(chapter, 1, t, chapterInlineStyle, false))
            blk.box(size * 0.35, null)
            return
        }
        val t = verse.toString()
        if (b.verseNumbers == VerseNumbers.MARGIN) {
            val st = verseNumStyle.copy(sizeMm = size * 0.7f)
            blk.box(0.0, VerseMark(chapter, verse, t, st, true))
        } else {
            blk.box(m.width(t, verseNumStyle), VerseMark(chapter, verse, t, verseNumStyle, false))
            blk.box(size * 0.12, null)
        }
    }

    private fun runStyle(r: ScriptureItem.Run): TextStyle = TextStyle(
        FontRef(b.bodyFamily, if (r.bold) 700 else 400, italic = r.italic),
        size,
        if (r.red && b.redLetters) ColorRole.CHRIST else ColorRole.BODY,
        smallCaps = r.smallCaps && b.smallCapsLord,
    )

    fun typeset(chapters: List<Chapter>): FrozenLayout {
        for ((ci, ch) in chapters.withIndex()) {
            flush()
            chapter = ch.number
            if (ci > 0) y += b.chapterGapMm
            pendingGap = 0.0
            chapterAnchors += FrozenLayout.ChapterAnchor(ch.number, y, lines.size)
            atChapterStart = true; afterHeading = false
            dropLines = 0; dropText = null
            val partBase = HashMap<Int, Int>()
            for (item in ch.items) when (item) {
                is ScriptureItem.Heading -> if (b.showHeadings) heading(item)
                is ScriptureItem.Verse -> {
                    val base = partBase[item.verse] ?: 0
                    verse(item, base)
                    partBase[item.verse] = base + item.plain.length + 1
                }
            }
            flush()
            placeDrop(lines.lastOrNull()?.baseline ?: y)
            dropLines = 0
        }
        y += b.bottomMm
        // Hand back the stored form, so a fresh layout and a reloaded one are the same to the micrometre.
        return FrozenLayout.decode(FrozenLayout(b.pageWidthMm, y, fontHashes, styles.toList(), runs.toList(), lines.toList(), verses.toList(), chapterAnchors.toList()).encode())
    }
}
