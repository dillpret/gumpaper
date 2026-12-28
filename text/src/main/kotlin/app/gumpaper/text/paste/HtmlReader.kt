package app.gumpaper.text.paste

import app.gumpaper.text.paste.TypedText.Kind

/**
 * Reads clipboard HTML into [TypedText] (PASTE-04): paragraphs, line breaks, bold, italic,
 * headings and simple lists come through; tables, pictures, links and everything else become
 * plain text. A small forgiving scanner, never a browser: scripts and styles are skipped, no
 * address is ever followed, and broken markup only loses its styling.
 */
internal object HtmlReader {
    private class Open(val tag: String, val bold: Boolean, val italic: Boolean)

    /** The tags still open, with how many there are of each: a page full of stray closing tags must not search them all for each. */
    private class OpenTags {
        private val stack = ArrayList<Open>()
        private val count = HashMap<String, Int>()
        val last get() = stack.lastOrNull()

        fun open(o: Open) { stack += o; count.merge(o.tag, 1, Int::plus) }
        fun shut(): String = stack.removeAt(stack.lastIndex).tag.also { count.merge(it, -1, Int::plus) }

        /** Closes the last open [tag] and all that was opened inside it, telling [closed] of each; false when none is open. */
        fun shut(tag: String, closed: (String) -> Unit): Boolean {
            if ((count[tag] ?: 0) == 0) return false
            do { val t = shut(); closed(t) } while (t != tag)
            return true
        }

        /** The end tags people leave out: a new item ends the last one, a new block an open paragraph. */
        fun endsBefore(tag: String): Boolean = when (tag) {
            "li", "tr" -> last?.tag == tag
            "td", "th" -> last?.tag == "td" || last?.tag == "th"
            in BLOCKS -> last?.tag == "p"
            else -> false
        }
    }

    private class ListLevel(val numbered: Boolean, var next: Int)

    private val SKIPPED = setOf("script", "style", "head", "title", "template", "noscript", "svg", "math", "object", "iframe", "select", "textarea", "button")
    private val VOID = setOf("br", "hr", "img", "input", "meta", "link", "wbr", "col", "area", "base", "embed", "source", "track", "param")
    private val BLOCKS = setOf("p", "div", "section", "article", "header", "footer", "main", "aside", "nav", "blockquote", "pre", "table", "tr", "caption",
        "figure", "figcaption", "address", "dl", "dt", "dd", "form", "fieldset", "body", "html", "details", "summary", "ul", "ol", "li", "h1", "h2", "h3", "h4", "h5", "h6")

    fun read(html: String): TypedText {
        val b = TypedTextBuilder()
        val tags = OpenTags()
        val lists = ArrayList<ListLevel>()
        var bold = false; var italic = false
        var pre = 0
        var heading = 0
        var i = 0
        val n = html.length

        fun restyle() { bold = tags.last?.bold ?: false; italic = tags.last?.italic ?: false }
        fun say(raw: String) {
            val t = Entities.decode(raw)
            if (heading > 0 && !b.open) b.begin(Kind.HEADING, heading)
            val strong = bold && heading == 0 // a heading is bold already
            if (pre == 0) { b.text(t, strong, italic); return }
            t.split('\n').forEachIndexed { k, line -> if (k > 0) b.lineBreak(); b.text(line, strong, italic) }
        }
        fun closed(tag: String) {
            when (tag) {
                "ul", "ol" -> { lists.removeLastOrNull(); b.end() }
                "pre" -> { pre = (pre - 1).coerceAtLeast(0); b.end() }
                "h1", "h2", "h3", "h4", "h5", "h6" -> { heading = 0; b.end() }
                "td", "th" -> b.text(" ", false, false)
                "li" -> b.end()
                in BLOCKS -> b.end()
            }
        }

        while (i < n) {
            val lt = html.indexOf('<', i)
            if (lt < 0) { say(html.substring(i)); break }
            if (lt > i) say(html.substring(i, lt))
            if (html.startsWith("<!--", lt)) { i = html.indexOf("-->", lt + 4).let { if (it < 0) n else it + 3 }; continue }
            val next = html.getOrNull(lt + 1)
            if (next == '!' || next == '?') { i = html.indexOf('>', lt).let { if (it < 0) n else it + 1 }; continue }
            if (next == null || !(next.isLetter() || next == '/')) { say("<"); i = lt + 1; continue }
            val gt = tagEnd(html, lt)
            if (gt < 0) break // an unfinished tag at the very end says nothing
            val closing = next == '/'
            val body = html.substring(lt + (if (closing) 2 else 1), gt)
            val tag = body.takeWhile { it.isLetterOrDigit() }.lowercase()
            i = gt + 1
            if (closing) {
                // A stray closing tag still ends its block; one that skips others closes them too.
                if (tags.shut(tag, ::closed)) restyle() else if (tag in BLOCKS) b.end()
                continue
            }
            if (tag in SKIPPED) {
                if (!body.endsWith("/")) { val end = html.indexOf("</$tag", i, ignoreCase = true); i = if (end < 0) n else html.indexOf('>', end).let { if (it < 0) n else it + 1 } }
                continue
            }
            when (tag) {
                "br" -> { b.lineBreak(); continue }
                "hr" -> { b.end(); continue }
            }
            if (tag in VOID) continue
            if (tags.endsBefore(tag)) { closed(tags.shut()); restyle() }
            if (tag in BLOCKS && !(tag != "li" && lists.isNotEmpty() && !b.open)) b.end()
            when (tag) {
                "ul" -> lists += ListLevel(false, 1)
                "ol" -> lists += ListLevel(true, attribute(body, "start")?.trim()?.toIntOrNull()?.coerceAtLeast(0) ?: 1)
                "li" -> {
                    val l = lists.lastOrNull()
                    val depth = (lists.size - 1).coerceIn(0, MAX_NEST)
                    if (l != null && l.numbered) b.begin(Kind.NUMBERED, depth, attribute(body, "value")?.trim()?.toIntOrNull()?.coerceAtLeast(0)?.also { l.next = it } ?: l.next).also { l.next++ }
                    else b.begin(Kind.BULLET, depth)
                }
                "pre" -> pre++
                "h1", "h2" -> { heading = tag[1] - '0' }
                "h3", "h4", "h5", "h6" -> heading = 3
            }
            var bo = bold; var it2 = italic
            when (tag) { "b", "strong" -> bo = true; "i", "em", "cite", "dfn", "var" -> it2 = true }
            // Google Docs and Word say it in styles, including <b style="font-weight:normal"> round everything.
            attribute(body, "style")?.lowercase()?.let { st ->
                property(st, "font-weight")?.let { w -> bo = w.startsWith("bold") || (w.toIntOrNull() ?: 0) >= 600 }
                property(st, "font-style")?.let { s -> it2 = s.startsWith("italic") || s.startsWith("oblique") }
            }
            if (!body.endsWith("/")) { tags.open(Open(tag, bo, it2)); restyle() }
        }
        return b.build()
    }

