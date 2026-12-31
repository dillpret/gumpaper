package app.gumpaper.app.create

import app.gumpaper.app.graph.AppGraph
import app.gumpaper.app.ui.SwatchBox
import app.gumpaper.core.Id
import app.gumpaper.store.PendingWrite
import app.gumpaper.store.StarterBag

/**
 * The swatch box while the very first Bible is chosen (CREATE-01). The bag is not filled until that
 * Bible is bound, as its pens follow the look chosen, so it can't be opened yet. What is mixed
 * waits in the box itself; the colours every box starts with go in ahead of it.
 */
internal class FirstSwatches(private val graph: AppGraph, private val bag: Id) : SwatchBox {
    private val waiting = ArrayList(graph.reader.swatches(bag))
    private val listeners = ArrayList<() -> Unit>()

    override val all get() = StarterBag.SWATCHES + waiting
    override val mixed get() = waiting.toList()

    override fun keep(argb: Int) {
        if (argb in all) return
        val at = waiting.size
        waiting += argb
        graph.saves.submit(PendingWrite("a mixed colour") { it.insertSwatch(bag, at, argb) })
        listeners.toList().forEach { it() }
    }

    override fun drop(argb: Int) {
        val at = waiting.indexOf(argb)
        if (at < 0) return
        waiting.removeAt(at)
        graph.saves.submit(PendingWrite("a mixed colour") { it.deleteSwatch(bag, at) })
        listeners.toList().forEach { it() }
    }

    override fun listen(l: () -> Unit) { listeners += l }
    override fun ignore(l: () -> Unit) { listeners -= l }
}
