package app.gumpaper.store

import app.gumpaper.core.Id
import app.gumpaper.core.bag.BagContents
import app.gumpaper.core.edit.Op
import app.gumpaper.core.model.Place
import app.gumpaper.core.model.ToolType

/**
 * Putting tools and holders in the quick slots on the cover flap and taking them out (BAG-06,
 * BAG-21), each as one undoable step through [perform]. Whatever is in a slot keeps its place in
 * the bag, and goes back there when it is taken out without being laid anywhere.
 */
internal class QuickSlots(private val shop: Workshop, private val perform: (List<Op>) -> Unit) {
    private val contents get() = shop.contents
    private fun slots(to: List<Id>) = Op.SetQuickSlots(shop.bag, contents.quickSlotIds, to)

    /** The tool or holder [id], if a quick slot takes it. */
    private fun fitting(id: Id): BagContents.Slotted? =
        contents.item(id)?.takeIf { it.stationery.trashedAt == null } ?: contents.container(id)?.takeIf { it.container.trashedAt == null && it.container.kind.fitsSlot }

    /** Puts [id] at the end or takes it out. False when all eight are full. */
    fun toggle(id: Id): Boolean {
        val it = fitting(id) ?: return false
        if (it == contents.eraser) return false // it always keeps a slot
        val now = contents.quickSlotIds
        val next = if (id in now) now - id else if (!contents.flapHasRoom || now.size >= Op.SetQuickSlots.MAX_QUICK_SLOTS) return false else now + id
        perform(listOf(slots(next)))
        return true
    }

    /**
     * Puts [id] in the quick slot at [index] on the cover flap (owner, 2026-12-20: quick slots
     * are physical places you drag things in and out of), or moves it there if it is already in
     * one. With all eight full, it swaps with the one at [index]: a tool goes to the newcomer's old
     * place, and a holder back to its own. The eraser is never swapped out. False when nothing changed.
     */
    fun put(id: Id, index: Int): Boolean {
        val it = fitting(id) ?: return false
        // As shown, with the eraser written into its place (it may not be stored yet).
        val now = contents.onFlap.map { s -> s.id }
        if (id in now) {
            val to = index.coerceIn(0, now.size - 1)
            if (now.indexOf(id) == to) return false
            perform(listOf(slots((now - id).toMutableList().apply { add(to, id) })))
            return true
        }
        if (now.size < Op.SetQuickSlots.MAX_QUICK_SLOTS) {
            perform(listOf(slots(now.toMutableList().apply { add(index.coerceIn(0, now.size), id) })))
            return true
        }
        val out = contents.onFlap.getOrNull(index.coerceIn(0, now.size - 1)) ?: return false
        if (out == contents.eraser) return false
        val swap = slots(now.map { s -> if (s == out.id) id else s })
        perform(listOfNotNull(swap, swapped(out, it)))
        return true
    }

    /** Lays tool [out] where [newcomer] was, or null when it goes back to its own place. */
    private fun swapped(out: BagContents.Slotted, newcomer: BagContents.Slotted): Op? {
        // A Keepsake goes back to its own pocket, and nothing else goes into one.
        if (out !is BagContents.Item || newcomer !is BagContents.Item || shop.pocketOf(out.id) != null) return null
        val home = shop.pocketOf(newcomer.id)?.let(shop::besidePocket) ?: newcomer.place
        if (home.container?.let(contents::container)?.container?.kind?.holds(out.stationery.tool) == false) return null
        return Op.MoveItem(out.id, out.place, home)
    }

    /**
     * Takes [id] out of its quick slot and lays it at [to] (on a divider face or, for a tool, into a
     * holder). The eraser always keeps a slot, so it stays. False when nothing changed.
     */
    fun takeOut(id: Id, to: Place): Boolean {
        if (!contents.inQuickSlot(id)) return false
        val free = slots(contents.quickSlotIds - id)
        val item = contents.item(id) ?: return contents.container(id)?.let { h -> perform(listOf(free) + contents.moving(h, to.copy(container = null))) } != null
        if (item.stationery.tool == ToolType.ERASER) return false
        // A Keepsake goes home to its pocket, wherever it is let go.
        if (shop.pocketOf(id) != null) { perform(listOf(free)); return true }
        val fixed = to.container?.let { c ->
            val h = contents.container(c) ?: return false
            if (!shop.hasRoom(c)) return false
            to.copy(divider = h.place.divider, xMm = if (to.xMm < 0) shop.nextSlot(c) else to.xMm)
        } ?: to
        perform(listOfNotNull(free, Op.MoveItem(id, item.place, fixed).takeIf { fixed != item.place }))
        return true
    }
}