    /** The '>' ending the tag at [lt], ignoring any inside quotes; -1 when it never ends. */
    private fun tagEnd(s: String, lt: Int): Int {
        var quote = ' '
        for (i in lt + 1 until s.length) {
            val c = s[i]
            if (quote != ' ') { if (c == quote) quote = ' ' }
            else if ((c == '"' || c == '\'') && s[i - 1] == '=') quote = c
            else if (c == '>') return i
        }
        return -1
    }

    private fun attribute(tag: String, name: String): String? {
        var at = tag.indexOf("$name=", ignoreCase = true)
        while (at > 0 && !tag[at - 1].isWhitespace()) at = tag.indexOf("$name=", at + 1, ignoreCase = true)
        if (at <= 0) return null
        val v = at + name.length + 1
        val q = tag.getOrNull(v) ?: return null
        return Entities.decode(if (q == '"' || q == '\'') tag.substring(v + 1, tag.indexOf(q, v + 1).let { if (it < 0) tag.length else it })
            else tag.substring(v).takeWhile { !it.isWhitespace() && it != '>' })
    }

    private fun property(style: String, name: String): String? = style.split(';').firstNotNullOfOrNull { d ->
        val c = d.indexOf(':'); if (c > 0 && d.substring(0, c).trim() == name) d.substring(c + 1).trim() else null
    }

    /** List items deeper than this are drawn at this depth. */
    const val MAX_NEST = 4
}

/** The character references that turn up in copied text. */
internal object Entities {
    private val named = mapOf(
        "amp" to "&", "lt" to "<", "gt" to ">", "quot" to "\"", "apos" to "'", "nbsp" to "\u00A0", "ensp" to " ", "emsp" to " ", "thinsp" to " ", "shy" to "",
        "ndash" to "–", "mdash" to "—", "lsquo" to "‘", "rsquo" to "’", "sbquo" to "‚", "ldquo" to "“", "rdquo" to "”", "bdquo" to "„", "laquo" to "«", "raquo" to "»",
        "lsaquo" to "‹", "rsaquo" to "›", "hellip" to "…", "bull" to "•", "middot" to "·", "sect" to "§", "para" to "¶", "dagger" to "†", "Dagger" to "‡", "deg" to "°",
        "copy" to "©", "reg" to "®", "trade" to "™", "times" to "×", "divide" to "÷", "plusmn" to "±", "minus" to "−", "frac12" to "½", "frac14" to "¼", "frac34" to "¾",
        "prime" to "′", "Prime" to "″", "larr" to "←", "rarr" to "→", "uarr" to "↑", "darr" to "↓", "euro" to "€", "pound" to "£", "yen" to "¥", "cent" to "¢",
        "agrave" to "à", "aacute" to "á", "acirc" to "â", "atilde" to "ã", "auml" to "ä", "aring" to "å", "aelig" to "æ", "ccedil" to "ç", "egrave" to "è", "eacute" to "é",
        "ecirc" to "ê", "euml" to "ë", "igrave" to "ì", "iacute" to "í", "icirc" to "î", "iuml" to "ï", "ntilde" to "ñ", "ograve" to "ò", "oacute" to "ó", "ocirc" to "ô",
        "otilde" to "õ", "ouml" to "ö", "oslash" to "ø", "ugrave" to "ù", "uacute" to "ú", "ucirc" to "û", "uuml" to "ü", "szlig" to "ß", "Eacute" to "É", "Ouml" to "Ö", "Uuml" to "Ü", "Auml" to "Ä",
    )

    fun decode(s: String): String {
        if ('&' !in s) return s
        val sb = StringBuilder(s.length)
        var i = 0
        while (i < s.length) {
            val c = s[i]
            val end = if (c == '&') s.indexOf(';', i).takeIf { it in i + 2..i + 10 } else null
            val out = end?.let { reference(s.substring(i + 1, it)) }
            if (out != null) { sb.append(out); i = end + 1 } else { sb.append(c); i++ }
        }
        return sb.toString()
    }

    private fun reference(r: String): String? {
        if (r[0] != '#') return named[r]
        val code = (if (r.length > 1 && r[1] in "xX") r.substring(2).toIntOrNull(16) else r.substring(1).toIntOrNull()) ?: return null
        return if (code in 1..0x10FFFF && code !in 0xD800..0xDFFF) String(Character.toChars(code)) else ""
    }
}
