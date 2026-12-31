package app.gumpaper.text.layout

import app.gumpaper.core.MmRect
import app.gumpaper.core.ByteSink
import app.gumpaper.core.ByteSource
import kotlin.math.abs
import kotlin.math.roundToInt

/**
 * The typeset text of one bound surface, frozen at binding (ENG-01, ADR 0007): every word's
 * position, style and place in the text. It is stored as bytes and always drawn from the
 * decoded form, so the app never re-typesets a bound book, and an upgraded typesetter cannot
 * move a glyph. Lengths are millimetres from the surface's top-left corner, quantised to
 * micrometres so the stored form is exact.
 */
class FrozenLayout(
    val widthMm: Double,
    val heightMm: Double,
    /** Bundled font id -> SHA-256 of the font file used (ENG-10). */
    val fonts: Map<String, String>,
    val styles: List<TextStyle>,
    val runs: List<PlacedRun>,
    val lines: List<PlacedLine>,
    val verses: List<VerseAnchor>,
    val chapters: List<ChapterAnchor>,
    /** Where the paper begins, left of the text's own origin or right of it; not stored, see [within]. */
    val leftMm: Double = 0.0,
) {
    /** The paper of the page. [widthMm] is where it ends on the right. */
    val paper: MmRect get() = MmRect(leftMm, 0.0, widthMm, heightMm)

    /** The same text on the paper a bound Bible has now, with blank margins narrower or wider than it was set with (CREATE-12). */
    fun within(b: BibleBinding): FrozenLayout {
        val left = b.marginLeftMm - (b.pageLeftMm ?: b.marginLeftMm); val right = b.marginLeftMm + b.columnWidthMm + (b.pageRightMm ?: b.marginRightMm)
        if (abs(left - leftMm) < 0.001 && abs(right - widthMm) < 0.001) return this
        return FrozenLayout(right, heightMm, fonts, styles, runs, lines, verses, chapters, left)
    }

    /**
     * A word (or word fragment) drawn at [x], [baseline], [width] wide as measured at binding.
     * A renderer whose measurement differs scales the word horizontally to [width], so text and
     * the ink placed against it can never drift apart. [chapter]/[verse] are 0 for headings and
     * other non-verse text; [charStart]/[charLength] index the verse's plain text.
     */
    class PlacedRun(
        val x: Double, val baseline: Double, val width: Double, val style: Int, val text: String,
        val chapter: Int, val verse: Int, val charStart: Int, val charLength: Int,
    )

    class PlacedLine(val top: Double, val baseline: Double, val bottom: Double, val firstRun: Int, val runCount: Int)

    class VerseAnchor(val chapter: Int, val verse: Int, val firstRun: Int, val top: Double)

    class ChapterAnchor(val chapter: Int, val top: Double, val firstLine: Int)

    /** Lines overlapping the band [top, bottom), by binary search. */
    fun linesIn(top: Double, bottom: Double): IntRange {
        var lo = 0; var hi = lines.size
        while (lo < hi) { val m = (lo + hi) ushr 1; if (lines[m].bottom <= top) lo = m + 1 else hi = m }
        var end = lo
        while (end < lines.size && lines[end].top < bottom) end++
        return lo until end
    }

    fun chapterTop(chapter: Int): Double? = chapters.firstOrNull { it.chapter == chapter }?.top

    fun verseTop(chapter: Int, verse: Int): Double? = verses.firstOrNull { it.chapter == chapter && it.verse == verse }?.top

    fun encode(): ByteArray = Codec.encode(this)

    companion object {
        /** Format 2 adds colours and letter spacing to styles; written only when some style has them, so bound books keep format 1. */
        const val FORMAT = 2
        fun decode(bytes: ByteArray): FrozenLayout = Codec.decode(bytes)
    }

    private object Codec {
        private fun q(mm: Double): Int = (mm * 1000.0).roundToInt()
        private fun mm(u: Int): Double = u / 1000.0

        fun encode(l: FrozenLayout): ByteArray {
            val s = ByteSink(64 + l.runs.size * 16)
            val own = l.styles.any { it.argb != null || it.spacing != 0f }
            s.byte(if (own) FORMAT else 1)
            s.zigzag(q(l.widthMm)); s.zigzag(q(l.heightMm))
            s.varint(l.fonts.size.toLong())
            for ((k, v) in l.fonts.toSortedMap()) { s.str(k); s.str(v) }
            s.varint(l.styles.size.toLong())
            for (st in l.styles) {
                s.str(st.font.family); s.varint(st.font.weight.toLong())
                s.byte((if (st.font.italic) 1 else 0) or (if (st.smallCaps) 2 else 0) or (if (st.superscript) 4 else 0))
                s.zigzag(q(st.sizeMm.toDouble())); s.str(st.role.code)
                if (own) { s.byte(if (st.argb != null) 1 else 0); s.varint((st.argb ?: 0).toUInt().toLong()); s.zigzag(q(st.spacing.toDouble())) }
            }
            s.varint(l.runs.size.toLong())
            var pb = 0; var pc = 0; var pv = 0
            for (r in l.runs) {
                val b = q(r.baseline)
                s.zigzag(q(r.x)); s.zigzag(b - pb); s.zigzag(q(r.width)); s.varint(r.style.toLong()); s.str(r.text)
                s.zigzag(r.chapter - pc); s.zigzag(r.verse - pv); s.varint(r.charStart.toLong()); s.varint(r.charLength.toLong())
                pb = b; pc = r.chapter; pv = r.verse
            }
            s.varint(l.lines.size.toLong())
            var pt = 0
            for (ln in l.lines) {
                val t = q(ln.top)
                s.zigzag(t - pt); s.zigzag(q(ln.baseline) - t); s.zigzag(q(ln.bottom) - t); s.varint(ln.firstRun.toLong()); s.varint(ln.runCount.toLong())
                pt = t
            }
            s.varint(l.verses.size.toLong())
            for (v in l.verses) { s.varint(v.chapter.toLong()); s.varint(v.verse.toLong()); s.varint(v.firstRun.toLong()); s.zigzag(q(v.top)) }
            s.varint(l.chapters.size.toLong())
            for (c in l.chapters) { s.varint(c.chapter.toLong()); s.zigzag(q(c.top)); s.varint(c.firstLine.toLong()) }
            return s.toByteArray()
        }

        fun decode(bytes: ByteArray): FrozenLayout {
            val s = ByteSource(bytes)
            val format = s.byte()
            require(format in 1..FORMAT) { "unknown layout format $format" }
            val w = mm(s.zigzag()); val h = mm(s.zigzag())
            val fonts = LinkedHashMap<String, String>()
            repeat(s.count()) { fonts[s.str()] = s.str() }
            val styles = List(s.count()) {
                val fam = s.str(); val weight = s.varint().toInt(); val flags = s.byte(); val size = mm(s.zigzag()).toFloat(); val role = ColorRole.of(s.str())
                val base = TextStyle(FontRef(fam, weight, flags and 1 != 0), size, role, flags and 2 != 0, flags and 4 != 0)
                if (format < 2) base else { val coloured = s.byte() != 0; val argb = s.varint().toInt(); base.copy(argb = argb.takeIf { coloured }, spacing = mm(s.zigzag()).toFloat()) }
            }
            var pb = 0; var pc = 0; var pv = 0
            val runs = List(s.count()) {
                val x = s.zigzag(); pb += s.zigzag(); val width = s.zigzag(); val style = s.varint().toInt(); val text = s.str()
                pc += s.zigzag(); pv += s.zigzag(); val cs = s.varint().toInt(); val cl = s.varint().toInt()
                PlacedRun(mm(x), mm(pb), mm(width), style, text, pc, pv, cs, cl)
            }
            var pt = 0
            val lines = List(s.count()) {
                pt += s.zigzag(); val bl = pt + s.zigzag(); val bt = pt + s.zigzag()
                PlacedLine(mm(pt), mm(bl), mm(bt), s.varint().toInt(), s.varint().toInt())
            }
            val verses = List(s.count()) { VerseAnchor(s.varint().toInt(), s.varint().toInt(), s.varint().toInt(), mm(s.zigzag())) }
            val chapters = List(s.count()) { ChapterAnchor(s.varint().toInt(), mm(s.zigzag()), s.varint().toInt()) }
            require(s.atEnd) { "layout data has trailing bytes" }
            return FrozenLayout(w, h, fonts, styles, runs, lines, verses, chapters)
        }

        private fun ByteSink.str(v: String) { val b = v.encodeToByteArray(); varint(b.size.toLong()); for (x in b) byte(x.toInt()) }
        private fun ByteSource.str(): String { val n = varint().toInt(); return ByteArray(n) { byte().toByte() }.decodeToString() }
        private fun ByteSource.count(): Int = varint().toInt().also { require(it in 0..50_000_000) { "bad count" } }
    }
}
