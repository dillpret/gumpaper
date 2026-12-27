package app.gumpaper.core.model

/** The kinds of eraser there are (Section 9.2), and the colour of rubber each starts with. */
enum class EraserKind(override val code: String, val argb: Int) : Coded {
    /** A white plastic block in a card sleeve. */
    SLEEVE("sleeve", 0xFFFBF8F2.toInt()),
    /** A bare block with slanted ends. */
    BLOCK("block", 0xFFE58F8C.toInt()),
    /** The cap that goes on the end of a pencil. */
    PENCIL_TOP("pencil-top", 0xFFEE8B62.toInt()),
}

/** How the eraser looks (TOOL-01, Section 9.2). Every eraser rubs out the same way: only its looks differ. */
data class EraserStyle(
    val kind: EraserKind = EraserKind.SLEEVE,
    val argb: Int = kind.argb,
    /** The card sleeve, and what is printed on it; only a [EraserKind.SLEEVE] eraser has one. */
    val sleeveArgb: Int = 0xFFB9D3EA.toInt(),
    val pattern: SheetPattern = SheetPattern.PLAIN,
    val patternArgb: Int = 0xFFFDFCF8.toInt(),
) : ToolLook {
    init { require(pattern != SheetPattern.PICTURE) }

    /** The kind [k], in that kind's own colour. */
    fun ofKind(k: EraserKind) = if (k == kind) this else copy(kind = k, argb = k.argb)

    fun encode(): String = START + listOf(
        "kind" to kind.code, "argb" to hex(argb), "sleeve" to hex(sleeveArgb), "pattern" to pattern.code, "patternArgb" to hex(patternArgb),
    ).joinToString(";") { (k, v) -> "$k=$v" }

    companion object {
        /** It shares the pens' style table; this start tells it apart. */
        private const val START = "eraser;"
        val PATTERNS = SheetPattern.entries - SheetPattern.PICTURE

        private fun hex(argb: Int) = argb.toUInt().toString(16).padStart(8, '0')

        /** The style in [text], or null when it is something else's. A missing key takes its default. */
        fun decode(text: String): EraserStyle? {
            if (!text.startsWith(START)) return null
            val m = text.substring(START.length).split(';').associate { it.substringBefore('=') to it.substringAfter('=') }
            val d = EraserStyle(m["kind"]?.let { codeOf<EraserKind>(it) } ?: EraserKind.SLEEVE)
            fun colour(key: String, or: Int) = m[key]?.toUInt(16)?.toInt() ?: or
            return d.copy(argb = colour("argb", d.argb), sleeveArgb = colour("sleeve", d.sleeveArgb), pattern = m["pattern"]?.let { codeOf<SheetPattern>(it) } ?: d.pattern, patternArgb = colour("patternArgb", d.patternArgb))
        }
    }
}
