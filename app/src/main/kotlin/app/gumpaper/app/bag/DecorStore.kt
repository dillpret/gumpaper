package app.gumpaper.app.bag

import app.gumpaper.core.Id
import app.gumpaper.core.bag.LabelInk
import app.gumpaper.core.bag.Laid
import app.gumpaper.store.Workshop
import app.gumpaper.text.decor.Decor

/**
 * Where the ink and the things on something decorated up close are kept: in the bag, for a cover,
 * a spine or a divider, or only in memory, for a sticker that is still being made (TOOL-15). Each
 * change is one undo step. UI thread only.
 */
internal interface DecorStore {
    fun label(owner: Id): LabelInk
    fun laid(owner: Id): Laid?
    fun setLabel(owner: Id, ink: LabelInk)
    /** Lays [decor] on [owner], with the ink written on [owner] itself when that changed in the same step. */
    fun setDecor(owner: Id, decor: Decor, ink: LabelInk? = null)

    /** Whether something was done here that can be undone, or undone that can be done again. */
    val canUndo: Boolean
    val canRedo: Boolean
    fun undo()
    fun redo()
    fun addListener(l: () -> Unit)
    fun removeListener(l: () -> Unit)
}

/** The bag's own: every step is saved at once. Undo goes back only over what was done here; the rest of the workshop is out of sight. */
internal class BagStore(private val workshop: Workshop) : DecorStore {
    private var steps = 0; private var undone = 0
    override val canUndo get() = steps > 0
    override val canRedo get() = undone > 0

    override fun label(owner: Id) = workshop.contents.label(owner)
    override fun laid(owner: Id) = workshop.contents.decorOn(owner)
    override fun setLabel(owner: Id, ink: LabelInk) = counted(owner) { workshop.setLabel(owner, ink) }
    override fun setDecor(owner: Id, decor: Decor, ink: LabelInk?) = counted(owner) { workshop.setDecor(owner, decor, ink) }

    private fun counted(owner: Id, act: () -> Unit) {
        val ink = label(owner); val laid = laid(owner)
        act()
        if (label(owner) !== ink || laid(owner) !== laid) { steps++; undone = 0 }
    }

    override fun undo() { if (canUndo && workshop.undo()) { steps--; undone++ } }
    override fun redo() { if (canRedo && workshop.redo()) { undone--; steps++ } }
    override fun addListener(l: () -> Unit) = workshop.addListener(l)
    override fun removeListener(l: () -> Unit) = workshop.removeListener(l)
}
