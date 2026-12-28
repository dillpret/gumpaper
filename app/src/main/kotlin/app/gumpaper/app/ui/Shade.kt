package app.gumpaper.app.ui

/** Sums with colours, for whatever draws. */
object Shade {
    /** Rough perceived lightness, 0 (black) to 1 (white), to pick ink that shows on a colour. */
    fun luma(c: Int): Float = (0.2126f * ((c shr 16) and 0xFF) + 0.7152f * ((c shr 8) and 0xFF) + 0.0722f * (c and 0xFF)) / 255f

    /** [a] with [t] of [b] in it, opaque. */
    fun mix(a: Int, b: Int, t: Float): Int {
        fun ch(s: Int) = (((a shr s) and 0xFF) * (1 - t) + ((b shr s) and 0xFF) * t).toInt().coerceIn(0, 255)
        return (0xFF shl 24) or (ch(16) shl 16) or (ch(8) shl 8) or ch(0)
    }
}
