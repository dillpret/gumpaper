package app.gumpaper.text.decor

import app.gumpaper.core.Id
import app.gumpaper.core.MmRect
import app.gumpaper.core.bag.BagInkPortions
import app.gumpaper.core.bag.LabelInk
import app.gumpaper.core.ink.Placement2D
import app.gumpaper.core.ink.PortionSource
import app.gumpaper.core.ink.Region
import app.gumpaper.core.ink.StrokeInput
import app.gumpaper.core.ink.StrokeSplitter
import app.gumpaper.core.ink.SurfacePlacement
import app.gumpaper.core.ink.SurfaceStack
import app.gumpaper.core.model.InkPortion

/**
 * Writing and erasing on part of the bag with things lying on it: the same rules as on a page.
 * Ink belongs to whatever is on top where the pen went (OBJECT-01), lettering lets a stroke pass
 * beneath but keeps the eraser off (LETTER-04), and the eraser reaches only what is exposed
 * (OBJECT-07). [lettersOf] says where a piece's letters are.
 */
class DecorInk(val wearer: Id, val base: LabelInk, val decor: Decor, private val lettersOf: (Decor.Piece) -> Region) {
    /** What a stroke or the eraser left: the wearer's own ink, and the things with theirs. */
    class Written(val base: LabelInk, val decor: Decor)

    private val own = BagInkPortions(wearer, base)
    private val things = decor.pieces.filter { it.lettering == null }.associate { it.id to BagInkPortions(it.id, it.ink) }
    private fun on(surface: Id) = if (surface == wearer) own else things[surface]

    val source = PortionSource { s, r -> on(s)?.source?.near(s, r).orEmpty() }
    fun halfWidth(p: InkPortion): Double = on(p.surface)?.halfWidth(p) ?: 0.0

    /** What takes ink, topmost first, down to the wearer itself. */
    fun stack(erasing: Boolean): SurfaceStack = SurfaceStack(
        decor.pieces.asReversed().mapNotNull { p ->
            val o = p.item
            if (p.lettering != null) return@mapNotNull if (erasing) SurfaceStack.Layer(SurfacePlacement(p.id, o.placement, NOWHERE), covers = lettersOf(p)) else null
            SurfaceStack.Layer(SurfacePlacement(p.id, o.placement, o.surface.outline?.let(Region::outline) ?: Region.rect(MmRect(0.0, 0.0, o.widthMm, o.heightMm))))
        } + SurfaceStack.Layer(SurfacePlacement(wearer, Placement2D.at(0.0, 0.0), Region.EVERYWHERE)))

    /** A finished stroke, in the wearer's millimetres and drawn like [like], on what it crossed. */
    fun written(input: StrokeInput, like: LabelInk.Stroke): Written {
        val parts = StrokeSplitter.split(stack(erasing = false), input, Id.new(), like.widthMm.toDouble(), Id::new)
        return changed(parts.groupBy { it.surface }.mapValues { (s, ps) ->
            // As wide on a sticker made smaller as beside it: its millimetres are smaller ones.
            val scale = decor.pieces.firstOrNull { it.id == s }?.item?.scale ?: 1f
            val drawn = if (scale == 1f) like else LabelInk.Stroke(like.argb, like.widthMm / scale, like.xy, like.style, like.pressure, like.timeMs, like.keepsake)
            LabelInk(inkOn(s).strokes + ps.mapNotNull { BagInkPortions.toStroke(it, drawn) }, LabelInk.Space.OBJECT)
        })
    }

    /** With [removed] portions gone and [added] pieces in their place, on each surface. */
    fun erased(removed: Collection<InkPortion>, added: Collection<InkPortion>): Written {
        val left = added.groupBy { it.surface }
        return changed(removed.groupBy { it.surface }.mapValues { (s, gone) -> on(s)!!.replaced(gone, left[s].orEmpty()) })
    }

    private fun inkOn(s: Id) = on(s)!!.ink
    private fun changed(ink: Map<Id, LabelInk>) = Written(ink[wearer] ?: base, decor.replacing(decor.pieces.mapNotNull { p -> ink[p.id]?.let { p.with(ink = it) } }))

    private companion object { val NOWHERE = Region { _, _ -> false } }
}
