package app.gumpaper.app.bag

import android.graphics.PointF
import android.view.MotionEvent
import app.gumpaper.app.surface.Floating
import app.gumpaper.app.surface.LiveInk
import app.gumpaper.app.surface.Pen
import app.gumpaper.app.surface.PenWriter
import app.gumpaper.app.ui.Ui
import app.gumpaper.core.Id
import app.gumpaper.core.model.Divider
import app.gumpaper.core.model.LetterStyle
import app.gumpaper.core.model.SHEET_TOOLS
import app.gumpaper.core.model.ToolType
import kotlin.math.hypot

/**
 * The worktable in Decorate mode (BAG-19): touches use the tool in hand on the bag, writing
 * ([BagWriting]) or pulling tape ([BagTaping]), and a tap turns to a tab, takes a tool or opens a holder.
 * Nothing is moved. Apart from the worktable's own way of seeing it needs nothing of [Arranging], so
 * that decorating can move to a place of its own (BAG-22).
 */
internal class Decorating(val table: Worktable) {
    val shop = table.shop
    private val face = table.face
    private val spots = table.spots
    private val contents get() = shop.contents

    /**
     * The same pen pipeline as Bible pages and margin sections (owner 2026-12-20): the same wet ink,
     * the same eraser cutting strokes instead of rubbing them out whole. The ink is kept on its wearer.
     */
    val live by lazy { LiveInk(table, shop.art.meshes, null) }
    val writer by lazy { PenWriter(null, null, null) { shop.art.brushOf(it) ?: error("missing brush style $it") } }
    /** Draws the strip being pulled. */
    val floating by lazy { Floating(shop.art.objects, shop.art.bag, shop.art.meshes) { emptyList() } }
    /** What was written on last and when, for the dot that follows. */
    private var wroteOn: Id? = null; private var wroteAt = 0L

    private val inHand: ToolType? get() = shop.heldTool()?.stationery?.tool

    fun begin(e: MotionEvent): TableGesture {
        val at = table.camera.toMm(e.x, e.y); val rubber = e.getToolType(0) == MotionEvent.TOOL_TYPE_ERASER
        val tool = inHand
        if (rubber || tool != null && !tool.isLaid()) write(e, at, rubber || tool == ToolType.ERASER)?.let { return it }
        return when {
            tool == ToolType.TAPE && !rubber -> BagTaping(this, e, at)
            // Lettering and stickers aren't drawn with: a tap says where they go, or does what a tap always does here.
            tool.isLaid() -> TapDown(this, e)
            else -> ToolTap(this)
        }
    }

    /** What is laid on the bag instead of drawn on it. */
    private fun ToolType?.isLaid() = this == ToolType.LETTERING || this in SHEET_TOOLS

    /** A line begun at [at], or null when nothing there takes ink or the tool in hand has none. */
    private fun write(e: MotionEvent, at: PointF, rubbing: Boolean): BagWriting? {
        if (table.strip.contains(e.x, e.y) || table.basket.contains(e.x, e.y)) return null
        val on = spots.inkAt(at.x, at.y) ?: return null
        val pen = shop.heldTool()?.stationery?.let { s -> s.style?.let { id -> shop.art.brushOf(id)?.let { Pen(it, id, s.keepsake) } } }
        return BagWriting(this, on, e).takeIf { it.begin(e, pen, rubbing) }
    }

    fun wrote(on: Id, at: Long) { wroteOn = on; wroteAt = at }
    /** Whether a tap at time [t] belongs to the line just written on [on], as the dot over an i. */
    fun dots(on: Id, t: Long) = on == wroteOn && t - wroteAt < DOT_MS

    /** Whether a tap at a face point does something here besides leaving a dot. */
    fun tapActs(at: PointF): Boolean {
        (spots.tabAt(at.x, at.y, addTab = false) as? Divider)?.let { return it.id != shop.divider }
        spots.toolAt(at.x, at.y)?.let { return it.stationery.id != shop.heldTool()?.stationery?.id }
        return spots.holderAt(at.x, at.y)?.container?.kind?.opens == true
    }

