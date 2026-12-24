package app.gumpaper.app.bag

import android.view.HapticFeedbackConstants
import android.view.View
import app.gumpaper.core.Id
import app.gumpaper.core.MmRect
import app.gumpaper.core.model.PlacedObject
import app.gumpaper.core.model.Sheet
import app.gumpaper.core.model.TapeShape

/**
 * Pulling a strip of tape off the roll in hand onto a part of the bag (BAG-14, BAG-19): from where
 * the pen lands to where it lifts, falling level or upright when it is pulled nearly so, as on a
 * page ([app.gumpaper.app.surface.TapePull]). The open bag and a part of it up close both use it.
 */
class BagTape(private val view: View) {
    /** The pen is held to a ruler: at the edge the strip ends along its line, and never bends off it (RULER-03). */
    var ruled: () -> Boolean = { false }
    /** The strip as it is now, in the millimetres of what it is pulled across, or null. */
    var strip: PlacedObject? = null
        private set
    /** What it is pulled across, or null when nothing is being pulled. */
    var on: Id? = null
        private set
    private var roll: Sheet? = null
    private var id = Id.new()
    private var wide = 0.0; private var high = 0.0
    private var x0 = 0.0; private var y0 = 0.0
    private var square = false

    /** The pen landed at ([x], [y]) on [on], which is [widthMm] by [heightMm]. */
    fun down(on: Id, roll: Sheet, widthMm: Float, heightMm: Float, x: Double, y: Double) {
        this.on = on; this.roll = roll; wide = widthMm.toDouble(); high = heightMm.toDouble()
        id = Id.new(); strip = null; square = false
        x0 = x.coerceIn(0.0, wide); y0 = y.coerceIn(0.0, high)
    }

    fun move(x: Double, y: Double) {
        val r = roll ?: return; val o = on ?: return
        // A strip ends at the edge of what it is laid on.
        val s = if (ruled()) TapeShape.reach(x0, y0, x, y, MmRect(0.0, 0.0, wide, high)) else 1.0
        val p = TapeShape.pull(x0, y0, (x0 + (x - x0) * s).coerceIn(0.0, wide), (y0 + (y - y0) * s).coerceIn(0.0, high), r.size.height)
        // A tick under the hand as it falls level, like tape along a ruler.
        if (p.square != square && p.lengthMm > TICK_FROM_MM) { square = p.square; if (square) view.performHapticFeedback(HapticFeedbackConstants.CLOCK_TICK) }
        strip = TapeShape.strip(p, r, id, o, o, 0L)
    }

    /** The pen lifted at ([x], [y]): the strip to lay down, or null when it was hardly pulled. */
    fun up(x: Double, y: Double): PlacedObject? { move(x, y); return strip.also { cancel() } }

    fun cancel() { strip = null; on = null; roll = null }

    private companion object { const val TICK_FROM_MM = 8.0 }
}
