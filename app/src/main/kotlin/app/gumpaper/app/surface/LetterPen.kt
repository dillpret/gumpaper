package app.gumpaper.app.surface

import app.gumpaper.core.Id
import app.gumpaper.core.MmRect
import app.gumpaper.core.edit.Op
import app.gumpaper.core.model.LetterStyle
import app.gumpaper.core.model.PlacedObject
import app.gumpaper.core.model.SurfaceKind
import kotlin.math.abs
import kotlin.math.max
import kotlin.math.min

/**
 * Beginning lettering with a style in hand (LETTER-01, LETTER-02): the pen taps the paper where
 * the words go, or is pulled across it to say how wide they may run. A tap on lettering opens
 * that instead. The Bible page, the margin and notebooks all use it, over the same [WriteTarget]s
 * the pen writes on; the screen then opens the typing box.
 */
class LetterPen {
    /** The style in hand, or null. */
    var style: LetterStyle? = null
    var onBegin: ((Begin) -> Unit)? = null

    /** Where typing begins: on [paper], or in lettering that was tapped ([on]). */
    class Begin(val layer: LyingLayer, val paper: Id, val area: MmRect, val xMm: Double, val yMm: Double, val wrapMm: Double?, val before: List<Op>, val on: PlacedObject?)

    private var target: WriteTarget? = null
    private var layer: LyingLayer? = null
    private var x0 = 0.0; private var y0 = 0.0
    private var vx0 = 0f; private var vy0 = 0f
    val busy: Boolean get() = target != null

    fun down(on: WriteTarget, layer: LyingLayer, vx: Float, vy: Float) {
        target = on; this.layer = layer; vx0 = vx; vy0 = vy
        on.toSurface(vx, vy).let { (x, y) -> x0 = x; y0 = y }
    }

    /** How far it was pulled across, once that is more than a tap. */
    private fun width(t: WriteTarget, vx: Float, vy: Float, slop: Float): Double? {
        if (abs(vx - vx0) < slop || abs(vx - vx0) < abs(vy - vy0)) return null
        val x = t.toSurface(vx, vy).first.coerceIn(t.paper.minX, t.paper.maxX)
        return abs(x - x0).takeIf { it >= ClipGestures.MIN_LETTER_MM }
    }

    fun move(vx: Float, vy: Float, slop: Float) {
        val t = target ?: return; val s = style ?: return
        val w = width(t, vx, vy, slop)
        val x = t.toSurface(vx, vy).first.coerceIn(t.paper.minX, t.paper.maxX)
        layer?.room = w?.let { t.surface to MmRect(min(x0, x), y0 - s.sizeMm * 0.6, max(x0, x), y0 + s.sizeMm * 0.7) }
    }

    fun up(vx: Float, vy: Float, slop: Float, begin: Boolean) {
        val t = target ?: return; val l = layer ?: return
        target = null; layer = null; l.room = null
        if (!begin) return
        val w = width(t, vx, vy, slop)
        val x = if (w == null) x0 else min(x0, t.toSurface(vx, vy).first.coerceIn(t.paper.minX, t.paper.maxX))
        val on = if (w == null) lettering(l, t.surface, x0, y0) else null
        onBegin?.invoke(Begin(l, t.surface, t.paper, x, y0, w, t.before(), on))
    }

    companion object {
        /** The lettering whose letters are topmost at a point of [paper], or null. */
        fun lettering(layer: LyingLayer, paper: Id, x: Double, y: Double): PlacedObject? =
            (layer.at(paper, x, y).firstOrNull() as? PlacedObject)?.takeIf { it.surface.kind == SurfaceKind.LETTERING }
    }
}
