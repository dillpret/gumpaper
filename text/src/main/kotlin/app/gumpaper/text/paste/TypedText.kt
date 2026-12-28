package app.gumpaper.text.paste

import app.gumpaper.core.ByteSink
import app.gumpaper.core.ByteSource
import app.gumpaper.core.model.LetterAlign
import kotlin.math.roundToInt

/**
 * Typed text as structured content (ENG-16, ADR 0026): paragraphs of styled runs, stored in the
 * app's own small versioned format beside its computed layout, never only as a picture. Pasted
 * text clippings and lettering each hold one. A run's text may hold '\n', a line break inside
 * its paragraph (a line of a poem).
 */
data class TypedText(val paragraphs: List<Paragraph>) {
    enum class Kind(val code: Int) {
        BODY(0),
        /** [Paragraph.level] 1 to 3. */
        HEADING(1),
        /** A list item with a bullet; [Paragraph.level] counts nesting from 0. */
        BULLET(2),
        /** A numbered list item: [Paragraph.number], nested [Paragraph.level] deep. */
        NUMBERED(3);

        companion object { fun of(code: Int) = entries.first { it.code == code } }
    }

    data class Run(val text: String, val bold: Boolean = false, val italic: Boolean = false,
        /** Its own size and colour, or null for the style's (LETTER-03). */
        val sizeMm: Float? = null, val argb: Int? = null)

    data class Paragraph(val runs: List<Run>, val kind: Kind = Kind.BODY, val level: Int = 0, val number: Int = 0,
        /** Its own alignment, or null for the style's (LETTER-03). */
        val align: LetterAlign? = null) {
        val plain: String get() = runs.joinToString("") { it.text }
    }

    val plain: String get() = paragraphs.joinToString("\n") { it.plain }
    val isEmpty: Boolean get() = paragraphs.all { it.plain.isBlank() }
    /** Whether anything but plain paragraphs came through. */
    val styled: Boolean get() = paragraphs.any { p -> p.kind != Kind.BODY || p.runs.any { it.bold || it.italic } }

    /**
     * At most [max] characters, cut between words; the same text when it is short enough. The
     * preview says so when a paste was cut (PASTE-04's layout limit).
     */
    fun limited(max: Int): TypedText {
        var left = max
        val out = ArrayList<Paragraph>()
        for (p in paragraphs) {
            val n = p.plain.length
            if (n <= left) { out += p; left -= n; continue }
            val cut = p.plain.lastIndexOf(' ', left).takeIf { it > 0 } ?: 0
            var room = cut
            val runs = ArrayList<Run>()
            for (r in p.runs) { if (room <= 0) break; val t = r.text.take(room); runs += r.copy(text = t); room -= t.length }
            if (runs.isNotEmpty()) out += p.copy(runs = runs)
            return TypedText(out)
        }
        return this
    }

    fun encode(): ByteArray {
        val s = ByteSink(64 + paragraphs.sumOf { p -> p.runs.sumOf { it.text.length + 4 } })
        // Format 1 where that says it all, so pasted text is stored as it always was.
        val own = paragraphs.any { p -> p.align != null || p.runs.any { it.sizeMm != null || it.argb != null } }
        s.byte(if (own) FORMAT else 1)
        s.varint(paragraphs.size.toLong())
        for (p in paragraphs) {
            s.byte(p.kind.code); s.varint(p.level.toLong()); s.varint(p.number.toLong()); s.varint(p.runs.size.toLong())
            if (own) s.byte(p.align?.let(ALIGN::getValue) ?: 0)
            for (r in p.runs) {
                s.byte((if (r.bold) 1 else 0) or (if (r.italic) 2 else 0) or (if (r.sizeMm != null) 4 else 0) or (if (r.argb != null) 8 else 0))
                r.sizeMm?.let { s.varint((it * 1000).roundToInt().toLong()) }
                r.argb?.let { s.varint(it.toUInt().toLong()) }
                val b = r.text.encodeToByteArray()
                s.varint(b.size.toLong()); for (x in b) s.byte(x.toInt())
            }
        }
        return s.toByteArray()
    }

