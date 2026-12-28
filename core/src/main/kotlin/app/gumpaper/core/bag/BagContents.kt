package app.gumpaper.core.bag

import app.gumpaper.core.Id
import app.gumpaper.core.edit.Edit
import app.gumpaper.core.edit.Op
import app.gumpaper.core.model.BrushStyle
import app.gumpaper.core.model.Container
import app.gumpaper.core.model.Divider
import app.gumpaper.core.model.ONE_OF_EACH
import app.gumpaper.core.model.Place
import app.gumpaper.core.model.Stationery
import app.gumpaper.core.model.ToolType

/**
 * What one bag holds, in memory (WU-11): its dividers, stationery with places, and swatch box.
 * Workshop edits are applied here at once and saved behind, so the bag never waits on disk.
 * Trashed items are kept (the wastebasket shows them) but left out of [liveDividers] and [items].
 */
class BagContents(
    val bag: Id,
    dividers: List<Divider>,
    stationery: List<Pair<Stationery, Place>>,
    swatches: List<Int>,
    quickSlots: List<Id> = emptyList(),
    containers: List<Pair<Container, Place>> = emptyList(),
    kept: Map<KeptOn, ByteArray> = emptyMap(),
) {
    class Item(val stationery: Stationery, val place: Place)
    class Holder(val container: Container, val place: Place)

    private val containerMap = LinkedHashMap<Id, Holder>().apply { containers.forEach { (c, p) -> put(c.id, Holder(c, p)) } }

    /** Containers not in the wastebasket, on live dividers. */
    val containers: List<Holder> get() {
        val live = liveDividers.map { it.id }.toSet()
        return containerMap.values.filter { it.container.trashedAt == null && it.place.divider in live }
    }
    fun container(id: Id): Holder? = containerMap[id]
    fun containersOn(divider: Id): List<Holder> = containers.filter { it.place.divider == divider }

    /** Items in [container], in the order they went in; one clipped into a quick slot is there instead. */
    fun itemsIn(container: Id): List<Item> = items.filter { it.place.container == container && it.stationery.tool != ToolType.ERASER && it.stationery.id !in slots }.sortedBy { it.place.xMm }

    private val dividerMap = LinkedHashMap<Id, Divider>().apply { dividers.forEach { put(it.id, it) } }
    private val itemMap = LinkedHashMap<Id, Item>().apply { stationery.forEach { (s, p) -> put(s.id, Item(s, p)) } }
    private val swatchList = ArrayList(swatches)

    /** Dividers not in the wastebasket, in order. */
    val liveDividers: List<Divider> get() = dividerMap.values.filter { it.trashedAt == null }.sortedWith(compareBy({ it.orderKey }, { it.id }))

    /** Stationery not in the wastebasket, on a live divider (and in a live container), oldest first. */
    val items: List<Item> get() {
        val live = liveDividers.map { it.id }.toSet()
        return itemMap.values.filter {
            it.stationery.trashedAt == null && it.place.divider in live &&
                (it.place.container == null || containerMap[it.place.container]?.container?.trashedAt == null && containerMap[it.place.container] != null)
        }
    }

    val swatches: List<Int> get() = swatchList.toList()

    private var slots: List<Id> = quickSlots

    private val keptMap = HashMap(kept)

    /** What is kept as [what] for [wearer], in its own bytes, or null. */
    fun kept(wearer: Id, what: Kept): ByteArray? = keptMap[KeptOn(wearer, what)]

    /** The drawn label on a divider, a tool or the bag's own flap (TOOL-05, BAG-02, BAG-17), as LabelInk bytes. */
    fun labelBytes(owner: Id): ByteArray? = kept(owner, Kept.INK)
    fun label(owner: Id): LabelInk = LabelInk.decode(labelBytes(owner))
    /** What is laid on [wearer], as the text module's Decor bytes, or null (BAG-17, LETTER-01). */
    fun decorOn(wearer: Id): ByteArray? = kept(wearer, Kept.LAID)
    /** Whether [book] stands spine out on the book divider (BAG-03). */
    fun spineOut(book: Id): Boolean = kept(book, Kept.SPINE_OUT) != null
    /** Where [book] was put, or null while it stands where it was first stood (BAG-02). */
    fun bookPlace(book: Id): BookPlace? = BookPlace.decode(kept(book, Kept.PLACE))

    /**
     * Quick slots in order (BAG-06), skipping items now in the wastebasket. They are physical
     * places on the satchel's cover flap (owner, 2026-12-20): a tool clipped there is not also on
     * its divider. The eraser is always in one of them, wherever it was moved; with no place
     * stored for it, it takes the last. Up to seven others share the flap with it.
     */
    val quickSlots: List<Item> get() {
        val live = items.associateBy { it.stationery.id }
        val e = eraser
        val listed = slots.mapNotNull { if (it == e?.stationery?.id) e else live[it] }
        val others = listed.filter { it.stationery.tool != ToolType.ERASER }.take(USER_QUICK_SLOTS)
        val shown = listed.filter { it.stationery.tool == ToolType.ERASER || it in others }
        return if (e == null || e in shown) shown else shown + e
    }

    /** Whether [id] is clipped into a quick slot (so it is not on its divider or in its holder). */
    fun inQuickSlot(id: Id): Boolean = quickSlots.any { it.stationery.id == id }
    val quickSlotIds: List<Id> get() = slots

    fun item(id: Id): Item? = itemMap[id]
    fun divider(id: Id): Divider? = dividerMap[id]

    /** The divider the Bibles stand on until they are moved (BAG-18): the first one if theirs was deleted, so they never leave the bag. */
    val bibleDivider: Id? get() = (liveDividers.firstOrNull { it.icon == "book" } ?: liveDividers.firstOrNull())?.id
    /** The divider the extra notebooks stand on until they are moved (BAG-18): with the Bibles only while there is none of their own. */
    val notebookDivider: Id? get() = liveDividers.firstOrNull { it.icon == "notebook" }?.id ?: bibleDivider
    /** Items lying loose on [divider] (not inside a container). */
    fun itemsOn(divider: Id): List<Item> = items.filter { it.place.divider == divider && it.place.container == null && it.stationery.tool != ToolType.ERASER && it.stationery.id !in slots }

    /** The Keepsake [id] (its pocket's and category's id): its tool, or null once it is deleted or thrown away. */
    fun keepsake(id: Id): Item? = items.firstOrNull { it.stationery.keepsake == id }

    /** The one eraser (TOOL-01). It lives in its own quick slot, never on a divider or in a container. */
    val eraser: Item? get() = itemMap.values.firstOrNull { it.stationery.tool == ToolType.ERASER && it.stationery.trashedAt == null }

    /** The one ruler (TOOL-01), wherever it lies, even on a divider that is in the wastebasket. */
    val ruler: Item? get() = itemMap.values.firstOrNull { it.stationery.tool == ToolType.RULER && it.stationery.trashedAt == null }

    /** Ink tools in bag order: divider by divider, then top to bottom, left to right. */
    fun inkTools(): List<Item> {
        val order = liveDividers.withIndex().associate { (i, d) -> d.id to i }
        return items.filter { it.stationery.tool in BrushStyle.INK_TOOLS && it.stationery.style != null }
            .sortedWith(compareBy({ order[it.place.divider] ?: Int.MAX_VALUE }, { it.place.yMm }, { it.place.xMm }))
    }

    /** Lettering styles in bag order, those in one type case as they lie in it (LETTER-02). */
    fun lettering(): List<Item> {
        val order = liveDividers.withIndex().associate { (i, d) -> d.id to i }
        return items.filter { it.stationery.tool == ToolType.LETTERING && it.stationery.style != null }
            .sortedWith(compareBy({ order[it.place.divider] ?: Int.MAX_VALUE }, { it.place.container?.toString() ?: "" }, { it.place.xMm }))
    }

    /** Something in the wastebasket (SAFE-09): a tool, a container with its contents, or a divider with everything on it. */
    sealed class Trashed(val id: Id, val at: Long) {
        class Tool(val item: Item) : Trashed(item.stationery.id, item.stationery.trashedAt!!)
        class Box(val holder: Holder, val contents: List<Item>) : Trashed(holder.container.id, holder.container.trashedAt!!)
        class Panel(val divider: Divider, val items: List<Item>, val boxes: List<Holder>) : Trashed(divider.id, divider.trashedAt!!)
    }

    /** Everything in [container], trashed or not (for disposal). */
    fun trashedOrLiveIn(container: Id): List<Item> = itemMap.values.filter { it.place.container == container }

    /** The bag's wastebasket, newest first. Things inside a trashed container or divider go with it. */
    fun trashed(): List<Trashed> {
        val out = ArrayList<Trashed>()
        val deadDividers = dividerMap.values.filter { it.trashedAt != null }.map { it.id }.toSet()
        for (d in dividerMap.values) if (d.trashedAt != null)
            out += Trashed.Panel(d, itemMap.values.filter { it.place.divider == d.id && it.stationery.tool !in ONE_OF_EACH }, containerMap.values.filter { it.place.divider == d.id })
        for (h in containerMap.values) if (h.container.trashedAt != null && h.place.divider !in deadDividers)
            out += Trashed.Box(h, itemMap.values.filter { it.place.container == h.container.id })
        for (i in itemMap.values) if (i.stationery.trashedAt != null && i.place.divider !in deadDividers &&
            containerMap[i.place.container]?.container?.trashedAt == null)
            out += Trashed.Tool(i)
        return out.sortedByDescending { it.at }
    }

    companion object {
        /** Quick slots the user fills; the eraser's own slot makes eight (BAG-06). */
        const val USER_QUICK_SLOTS = 7
    }

    fun apply(edit: Edit) { for (op in edit.ops) apply(op) }

    fun apply(op: Op) {
        when (op) {
            is Op.AddStationery -> itemMap[op.item.id] = Item(op.item, op.place)
            is Op.RemoveStationery -> itemMap.remove(op.item.id)
            is Op.SetStationeryStyle -> itemMap[op.item]?.let { itemMap[op.item] = Item(it.stationery.copy(style = op.to), it.place) }
            is Op.SetKeepsake -> itemMap[op.item]?.let { itemMap[op.item] = Item(it.stationery.copy(keepsake = op.to), it.place) }
            is Op.TrashStationery -> itemMap[op.item]?.let { itemMap[op.item] = Item(it.stationery.copy(trashedAt = op.to), it.place) }
            is Op.MoveItem -> {
                itemMap[op.item]?.let { itemMap[op.item] = Item(it.stationery, op.to) }
                containerMap[op.item]?.let { containerMap[op.item] = Holder(it.container, op.to) }
            }
            is Op.AddDivider -> dividerMap[op.divider.id] = op.divider
            is Op.RemoveDivider -> dividerMap.remove(op.divider.id)
            is Op.SetDivider -> dividerMap[op.to.id] = op.to
            is Op.AddSwatch -> swatchList.add(op.index.coerceIn(0, swatchList.size), op.argb)
            is Op.RemoveSwatch -> if (op.index in swatchList.indices) swatchList.removeAt(op.index)
            is Op.SetQuickSlots -> slots = op.to
            is Op.SetKept -> if (op.to == null) keptMap.remove(op.on) else keptMap[op.on] = op.to
            is Op.AddContainer -> containerMap[op.container.id] = Holder(op.container, op.place)
            is Op.RemoveContainer -> containerMap.remove(op.container.id)
            is Op.SetContainer -> containerMap[op.to.id]?.let { containerMap[op.to.id] = Holder(op.to, it.place) }
            else -> Unit
        }
    }
}
