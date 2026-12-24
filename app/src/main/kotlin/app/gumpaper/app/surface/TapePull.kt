package app.gumpaper.app.surface

import android.view.HapticFeedbackConstants
import android.view.View
import app.gumpaper.core.Id
import app.gumpaper.core.edit.Edit
import app.gumpaper.core.edit.Op
import app.gumpaper.core.model.Placed
import app.gumpaper.core.model.PlacedObject
import app.gumpaper.core.model.Sheet
import app.gumpaper.core.model.TapeShape
import app.gumpaper.store.Document

/**
 * Laying tape with a roll in hand (Section 9.2, OBJECT-10): the pen pulls a strip off the roll
 * from where it lands to where it lifts, as with a ruler, and the strip is then one undo step on
 * top of its paper. It lies level or upright when it is pulled nearly so. The Bible page, the
 * margin and notebooks all use it, over the same [WriteTarget]s the pen writes on.
 */
class TapePull(private val doc: Document, private val workspace: Id) {
    /** The roll in hand, or null. */
    var roll: Sheet? = null
    /** The Keepsake [roll] is, if it is one (TAG-04). */
    var keepsake: Id? = null
    /** A strip was laid down. */
    var onLaid: (() -> Unit)? = null
    /** The pen only touched the paper, so nothing was pulled. */
    var onTooShort: (() -> Unit)? = null

    /** The pen is held to a ruler: at the paper's edge the strip ends along its line, and never bends off it (RULER-03). */
    var ruled: () -> Boolean = { false }

    private var target: WriteTarget? = null
    private var layer: LyingLayer? = null
    private var id = Id.new()
    private var x0 = 0.0; private var y0 = 0.0
    private var square = false
    val pulling: Boolean get() = target != null

    /** The pen landed at ink-view point ([vx], [vy]) on [on], whose things lie in [layer]. */
    fun down(on: WriteTarget, layer: LyingLayer, vx: Float, vy: Float) {
        target = on; this.layer = layer; id = Id.new(); square = false
        val p = on.paper
        on.toSurface(vx, vy).let { (x, y) -> x0 = x.coerceIn(p.minX, p.maxX); y0 = y.coerceIn(p.minY, p.maxY) }
    }

    fun move(view: View, vx: Float, vy: Float) {
        val t = target ?: return
        t.moved(vx, vy)
        val p = pullTo(t, vx, vy) ?: return
        // A tick under the hand as it falls level, like tape along a ruler.
        if (p.square != square && p.lengthMm > TICK_FROM_MM) { square = p.square; if (square) view.performHapticFeedback(HapticFeedbackConstants.CLOCK_TICK) }
        layer?.pulling = strip(t, p)
    }

    /** The pen lifted: the strip lies down, unless it was called off ([lay] false) or hardly pulled. */
    fun up(view: View, vx: Float, vy: Float, lay: Boolean) {
        val t = target ?: return; val l = layer ?: return
        target = null; layer = null
        val o = if (lay) pullTo(t, vx, vy)?.let { strip(t, it) } else null
        if (o != null) {
            val now = System.currentTimeMillis()
            val laid = o.withSurface(o.surface.copy(orderKey = Placed.stackKeyOf(now), createdAt = now, modifiedAt = now)).let { (it as PlacedObject).copy(keepsake = keepsake) }
            doc.perform(Edit(Id.new(now), workspace, t.before() + Op.AddObject(laid)))
            l.land(laid)
            l.tellHeld(laid)
            onLaid?.invoke()
        }
        l.pulling = null
        if (o == null && lay) onTooShort?.invoke()
    }

    private fun pullTo(t: WriteTarget, vx: Float, vy: Float): TapeShape.Pull? {
        val r = roll ?: return null
        val (x, y) = t.toSurface(vx, vy)
        // A strip ends at its paper's edge.
        val p = t.paper
        if (ruled()) { val s = TapeShape.reach(x0, y0, x, y, p); return TapeShape.pull(x0, y0, x0 + (x - x0) * s, y0 + (y - y0) * s, r.size.height) }
        return TapeShape.pull(x0, y0, x.coerceIn(p.minX, p.maxX), y.coerceIn(p.minY, p.maxY), r.size.height)
    }

    private fun strip(t: WriteTarget, p: TapeShape.Pull): PlacedObject? = roll?.let { TapeShape.strip(p, it, id, t.surface, workspace, 0L) }

    private companion object { const val TICK_FROM_MM = 8.0 }
}
