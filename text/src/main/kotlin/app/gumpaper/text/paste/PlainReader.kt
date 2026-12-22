package app.gumpaper.text.paste

import app.gumpaper.text.paste.TypedText.Kind

/**
 * Reads plain clipboard text into [TypedText] (PASTE-04). Text that is plainly Markdown keeps its
 * headings, bold, italic and lists; anything else is taken as it stands, stars and all. Blank
 * lines part paragraphs. Lines hard-wrapped at one width (a mail, a PDF) flow together again;
 * shorter ones (a poem, an address) stay lines.
 */
internal object PlainReader {
    private val HEADING = Regex("""^ {0,3}(#{1,6})\s+(\S.*)$""")
    private val CLOSING = Regex("""(?<=\s)#+$""")
    private val BULLET = Regex("""^(\s*)[-*+•◦▪‣]\s+(\S.*)$""")
    private val DOT = Regex("""^(\s*)[•◦▪‣]\s*(\S.*)$""")
    private val NUMBER = Regex("""^(\s*)(\d{1,4})[.)]\s+(\S.*)$""")
    private val STRONG = Regex("""(\*\*|__)(?=\S)(.{1,2000}?)(?<=\S)\1""")
    private val LINK = Regex("""!?\[([^\]\n]{0,1000}+)\]\((?:[^()\s]++|\([^()\s]*+\)){0,50}+(?:\s+"[^"]{0,1000}+")?\)""")
    private val FENCE = Regex("""^ {0,3}(```|~~~).*$""")

    /** A line across the page: three or more of one mark. */
    private fun rule(line: String): Boolean = line.filterNot { it.isWhitespace() }.let { l -> l.length >= 3 && l[0] in "-*_" && l.all { it == l[0] } }

    /** The dashes under a table's headings. */
    private fun tableRule(line: String): Boolean = line.trim().let { l -> '|' in l && "--" in l && l.all { it in "|:- \t" } }

    /** Marks that hardly ever turn up in ordinary prose. */
    fun looksMarkdown(t: String): Boolean {
        val lines = t.lines()
        return lines.any { HEADING.matches(it) || FENCE.matches(it) || tableRule(it) } || STRONG.containsMatchIn(t) || LINK.containsMatchIn(t) ||
            lines.count { BULLET.matches(it) } >= 2 || lines.count { NUMBER.matches(it) } >= 2
    }

    fun read(text: String): TypedText {
        val t = text.replace("\r\n", "\n").replace('\r', '\n').replace('\u2028', '\n').replace("\u2029", "\n\n")
        val md = looksMarkdown(t)
        val b = TypedTextBuilder()
        val block = ArrayList<String>()
        var fenced = false
        fun flush() {
            if (block.isEmpty()) return
            if (!b.open) b.begin()
            val flow = wrapped(block)
            block.forEachIndexed { i, line ->
                if (i > 0) { if (flow) b.text(" ", false, false) else b.lineBreak() }
                if (md) Inline.add(b, line.trim()) else b.text(line, false, false)
            }
            block.clear(); b.end()
        }
        for (raw in t.lines()) {
            if (md && FENCE.matches(raw)) { flush(); fenced = !fenced; continue }
            if (fenced) { if (b.open) b.lineBreak() else b.begin(); b.text(raw, false, false); continue }
            var line = raw
            if (md) while (line.trimStart().startsWith(">")) line = line.trimStart().substring(1)
            if (line.isBlank()) { flush(); b.end(); continue }
            val head = if (md) HEADING.matchEntire(line) else null
            val item = (if (md) BULLET else DOT).matchEntire(line)
            val num = if (md) NUMBER.matchEntire(line) else null
            when {
                md && (rule(line) || tableRule(line)) -> { flush(); b.end() }
                head != null -> { flush(); b.begin(Kind.HEADING, head.groupValues[1].length.coerceAtMost(3)); Inline.add(b, head.groupValues[2].trimEnd().replace(CLOSING, "").trimEnd(), heading = true); b.end() }
                item != null -> { flush(); b.begin(Kind.BULLET, nest(item.groupValues[1])); if (md) Inline.add(b, item.groupValues[2]) else b.text(item.groupValues[2], false, false) }
                num != null -> { flush(); b.begin(Kind.NUMBERED, nest(num.groupValues[1]), num.groupValues[2].toInt()); Inline.add(b, num.groupValues[3]) }
                // An indented line under a list item carries on with it.
                b.open && block.isEmpty() && line[0].isWhitespace() -> { b.text(" ", false, false); if (md) Inline.add(b, line.trim()) else b.text(line, false, false) }
                md && line.trim().startsWith("|") && line.trim().endsWith("|") -> { flush(); b.begin(); Inline.add(b, line.trim().trim('|').split('|').joinToString("  ") { it.trim() }); b.end() }
                else -> { if (block.isEmpty()) b.end(); block += line }
            }
        }
        flush()
        return b.build()
    }

