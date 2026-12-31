package app.gumpaper.app.bag

import android.graphics.Canvas
import android.graphics.PointF
import app.gumpaper.app.data.refusal
import app.gumpaper.core.Id
import app.gumpaper.core.MmRect
import app.gumpaper.core.bag.Arrange
import app.gumpaper.core.bag.BagContents
import app.gumpaper.core.model.BookKind
import app.gumpaper.core.model.ContainerKind
import app.gumpaper.core.model.Place
import app.gumpaper.core.model.ToolType

/**
 * Where something carried is let go: the finger at the face point [at], the thing's own point at ([xMm],
 * [yMm]) turned by [rotDeg], over the quick slot [slot], the [basket] or another divider's [tab], if any.
 */
internal class Drop(val at: PointF, val xMm: Float, val yMm: Float, val rotDeg: Float, val slot: Int?, val basket: Boolean, val tab: Id?)

/** Something of the bag that a finger can carry ([Lift]), and what comes of tapping it or letting it go. */
internal abstract class Carried(protected val table: Worktable, val id: Id,
    /** Its own point as it lies: the middle of a tool's or book's top edge, or a holder's corner. */
    val xMm: Float, val yMm: Float, val rotDeg: Float = 0f) {
    protected val shop get() = table.shop
    protected val workshop get() = table.shop.workshop
    protected val contents get() = table.shop.contents
    protected val face get() = table.face

    /** Whether a second finger turns it. */
    open val turns get() = true
    /** Whether a quick slot takes it. */
    open val fitsSlots get() = false
    /** The holder it would go into at [at]. */
    open fun goesInto(at: PointF): BagContents.Holder? = null
    /** Its outline with its own point at ([x], [y]) and turned by [rot], for lining it up. */
    abstract fun outline(x: Double, y: Double, rot: Float): MmRect?
    abstract fun draw(canvas: Canvas, x: Float, y: Float, rot: Float)
    /** Tapped at the view's pixel ([x], [y]). */
    abstract fun tap(x: Float, y: Float)
    abstract fun drop(d: Drop)

    /** Clips tool or holder [tool] into the loop [slot] on the cover flap, or moves it along there (BAG-06). */
    protected fun clipIn(tool: Id, slot: Int) {
        if (!workshop.putInQuickSlot(tool, slot) && !contents.inQuickSlot(tool)) shop.note("The quick slots are full, and the eraser always keeps its own.")
    }
}

/** A tool, pad or sticker: loose, or out of its holder or its loop on the flap. */
internal class CarriedTool(table: Worktable, item: BagContents.Item, x: Float, y: Float, rot: Float = 0f) : Carried(table, item.stationery.id, x, y, rot) {
    private val tool = item.stationery.tool
    private val size = ToolSize.of(tool)
    private fun now() = contents.item(id)

    override val turns get() = tool != ToolType.ERASER
    override val fitsSlots get() = true

    override fun goesInto(at: PointF): BagContents.Holder? {
        val home = now()?.place?.container
        return table.spots.holderAt(at.x, at.y)?.takeIf { it.container.id != home || contents.inQuickSlot(id) }
    }

    override fun outline(x: Double, y: Double, rot: Float) = Arrange.turnedBox(x, y, size.widthMm.toDouble(), size.lengthMm.toDouble(), rot)
    override fun draw(canvas: Canvas, x: Float, y: Float, rot: Float) {
        now()?.let { face.drawItem(canvas, tool, it.stationery.style, x, y, rot, true, contents.label(id), id) }
    }
    override fun tap(x: Float, y: Float) = table.menus.item(id, x, y)

    override fun drop(d: Drop) {
        val item = now() ?: return
        when {
            d.slot != null -> clipIn(id, d.slot)
            // The eraser always keeps a quick slot (owner, 2026-12-20): anywhere else, it springs back.
            tool == ToolType.ERASER -> shop.note("The eraser always stays in a quick slot.")
            d.basket -> if (tool == ToolType.RULER) shop.note("There is one ruler, and it always stays in your bag.") else workshop.trash(id)
            workshop.pocketOf(id) != null -> goHome(item)
            d.tab != null -> if (item.place.container != null) workshop.takeOut(id, Place(d.tab, BagFace.FACE_W / 2, 30.0)) else workshop.move(id, item.place.copy(divider = d.tab))
            else -> {
                val into = goesInto(d.at)
                if (into != null) { if (!workshop.putIn(id, into.container.id)) shop.note(refusal(into.container.kind)) }
                // Back over the holder it is in, it stays there.
                else if (table.spots.holderAt(d.at.x, d.at.y) == null) lay(item, d)
            }
        }
    }

    /** A Keepsake out of its quick slot always goes home to its pocket (TAG-05). */
    private fun goHome(item: BagContents.Item) {
        workshop.takeOutOfQuickSlot(id, item.place)
        if (item.place.divider != shop.divider) shop.note("It went back to its pocket on its own divider.")
    }

    /** Why a holder of [kind] won't take it. */
    private fun refusal(kind: ContainerKind) = when {
        kind == ContainerKind.KEEPSAKE -> "A clipping pocket only holds its own Keepsake."
        kind == ContainerKind.STICKER_BOOK -> "The sticker book only holds stickers."
        kind == ContainerKind.TYPE_CASE -> "The type case only holds lettering styles."
        tool == ToolType.LETTERING -> "Lettering styles go in a type case. They can also lie on the divider or go in a quick slot."
        kind == ContainerKind.TAPE_RING -> "The tape ring only holds rolls of tape."
        tool == ToolType.TAPE -> "Rolls of tape go on a tape ring. They can also lie on the divider or go in a quick slot."
        !kind.holds(tool) -> "That is too wide to go in there. It can lie on the divider or go in a quick slot."
        else -> "A loop holds one tool."
    }

