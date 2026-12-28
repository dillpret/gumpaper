package app.gumpaper.app.bag

import android.view.View
import app.gumpaper.app.surface.LiveInk
import app.gumpaper.app.surface.OwnInk
import app.gumpaper.app.surface.Pen
import app.gumpaper.app.surface.WetInk
import app.gumpaper.app.surface.WriteTarget
import app.gumpaper.core.Id
import app.gumpaper.core.bag.LabelInk
import app.gumpaper.core.edit.Op
import app.gumpaper.core.ink.EraseSession
import app.gumpaper.core.ink.StrokeInput
import app.gumpaper.core.model.BrushStyle
import app.gumpaper.core.model.InkPortion
import app.gumpaper.store.Workshop
import app.gumpaper.text.decor.Decor
import app.gumpaper.text.decor.DecorInk

/**
 * Writing and rubbing out on one part of the bag ([surface]), whether on the worktable (BAG-19) or
 * with a cover brought up close (CREATE-11): the same pen pipeline as a page, with the ink kept as
 * [LabelInk] on what wears it or on the things lying there. [base] is the wearer's own ink, in its
 * millimetres. [pen] is the tool in hand, null for the eraser.
 */
abstract class BagInkTarget(
    private val workshop: Workshop,
    override val surface: Id,
    private val base: LabelInk,
    override val live: LiveInk,
    private val pen: Pen?,
    /** Whether this is a book's cover: only writing there counts for a Keepsake (TAG-14, TAG-15). */
    private val cover: Boolean,
) : WriteTarget(), OwnInk {
    /** What lies there: ink goes on it, and the eraser reaches only what it leaves bare. */
    private val on = DecorInk(surface, base, DecorArt.decor(surface, workshop.contents.decorOn(surface)), DecorArt::onLetters)

    /** What draws it. */
    protected abstract val view: View
    /** Shows a working copy while the pen is down: the wearer's ink, the line being drawn, and what lies there if rubbing changed it. */
    protected abstract fun show(base: LabelInk, stroke: Pair<LabelInk.Stroke, BrushStyle>?, decor: Decor?)
    /** The pen is up and whatever it did is kept: what is stored shows again. */
    protected abstract fun ended()

    override val wetLayer get() = false
    override val own get() = this
    override fun stack(erasing: Boolean) = on.stack(erasing)
    /** The pen reports several times a frame, and each time the whole line would be made again: once a frame is enough. */
    override fun moved(vx: Float, vy: Float) { if (!waiting) { waiting = true; line = live.wet; view.postOnAnimation(showLine) } }
    private var waiting = false
    private var line: WetInk? = null
    private val showLine = Runnable { waiting = false; if (line != null && live.wet === line) show(base, liveStroke(), null) }
    private fun done() { view.removeCallbacks(showLine); waiting = false; ended() }

    override fun eraser(radiusMm: Double) = EraseSession(on.stack(erasing = true), radiusMm, on.source, on::halfWidth, Id::new)
    override fun previewErase(removed: Collection<InkPortion>, added: Collection<InkPortion>) {
        val left = on.erased(removed, added)
        show(left.base, null, left.decor.takeIf { removed.any { it.surface != surface } })
    }
    override fun commitErase(op: Op.ReplacePortions?) {
        if (op != null) save(on.erased(op.removed, op.added))
        done()
    }

    override fun commitStroke(input: StrokeInput, pen: Pen) {
        // A pen put down and lifted leaves a dot, as over an i.
        if (input.size >= 1) {
            val stroke = strokeOf(input, pen, pen.keepsake.takeIf { cover })
            if (DecorArt.takesInk(on.decor)) save(on.written(input, stroke)) else workshop.setLabel(surface, base.plus(stroke))
        }
        done()
    }

    /** Ink that went only on things leaves what is written on the wearer as it is stored. */
    private fun save(to: DecorInk.Written) {
        if (on.decor.pieces.isEmpty()) workshop.setLabel(surface, to.base) else workshop.setDecor(surface, to.decor, to.base.takeIf { it !== base })
    }

    private fun strokeOf(input: StrokeInput, pen: Pen, keepsake: Id? = null) = LabelInk.Stroke(pen.style.argb, pen.style.sizeMm,
        FloatArray(input.size * 2) { i -> (if (i % 2 == 0) input.xs[i / 2] else input.ys[i / 2]).toFloat() }, pen.styleId, input.pressure, input.timeMs, keepsake)

    /** The stroke under the pen as bag ink with the tool's look, to draw like dry ink. */
    private fun liveStroke(): Pair<LabelInk.Stroke, BrushStyle>? {
        val input = live.wet?.inputAhead() ?: return null
        val p = pen ?: return null
        return if (input.size < 2) null else strokeOf(input, p) to p.style
    }
}
