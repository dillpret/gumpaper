package app.gumpaper.app.bag

import android.graphics.Rect
import android.graphics.RectF
import android.view.Gravity
import android.view.View
import android.widget.FrameLayout
import app.gumpaper.core.Id
import app.gumpaper.core.bag.BagContents
import app.gumpaper.core.model.BrushStyle
import app.gumpaper.core.model.ToolType

/**
 * The bag over a stationery bench (TOOL-02): the satchel hangs over the scratch sheet, and its buckle
 * opens the whole bag over the controls, so that what is being made can be tried over and under the
 * other tools. Whatever is changed on the bench takes the tool being made back in hand.
 */
class BenchBag internal constructor(private val bag: BagAtHand.Bag, private val item: Id, private val say: (String) -> Unit) {
    private val own = bag.contents().item(item)
    private val making = own?.stationery?.tool
    private lateinit var sheet: ScratchSheet
    private lateinit var spot: View
    private lateinit var panel: View
    /** The satchel over the bench, once that is shown (test hook). */
    internal var atHand: BagAtHand? = null
        private set

    /** Where things are on the bench: the [sheet], the free [spot] above it for the satchel, and the [panel] with the controls. */
    internal fun over(sheet: ScratchSheet, spot: View, panel: View) { this.sheet = sheet; this.spot = spot; this.panel = panel }

    /** Hangs the satchel over [bench]. */
    internal fun hang(bench: FrameLayout) {
        val hand = BagAtHand(bench, bag, BagBeside(leftHanded = false, { _, _ -> RectF(within(bench, panel)) }, whyNot = ::whyNot, say = say), ::moved, ::pick)
        atHand = hand
        if (making != ToolType.RULER) hand.rule(sheet, { if (sheet.erasing) null else sheet.look }, { true }) { sheet.pxPerMm }
        // The papers beside it make room for as much of it as shows.
        hand.satchel.addOnLayoutChangeListener { v, l, _, r, _, _, _, _, _ -> if (spot.layoutParams.width != r - l) v.post { spot.layoutParams.width = v.width; spot.requestLayout() } }
        spot.addOnLayoutChangeListener { _, _, _, _, _, _, _, _, _ ->
            val at = within(bench, spot); val p = hand.satchel.layoutParams as FrameLayout.LayoutParams
            if (p.leftMargin != at.left || p.topMargin != at.top) hand.satchel.post { p.gravity = Gravity.TOP or Gravity.LEFT; p.leftMargin = at.left; p.topMargin = at.top; hand.satchel.layoutParams = p }
        }
        (if (making in DRAWS) own else bag.contents().inkTools().firstOrNull { it.stationery.tool == ToolType.PEN })?.let(hand::holding)
    }

    /** The open bag lies on the bare bench, not over half the controls. */
    private fun moved() { panel.visibility = if (atHand?.openBag != null) View.INVISIBLE else View.VISIBLE }

    private fun within(bench: FrameLayout, v: View) = Rect(0, 0, v.width, v.height).also { bench.offsetDescendantRectToMyCoords(v, it) }

    private fun whyNot(i: BagContents.Item): String? = when {
        i.stationery.tool in DRAWS || i.stationery.tool == ToolType.RULER && making != ToolType.RULER -> null
        i.stationery.id == item -> "This is what you are making. It is on the sheet already."
        i.stationery.tool == ToolType.RULER -> "The ruler you are making is on the sheet already."
        else -> "On this sheet you can try what writes, the eraser and a ruler."
    }

    private fun pick(i: BagContents.Item) {
        val hand = atHand ?: return
        val again = hand.satchel.chosen == i.stationery.id
        if (i.stationery.id == item) { takeOwn(); return }
        sheet.erasing = i.stationery.tool == ToolType.ERASER
        if (sheet.erasing) { sheet.eraserPx = bag.eraser.px; if (again) hand.offerEraserSizes() }
        else sheet.borrowed = i.stationery.style?.let(bag.art::brushOf) ?: return
        hand.holding(i)
    }

    /** The tool being made is in hand again, if it is one that draws or rubs out. */
    internal fun takeOwn() {
        val it = own ?: return; val hand = atHand ?: return
        if (making !in DRAWS || hand.satchel.chosen == item) return
        sheet.borrowed = null; sheet.erasing = making == ToolType.ERASER
        hand.holding(it)
    }

    internal fun refresh() { atHand?.refresh() }
    /** Back: shuts the open bag first. */
    internal fun back() = atHand?.back() ?: false
    internal fun release() { atHand?.release() }

    private companion object { val DRAWS = BrushStyle.INK_TOOLS + ToolType.ERASER }
}
