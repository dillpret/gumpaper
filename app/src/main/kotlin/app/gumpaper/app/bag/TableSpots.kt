package app.gumpaper.app.bag

import android.graphics.Canvas
import android.graphics.PointF
import app.gumpaper.core.Id
import app.gumpaper.core.MmRect
import app.gumpaper.core.bag.Arrange
import app.gumpaper.core.bag.BagContents
import app.gumpaper.core.bag.BagInk
import app.gumpaper.core.bag.LabelInk
import app.gumpaper.core.model.Divider

/** What lies at a face point of the open bag, in millimetres: for taps and drags, for ink and for tape. */
internal class TableSpots(private val table: Worktable) {
    private val shop = table.shop
    private val face = table.face
    private val contents get() = shop.contents

    fun itemInOpen(mx: Float, my: Float) = face.itemInOpen(contents, shop.divider, shop.openContainer, mx, my)
    fun itemAt(mx: Float, my: Float) = face.itemAt(contents, shop.divider, mx, my)
    /** The holder there: lying on the divider, open over it, or small in a quick slot (BAG-21). */
    fun holderAt(mx: Float, my: Float): BagContents.Holder? = flapSlotAt(mx, my)?.let { contents.onFlap.getOrNull(it) as? BagContents.Holder } ?: face.containerAt(contents, shop.divider, shop.openContainer, mx, my)
    fun bookAt(mx: Float, my: Float) = face.bookAt(contents, shop.divider, shop.openContainer, table.books, mx, my)
    /** The divider whose tab is there, "+" for the add tab, or null. */
    fun tabAt(mx: Float, my: Float, addTab: Boolean): Any? = face.tabAt(contents, mx, my, addTab)
    fun onEditPill(at: PointF) = shop.openContainer != null && face.onEditPill(contents, shop.divider, shop.openContainer, at.x, at.y)

    private fun loopAt(mx: Float, my: Float, downTo: Float): Int? =
        CoverFlap.slotAt(mx, my - WorkshopView.HINGE).takeIf { it >= 0 && my < WorkshopView.HINGE + CoverFlap.POKE + downTo }
    /** The quick slot there, down to the tip of what is in it, or null. */
    fun flapSlotAt(mx: Float, my: Float): Int? = loopAt(mx, my, CoverFlap.RAISE + 2f)
    /** The quick slot something let go there falls into, or null. */
    fun dropSlotAt(mx: Float, my: Float): Int? = loopAt(mx, my, 4f)

    /** The tool there: in a quick slot, in a holder that shows its tools, or loose. */
    fun toolAt(mx: Float, my: Float): BagContents.Item? {
        flapSlotAt(mx, my)?.let { return contents.onFlap.getOrNull(it) as? BagContents.Item }
        return itemInOpen(mx, my) ?: itemAt(mx, my)
    }

    /** The outlines of all that lies on the divider but the thing [but]. */
    fun outlines(but: Id): List<MmRect> {
        val d = shop.divider ?: return emptyList()
        val out = ArrayList<MmRect>()
        for (o in contents.itemsOn(d)) if (o.stationery.id != but) {
            val s = ToolSize.of(o.stationery.tool)
            out += Arrange.turnedBox(o.place.xMm, o.place.yMm, s.widthMm.toDouble(), s.lengthMm.toDouble(), o.place.rotDeg)
        }
        for (h in contents.containersOn(d)) if (h.container.id != but) face.bounds(contents, h, h.container.id == shop.openContainer).let { b ->
            out += MmRect(b.left.toDouble(), b.top.toDouble(), b.right.toDouble(), b.bottom.toDouble())
        }
        for (b in table.books) if (b.id != but) out += Arrange.turnedBox(b.place.xMm, b.place.yMm, b.wMm.toDouble(), BookArt.H.toDouble(), b.place.rotDeg)
        return out
    }

    // ---- What takes ink ----

    /**
     * What takes ink there (owner, 2026-12-19: use stationery on the bag the same way as on a page): a tab,
     * a book, a tool's name tape, the front of a pocket, or the face beneath them all.
     */
    fun inkAt(mx: Float, my: Float): DecorBoard.Spot? = tabInk(mx, my) ?: bookInk(mx, my) ?: nameTape(mx, my) ?: frontInk(mx, my) ?: faceInk(mx, my)

    private fun tabInk(mx: Float, my: Float): DecorBoard.Spot? {
        val d = tabAt(mx, my, addTab = false) as? Divider ?: return null
        val x0 = (BagFace.FACE_W - BagFace.TAB_W).toFloat() * d.tabX; val w = BagFace.TAB_W.toFloat(); val h = BagFace.TAB_H.toFloat()
        return DecorBoard.Spot(d.id, contents.label(d.id).toObject(1.5f, 1f, w - 1.5f, h + 1f)) { x, y -> floatArrayOf(x - x0, y + h) }
    }

