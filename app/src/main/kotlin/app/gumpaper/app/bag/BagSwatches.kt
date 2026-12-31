package app.gumpaper.app.bag

import app.gumpaper.app.ui.SwatchBox
import app.gumpaper.store.StarterBag
import app.gumpaper.store.Workshop

/** This bag's swatch box (UX-14). Keeping a colour and taking one out are steps the bag's undo takes back. */
fun Workshop.swatchBox(): SwatchBox = object : SwatchBox {
    override val all get() = contents.swatches
    override val mixed get() = contents.swatches - StarterBag.SWATCHES.toSet()
    override fun keep(argb: Int) = addSwatch(argb)
    override fun drop(argb: Int) = removeSwatch(argb)
    override fun listen(l: () -> Unit) = addListener(l)
    override fun ignore(l: () -> Unit) = removeListener(l)
}
