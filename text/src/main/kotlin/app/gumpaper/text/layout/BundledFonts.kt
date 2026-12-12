package app.gumpaper.text.layout

/**
 * The openly licensed fonts bundled with the app (ENG-10), in `ink/src/main/assets/fonts/`
 * with their licences (packaged as app assets). A font id always names the same files: a font update gets a new
 * id, so a bound book keeps its glyphs forever (ENG-01). The hashes are checked by a test.
 * More faces (friendly and dyslexia-friendly ones) join this list in GATE-06.
 */
object BundledFonts {
    enum class Category { BOOK_SERIF, FRIENDLY, HYPER_LEGIBLE }

    class Face(
        val id: String,
        val displayName: String,
        val category: Category,
        val regularFile: String,
        val italicFile: String,
        val regularSha256: String,
        val italicSha256: String,
        val licenceFile: String,
    ) {
        /** Recorded in a frozen layout as this face's identity. */
        val identity get() = "$regularSha256,$italicSha256"
        fun file(italic: Boolean) = if (italic) italicFile else regularFile
    }

    val all = listOf(
        Face(
            "eb-garamond", "EB Garamond", Category.BOOK_SERIF, "eb-garamond.ttf", "eb-garamond-italic.ttf",
            "ef9512f92f6d579e5dc75af59a5a4b1b8b47d2eda89e00b954d44520e5369027",
            "bba2c4499c93c9612b90b9825d32b07da52fce2fe57562a1eb6b833553f93c4e", "eb-garamond-OFL.txt",
        ),
        Face(
            "literata", "Literata", Category.BOOK_SERIF, "literata.ttf", "literata-italic.ttf",
            "b41138c9373112f32abb589cc22e8674b06ed4048b0c513be922bdd26f274440",
            "d483dfaeba9cbf4ce71d32a52ee65df82f7e35b15fff8d1011cdb242d1fcd465", "literata-OFL.txt",
        ),
    )

    fun face(id: String): Face = all.firstOrNull { it.id == id } ?: error("no bundled font $id")

    /** Identities of the faces a binding uses, for [FrozenLayout.fonts]. */
    fun identities(vararg ids: String): Map<String, String> = ids.distinct().associateWith { face(it).identity }
}
