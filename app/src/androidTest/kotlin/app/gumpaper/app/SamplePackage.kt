package app.gumpaper.app

/**
 * A synthetic Bible package in the real schema for emulator tests and screenshots. The repository
 * never holds ESV text (TEXT-04), so these are placeholder sentences with the same structure:
 * headings, prose paragraphs, poetry lines with indents, small caps, red letters and Selah.
 */
object SamplePackage {
    private val prose = listOf(
        "At first there was a quiet garden by a river, and the people who lived there kept it with care.",
        "They planted trees along the water and set stones beside the path so travellers could rest in the shade.",
        "Each morning the keeper walked the rows, counted the new buds, and wrote what he saw in a small brown book.",
        "When the dry season came the river ran low, but the roots went deep and the leaves stayed green.",
        "Neighbours came from the hills to see it, and some stayed to learn how the garden was kept.",
        "So the garden grew wider year by year, and its paths reached the edge of the valley.",
    )
    private val poem = listOf(
        "Sing to the Lord a song of morning,", "let the fields answer with their grain;",
        "the rivers clap along the valleys,", "the hills give thanks for gentle rain.",
        "He keeps the sparrow and the cedar,", "he hears the cry of those who wait;",
        "his kindness walks beside the weary", "and opens wide the narrow gate.",
    )

    private fun esc(s: String) = s.replace("\"", "\\\"")

    private fun proseChapter(n: Int, red: Boolean): String {
        val items = ArrayList<String>()
        items += """{"k":"h","kind":"section","t":"The Garden by the River"}"""
        for (v in 1..14) {
            val text = prose[(v + n) % prose.size]
            val br = if (v % 5 == 1) ""","br":"p"""" else ""
            val r = if (red && v in 6..10) ""","red":1""" else ""
            // A footnote and a cross-reference letter, so markers can be pressed in the binding sample.
            val marks = when (v) {
                2 -> ""","notes":[{"w":3,"a":"a","t":"Or the keepers of the garden"}]"""
                3 -> ""","xrefs":[{"w":0,"a":"b","refs":["Genesis 2:8","Psalm 1:3","Revelation 22:2"]}]"""
                else -> ""
            }
            items += """{"k":"v","v":$v,"plain":"${esc(text)}","runs":[{"t":"${esc(text)}"$br$r}]$marks}"""
            if (v == 8) items += """{"k":"h","kind":"section","t":"Visitors from the Hills"}"""
        }
        return """{"n":$n,"items":[${items.joinToString(",")}]}"""
    }

    private fun psalmChapter(n: Int): String {
        val items = ArrayList<String>()
        items += """{"k":"h","kind":"section","t":"A Song for the Morning"}"""
        items += """{"k":"h","kind":"superscription","t":"A Psalm of the sample."}"""
        for (v in 1..8) {
            val a = poem[(2 * v) % poem.size]; val b = poem[(2 * v + 1) % poem.size]
            val (a1, a2) = a.split(" the Lord ").let { if (it.size == 2) it[0] + " the" to it[1] else a to null }
            val runs = if (a2 != null) """{"t":"${esc(a1)}","br":"${if (v % 4 == 1) "p" else "l"}","ind":1},{"t":"Lord","sc":1},{"t":"${esc(a2)}"},{"t":"${esc(b)}","br":"l","ind":2}"""
                else """{"t":"${esc(a)}","br":"${if (v % 4 == 1) "p" else "l"}","ind":1},{"t":"${esc(b)}","br":"l","ind":2}"""
            val plain = (a.replace(" Lord ", " LORD ") + " " + b)
            val marks = if (v == 1) ""","notes":[{"w":2,"a":"a","t":"Or a song at dawn"}],"xrefs":[{"w":0,"a":"b","refs":["Psalm 5:3","Psalm 92:1–2"]}]""" else ""
            items += """{"k":"v","v":$v,"plain":"${esc(plain)}","runs":[$runs]$marks}"""
            if (v == 4) items += """{"k":"h","kind":"acrostic","t":"Beth"}"""
        }
        return """{"n":$n,"items":[${items.joinToString(",")}]}"""
    }

    private fun book(id: String, name: String, chapters: List<String>) =
        """{"schema":"gumpaper-bible-text/1","id":"$id","name":"$name","chapters":[${chapters.joinToString(",")}]}"""

    val files: Map<String, ByteArray> = mapOf(
        "manifest.json" to """{"schema":"gumpaper-bible-manifest/1","id":"smp","name":"Sample Bible","abbrev":"SMP","edition":"synthetic","books":[{"id":"GEN","name":"Genesis"},{"id":"PSA","name":"Psalms"},{"id":"MAT","name":"Matthew"}]}""",
        "GEN.json" to book("GEN", "Genesis", (1..4).map { proseChapter(it, false) }),
        "PSA.json" to book("PSA", "Psalms", (1..6).map { psalmChapter(it) }),
        "MAT.json" to book("MAT", "Matthew", (1..3).map { proseChapter(it, true) }),
    ).mapValues { it.value.toByteArray() }
}