    private fun bookInk(mx: Float, my: Float): DecorBoard.Spot? {
        val at = bookAt(mx, my) ?: return null
        val b = at.cover
        return if (b.spineOut) DecorBoard.Spot(BagInk.spineOf(b.book.id), b.spineLabel.toObject(1f, 1f, 2f, 2f), at::local)
        else DecorBoard.Spot(b.book.id, BookArt.inkOn(b.label), at::local)
    }

    /** A tool without a name tape there takes none: the ink goes on what is beneath it, hidden by the tool. */
    private fun nameTape(mx: Float, my: Float): DecorBoard.Spot? {
        val held = itemInOpen(mx, my)
        val item = held ?: itemAt(mx, my) ?: return null
        val id = item.stationery.id; val tool = item.stationery.tool
        val label = contents.label(id)
        if (label.space != LabelInk.Space.OBJECT && label.isEmpty) return null
        val local = if (held != null) face.slotOf(contents, face.holderOf(contents, held)!!, id, shop.openContainer)!!.let { (x, y) -> turnedBack(x, y, 0f) }
            else turnedBack(item.place.xMm.toFloat(), item.place.yMm.toFloat(), item.place.rotDeg)
        val p = local(mx, my)
        val s = ToolSize.of(tool)
        if (!s.nameTape().contains(p[0], p[1])) return null
        val len = s.lengthMm * 0.34f - 1.2f; val thick = s.widthMm * 0.92f - 0.8f; val cy = s.lengthMm * 0.46f + s.lengthMm * 0.17f
        return DecorBoard.Spot(id, label.toObject(-thick / 2, cy - len / 2, thick / 2, cy + len / 2, turned = true), local)
    }

    /** Face points in the own millimetres of something at ([x0], [y0]) turned by [rotDeg]. */
    private fun turnedBack(x0: Float, y0: Float, rotDeg: Float) = { x: Float, y: Float ->
        val a = Math.toRadians(-rotDeg.toDouble()); val dx = x - x0; val dy = y - y0
        floatArrayOf((dx * Math.cos(a) - dy * Math.sin(a)).toFloat(), (dx * Math.sin(a) + dy * Math.cos(a)).toFloat())
    }

    private fun frontInk(mx: Float, my: Float): DecorBoard.Spot? {
        val h = holderAt(mx, my) ?: return null
        val on = face.front(contents, h, h.container.id == shop.openContainer)?.takeIf { it.contains(mx, my) } ?: return null
        return DecorBoard.Spot(h.container.id, contents.label(h.container.id).toObject(0f, 0f, 1f, 1f)) { x, y -> floatArrayOf(x - on.left, y - on.top) }
    }

    private fun faceInk(mx: Float, my: Float): DecorBoard.Spot? {
        val d = shop.divider?.takeIf { onFace(mx, my) } ?: return null
        val owner = BagInk.faceOf(d)
        return DecorBoard.Spot(owner, contents.label(owner).toObject(0f, 0f, 1f, 1f)) { x, y -> floatArrayOf(x, y) }
    }

    fun onFace(mx: Float, my: Float) = mx in 0f..BagFace.FACE_W.toFloat() && my in 0f..BagFace.FACE_H.toFloat()

    // ---- What tape and stickers lie on ----

    /** A part of the bag that things are laid on: its key and size, its colour, and the [book] it is, or null for the divider's face. */
    class Across(val id: Id, val widthMm: Float, val heightMm: Float, val argb: Int, val book: BagBook? = null) {
        /** A Keepsake counts only on a cover. */
        val cover get() = book != null && !book.cover.spineOut
        /** A face point in its own millimetres. */
        fun local(mx: Float, my: Float): FloatArray = book?.local(mx, my) ?: floatArrayOf(mx, my)
        /** Turns a canvas in face millimetres to its own. */
        fun into(canvas: Canvas) {
            if (book == null) return
            canvas.translate(book.place.xMm.toFloat(), book.place.yMm.toFloat()); canvas.rotate(book.place.rotDeg); canvas.translate(-widthMm / 2, 0f)
        }
    }

    fun acrossAt(mx: Float, my: Float): Across? {
        table.books.lastOrNull { it.contains(mx, my) }?.let { b ->
            return Across(if (b.cover.spineOut) BagInk.spineOf(b.id) else b.id, b.wMm, BookArt.H, b.cover.coverArgb, b)
        }
        val d = shop.divider?.takeIf { onFace(mx, my) }?.let(contents::divider) ?: return null
        return Across(BagInk.faceOf(d.id), BagFace.FACE_W.toFloat(), BagFace.FACE_H.toFloat(), d.argb)
    }
}
