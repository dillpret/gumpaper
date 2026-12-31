package app.gumpaper.store

import app.gumpaper.core.Id
import app.gumpaper.core.bag.BagContents
import app.gumpaper.core.bag.BagInk
import app.gumpaper.core.bag.BookPlace
import app.gumpaper.core.bag.InkOn
import app.gumpaper.core.bag.Kept
import app.gumpaper.core.bag.KeptOn
import app.gumpaper.core.bag.LabelInk
import app.gumpaper.core.bag.TabInk
import app.gumpaper.core.bag.TabRow
import app.gumpaper.core.edit.Edit
import app.gumpaper.core.edit.History
import app.gumpaper.core.edit.Op
import app.gumpaper.core.model.Container
import app.gumpaper.core.model.ContainerKind
import app.gumpaper.core.model.Divider
import app.gumpaper.core.model.KEEPSAKE_TOOLS
import app.gumpaper.core.model.ONE_OF_EACH
import app.gumpaper.core.model.Place
import app.gumpaper.core.model.Sheet
import app.gumpaper.core.model.Stationery
import app.gumpaper.core.model.ToolLook
import app.gumpaper.core.model.ToolType
import app.gumpaper.text.decor.Decor
import app.gumpaper.text.decor.DecorBin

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
    private val intern: (ToolLook) -> Id,
    private val newId: () -> Id = Id::new,
    private val clock: () -> Long = System::currentTimeMillis,
) {
    private val listeners = ArrayList<() -> Unit>()
    fun addListener(l: () -> Unit) { listeners += l }
    fun removeListener(l: () -> Unit) { listeners -= l }

    val bag get() = contents.bag

    fun create(tool: ToolType, style: ToolLook?, place: Place): Id {
        require(tool !in ONE_OF_EACH) { "a bag has exactly one ${tool.code} (TOOL-01)" }
        val item = Stationery(newId(), bag, tool, style?.let(intern), createdAt = clock())
        perform(Op.AddStationery(item, place))
        return item.id
    }

    /** Keeps [style] to draw with, for a tool that isn't in the bag; returns its id. */
    fun keepStyle(style: ToolLook): Id = intern(style)

    /**
     * Sticks a new sticker in at the end of a sticker book: [book] if it is one, otherwise the
     * bag's first; loose at [spot] when the bag has none.
     */
    fun keepSticker(sheet: Sheet, spot: Place, book: Id? = null): Id {
        val books = contents.liveDividers.flatMap { contents.containersOn(it.id) }.filter { it.container.kind == ContainerKind.STICKER_BOOK && hasRoom(it.container.id) }
        val into = books.firstOrNull { it.container.id == book } ?: books.firstOrNull() ?: return create(ToolType.STICKER, sheet, spot)
        return create(ToolType.STICKER, sheet, Place(into.place.divider, nextSlot(into.container.id), 0.0, 0f, into.container.id))
    }

    /** A copy beside the original (TOOL-01); the copy shares the style snapshot. */
    fun duplicate(id: Id): Id? {
        val src = contents.item(id) ?: return null
        if (src.stationery.tool in ONE_OF_EACH) return null
        val item = src.stationery.copy(id = newId(), keepsake = null, createdAt = clock(), trashedAt = null)
        // TOOL-07: a Keepsake's copy is ordinary, so it lies beside the pocket, not in it.
        val place = pocketOf(src)?.let { besidePocket(it) } ?: src.place.copy(xMm = src.place.xMm + DUPLICATE_STEP_MM, yMm = src.place.yMm + DUPLICATE_STEP_MM)
        perform(Op.AddStationery(item, place))
        return item.id
    }

    // ---- Keepsakes (TOOL-06, TAG-05) ----

    private fun pocketOf(i: BagContents.Item): BagContents.Holder? = i.stationery.keepsake?.let(contents::container)

    /** The clipping pocket [item] is clipped to, or null for an ordinary tool. */
    fun pocketOf(item: Id): BagContents.Holder? = contents.item(item)?.let { pocketOf(it) }

    /** Loose on the panel next to [pocket]: to its right where there is room, else to its left. */
    private fun besidePocket(pocket: BagContents.Holder): Place = pocket.place.let {
        Place(it.divider, if (it.xMm < POCKET_TURN_MM) it.xMm + POCKET_STEP_MM else it.xMm - POCKET_STEP_MM / 2, it.yMm)
    }

    /**
     * Makes [id] a Keepsake (TOOL-06; the caller confirms first): it is locked as it is now, and a
     * clipping pocket at [pocket] on the panel holds it from here on. It is permanent, so like
     * throwing something away it clears the bag's undo history: an older step could otherwise
     * change the look that is now locked. Returns the Keepsake's id, or null when it can't be one.
     */
    fun makeKeepsake(id: Id, pocket: Place, argb: Int): Id? {
        val item = contents.item(id) ?: return null
        if (item.stationery.keepsake != null || item.stationery.trashedAt != null || item.stationery.tool !in KEEPSAKE_TOOLS) return null
        val k = newId()
        val at = pocket.copy(container = null, rotDeg = 0f)
        permanently(listOf(
            Op.SetKeepsake(bag, id, null, k),
            Op.AddContainer(Container(k, bag, ContainerKind.KEEPSAKE, "paper", argb, clock()), at),
            Op.MoveItem(id, item.place, Place(at.divider, 0.0, 0.0, 0f, k)),
        ))
        return k
    }

    /** Applies [ops] for good: nothing is recorded and the bag's undo history starts afresh. */
    private fun permanently(ops: List<Op>) {
        contents.apply(Edit(newId(), bag, ops))
        history.clear()
        saves.submit(Edits.disposeWrite(bag, ops, clock()))
        listeners.forEach { it() }
    }

    /** Changes the tool's look for future ink only (TOOL-03). */
    fun setStyle(id: Id, style: ToolLook) {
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
            pocketOf(item)?.let { p ->
                // A Keepsake never leaves its pocket: it goes along (TAG-05), and out of a quick slot it goes home.
                if (contents.inQuickSlot(id)) takeOutOfQuickSlot(id, to) else if (to.container == null) move(p.container.id, to)
                return
            }
            val into = to.container
            val fixed = if (into == null) to else {
                val holder = contents.container(into) ?: return
                to.copy(divider = holder.place.divider)
            }
            if (contents.inQuickSlot(id)) { takeOutOfQuickSlot(id, fixed); return }
            if (item.place != fixed) perform(Op.MoveItem(id, item.place, fixed))
            return
        }
        val holder = contents.container(id) ?: return
        val dest = to.copy(container = null)
        if (holder.place == dest) return
        val ops = ArrayList<Op>()
        ops += Op.MoveItem(id, holder.place, dest)
        if (dest.divider != holder.place.divider) {
            // One that is out in a quick slot still belongs here.
            contents.trashedOrLiveIn(id).forEach { ops += Op.MoveItem(it.stationery.id, it.place, it.place.copy(divider = dest.divider)) }
        }
        perform(*ops.toTypedArray())
    }

    /** Puts [item] into [container] at the end of its row, or takes it out onto the panel at [out]. */
    fun putIn(item: Id, container: Id): Boolean {
        val c = contents.container(container) ?: return false
        val i = contents.item(item) ?: return false
        if (i.place.container == container && !contents.inQuickSlot(item) || i.stationery.tool == ToolType.ERASER) return false
        pocketOf(i)?.let { return it.container.id == container && takeOutOfQuickSlot(item, it.place) }
        if (c.container.kind == ContainerKind.KEEPSAKE || !hasRoom(container) || !c.container.kind.holds(i.stationery.tool)) return false
        val to = Place(c.place.divider, nextSlot(container), 0.0, 0f, container)
        // Out of a quick slot and into the holder is one step.
        if (contents.inQuickSlot(item)) return takeOutOfQuickSlot(item, to)
        perform(Op.MoveItem(item, i.place, to))
        return true
    }

    /** Whether [container] can take one more tool (a loop holds one). */
    fun hasRoom(container: Id): Boolean {
        val c = contents.container(container) ?: return false
        return contents.itemsIn(container).size < c.container.kind.capacity
    }

    private fun nextSlot(container: Id) = (contents.itemsIn(container).maxOfOrNull { it.place.xMm } ?: -1.0) + 1.0

    fun takeOut(item: Id, out: Place) {
        val i = contents.item(item) ?: return
        if (contents.inQuickSlot(item)) { takeOutOfQuickSlot(item, out.copy(container = null)); return }
        if (i.place.container == null) return
        if (pocketOf(i) != null) { move(item, out); return }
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

    /** A container and its contents go to the wastebasket as one undoable item. The ruler is laid beside it first (TOOL-01). */
    fun trashContainer(id: Id) {
        val h = contents.container(id) ?: return
        if (h.container.trashedAt != null) return
        perform(*rulerOut({ it.container == id }) { Place(h.place.divider, h.place.xMm + DUPLICATE_STEP_MM, h.place.yMm + DUPLICATE_STEP_MM) }, Op.SetContainer(h.container, h.container.copy(trashedAt = clock())))
    }

    /** Moves the ruler to where [to] says when it lies [where] something is about to go: it never leaves the bag (TOOL-01). */
    private fun rulerOut(where: (Place) -> Boolean, to: (Place) -> Place?): Array<Op> {
        val r = contents.ruler?.takeIf { where(it.place) } ?: return emptyArray()
        return to(r.place)?.let { arrayOf(Op.MoveItem(r.stationery.id, r.place, it)) } ?: emptyArray()
    }

    fun trash(id: Id) {
        val it = contents.item(id) ?: return
        if (it.stationery.tool in ONE_OF_EACH || it.stationery.trashedAt != null) return
        // SAFE-14: a Keepsake and its pocket go, and come back, together.
        pocketOf(it)?.let { p -> trashContainer(p.container.id); return }
        perform(Op.TrashStationery(id, null, clock()))
    }

    fun addDivider(argb: Int, icon: String): Id {
        val last = contents.liveDividers.lastOrNull()?.orderKey ?: ""
        val d = Divider(newId(), bag, OrderKeys.after(last), argb, icon, TabRow.freeSpot(contents.liveDividers.map { it.tabX }), clock())
        // Its tab picture is starter ink, erasable like anything written on the bag (owner, 2026-12-19).
        // A ruler left without a divider, when the last one was deleted, is on the new one.
        val live = contents.liveDividers.mapTo(HashSet()) { it.id }
        perform(Op.AddDivider(d), *rulerOut({ it.divider !in live }) { it.copy(divider = d.id, container = null) }, *starter(d.id, icon))
        return d.id
    }

    private fun starter(divider: Id, icon: String) = contents.wear.relabelled(bag, divider, TabInk.starter(icon, TabInk.TAB_W, TabInk.TAB_H)).toTypedArray()

    fun restyleDivider(id: Id, argb: Int = contents.divider(id)!!.argb, icon: String = contents.divider(id)!!.icon, tabX: Float = contents.divider(id)!!.tabX) {
        val d = contents.divider(id) ?: return
        val to = d.copy(argb = argb, icon = icon, tabX = tabX.coerceIn(0f, 1f))
        if (to == d) return
        // Choosing a picture redraws the tab's ink as that picture, in the same undo step.
        if (icon != d.icon) perform(Op.SetDivider(d, to), *starter(id, icon))
        else perform(Op.SetDivider(d, to))
    }

    /** A divider and everything on it go to the wastebasket as one undoable item (BAG-03), but the ruler moves to another (TOOL-01). */
    fun trashDivider(id: Id) {
        val d = contents.divider(id) ?: return
        if (d.trashedAt != null) return
        val next = contents.liveDividers.firstOrNull { it.id != id }
        perform(*rulerOut({ it.divider == id }) { p -> next?.let { p.copy(divider = it.id, container = null, xMm = if (p.container == null) p.xMm else 24.0, yMm = if (p.container == null) p.yMm else 30.0) } }, Op.SetDivider(d, d.copy(trashedAt = clock())))
    }

    /** A mixed colour joins the swatch box (UX-14); a colour already there is not added twice. */
    fun addSwatch(argb: Int) {
        if (argb in contents.swatches) return
        perform(Op.AddSwatch(bag, contents.swatches.size, argb))
    }

    /** Takes a colour out of the swatch box (UX-14). Whatever has it already keeps it. */
    fun removeSwatch(argb: Int) {
        val at = contents.swatches.indexOf(argb)
        if (at >= 0) perform(Op.RemoveSwatch(bag, at, argb))
    }

    /** Puts [id] in the quick slots (at the end) or takes it out (BAG-06). False when all eight are full. */
    fun toggleQuickSlot(id: Id): Boolean {
        val now = contents.quickSlotIds
        if (contents.item(id)?.stationery?.tool == ToolType.ERASER) return false // it always keeps a slot
        val users = now.count { contents.item(it)?.stationery?.tool != ToolType.ERASER }
        val next = if (id in now) now - id else if (users >= BagContents.USER_QUICK_SLOTS || now.size >= Op.SetQuickSlots.MAX_QUICK_SLOTS) return false else now + id
        perform(Op.SetQuickSlots(bag, now, next))
        return true
    }

    /** The quick-slot order as shown, with the eraser written into its place (it may not be stored yet). */
    private fun shownSlots(): List<Id> = contents.quickSlots.map { it.stationery.id }

    /**
     * Clips [id] into the quick slot at [index] on the cover flap (owner, 2026-12-20: quick slots
     * are physical places you drag things in and out of), or moves it there if it is already in
     * one. With all eight full, a tool from outside swaps with the one at [index], which goes to
     * the newcomer's old place; the eraser is never swapped out. False when nothing changed.
     */
    fun putInQuickSlot(id: Id, index: Int): Boolean {
        val item = contents.item(id) ?: return false
        if (item.stationery.trashedAt != null) return false
        val now = shownSlots()
        val stored = contents.quickSlotIds
        if (id in now) {
            val to = index.coerceIn(0, now.size - 1)
            if (now.indexOf(id) == to) return false
            val next = (now - id).toMutableList().apply { add(to, id) }
            perform(Op.SetQuickSlots(bag, stored, next))
            return true
        }
        if (now.size < Op.SetQuickSlots.MAX_QUICK_SLOTS) {
            val next = now.toMutableList().apply { add(index.coerceIn(0, now.size), id) }
            perform(Op.SetQuickSlots(bag, stored, next))
            return true
        }
        val out = now.getOrNull(index.coerceIn(0, now.size - 1)) ?: return false
        val outItem = contents.item(out) ?: return false
        if (outItem.stationery.tool == ToolType.ERASER) return false
        val next = now.map { if (it == out) id else it }
        val swap = Op.SetQuickSlots(bag, stored, next)
        // A Keepsake goes back to its own pocket, and nothing else goes into one.
        val home = pocketOf(item)?.let { besidePocket(it) } ?: item.place
        if (pocketOf(outItem) != null) perform(swap) else perform(swap, Op.MoveItem(out, outItem.place, home))
        return true
    }

    /**
     * Unclips [id] from its quick slot and lays it at [to] (on a divider face or into a holder),
     * as one undoable step. The eraser always keeps a slot, so it stays. False when nothing changed.
     */
    fun takeOutOfQuickSlot(id: Id, to: Place): Boolean {
        val item = contents.item(id) ?: return false
        if (item.stationery.tool == ToolType.ERASER || !contents.inQuickSlot(id)) return false
        val stored = contents.quickSlotIds
        // A Keepsake goes home to its pocket, wherever it is let go.
        if (pocketOf(item) != null) { perform(Op.SetQuickSlots(bag, stored, stored - id)); return true }
        val fixed = to.container?.let { c ->
            val h = contents.container(c) ?: return false
            if (!hasRoom(c)) return false
            to.copy(divider = h.place.divider, xMm = if (to.xMm < 0) nextSlot(c) else to.xMm)
        } ?: to
        val ops = arrayListOf<Op>(Op.SetQuickSlots(bag, stored, stored - id))
        if (fixed != item.place) ops += Op.MoveItem(id, item.place, fixed)
        perform(*ops.toTypedArray())
        return true
    }

    // ---- The wastebasket (WU-18, SAFE-09 to SAFE-12) ----

    /**
     * Takes [id] out of the wastebasket, as one undoable step. A tool or container whose divider
     * or container is gone lands on the bag's first divider (SAFE-11).
     */
    fun restore(id: Id) {
        val first = contents.liveDividers.firstOrNull() ?: return
        val liveIds = contents.liveDividers.map { it.id }.toSet()
        val ops = ArrayList<Op>()
        contents.divider(id)?.let { d -> if (d.trashedAt != null) ops += Op.SetDivider(d, d.copy(trashedAt = null)) }
        contents.container(id)?.let { h ->
            if (h.container.trashedAt == null) return@let
            ops += Op.SetContainer(h.container, h.container.copy(trashedAt = null))
            if (h.place.divider !in liveIds) {
                ops += Op.MoveItem(id, h.place, h.place.copy(divider = first.id))
                contents.trashedOrLiveIn(id).forEach { ops += Op.MoveItem(it.stationery.id, it.place, it.place.copy(divider = first.id)) }
            }
        }
        contents.item(id)?.let { i ->
            if (i.stationery.trashedAt == null) return@let
            ops += Op.TrashStationery(id, i.stationery.trashedAt, null)
            val box = i.place.container?.let { contents.container(it) }
            val homeGone = i.place.divider !in liveIds || (i.place.container != null && (box == null || box.container.trashedAt != null))
            if (homeGone) {
                val n = contents.itemsOn(first.id).size
                ops += Op.MoveItem(id, i.place, Place(first.id, 24.0 + (n % 9) * 22.0, 30.0))
            }
        }
        if (ops.isNotEmpty()) perform(*ops.toTypedArray())
    }

    /**
     * Throws [id] away for good (SAFE-12; the caller confirms first). Its contents go with it, and
     * the bag's undo history is cleared so nothing can undo into what no longer exists. Ink drawn
     * with a thrown-away tool stays (SAFE-13): marks keep their own style snapshot.
     */
    fun dispose(id: Id) {
        val t = contents.trashed().firstOrNull { it.id == id } ?: return
        val ops = ArrayList<Op>()
        val gone = HashSet<Id>()
        fun dropItem(i: BagContents.Item) { ops += Op.RemoveStationery(i.stationery, i.place); gone += i.stationery.id }
        fun dropBox(h: BagContents.Holder) {
            contents.trashedOrLiveIn(h.container.id).filter { it.stationery.tool !in ONE_OF_EACH }.forEach(::dropItem)
            ops += Op.RemoveContainer(h.container, h.place)
            gone += h.container.id
        }
        when (t) {
            is BagContents.Trashed.Tool -> dropItem(t.item)
            is BagContents.Trashed.Box -> dropBox(t.holder)
            is BagContents.Trashed.Panel -> {
                t.boxes.forEach(::dropBox)
                t.items.filter { it.stationery.id !in gone }.forEach(::dropItem)
                // The eraser and the ruler are never thrown away; their stored places move off the divider.
                for (e in listOfNotNull(contents.eraser, contents.ruler)) if (e.place.divider == t.divider.id)
                    contents.liveDividers.firstOrNull { it.id != t.divider.id }?.let { d -> ops += Op.MoveItem(e.stationery.id, e.place, e.place.copy(divider = d.id, container = null)) }
                ops += Op.RemoveDivider(t.divider)
            }
        }
        if (t is BagContents.Trashed.Panel) { gone += BagInk.ofDivider(t.divider.id) }
        for (g in gone) {
            for (what in Kept.entries) contents.wear.kept(g, what)?.let { ops += Op.SetKept(bag, KeptOn(g, what), it, null) }
            for ((on, strokes) in contents.wear.allInk(g)) ops += Op.SetInk(bag, on, strokes, emptyList())
        }
        val slots = contents.quickSlotIds
        if (slots.any { it in gone }) ops.add(0, Op.SetQuickSlots(bag, slots, slots - gone))
        permanently(ops)
    }

    /** Empties the wastebasket (SAFE-10, SAFE-12; the caller confirms first). */
    fun emptyWastebasket() { contents.trashed().forEach { dispose(it.id) } }

    /**
     * Writes or wipes the drawn label on [owner] (TOOL-05, BAG-02, BAG-17) as one undo step.
     * An empty label is no label.
     */
    fun setLabel(owner: Id, ink: LabelInk) { contents.wear.relabelled(bag, owner, ink).let { if (it.isNotEmpty()) perform(*it.toTypedArray()) } }

    /**
     * Lays [decor] on [wearer] as one undo step (BAG-14, BAG-17, LETTER-01), together with the ink
     * written on the wearer itself when a stroke or the eraser went over both. What is no longer
     * there goes to the wastebasket in the same step if it means something (SAFE-08), and what
     * was put back leaves it.
     */
    fun setDecor(wearer: Id, decor: Decor, ink: LabelInk? = null) {
        val bin = binAfter(wearer, decor)
        // Ink stays with what it is on, so taking a thing off or putting it back moves none. Only a thing gone for good takes its ink.
        val written = (bin.things.map { it.piece } + decor.pieces).associateBy { it.id }
        val inked = contents.wear.allInk(wearer).keys.mapNotNull { it.thing } + written.filterValues { it.ink.hasInk }.keys
        val ops = ink?.let { contents.wear.relabelled(bag, wearer, it) }.orEmpty() +
            inked.distinct().mapNotNull { contents.wear.rewritten(bag, InkOn(wearer, it), written[it]?.ink?.strokes.orEmpty()) } +
            listOfNotNull(change(wearer, Kept.LAID, decor.encode()), change(wearer, Kept.TAKEN_OFF, bin.encode()))
        if (ops.isNotEmpty()) perform(*ops.toTypedArray())
    }

    private fun bin(wearer: Id) = DecorBin.decode(contents.wear.takenOff(wearer), wearer)

    private fun binAfter(wearer: Id, decor: Decor): DecorBin {
        val there = decor.pieces.mapTo(HashSet()) { it.id }
        val gone = Decor.decode(contents.decorOn(wearer), wearer).pieces.filter { it.id !in there && it.item.worthKeeping(it.ink.hasInk) }
        return bin(wearer).without(there).plus(gone, clock())
    }

    /** Something taken off [wearer], waiting in the wastebasket (SAFE-08). */
    class TakenOff(val wearer: Id, val at: Long, val piece: Decor.Piece)

    /**
     * What was taken off the flap, the dividers and the covers and spines of [books] (the live
     * ones). A divider or book in the wastebasket itself keeps what is its own until it is back.
     */
    fun takenOff(books: List<Id>): List<TakenOff> =
        (listOf(bag) + contents.liveDividers.map { BagInk.faceOf(it.id) } + books.flatMap { listOf(it, BagInk.spineOf(it)) })
            .flatMap { w -> bin(w).things.map { TakenOff(w, it.at, it.piece) } }

    /** Lays [t] back where it was, on top of what lies there now, with its ink (SAFE-16): one undo step. */
    fun putBack(t: TakenOff) {
        if (bin(t.wearer).things.none { it.piece.id == t.piece.id }) return
        setDecor(t.wearer, Decor.decode(contents.decorOn(t.wearer), t.wearer).plus(t.piece))
    }

    /** Throws [things] away for good (SAFE-12; the caller confirms first); the bag's undo history goes with them, as in [dispose]. */
    fun disposeTakenOff(things: List<TakenOff>) {
        val ops = things.groupBy { it.wearer }.mapNotNull { (w, l) -> change(w, Kept.TAKEN_OFF, bin(w).without(l.mapTo(HashSet()) { it.piece.id }).encode()) } +
            things.mapNotNull { contents.wear.rewritten(bag, InkOn(it.wearer, it.piece.id), emptyList()) }
        if (ops.isNotEmpty()) permanently(ops)
    }

    /** Stands [book] spine out or front out on the book divider (BAG-03). */
    fun standSpineOut(book: Id, out: Boolean) { change(book, Kept.SPINE_OUT, if (out) byteArrayOf(1) else null)?.let { perform(it) } }

    /**
     * Puts [book] at [to] on top of the other books, standing [spineOut] if that changes too, as
     * one undo step (BAG-02, BAG-03). [others] are the books round it and where they are: any
     * that was never moved keeps its place from now on, so nothing shuffles up (BAG-04).
     */
    fun placeBook(book: Id, to: Place, others: List<Pair<Id, Place>>, spineOut: Boolean? = null) {
        val all = others.filter { it.first != book }.distinctBy { it.first }
        val top = all.maxOfOrNull { contents.bookPlace(it.first)?.order ?: 0 } ?: 0
        val ops = all.filter { contents.bookPlace(it.first)?.place != it.second }.mapNotNull { (id, p) -> change(id, Kept.PLACE, BookPlace(p, 0).encode()) } +
            listOfNotNull(change(book, Kept.PLACE, BookPlace(to, top + 1).encode()),
                spineOut?.let { change(book, Kept.SPINE_OUT, if (it) byteArrayOf(1) else null) })
        if (ops.isNotEmpty()) perform(*ops.toTypedArray())
    }

    /** Keeping [to] as [what] of [wearer], or null when that is what is kept already. */
    private fun change(wearer: Id, what: Kept, to: ByteArray?): Op.SetKept? {
        val from = contents.wear.kept(wearer, what)
        return if (from == null && to == null || from != null && to != null && from.contentEquals(to)) null else Op.SetKept(bag, KeptOn(wearer, what), from, to)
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
        /** A pocket's width and a little: how far beside it something loose is laid, and where that turns to its left. */
        const val POCKET_STEP_MM = 50.0
        private const val POCKET_TURN_MM = 170.0
        const val HISTORY_DEPTH = 200

        /** Loads a bag's contents and its workshop history. */
        fun load(store: Store, bag: Id, saves: SaveQueue, intern: (ToolLook) -> Id): Workshop {
            val contents = BagContents(
                bag, store.dividers(bag),
                store.stationery(bag).mapNotNull { s -> store.place(s.id)?.let { s to it } },
                store.swatches(bag),
                store.quickSlots(bag),
                store.containers(bag).mapNotNull { c -> store.place(c.id)?.let { c to it } },
                store.wear(bag),
            )
            return Workshop(contents, Edits.loadHistory(store, bag, HISTORY_DEPTH) { saves.onTrouble("older undo steps can't be read", it) }, saves, intern)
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

    /** A key that sorts after [a] and before [b] (either may be null: no neighbour that side). */
    fun between(a: String?, b: String?): String {
        if (b == null) return after(a ?: "")
        val lo = a ?: ""
        require(lo < b) { "keys out of order: '$lo' !< '$b'" }
        val out = StringBuilder()
        var i = 0
        while (true) {
            val x = if (i < lo.length) DIGITS.indexOf(lo[i]) else 0
            val y = if (i < b.length) DIGITS.indexOf(b[i]) else DIGITS.length
            if (y - x > 1) { out.append(DIGITS[(x + y) / 2]); return out.toString() }
            // No room at this digit: keep the lower one and look one digit further.
            out.append(DIGITS[x])
            i++
            if (y > x) {
                // Past this digit anything above lo's remainder sorts below b.
                val rest = lo.drop(i)
                return out.toString() + after(rest).let { if (rest.isEmpty()) "m" else it }
            }
        }
    }
}