    /** Lays it on the face, turned as it was carried: its turned outline is pushed back inside the edges. */
    private fun lay(item: BagContents.Item, d: Drop) {
        var x = d.xMm.toDouble(); var y = d.yMm.toDouble()
        val box = outline(x, y, d.rotDeg)
        x += maxOf(0.0, -box.minX) - maxOf(0.0, box.maxX - BagFace.FACE_W)
        y += maxOf(0.0, -box.minY) - maxOf(0.0, box.minY - (BagFace.FACE_H - 20.0))
        // Out of its loop on the flap, it lies on the face shown.
        if (contents.inQuickSlot(id)) workshop.takeOutOfQuickSlot(id, Place(shop.divider ?: item.place.divider, x, y, d.rotDeg))
        else if (item.place.container != null) workshop.takeOut(id, Place(shop.divider ?: item.place.divider, x, y, d.rotDeg))
        else workshop.move(id, item.place.copy(xMm = x, yMm = y, rotDeg = d.rotDeg))
    }
}

/** A pouch, roll, pocket, loop, book of stickers, ring or case, with what is in it. */
internal class CarriedHolder private constructor(table: Worktable, id: Id, x: Float, y: Float, private val keepsake: Id?) : Carried(table, id, x, y) {
    private val open get() = id == shop.openContainer
    private fun now() = contents.container(id)

    override val turns get() = false
    /** Pulled up to the cover flap, a holder goes in whole (BAG-21); a clipping pocket stays where it is and its Keepsake is clipped in (BAG-06). */
    override val fitsSlots get() = contents.keepsake(id) != null || now()?.container?.kind?.fitsSlot == true

    override fun outline(x: Double, y: Double, rot: Float) = now()?.let { h -> face.bounds(contents, h, open).let { b -> MmRect(x, y, x + b.width(), y + b.height()) } }
    override fun draw(canvas: Canvas, x: Float, y: Float, rot: Float) { now()?.let { face.drawLifted(canvas, contents, it, open, x, y) } }

    /**
     * A tap opens or closes a pouch, roll or pocket in place (its menu is on the edit pill, owner 2026-12-20);
     * loops never close, so a tap gives their menu, or that of the Keepsake tapped in one.
     */
    override fun tap(x: Float, y: Float) {
        val h = now() ?: return
        val at = table.camera.toMm(x, y)
        when {
            keepsake != null -> table.menus.item(keepsake, x, y)
            !h.container.kind.opens -> table.menus.holder(id, x, y)
            open && face.leafAt(contents, shop.divider, id, at.x, at.y) -> table.refresh()
            else -> shop.openContainer = if (open) null else id
        }
    }

    override fun drop(d: Drop) {
        val h = now() ?: return
        val kept = contents.keepsake(id)?.stationery?.id?.takeIf { h.container.kind == ContainerKind.KEEPSAKE }
        when {
            kept != null && d.slot != null -> clipIn(kept, d.slot)
            d.slot != null && fitsSlots -> { if (open) shop.openContainer = null; clipIn(id, d.slot) }
            d.basket -> if (kept != null) workshop.trash(kept) else table.menus.trashHolder(h)
            d.tab != null -> lay(h.place.copy(divider = d.tab))
            else -> {
                val (x, y) = if (open) face.placeForOpenAt(contents, h, d.xMm, d.yMm) else d.xMm.toDouble() to d.yMm.toDouble()
                lay(Place(shop.divider ?: h.place.divider, x.coerceIn(0.0, BagFace.FACE_W - 20), y.coerceIn(0.0, BagFace.FACE_H - 30)))
            }
        }
    }

    private fun lay(to: Place) { if (!workshop.takeOutOfQuickSlot(id, to)) workshop.move(id, to) }

    companion object {
        /** [h] as it lies, open or shut; pressed on its [keepsake], if that is what was under the finger. */
        fun of(table: Worktable, h: BagContents.Holder, open: Boolean, keepsake: Id? = null): CarriedHolder {
            val b = table.face.bounds(table.shop.contents, h, open)
            return CarriedHolder(table, h.container.id, b.left, b.top, keepsake)
        }
    }
}

/** A Bible or notebook (BAG-02, BAG-03). */
internal class CarriedBook(table: Worktable, private val book: BagBook) : Carried(table, book.id, book.place.xMm.toFloat(), book.place.yMm.toFloat(), book.place.rotDeg) {
    override fun outline(x: Double, y: Double, rot: Float) = Arrange.turnedBox(x, y, book.wMm.toDouble(), BookArt.H.toDouble(), rot)
    override fun draw(canvas: Canvas, x: Float, y: Float, rot: Float) =
        book.draw(canvas, face, book.place.copy(xMm = x.toDouble(), yMm = y.toDouble(), rotDeg = rot), lifted = true)
    override fun tap(x: Float, y: Float) = table.menus.book(book, x, y)

    /** On the bin it asks, on another tab it moves there, else it lies where it is. */
    override fun drop(d: Drop) {
        val b = book.cover.book
        when {
            d.basket -> if (b.kind == BookKind.NOTEBOOK) shop.confirmTrashNotebook(b) else shop.confirmTrashBible(b)
            d.tab != null -> shop.bookToDivider(book, d.tab)
            else -> shop.placeBook(book, shop.onFace(book.place.copy(xMm = d.xMm.toDouble(), yMm = d.yMm.toDouble(), rotDeg = d.rotDeg), book.wMm.toDouble(), BookArt.H.toDouble()))
        }
    }
}
