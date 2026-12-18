package app.gumpaper.core.bag

import app.gumpaper.core.Id
import app.gumpaper.core.edit.Edit
import app.gumpaper.core.edit.Op
import app.gumpaper.core.model.Divider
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
) {
    class Item(val stationery: Stationery, val place: Place)

    private val dividerMap = LinkedHashMap<Id, Divider>().apply { dividers.forEach { put(it.id, it) } }
    private val itemMap = LinkedHashMap<Id, Item>().apply { stationery.forEach { (s, p) -> put(s.id, Item(s, p)) } }
    private val swatchList = ArrayList(swatches)

    /** Dividers not in the wastebasket, in order. */
    val liveDividers: List<Divider> get() = dividerMap.values.filter { it.trashedAt == null }.sortedWith(compareBy({ it.orderKey }, { it.id }))

    /** Stationery not in the wastebasket, on a live divider, oldest first. */
    val items: List<Item> get() {
        val live = liveDividers.map { it.id }.toSet()
        return itemMap.values.filter { it.stationery.trashedAt == null && it.place.divider in live }
    }

    val swatches: List<Int> get() = swatchList.toList()

    private var slots: List<Id> = quickSlots

    /** Quick slots in order (BAG-06), skipping items now in the wastebasket. */
    val quickSlots: List<Item> get() { val live = items.associateBy { it.stationery.id }; return slots.mapNotNull { live[it] } }
    val quickSlotIds: List<Id> get() = slots

    fun item(id: Id): Item? = itemMap[id]
    fun divider(id: Id): Divider? = dividerMap[id]
    fun itemsOn(divider: Id): List<Item> = items.filter { it.place.divider == divider }

    /** The one eraser (TOOL-01). */
    val eraser: Item? get() = items.firstOrNull { it.stationery.tool == ToolType.ERASER }

    /** Ink tools in bag order: divider by divider, then top to bottom, left to right. */
    fun inkTools(): List<Item> {
        val order = liveDividers.withIndex().associate { (i, d) -> d.id to i }
        return items.filter { it.stationery.tool != ToolType.ERASER && it.stationery.style != null }
            .sortedWith(compareBy({ order[it.place.divider] ?: Int.MAX_VALUE }, { it.place.yMm }, { it.place.xMm }))
    }

    fun apply(edit: Edit) { for (op in edit.ops) apply(op) }

    fun apply(op: Op) {
        when (op) {
            is Op.AddStationery -> itemMap[op.item.id] = Item(op.item, op.place)
            is Op.RemoveStationery -> itemMap.remove(op.item.id)
            is Op.SetStationeryStyle -> itemMap[op.item]?.let { itemMap[op.item] = Item(it.stationery.copy(style = op.to), it.place) }
            is Op.TrashStationery -> itemMap[op.item]?.let { itemMap[op.item] = Item(it.stationery.copy(trashedAt = op.to), it.place) }
            is Op.MoveItem -> itemMap[op.item]?.let { itemMap[op.item] = Item(it.stationery, op.to) }
            is Op.AddDivider -> dividerMap[op.divider.id] = op.divider
            is Op.RemoveDivider -> dividerMap.remove(op.divider.id)
            is Op.SetDivider -> dividerMap[op.to.id] = op.to
            is Op.AddSwatch -> swatchList.add(op.index.coerceIn(0, swatchList.size), op.argb)
            is Op.RemoveSwatch -> if (op.index in swatchList.indices) swatchList.removeAt(op.index)
            is Op.SetQuickSlots -> slots = op.to
            else -> Unit
        }
    }
}
