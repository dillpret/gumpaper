package app.gumpaper.core.model

/** What a ruler is made of (Section 9.2), and the colour it starts with. */
enum class RulerMaterial(override val code: String, val argb: Int) : Coded {
    WOOD("wood", 0xFFDDB880.toInt()),
    /** Clear plastic, tinted with its colour. */
    ACRYLIC("acrylic", 0xFFBFE0EA.toInt()),
    BRASS("brass", 0xFFC9A24E.toInt()),
    /** Card printed with a pattern. */
    PATTERN("pattern", 0xFFF6EEDD.toInt()),
}

/** How a ruler looks (RULER-05, Section 9.2). Every ruler rules the same way: only its looks differ. */
data class RulerStyle(
    val material: RulerMaterial = RulerMaterial.WOOD,
    val argb: Int = material.argb,
    /** What is printed on a [RulerMaterial.PATTERN] ruler, in [patternArgb]; the others leave it out. */
    val pattern: SheetPattern = SheetPattern.FLORAL,
    val patternArgb: Int = 0xFFC46A7A.toInt(),
    /** Whether millimetres are marked along its edge. */
    val ticks: Boolean = true,
    val lengthMm: Int = SHORT_MM,
    val finish: Finish = Finish.MATTE,
) : ToolLook {
    init {
        require(lengthMm == SHORT_MM || lengthMm == LONG_MM) { "a ruler is 15 or 30 cm" }
        require(pattern != SheetPattern.PICTURE && pattern != SheetPattern.PLAIN)
    }

    /** Made of [m], in that material's own colour. */
    fun madeOf(m: RulerMaterial) = if (m == material) this else copy(material = m, argb = m.argb)

    fun encode(): String = START + listOf(
        "material" to material.code, "argb" to hex(argb), "pattern" to pattern.code, "patternArgb" to hex(patternArgb), "ticks" to ticks, "length" to lengthMm, "finish" to finish.code,
    ).joinToString(";") { (k, v) -> "$k=$v" }

    companion object {
        /** Rulers share the pens' style table; this start tells them apart. */
        private const val START = "ruler;"
        const val SHORT_MM = 150
        const val LONG_MM = 300
        const val WIDTH_MM = 25f
        /** Blank ends before the first mark and after the last. */
        const val END_MM = 5f
        val PATTERNS = SheetPattern.entries - SheetPattern.PICTURE - SheetPattern.PLAIN

        private fun hex(argb: Int) = argb.toUInt().toString(16).padStart(8, '0')

        /** The style in [text], or null when it is something else's. A missing key takes its default. */
        fun decode(text: String): RulerStyle? {
            if (!text.startsWith(START)) return null
            val m = text.substring(START.length).split(';').associate { it.substringBefore('=') to it.substringAfter('=') }
            val d = RulerStyle(m["material"]?.let { codeOf<RulerMaterial>(it) } ?: RulerMaterial.WOOD)
            return d.copy(
                argb = m["argb"]?.toUInt(16)?.toInt() ?: d.argb, pattern = m["pattern"]?.let { codeOf<SheetPattern>(it) } ?: d.pattern,
                patternArgb = m["patternArgb"]?.toUInt(16)?.toInt() ?: d.patternArgb, ticks = m["ticks"]?.toBooleanStrict() ?: d.ticks,
                lengthMm = m["length"]?.toInt() ?: d.lengthMm, finish = m["finish"]?.let { codeOf<Finish>(it) } ?: d.finish,
            )
        }
    }
}
