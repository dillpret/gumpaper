package app.gumpaper.core.model

/** How a letter is made (LETTER-02). */
enum class LetterTreatment(override val code: String) : Coded {
    PRINTED("printed"),
    /** Metal foil of the style's colour: gold, silver, copper or any other (its moving gleam comes with WU-32). */
    FOIL("foil"),
    /** Raised out of the paper or leather with no colour of its own. */
    EMBOSSED("embossed"),
    /** Pressed into it. */
    DEBOSSED("debossed"),
    /** A running stitch along each letter, for leather, felt and canvas. */
    STITCHED("stitched");

    /** Whether the style's colour shows at all: a blind press takes that of what it is pressed into. */
    val coloured: Boolean get() = this != EMBOSSED && this != DEBOSSED
}

enum class LetterAlign(override val code: String) : Coded { LEFT("left"), CENTRE("centre"), RIGHT("right") }

/**
 * A lettering style kept in the bag's type case and chosen like a pen (LETTER-02). Lettering
 * copies it when it is placed, so editing a style changes only new lettering (TOOL-03).
 */
data class LetterStyle(
    /** A bundled font's id (ENG-10). */
    val family: String = "eb-garamond",
    val sizeMm: Float = 6f,
    val argb: Int = INK,
    val weight: Int = 400,
    val italic: Boolean = false,
    /** Extra room between letters, as a share of the type size. */
    val spacing: Float = 0f,
    val align: LetterAlign = LetterAlign.LEFT,
    val treatment: LetterTreatment = LetterTreatment.PRINTED,
) : ToolLook {
    init {
        require(sizeMm in MIN_SIZE_MM..MAX_SIZE_MM) { "lettering is $MIN_SIZE_MM to $MAX_SIZE_MM mm high" }
        require(weight in 400..800 && spacing in MIN_SPACING..MAX_SPACING)
    }

    fun encode(): String = START + listOf(
        "family" to family, "size" to sizeMm, "argb" to argb.toUInt().toString(16).padStart(8, '0'), "weight" to weight, "italic" to italic,
        "spacing" to spacing, "align" to align.code, "treatment" to treatment.code,
    ).joinToString(";") { (k, v) -> "$k=$v" }

    companion object {
        /** Lettering styles share the pens' style table; this start tells them apart. */
        private const val START = "letter;"
        const val MIN_SIZE_MM = 2f
        const val MAX_SIZE_MM = 40f
        const val MIN_SPACING = -0.05f
        const val MAX_SPACING = 0.5f
        const val INK = 0xFF262320.toInt()
        const val GOLD = 0xFFC9A24B.toInt()
        const val SILVER = 0xFFB9BDC4.toInt()
        const val COPPER = 0xFFB8734A.toInt()

        /** The style in [text], or null when it is something else's. A missing key takes its default. */
        fun decode(text: String): LetterStyle? {
            if (!text.startsWith(START)) return null
            val m = text.substring(START.length).split(';').associate { it.substringBefore('=') to it.substringAfter('=') }
            val d = LetterStyle()
            return LetterStyle(
                m["family"] ?: d.family, m["size"]?.toFloat() ?: d.sizeMm, m["argb"]?.toUInt(16)?.toInt() ?: d.argb, m["weight"]?.toInt() ?: d.weight,
                m["italic"]?.toBooleanStrict() ?: d.italic, m["spacing"]?.toFloat() ?: d.spacing,
                m["align"]?.let { codeOf<LetterAlign>(it) } ?: d.align, m["treatment"]?.let { codeOf<LetterTreatment>(it) } ?: d.treatment,
            )
        }
    }
}