    private fun nest(indent: String): Int = (indent.fold(0) { n, c -> n + if (c == '\t') 4 else 1 } / 2).coerceAtMost(HtmlReader.MAX_NEST)

    /** Whether a block's lines were broken by a machine at one width rather than by its writer. */
    internal fun wrapped(block: List<String>): Boolean {
        if (block.size < 2) return false
        val full = block.dropLast(1).map { it.trim().length }
        val longest = maxOf(full.max(), block.last().trim().length)
        // Each line ends only because the next word would not have fitted.
        return longest in 45..110 && full.indices.all { i ->
            full[i] + 1 + block[i + 1].trim().substringBefore(' ').length > longest - 4 || full[i] >= longest * 0.85
        }
    }

    /** Bold, italic, links and code inside a line of Markdown. */
    internal object Inline {
        fun add(b: TypedTextBuilder, s: String, bold: Boolean = false, italic: Boolean = false, heading: Boolean = false, depth: Int = 0) {
            if (depth > MAX_DEPTH) { b.text(s, bold && !heading, italic); return }
            val plain = StringBuilder()
            fun say() { if (plain.isNotEmpty()) { b.text(plain.toString(), bold && !heading, italic); plain.clear() } }
            // Marks already known never to close from here on, so that a page of stray stars is read once and not once a star.
            val dead = HashSet<Pair<Char, Int>>()
            var i = 0
            while (i < s.length) {
                val c = s[i]
                if (c == '\\' && i + 1 < s.length && s[i + 1] in ESCAPABLE) { plain.append(s[i + 1]); i += 2; continue }
                if (c == '`') {
                    val ticks = count(s, i)
                    val end = if (c to ticks in dead) -1 else s.indexOf("`".repeat(ticks), i + ticks)
                    if (end > 0) { plain.append(s, i + ticks, end); i = end + ticks; continue }
                    dead += c to ticks
                    plain.append(s, i, i + ticks); i += ticks; continue
                }
                val link = if (c == '[' || (c == '!' && s.getOrNull(i + 1) == '[')) LINK.matchAt(s, i) else null
                if (link != null) { say(); add(b, link.groupValues[1], bold, italic, heading, depth + 1); i = link.range.last + 1; continue }
                val address = if (c == '<') AUTOLINK.matchAt(s, i) else null
                if (address != null) { plain.append(address.groupValues[1]); i = address.range.last + 1; continue }
                if (c == '*' || c == '_') {
                    val run = count(s, i).coerceAtMost(3)
                    val end = if (c to run !in dead && opens(s, i, run)) close(s, i + run, c, run).also { if (it < 0) dead += c to run } else -1
                    if (end > 0) {
                        say()
                        add(b, s.substring(i + run, end), bold || run >= 2, italic || run != 2, heading, depth + 1)
                        i = end + run
                    } else { plain.append(s, i, i + run); i += run }
                    continue
                }
                plain.append(c); i++
            }
            say()
        }

        /** Styles nested deeper than any writer means are left as they stand. */
        private const val MAX_DEPTH = 12
        private const val ESCAPABLE = "\\`*_{}[]()#+-.!|>~<\"'"
        private val AUTOLINK = Regex("""<((?:https?://|mailto:)[^>\s]{1,2000}+)>""")

        /** How many times the mark at [i] stands in a row. */
        private fun count(s: String, i: Int): Int { var n = i; while (n < s.length && s[n] == s[i]) n++; return n - i }

        private fun opens(s: String, i: Int, run: Int): Boolean =
            s.getOrNull(i + run)?.isWhitespace() == false && (s[i] == '*' || i == 0 || !s[i - 1].isLetterOrDigit())

        private fun close(s: String, from: Int, c: Char, run: Int): Int {
            var i = from
            while (i < s.length) {
                if (s[i] == '\\') { i += 2; continue }
                if (s[i] != c) { i++; continue }
                val n = count(s, i)
                // "**bold *both***" ends the inner run first; a lone star never ends at a double one.
                val fits = if (run == 1) n % 2 == 1 else n >= run
                if (fits && i > from && !s[i - 1].isWhitespace() && (c == '*' || s.getOrNull(i + n)?.isLetterOrDigit() != true)) return i + n - run
                i += n
            }
            return -1
        }
    }
}
