package app.gumpaper.text.paste

// Spec: PASTE-01, PASTE-04, ENG-16

import app.gumpaper.text.paste.TypedText.Kind
import kotlin.test.assertContentEquals
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue
import org.junit.Test

class PasteReaderTest {
    private fun html(s: String) = PasteReader.read(s, null)
    private fun plain(s: String) = PasteReader.read(null, s)

    /** A readable picture of the text: kind, level or number, and *italic* or **bold** runs. */
    private fun show(t: TypedText) = t.paragraphs.map { p ->
        val mark = when (p.kind) { Kind.BODY -> ""; Kind.HEADING -> "h${p.level} "; Kind.BULLET -> "-".repeat(p.level + 1) + " "; Kind.NUMBERED -> "${p.number}".padStart(p.level + 1, '>') + ". " }
        mark + p.runs.joinToString("") { r -> val s = (if (r.bold) "**" else "") + (if (r.italic) "*" else ""); s + r.text + s.reversed() }
    }

    @Test fun `html keeps paragraphs, bold, italic, headings and lists`() {
        val t = html("""<html><head><style>p{color:red}</style><title>No</title></head><body><!--StartFragment-->
            <h2>On   <i>rest</i></h2><p>Be <b>still</b>, and
            know &amp; <em>wait</em>.</p><ul><li>one</li><li><p>two <strong>bold</strong></p><ol start="3"><li>deep<li>deeper</ol></li></ul>
            <h5>Small</h5>last<!--EndFragment--><script>alert('x')</script></body></html>""")
        assertEquals(listOf("h2 On *rest*", "Be **still**, and know & *wait*.", "- one", "- two **bold**", ">3. deep", ">4. deeper", "h3 Small", "last"), show(t))
    }

    @Test fun `styles written the Google Docs way are understood`() {
        val t = html("""<meta charset='utf-8'><b style="font-weight:normal;" id="docs-internal"><p dir="ltr"><span style="font-weight:400">Plain </span><span style="font-weight:700;font-style:italic">both</span></p><br><p><span style="font-style:italic">slant</span></p></b>""")
        assertEquals(listOf("Plain ***both***", "*slant*"), show(t))
    }

    @Test fun `tables, pictures and links become plain text`() {
        val t = html("""<table><tr><th>Name</th><th>Age</th></tr><tr><td>Ann</td><td>4</td></tr></table><p>See <a href="https://x.example/?a=1&amp;b">this <img src="y.png" alt="z"></a> now</p>""")
        assertEquals(listOf("Name Age", "Ann 4", "See this now"), t.paragraphs.map { it.plain })
        assertTrue(t.paragraphs.all { it.kind == Kind.BODY })
    }

    @Test fun `broken or hostile html only loses its styling`() {
        assertEquals("a < b and c", html("<p>a < b and <b>c").plain)
        assertEquals("x", html("x<p attr=\"never closed").plain)
        assertEquals("one\ntwo", html("<div>one</div></i></div></p><div>two").plain)
        assertEquals("A & B &nope; é—", html("A &amp; B &nope; &#233;&#x2014;&#0;").plain)
        assertTrue(html("<script>only()</script>").isEmpty)
        assertTrue(html("<".repeat(20_000)).plain.length <= 20_000)
        html("<b>".repeat(20_000) + "x")
        html("<ul><li>".repeat(5_000) + "x").paragraphs.forEach { assertTrue(it.level <= 4) }
    }

    @Test fun `line breaks and preformatted lines stay`() {
        assertEquals("first\nsecond", html("<p>first<br>second<br></p>").paragraphs.single().plain)
        assertEquals("a\nb c", html("<pre>a\nb   c\n</pre>").paragraphs.single().plain)
    }

    @Test fun `markdown is read when it plainly is markdown`() {
        val t = plain("# Title\n\nSome **bold**, *slanted* and ***both***, with [a link](https://x.example/a_(b)) and `code*`.\n\n- one\n- two\n  - under\n\n1. first\n2. second\n   carries on\n\n> quoted\n\n---\nend \\*star\\*")
        assertEquals(listOf("h1 Title", "Some **bold**, *slanted* and ***both***, with a link and code*.", "- one", "- two", "-- under", "1. first", "2. second carries on", "quoted", "end *star*"), show(t))
        assertEquals(listOf("**a *b***"), show(plain("**a *b***")).map { it.replace("**a **", "**a ").replace("***b***", "*b***") })
    }

    @Test fun `ordinary text keeps its stars and hashes`() {
        assertEquals("5 * 3 * 2 = 30 and snake_case_name", plain("5 * 3 * 2 = 30 and snake_case_name").plain)
        assertEquals("*starred* once", plain("*starred* once").plain)
        assertEquals("- a lone dash line", plain("- a lone dash line").plain)
        assertFalse(PlainReader.looksMarkdown("1. In the beginning"))
    }

