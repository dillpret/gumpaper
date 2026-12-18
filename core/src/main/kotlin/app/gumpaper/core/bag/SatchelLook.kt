package app.gumpaper.core.bag

/**
 * How the satchel itself looks (BAG-17): its material and colour, chosen in the bag workshop.
 * Stored per bag as a short string; anything unreadable falls back to the starter brown leather.
 */
data class SatchelLook(val material: Material = Material.LEATHER, val argb: Int = STARTER_BROWN) {
    enum class Material(val code: String) { LEATHER("leather"), CANVAS("canvas"), FELT("felt") }

    fun encode(): String = material.code + ":" + Integer.toHexString(argb)

    companion object {
        const val STARTER_BROWN = 0xFF7A5232.toInt()

        /** Colours offered for the satchel: leathers, canvas shades and felts. */
        val COLOURS = listOf(
            0xFF7A5232, 0xFF4E342E, 0xFF2F2A26, 0xFF8B3A3A, 0xFF35524A, 0xFF2E4A62,
            0xFFC9B48A, 0xFF7C8F6A, 0xFFB86B77, 0xFF9C89B8, 0xFFE0A458, 0xFF6E8FA8,
        ).map { it.toInt() }

        fun decode(s: String?): SatchelLook {
            val parts = s?.split(':') ?: return SatchelLook()
            val m = Material.entries.firstOrNull { it.code == parts.getOrNull(0) } ?: return SatchelLook()
            val c = parts.getOrNull(1)?.toLongOrNull(16)?.toInt() ?: return SatchelLook(m)
            return SatchelLook(m, c or 0xFF000000.toInt())
        }

        fun key(bag: String) = "bag.satchel.$bag"
    }
}