    /** A tap: turns to another divider, takes a tool in hand (owner, 2026-12-20), lays what is in hand, or opens or closes a holder. */
    fun tap(e: MotionEvent) {
        val at = table.camera.toMm(e.x, e.y)
        (spots.tabAt(at.x, at.y, addTab = false) as? Divider)?.let { if (it.id != shop.divider) shop.showDivider(it.id); return }
        spots.toolAt(at.x, at.y)?.let { shop.takeUp(it); return }
        if (e.getToolType(0) == MotionEvent.TOOL_TYPE_FINGER && reach(at)) return
        if (layAt(at)) return
        spots.holderAt(at.x, at.y)?.takeIf { it.container.kind.opens }?.let { h -> shop.openContainer = h.container.id.takeIf { it != shop.openContainer } }
    }

    /** Something laid on the bag at a face point, brought up close with its handles out: true when there was something. */
    private fun reach(at: PointF): Boolean {
        val a = spots.acrossAt(at.x, at.y) ?: return false
        if (spots.holderAt(at.x, at.y) != null) return false
        val (x, y) = a.local(at.x, at.y).map { it.toDouble() }
        val there = shop.art.decor.decor(a.id, contents.decorOn(a.id)).pieces.lastOrNull { p -> p.item.placement.toLocal(x, y).let { p.item.holds(it.x, it.y) } } ?: return false
        val board = upClose(a.book)
        board?.show(there.id)
        return board != null
    }

    /** [book], or with none the divider shown, up close. */
    private fun upClose(book: BagBook?) = if (book != null) shop.decorateBook(book.cover, book.cover.spineOut) else shop.divider?.let(contents::divider)?.let(shop::decorateDivider)

    /** With lettering, a sticker, paper or tape in hand, takes it to the book or divider tapped (BAG-19). */
    private fun layAt(at: PointF): Boolean {
        val held = shop.heldTool()?.takeIf { it.stationery.tool.isLaid() } ?: return false
        if (spots.holderAt(at.x, at.y) != null) return false
        if (held.stationery.tool == ToolType.TAPE) {
            if (spots.acrossAt(at.x, at.y) == null) return false
            shop.note("Pull the tape from where it starts to where it ends."); return true
        }
        val style = held.stationery.style?.let(shop.art.styleOf) ?: return false
        val book = spots.bookAt(at.x, at.y)
        if (book == null && !spots.onFace(at.x, at.y)) return false
        val (x, y) = book?.local(at.x, at.y) ?: floatArrayOf(at.x, at.y)
        val board = upClose(book)
        // Once it is laid out and knows its size.
        board?.post {
            if (shop.decorBoard !== board || board.editor != null) return@post
            if (style is LetterStyle) board.begin(x.toDouble(), y.toDouble(), style) else board.lay(held, x.toDouble(), y.toDouble())
        }
        return true
    }

    /** Whether [e] is still where the finger or pen came down. */
    fun tapped(e: MotionEvent, downX: Float, downY: Float) = hypot(e.x - downX, e.y - downY) < Ui.dp(table.context, TAP_DP)

    private companion object {
        /** A tap of the pen this soon after a line on the same thing is a dot. */
        const val DOT_MS = 1500L
        const val TAP_DP = 12f
    }
}

/** Lettering, a sticker or paper in hand: only a tap does anything. */
private class TapDown(private val mode: Decorating, e: MotionEvent) : TableGesture() {
    private val downX = e.x; private val downY = e.y
    override fun up(e: MotionEvent) { if (mode.tapped(e, downX, downY)) mode.tap(e) }
}

/** Off all that can be written on: a tool where the finger lifts is taken in hand, or is there already. */
private class ToolTap(private val mode: Decorating) : TableGesture() {
    override fun up(e: MotionEvent) {
        val at = mode.table.camera.toMm(e.x, e.y); val spots = mode.table.spots
        val tool = spots.toolAt(at.x, at.y) ?: mode.shop.heldTool()?.takeIf { mode.table.onInHand(at.x, at.y) }
        // A holder in a quick slot opens over the divider, or closes (BAG-21).
        if (tool != null) mode.shop.takeUp(tool) else spots.holderAt(at.x, at.y)?.takeIf { it.container.kind.fitsSlot }?.let { h -> mode.shop.openContainer = h.id.takeIf { it != mode.shop.openContainer } }
    }
}
