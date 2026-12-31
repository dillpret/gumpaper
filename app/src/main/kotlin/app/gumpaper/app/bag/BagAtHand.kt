package app.gumpaper.app.bag

import android.content.Context
import android.graphics.Rect
import android.graphics.RectF
import android.view.Gravity
import android.view.View
import android.widget.FrameLayout
import android.widget.FrameLayout.LayoutParams
import android.widget.PopupWindow
import app.gumpaper.app.ui.Ui
import app.gumpaper.core.Id
import app.gumpaper.core.bag.BagContents
import app.gumpaper.core.bag.SatchelLook
import app.gumpaper.core.model.ToolLook
import app.gumpaper.core.model.ToolType

/**
 * The bag itself within reach while a part of it is decorated up close or a sticker is drawn
 * (BAG-17; owner, 2026-12-23: "decorating the bag should feel like writing in a notebook"): the same
 * satchel at the same edge as over a page, with the quick slots and the eraser, and the same open
 * bag behind its buckle, which opens beside the work and stays open until its buckle or Back shuts
 * it (BAG-22). Tools are only picked here, never moved.
 */
internal class BagAtHand(
    private val over: FrameLayout,
    private val bag: Bag,
    /** How it lies open beside the work (BAG-22): it stays open from pick to pick. */
    private val beside: BagBeside,
    /** It was opened or shut, so the free part of the desk is another. */
    private val onMoved: () -> Unit = {},
    private val pick: (BagContents.Item) -> Unit,
) {
    /** What the bag holds and how it looks, the same for everything opened over the workshop. */
    class Bag(
        val contents: () -> BagContents,
        val art: BagArt,
        val look: () -> SatchelLook,
        val leftHanded: Boolean,
        /** Where the bag lies open under it: it opens there the first time, and after that where it was last left (BAG-05). */
        start: () -> BagPlace,
        val books: () -> List<BookCover>,
        val eraser: EraserSize,
        val prints: (Id) -> Int,
        val onCollection: (Id) -> Unit,
        /** Whether a finger draws too: only until a stylus has been used. */
        val fingersWrite: () -> Boolean,
    ) {
        /** The tool last in hand up close, which the next piece begins with. */
        internal var inHand: Id? = null
        private var left: BagPlace? = null
        private val first by lazy(start)
        internal var place: BagPlace
            get() = left ?: first
            set(v) { left = v }
    }

    private val context: Context get() = over.context
    /** A ruler out of the bag, over what is decorated or drawn. */
    val ruler: RulerOut = RulerOut(context, bag.contents, bag.art.styleOf) { satchel.out = it; openBag?.out = it }.also { it.overlay.fingersDraw = bag.fingersWrite }
    /** A ruler comes out or goes back whatever is in hand; anything else is taken in hand. */
    private val onPick: (BagContents.Item) -> Unit = { slotHolder.close(); if (!beside.refuses(it)) if (it.stationery.tool == ToolType.RULER) ruler.pick(it) else pick(it) }
    val satchel: SatchelView = SatchelView(context, bag.contents, bag.art, onPick, { slotHolder.close(); open() }, bag.onCollection, bag.prints) { slotHolder.toggle(it) }.also { v ->
        v.look = bag.look(); v.elevation = Ui.dp(context, SlotHolder.SATCHEL_DP)
        // CTRL-02: left-handed, it hangs on the other side, mirrored.
        if (bag.leftHanded) v.scaleX = -1f
        val gap = Ui.dp(context, 10f).toInt()
        over.addView(v, LayoutParams(LayoutParams.WRAP_CONTENT, LayoutParams.WRAP_CONTENT, Gravity.TOP or side(bag.leftHanded)).apply { leftMargin = gap; rightMargin = gap })
    }

    /** A holder out of a quick slot, open under the satchel (BAG-21). */
    internal val slotHolder: SlotHolder by lazy { SlotHolder(over, satchel, bag.contents, bag.art, onPick) }
    /** The open bag (test hook), or null. */
    var openBag: OpenBagView? = null
        private set
    private var sizes: PopupWindow? = null

    /** Lays the ruler over [paper], which fills this, held by what [look] says is in hand at [pxPerMm] (null: nothing that draws). */
    fun rule(paper: View, look: () -> ToolLook?, draws: () -> Boolean, pxPerMm: () -> Float) {
        val on = paper.parent as FrameLayout
        on.addView(ruler.overlay, on.indexOfChild(paper) + 1, LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.MATCH_PARENT))
        ruler.over(paper)
        ruler.overlay.rules = draws
        ruler.overlay.clearance = { _, _ -> RulerOut.halfWidth(look(), pxPerMm(), bag.eraser.px()) }
    }

    /** Clear of the status bar. */
    fun inset(top: Int) { (satchel.layoutParams as LayoutParams).let { if (it.topMargin != top) { it.topMargin = top; satchel.layoutParams = it } } }

    /** The tool in hand: raised in its loop, or hanging beside the satchel. */
    fun holding(item: BagContents.Item) { satchel.visitor = item; satchel.chosen = item.stationery.id; openBag?.let { it.visitor = item; it.chosen = item.stationery.id } }

    /** The bag has changed. */
    fun refresh() { ruler.refresh(); satchel.look = bag.look(); satchel.requestLayout(); openBag?.invalidate() }

    /** Out of the way while something is typed, the bag as open as it was. */
    fun shown(on: Boolean) {
        slotHolder.close()
        val seen = if (on) View.VISIBLE else View.INVISIBLE
        openBag?.visibility = seen; satchel.visibility = if (openBag == null) seen else View.INVISIBLE
        ruler.overlay.visibility = if (on && ruler.id != null) View.VISIBLE else View.INVISIBLE
    }

    /** What the open bag leaves free of [v], a view in what it lies over, in its own pixels. */
    fun free(v: View): RectF {
        val r = if (openBag == null) RectF(0f, 0f, over.width.toFloat(), over.height.toFloat()) else beside.leaves(over.width, over.height)
        val at = Rect(); if (v !== over && v.isLaidOut) over.offsetDescendantRectToMyCoords(v, at)
        r.offset(-at.left.toFloat(), -at.top.toFloat())
        return r.apply { if (!intersect(0f, 0f, v.width.toFloat(), v.height.toFloat())) set(0f, 0f, v.width.toFloat(), v.height.toFloat()) }
    }

    /** Opens the whole bag out of the satchel, to pick from. */
    fun open(): OpenBagView = openBag ?: run {
        sizes?.dismiss()
        val place = bag.place.within(bag.contents()).also { bag.place = it }
        OpenBagView(context, bag.contents, bag.art, place.divider, place.holder,
            onPick = { onPick(it) }, onDivider = { bag.place = BagPlace(it) }, onContainer = { bag.place = BagPlace(bag.place.divider, it) }, onWorkshop = {}, onDismiss = ::close,
            bibles = bag.books,
            from = if (satchel.width == 0) null else OpenBagView.SatchelOrigin(
                if (bag.leftHanded) satchel.right - satchel.flapLeft - CoverFlap.W * satchel.k else satchel.left + satchel.flapLeft,
                satchel.top + satchel.flapBottom, satchel.k),
            look = bag.look(), chosen = satchel.chosen, out = satchel.out, activeLeft = beside.leftHanded, onCollection = bag.onCollection, prints = bag.prints, beside = beside,
        ).also { v ->
            openBag = v; v.visitor = satchel.visitor; v.elevation = Ui.dp(context, 30f)
            over.addView(v, LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.MATCH_PARENT))
            satchel.visibility = View.INVISIBLE
            onMoved()
        }
    }

    private fun close() { back() }
    /** Shuts it, and any holder out of a quick slot. */
    fun shut() { while (back()) Unit }

    /** Back: closes the open bag or holder, if one is open. */
    fun back(): Boolean {
        if (slotHolder.close()) return true
        val v = openBag ?: return false
        openBag = null
        v.close { over.removeView(v); if (openBag == null) satchel.visibility = View.VISIBLE }
        onMoved()
        return true
    }

    /** The eraser was picked again while in hand (BAG-11). */
    fun offerEraserSizes() {
        sizes?.dismiss()
        val id = bag.contents().eraser?.stationery?.id
        val tip = id?.let { openBag?.tipOf(it) }
        sizes = if (tip != null) bag.eraser.offer(over, tip.x, tip.y) else bag.eraser.offer(over, satchel, id, bag.leftHanded)
    }

    fun release() { sizes?.dismiss() }

    companion object {
        /** The side of the hand that does not write, where the satchel hangs. */
        fun side(leftHanded: Boolean) = if (leftHanded) Gravity.END else Gravity.START
    }
}
