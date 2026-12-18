package app.gumpaper.store

import app.gumpaper.core.Id
import app.gumpaper.core.bag.BagContents
import app.gumpaper.core.edit.Edit
import app.gumpaper.core.edit.History
import app.gumpaper.core.edit.Op
import app.gumpaper.core.model.BrushStyle
import app.gumpaper.core.model.Container
import app.gumpaper.core.model.ContainerKind
import app.gumpaper.core.model.Divider
import app.gumpaper.core.model.Place
import app.gumpaper.core.model.Stationery
import app.gumpaper.core.model.ToolType

/**
 * The bag workshop's edits (WU-11, BAG-15, Section 12.2). Every change applies at once to
 * [contents], is saved behind through [saves], and is one undoable step in the bag's own history
 * (workspace = the bag id), so leaving the workshop needs no save (acceptance 4).
 *
 * [intern] stores a brush-style snapshot and returns its id. Styles are immutable, so a tool's
 * new look never touches ink already drawn with the old one (TOOL-03).
 */
class Workshop(
    val contents: BagContents,
    val history: History,
    private val saves: SaveQueue,
    private val intern: (BrushStyle) -> Id,
    private val newId: () -> Id = Id::new,
    private val clock: () -> Long = System::currentTimeMillis,
) {
    private val listeners = ArrayList<() -> Unit>()
    fun addListener(l: () -> Unit) { listeners += l }
    fun removeListener(l: () -> Unit) { listeners -= l }

    val bag get() = contents.bag

    fun create(tool: ToolType, style: BrushStyle?, place: Place): Id {
        require(tool != ToolType.ERASER) { "there is exactly one eraser (TOOL-01)" }
        val item = Stationery(newId(), bag, tool, style?.let(intern), createdAt = clock())
        perform(Op.AddStationery(item, place))
        return item.id
    }

    /** A copy beside the original (TOOL-01); the copy shares the style snapshot. */
    fun duplicate(id: Id): Id? {
        val src = contents.item(id) ?: return null
        if (src.stationery.tool == ToolType.ERASER) return null
        val item = src.stationery.copy(id = newId(), keepsake = null, createdAt = clock(), trashedAt = null)
        perform(Op.AddStationery(item, src.place.copy(xMm = src.place.xMm + DUPLICATE_STEP_MM, yMm = src.place.yMm + DUPLICATE_STEP_MM)))
        return item.id
    }

    /** Changes the tool's look for future ink only (TOOL-03). */
    fun setStyle(id: Id, style: BrushStyle) {
        val it = contents.item(id) ?: return
        require(it.stationery.keepsake == null) { "a Keepsake is locked (TOOL-06)" }
        val to = intern(style)
        if (to != it.stationery.style) perform(Op.SetStationeryStyle(id, it.stationery.style, to))
    }

    /**
     * Moves an item or a container. A container never goes into another container (BAG-16), and
     * moving one to another divider takes its contents along, all as one undoable step.
     */
    fun move(id: Id, to: Place) {
        contents.item(id)?.let { item ->
            if (item.stationery.tool == ToolType.ERASER) return
            val into = to.container
            val fixed = if (into == null) to else {
                val holder = contents.container(into) ?: return
                to.copy(divider = holder.place.divider)
            }
            if (item.place != fixed) perform(Op.MoveItem(id, item.place, fixed))
            return
        }
        val holder = contents.container(id) ?: return
        val dest = to.copy(container = null)
        if (holder.place == dest) return
        val ops = ArrayList<Op>()
        ops += Op.MoveItem(id, holder.place, dest)
        if (dest.divider != holder.place.divider) {
            contents.itemsIn(id).forEach { ops += Op.MoveItem(it.stationery.id, it.place, it.place.copy(divider = dest.divider)) }
        }
        perform(*ops.toTypedArray())
    }

    /** Puts [item] into [container] at the end of its row, or takes it out onto the panel at [out]. */
    fun putIn(item: Id, container: Id) {
        val c = contents.container(container) ?: return
        val i = contents.item(item) ?: return
        if (i.place.container == container || i.stationery.tool == ToolType.ERASER) return
        val slot = (contents.itemsIn(container).maxOfOrNull { it.place.xMm } ?: -1.0) + 1.0
        perform(Op.MoveItem(item, i.place, Place(c.place.divider, slot, 0.0, 0f, container)))
    }

    fun takeOut(item: Id, out: Place) {
        val i = contents.item(item) ?: return
        if (i.place.container == null) return
        perform(Op.MoveItem(item, i.place, out.copy(container = null)))
    }

    fun addContainer(kind: ContainerKind, material: String, argb: Int, place: Place): Id {
        val c = Container(newId(), bag, kind, material, argb, clock())
        perform(Op.AddContainer(c, place.copy(container = null)))
        return c.id
    }

    fun restyleContainer(id: Id, material: String, argb: Int) {
        val h = contents.container(id) ?: return
        val to = h.container.copy(material = material, argb = argb)
        if (to != h.container) perform(Op.SetContainer(h.container, to))
    }

    /** A container and its contents go to the wastebasket as one undoable item; never with the eraser inside. */
    fun trashContainer(id: Id) {
        val h = contents.container(id) ?: return
        if (h.container.trashedAt != null) return
        perform(Op.SetContainer(h.container, h.container.copy(trashedAt = clock())))
    }

    fun trash(id: Id) {
        val it = contents.item(id) ?: return
        if (it.stationery.tool == ToolType.ERASER || it.stationery.trashedAt != null) return
        perform(Op.TrashStationery(id, null, clock()))
    }

    fun addDivider(argb: Int, icon: String): Id {
        val last = contents.liveDividers.lastOrNull()?.orderKey ?: ""
        val d = Divider(newId(), bag, OrderKeys.after(last), argb, icon, 0.5f, clock())
        perform(Op.AddDivider(d))
        return d.id
    }

    fun restyleDivider(id: Id, argb: Int = contents.divider(id)!!.argb, icon: String = contents.divider(id)!!.icon, tabX: Float = contents.divider(id)!!.tabX) {
        val d = contents.divider(id) ?: return
        val to = d.copy(argb = argb, icon = icon, tabX = tabX.coerceIn(0f, 1f))
        if (to != d) perform(Op.SetDivider(d, to))
    }

    /** A divider and everything on it go to the wastebasket as one undoable item (BAG-03). */
    fun trashDivider(id: Id) {
        val d = contents.divider(id) ?: return
        if (d.trashedAt != null) return
        perform(Op.SetDivider(d, d.copy(trashedAt = clock())))
    }

    /** A mixed colour joins the swatch box (UX-14); a colour already there is not added twice. */
    fun addSwatch(argb: Int) {
        if (argb in contents.swatches) return
        perform(Op.AddSwatch(bag, contents.swatches.size, argb))
    }

    /** Puts [id] in the quick slots (at the end) or takes it out (BAG-06). False when all eight are full. */
    fun toggleQuickSlot(id: Id): Boolean {
        val now = contents.quickSlotIds
        if (contents.item(id)?.stationery?.tool == ToolType.ERASER) return false // its slot is fixed
        val users = now.count { contents.item(it)?.stationery?.tool != ToolType.ERASER }
        val next = if (id in now) now - id else if (users >= BagContents.USER_QUICK_SLOTS || now.size >= Op.SetQuickSlots.MAX_QUICK_SLOTS) return false else now + id
        perform(Op.SetQuickSlots(bag, now, next))
        return true
    }

    fun undo(): Boolean = step(history.undo())
    fun redo(): Boolean = step(history.redo())

    private fun step(r: Pair<Edit, History.Change.Flipped>?): Boolean {
        val (edit, change) = r ?: return false
        contents.apply(edit)
        saves.submit(Edits.stepWrite(edit, change, clock()))
        listeners.forEach { it() }
        return true
    }

    private fun perform(vararg ops: Op) {
        val edit = Edit(newId(), bag, ops.toList())
        contents.apply(edit)
        val change = history.record(edit)
        saves.submit(Edits.recordWrite(edit, change, clock()))
        listeners.forEach { it() }
    }

    companion object {
        const val DUPLICATE_STEP_MM = 8.0
        const val HISTORY_DEPTH = 200

        /** Loads a bag's contents and its workshop history. */
        fun load(store: Store, bag: Id, saves: SaveQueue, intern: (BrushStyle) -> Id): Workshop {
            val contents = BagContents(
                bag, store.dividers(bag),
                store.stationery(bag).mapNotNull { s -> store.place(s.id)?.let { s to it } },
                store.swatches(bag),
                store.quickSlots(bag),
                store.containers(bag).mapNotNull { c -> store.place(c.id)?.let { c to it } },
            )
            return Workshop(contents, Edits.loadHistory(store, bag, HISTORY_DEPTH), saves, intern)
        }
    }
}

/** Fractional order keys: a key can always be made between or after others without renumbering. */
object OrderKeys {
    private const val DIGITS = "0123456789abcdefghijklmnopqrstuvwxyz"
    fun after(key: String): String {
        if (key.isEmpty()) return "m"
        val last = key.last()
        val i = DIGITS.indexOf(last)
        return if (i < DIGITS.length - 1) key.dropLast(1) + DIGITS[i + 1] else key + "m"
    }
}