    @Test fun `blank lines part paragraphs, wrapped lines flow and short lines stay`() {
        val mail = "It is a truth universally acknowledged, that a single man in\npossession of a good fortune, must be in want of a wife. However\nlittle known the feelings or views of such a man may be on his\nfirst entering a neighbourhood."
        assertEquals(1, plain(mail).paragraphs.size)
        assertFalse('\n' in plain(mail).plain)
        val poem = "Tyger Tyger, burning bright,\nIn the forests of the night;\r\nWhat immortal hand or eye,\n\nIn what distant deeps"
        assertEquals(listOf(3, 1), plain(poem).paragraphs.map { it.plain.lines().size })
        assertEquals(listOf("- one", "- two"), show(plain("• one\n• two")))
    }

    @Test fun `html that styles nothing gives way to the markdown beside it`() {
        assertEquals(listOf("h1 Hi", "**yes**"), show(PasteReader.read("<div># Hi</div><div>**yes**</div>", "# Hi\n\n**yes**")))
        assertEquals(listOf("*real*"), show(PasteReader.read("<i>real</i>", "*real* **no**")))
        assertEquals("only plain", PasteReader.read("  ", "only plain").plain)
        assertTrue(PasteReader.read(null, " \n ").isEmpty)
    }

    @Test fun `a long link and long markdown read quickly`() {
        val link = "[x](https://x.example/" + "a".repeat(50_000) + ")"
        assertEquals("x", plain(link).plain)
        val t0 = System.nanoTime()
        plain("**word** and *more* [open( __x ".repeat(4_000)); plain("*".repeat(50_000)); plain("[".repeat(20_000) + "\n# h")
        plain("# h\n" + "**a ".repeat(20_000)); plain("# h" + " ".repeat(50_000) + "x"); plain("# h\n" + "`a``".repeat(20_000)); plain("# h\n" + "<https://".repeat(10_000))
        val ms = (System.nanoTime() - t0) / 1_000_000
        assertTrue(ms < 8_000, "took $ms ms")
    }

    @Test fun `anything at all can be pasted or shared`() {
        // Whatever it is, it is read without failing, and in a moment.
        fun quick(what: String, read: () -> TypedText) {
            val t0 = System.nanoTime(); val t = read(); val ms = (System.nanoTime() - t0) / 1_000_000
            assertTrue(ms < 4_000, "$what took $ms ms"); TypedText.decode(t.encode()); t.limited(PasteReader.MAX_CHARS)
        }
        val open = "<b>".repeat(100_000); val shut = "</i>".repeat(100_000)
        quick("tags that close nothing") { html(open + "x" + shut) }
        quick("lists in lists") { html("<ul><li>x".repeat(50_000)) }
        quick("attributes without end") { html("<p " + "style= ".repeat(100_000) + ">x") }
        quick("comments without end") { html("<!-- <p>".repeat(100_000)) }
        quick("quotes in tags") { html("<a =\"".repeat(100_000)) }
        quick("skipped parts") { html("<script>x</script >y".repeat(50_000)) }
        quick("references") { html("&#x1F600;&#xD800;&#99999999999;&;".repeat(50_000)) }
        quick("a very long text") { plain("word ".repeat(1_000_000)) }
        quick("a very long line of quotes") { plain("# h\n" + ">".repeat(20_000)) }
        quick("empty lines") { plain("\n".repeat(1_000_000)) }
        // Bytes that are no text, and half of a character that takes two.
        val r = kotlin.random.Random(7)
        repeat(300) { n ->
            val any = String(CharArray(200) { if (r.nextInt(4) == 0) "<>/&;#*_`[]()\\\"'= \n\t\u0000\uD83D\uDE00"[r.nextInt(23)] else r.nextInt(1, 0x10000).toChar() })
            quick("mess $n") { html(any) }; quick("mess $n") { plain(any) }; quick("mess $n") { PasteReader.read(any, any) }
        }
    }

    @Test fun `typed text round-trips and cuts between words`() {
        val t = plain("# Ünï 漢字\n\n**a** b\n\n1. x\n2. y")
        assertEquals(t, TypedText.decode(t.encode()))
        assertContentEquals(byteArrayOf(1, 1, 1, 2, 0, 1, 1, 2, 104, 105), TypedText(listOf(TypedText.Paragraph(listOf(TypedText.Run("hi", bold = true)), Kind.HEADING, 2))).encode(), "format 1 never changes")
        assertEquals("one two", plain("one two three four").limited(9).plain)
        assertEquals("one\ntwo", plain("one\n\ntwo three").limited(7).plain)
        assertEquals(t, t.limited(1_000))
    }
}
