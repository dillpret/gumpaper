package app.gumpaper.app.ui

/**
 * The bag's box of colours, as the places that offer colours see it (UX-14). Whatever is mixed
 * anywhere is kept here and offered everywhere, until it is taken out again.
 */
interface SwatchBox {
    /** Every colour in the box, opaque and in order. */
    val all: List<Int>
    /** Those that were mixed, without the ones every box starts with. */
    val mixed: List<Int>
    fun keep(argb: Int)
    /** Takes [argb] out of the box; whatever is already that colour stays so. */
    fun drop(argb: Int)

    /** Calls [l] whenever the box may have changed, until [ignore]. */
    fun listen(l: () -> Unit)
    fun ignore(l: () -> Unit)
}
