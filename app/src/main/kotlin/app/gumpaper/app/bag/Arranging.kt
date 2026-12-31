package app.gumpaper.app.bag

import android.graphics.PointF
import android.view.MotionEvent
import app.gumpaper.core.bag.BagContents
import app.gumpaper.core.bag.TabRow
import app.gumpaper.core.model.Divider
import kotlin.math.abs

/**
 * The worktable while the bag is arranged (BAG-15): a finger or pen carries tools, holders and books
 * about ([Lift]), slides tabs, and taps things for their menus.
 */
internal class Arranging(private val table: Worktable) {
    private val shop = table.shop
    private val face = table.face
    private val spots = table.spots

    fun begin(e: MotionEvent): TableGesture {
        // Every move is delivered as it happens rather than batched per frame, so the
        // lifted thing keeps up with the finger.
        table.requestUnbufferedDispatch(e)
        val at = table.camera.toMm(e.x, e.y)
        if (spots.onEditPill(at)) return PillPress(table)
        pressed(at)?.let { return Lift(table, it, e, at) }
        val tab = spots.tabAt(at.x, at.y, addTab = true) as? Divider
        return if (tab != null) TabSlide(table, tab, e.x) else TablePress(table)
    }

    /** What can be picked up at [at], or null. */
    private fun pressed(at: PointF): Carried? {
        val contents = shop.contents
        // A tool or holder lifted out of its loop on the cover flap; an empty loop is only the flap.
        spots.flapSlotAt(at.x, at.y)?.let { slot ->
            return when (val it = contents.onFlap.getOrNull(slot)) {
                is BagContents.Item -> CarriedTool(table, it, CoverFlap.slotX(slot), WorkshopView.HINGE + CoverFlap.toolTop(it))
                is BagContents.Holder -> CarriedHolder.of(table, it, open = it.id == shop.openContainer)
                null -> null
            }
        }
        spots.itemInOpen(at.x, at.y)?.let { item ->
            // A Keepsake takes its whole pocket along.
            shop.workshop.pocketOf(item.stationery.id)?.let { return CarriedHolder.of(table, it, open = true, keepsake = item.stationery.id) }
            val (x, y) = face.slotOf(contents, face.holderOf(contents, item)!!, item.stationery.id, shop.openContainer)!!
            return CarriedTool(table, item, x, y)
        }
        // What is opened lies over the rest.
        val holder = spots.holderAt(at.x, at.y)
        if (holder != null && holder.container.id == shop.openContainer) return CarriedHolder.of(table, holder, open = true)
        spots.itemAt(at.x, at.y)?.let { return CarriedTool(table, it, it.place.xMm.toFloat(), it.place.yMm.toFloat(), it.place.rotDeg) }
        if (holder != null) return CarriedHolder.of(table, holder, open = false)
        return spots.bookAt(at.x, at.y)?.let { CarriedBook(table, it) }
    }
}

/** The edit pill of the open pouch or roll: its menu, on lifting. */
internal class PillPress(private val table: Worktable) : TableGesture() {
    override fun up(e: MotionEvent) {
        if (table.spots.onEditPill(table.camera.toMm(e.x, e.y))) table.shop.openContainer?.let { table.menus.holder(it, e.x, e.y) }
    }
}

/** A press on nothing that can be carried: what a finger lifts from is used. */
internal open class TablePress(protected val table: Worktable) : TableGesture() {
    protected val shop get() = table.shop

    override fun up(e: MotionEvent) {
        val at = table.camera.toMm(e.x, e.y)
        when {
            table.basket.contains(e.x, e.y) -> shop.openWastebasket()
            // The buckle fastens the bag: its look and name.
            CoverFlap.onBuckle(at.x, at.y - WorkshopView.HINGE) -> shop.openSatchelPicker()
            table.strip.contains(e.x, e.y) -> {}
            else -> when (val t = table.spots.tabAt(at.x, at.y, addTab = true)) {
                "+" -> shop.addDivider()
                is Divider -> if (t.id == shop.divider) table.menus.divider(t, e.x, e.y) else shop.showDivider(t.id)
                else -> shop.openContainer = null
            }
        }
    }
}

/** A divider's tab, held to slide it along the top edge (owner, 2026-12-18: hold and drag), or tapped. */
internal class TabSlide(table: Worktable, private val tab: Divider, private val downX: Float) : TablePress(table) {
    /** Where it has been slid to, or null while it may still be a tap. */
    private var to: Float? = null

    override fun move(e: MotionEvent) {
        if (to == null && abs(e.x - downX) <= WOBBLE_PX) return
        to = (tab.tabX + (e.x - downX) / table.camera.k / (BagFace.FACE_W - BagFace.TAB_W).toFloat()).coerceIn(0f, TabRow.LAST).also { table.face.tabOverride = tab.id to it }
        table.invalidate()
    }

    override fun up(e: MotionEvent) {
        table.face.tabOverride = null
        to?.let { shop.workshop.restyleDivider(tab.id, tabX = it) } ?: super.up(e)
    }

    override fun cancel() { table.face.tabOverride = null }
}

/** How far, in pixels, a finger on the worktable may wander and still tap. */
internal const val WOBBLE_PX = 12