    companion object {
        /** One line with nothing on it yet: where typing begins. */
        val EMPTY = TypedText(listOf(Paragraph(emptyList())))
        /** Format 2 adds a run's size and colour and a paragraph's alignment. */
        const val FORMAT = 2
        /** What stands for each alignment in the stored bytes; 0 is the style's own. */
        private val ALIGN = mapOf(LetterAlign.LEFT to 1, LetterAlign.CENTRE to 2, LetterAlign.RIGHT to 3)

        fun decode(bytes: ByteArray): TypedText {
            val s = ByteSource(bytes)
            val f = s.byte()
            require(f in 1..FORMAT) { "unknown typed text format $f" }
            fun count() = s.varint().toInt().also { require(it in 0..10_000_000) { "bad count" } }
            val t = TypedText(List(count()) {
                val kind = Kind.of(s.byte()); val level = count(); val number = count(); val n = count()
                val align = if (f >= 2) s.byte().let { c -> if (c == 0) null else ALIGN.entries.first { it.value == c }.key } else null
                Paragraph(List(n) {
                    val flags = s.byte()
                    val size = if (flags and 4 != 0) count() / 1000f else null
                    val argb = if (flags and 8 != 0) s.varint().toInt() else null
                    Run(ByteArray(count()) { s.byte().toByte() }.decodeToString(), flags and 1 != 0, flags and 2 != 0, size, argb)
                }, kind, level, number, align)
            })
            require(s.atEnd) { "typed text has trailing bytes" }
            return t
        }
    }
}

/**
 * Builds [TypedText] from a reader: collapses white space as a page would, joins neighbouring
 * runs of one style, and drops empty paragraphs.
 */
internal class TypedTextBuilder {
    private val out = ArrayList<TypedText.Paragraph>()
    private val runs = ArrayList<TypedText.Run>()
    private var kind = TypedText.Kind.BODY
    private var level = 0
    private var number = 0
    private var space = false

    /** Whether the open paragraph has any words yet. */
    val open: Boolean get() = runs.isNotEmpty()

    /** Ends the paragraph being written; what follows is a [kind]. */
    fun begin(kind: TypedText.Kind = TypedText.Kind.BODY, level: Int = 0, number: Int = 0) {
        end()
        this.kind = kind; this.level = level; this.number = number
    }

    fun end() {
        // No line breaks or spaces at the end of a paragraph.
        while (runs.isNotEmpty()) {
            val t = runs.last().text.trimEnd()
            if (t == runs.last().text) break
            if (t.isEmpty()) runs.removeAt(runs.lastIndex) else { runs[runs.lastIndex] = runs.last().copy(text = t); break }
        }
        if (runs.isNotEmpty()) out += TypedText.Paragraph(runs.toList(), kind, level, number)
        runs.clear(); space = false
        kind = TypedText.Kind.BODY; level = 0; number = 0
    }

    fun lineBreak() { if (runs.isNotEmpty()) { add("\n", runs.last().bold, runs.last().italic); space = false } }

    /** Adds text whose runs of white space (including newlines) become one space. */
    fun text(t: String, bold: Boolean, italic: Boolean) {
        // A space between two styles belongs to the words before it.
        if (space && t.firstOrNull()?.isWhitespace() == false) {
            runs.lastOrNull()?.let { r -> if ((r.bold != bold || r.italic != italic) && !r.text.endsWith('\n')) { runs[runs.lastIndex] = r.copy(text = r.text + " "); space = false } }
        }
        val sb = StringBuilder()
        for (ch in t) when {
            ch.isWhitespace() || ch == '\u00A0' -> space = true
            ch in INVISIBLE || (ch < ' ') -> Unit
            else -> {
                val before = sb.lastOrNull() ?: runs.lastOrNull()?.text?.lastOrNull()
                if (space && before != null && before != '\n') sb.append(' ')
                space = false
                sb.append(ch)
            }
        }
        if (sb.isNotEmpty()) add(sb.toString(), bold, italic)
    }

    private fun add(t: String, bold: Boolean, italic: Boolean) {
        val last = runs.lastOrNull()
        if (last != null && last.bold == bold && last.italic == italic) runs[runs.lastIndex] = last.copy(text = last.text + t)
        else runs += TypedText.Run(t, bold, italic)
    }

    fun build(): TypedText { end(); return TypedText(out.toList()) }

    private companion object {
        /** Characters that never print: soft hyphen, zero-width space, byte order mark, object replacement. */
        const val INVISIBLE = "\u00AD\u200B\u2060\uFEFF\uFFFC"
    }
}
