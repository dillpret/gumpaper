package app.gumpaper.text.layout

/**
 * The openly licensed fonts bundled with the app (ENG-10), in `ink/src/main/assets/fonts/`
 * with their licences (packaged as app assets). A font id always names the same files: a font update gets a new
 * id, so a bound book keeps its glyphs forever (ENG-01). The hashes are checked by a test.
 * Book serifs, a friendly face and two hyper-legible, dyslexia-friendly ones (CREATE-08).
 */
object BundledFonts {
    enum class Category { BOOK_SERIF, FRIENDLY, HYPER_LEGIBLE, TYPEWRITER }

    class Face(
        val id: String,
        val displayName: String,
        val category: Category,
        val regularFile: String,
        val italicFile: String,
        val regularSha256: String,
        val italicSha256: String,
        val licenceFile: String,
        /** Bold files of a family that is not one variable font, else null. */
        val boldFile: String? = null,
        val boldItalicFile: String? = null,
        val boldSha256: String = "",
        val boldItalicSha256: String = "",
    ) {
        /** Recorded in a frozen layout as this face's identity. */
        val identity get() = "$regularSha256,$italicSha256" + if (boldFile != null) ",$boldSha256,$boldItalicSha256" else ""
        /** Whether weights are cut from one variable file. */
        val variable: Boolean get() = boldFile == null
        fun file(italic: Boolean, weight: Int = 400): String =
            if (!variable && weight >= 600) (if (italic) boldItalicFile!! else boldFile!!) else if (italic) italicFile else regularFile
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
        Face(
            "nunito", "Nunito", Category.FRIENDLY, "nunito.ttf", "nunito-italic.ttf",
            "bb55a5ca5c2042335b3991af27c4d0705d0ef41cac6164ac737fd8f2a1e85207",
            "b520cc871868b0acfca1beda875df7f4a44ebce914f8a89f83977fc9c09529c8", "nunito-OFL.txt",
        ),
        Face(
            "atkinson-hyperlegible", "Atkinson Hyperlegible", Category.HYPER_LEGIBLE, "atkinson-hyperlegible.ttf", "atkinson-hyperlegible-italic.ttf",
            "7fb917c89019896d0b52ee84b7cbb3304c18cb90b19a62f5e32712bd23e97669",
            "021beda4d3c6edfc78872e436d74009f9a1bcb294331908fe5747c61d3dcc514", "atkinson-hyperlegible-OFL.txt",
        ),
        // Lexend has no italic; its upright face serves both.
        Face(
            "lexend", "Lexend", Category.HYPER_LEGIBLE, "lexend.ttf", "lexend.ttf",
            "3add53e641fbc81da64da4bb254285e2831b52b029527bc0714e2b9610832ee6",
            "3add53e641fbc81da64da4bb254285e2831b52b029527bc0714e2b9610832ee6", "lexend-OFL.txt",
        ),
    )

    /**
     * Faces for typed text on top of the binding ones (LETTER-02): a typewriter. Bibles are not
     * offered it, since a whole book in it is hard to read.
     */
    val lettering = all + Face(
        "courier-prime", "Courier Prime", Category.TYPEWRITER, "courier-prime.ttf", "courier-prime-italic.ttf",
        "72f793376f8e2841656bf21d77a5de010f2929bd6956a22ee848ad0c7eb978af",
        "f1b9a5829789f7e56432a9f3bc7665ef4531dbba1c112639e48bef39621a006b", "courier-prime-OFL.txt",
        "courier-prime-bold.ttf", "courier-prime-bold-italic.ttf",
        "ff1f38786c849d1c41fa8e447960abdb2bd75fdfb0cfcdeb524fad65a5af3638",
        "3355273f3ea6d6362658f9564f4e83d59e156cf1a182e3c1592b5c5943627dcc",
    )

    fun face(id: String): Face = lettering.firstOrNull { it.id == id } ?: error("no bundled font $id")

    /** Identities of the faces a binding uses, for [FrozenLayout.fonts]. */
    fun identities(vararg ids: String): Map<String, String> = ids.distinct().associateWith { face(it).identity }
}
