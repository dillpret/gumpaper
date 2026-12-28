package app.gumpaper.app.bag

import android.graphics.Canvas
import android.graphics.PointF
import android.view.HapticFeedbackConstants
import android.view.MotionEvent
import app.gumpaper.core.model.Fastening
import app.gumpaper.core.model.Placed
import app.gumpaper.core.model.PlacedObject
import app.gumpaper.core.model.Sheet
import app.gumpaper.text.decor.Decor
import app.gumpaper.text.layout.BibleBinding

/** With a roll in hand, a strip is pulled straight across the bag, as over a page (BAG-19); a tap still turns tabs and picks tools. */
internal class BagTaping(private val mode: Decorating, e: MotionEvent, at: PointF) : TableGesture() {
    private val table = mode.table
    private val shop = mode.shop
    private val downX = e.x; private val downY = e.y
    private val tape = BagTape(table).also { it.ruled = { shop.ruler.overlay.line != null } }
    /** What the strip goes on, or null when nothing there takes tape. */
    private var across: TableSpots.Across? = null
    /** It began on a holder, which takes no tape. */
    private var overHolder = false

    init {
        table.requestUnbufferedDispatch(e)
        val roll = shop.heldTool()?.stationery?.style?.let(shop.art.styleOf) as? Sheet
        val on = table.spots.acrossAt(at.x, at.y)
        if (roll != null && on != null) {
            if (table.spots.holderAt(at.x, at.y) != null) overHolder = true
            else { across = on; on.local(at.x, at.y).let { tape.down(on.id, roll, on.widthMm, on.heightMm, it[0].toDouble(), it[1].toDouble()) } }
        }
    }

    private fun on(a: TableSpots.Across, e: MotionEvent) = table.camera.toMm(e.x, e.y).let { a.local(it.x, it.y) }

    override fun move(e: MotionEvent) {
        val a = across ?: return
        if (tape.strip == null && mode.tapped(e, downX, downY)) return
        on(a, e).let { tape.move(it[0].toDouble(), it[1].toDouble()) }
        table.invalidate()
    }

    override fun up(e: MotionEvent) {
        val a = across
        when {
            mode.tapped(e, downX, downY) -> { cancel(); mode.tap(e); return }
            a != null -> on(a, e).let { tape.up(it[0].toDouble(), it[1].toDouble()) }?.let { lay(a, it) }
            overHolder -> shop.note("Tape sticks to the bag and to covers. Start beside the holder.")
        }
        cancel()
    }

    override fun cancel() { tape.cancel(); table.still.release() }

    /** Lays the strip [o] on top of what lies on [a], as one step, with a firm tick when it holds something down (OBJECT-11). */
    private fun lay(a: TableSpots.Across, o: PlacedObject) {
        val there = shop.art.decor.decor(a.id, shop.contents.decorOn(a.id)).pieces
        val top = (there.maxOfOrNull { Placed.stackValue(it.item.stackKey) } ?: 0L) + 1
        val laid = o.copy(surface = o.surface.copy(orderKey = Placed.stackKeyOf(top)), keepsake = shop.heldTool()?.stationery?.keepsake.takeIf { a.cover })
        shop.workshop.setDecor(a.id, Decor.of(there + Decor.Piece(laid)))
        if (Fastening(there.map { it.item } + laid).stuckTo(laid.id).size > 1) table.performHapticFeedback(HapticFeedbackConstants.CONTEXT_CLICK)
    }

    /** The bag as it was, under the strip. */
    override val scene get() = table.still.takeIf { tape.strip != null }

    override fun draw(canvas: Canvas) {
        val a = across ?: return; val o = tape.strip ?: return
        table.camera.inMm(canvas) {
            a.into(canvas); canvas.translate(o.xMm.toFloat(), o.yMm.toFloat()); canvas.rotate(o.rotDeg)
            mode.floating?.draw(canvas, o, table.camera.k, lifted = true, moving = true, BibleBinding.dark(a.argb), a.argb)
        }
    }
}
