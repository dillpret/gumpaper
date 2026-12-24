package app.gumpaper.app.surface

import android.graphics.Canvas
import app.gumpaper.app.pictures.ObjectArt
import app.gumpaper.app.study.ClipArt
import app.gumpaper.core.Id
import app.gumpaper.core.MmRect
import app.gumpaper.core.model.BrushStyle
import app.gumpaper.core.model.Fastening
import app.gumpaper.core.model.Finish
import app.gumpaper.core.model.InkPortion
import app.gumpaper.core.model.Outline
import app.gumpaper.core.model.Placed
import app.gumpaper.core.model.PlacedObject
import app.gumpaper.core.model.ScriptureClip
import app.gumpaper.core.model.SeeThrough
import app.gumpaper.ink.Beneath
import app.gumpaper.ink.LyingArt
import app.gumpaper.ink.ShineArt
import app.gumpaper.ink.TileRenderer
import app.gumpaper.ink.toPath
import app.gumpaper.text.layout.BibleBinding

/**
 * Draws what lies on a paper coloured [paperArgb] into a picture of that paper: its tiles, its
 * thumbnails, its export and a Keepsake's clippings all use it, so a thing looks the same wherever
 * its page is shown (ENG-15). [ink] reads the ink on a surface.
 */
class LyingArtist(
    private val clipArt: ClipArt?, private val objectArt: ObjectArt?, private val bag: Id?, private val paperArgb: Int,
    private val ink: (Id, MmRect) -> List<Pair<InkPortion, BrushStyle>>,
) {
    /** What of [things] (lowest first) meets [region]; what [fastening] holds down lies flatter. */
    fun art(things: List<Placed>, fastening: Fastening, region: MmRect): List<LyingArt> {
        val flat = fastening.held
        return things.filter { it.area(ObjectArt.REACH_MM).intersects(region) }.map { p ->
            val written = ink(p.id, p.placement.viewRectToLocal(reach(things, region)))
            object : LyingArt {
                override val seeThrough = p is PlacedObject && !p.look.opaque
                override val area = p.area(ObjectArt.REACH_MM)
                override fun draw(canvas: Canvas, local: MmRect, pxPerMm: Double, renderer: TileRenderer, beneath: Beneath?) =
                    drawOne(canvas, p, local, pxPerMm, written, renderer, beneath, held = p.id in flat)
                override val shines = written.any { ShineArt.shines(it.second) } || p is PlacedObject && objectArt?.shines(p) == true
                override fun drawShine(canvas: Canvas, mapPxPerMm: Double, art: ShineArt) {
                    canvas.save()
                    canvas.translate(p.xMm.toFloat(), p.yMm.toFloat()); canvas.rotate(p.rotDeg); canvas.scale(p.scale, p.scale)
                    val shape = (p.surface.outline ?: Outline.rect(p.widthMm, p.heightMm)).toPath()
                    if (p is PlacedObject && objectArt != null && bag != null) objectArt.drawShine(canvas, p, bag, shape, art) else art.surface(canvas, shape, Finish.MATTE)
                    canvas.clipPath(shape)
                    art.ink(canvas, written, mapPxPerMm * p.scale)
                    canvas.restore()
                }
            }
        }
    }

    /** Draws [p] with its [ink] on [canvas], which is in its page's millimetres. */
    private fun drawOne(canvas: Canvas, p: Placed, local: MmRect, k: Double, ink: List<Pair<InkPortion, BrushStyle>>, renderer: TileRenderer, beneath: Beneath?, held: Boolean) {
        canvas.save()
        when (p) {
            is ScriptureClip -> {
                // Clippings are drawn in pixels.
                canvas.scale((1 / k).toFloat(), (1 / k).toFloat())
                clipArt?.drawPlaced(canvas, p, (p.xMm * k).toFloat(), (p.yMm * k).toFloat(), k.toFloat(), paperArgb, ink, renderer, held)
            }
            is PlacedObject -> {
                canvas.translate(p.xMm.toFloat(), p.yMm.toFloat()); canvas.rotate(p.rotDeg); canvas.scale(p.scale, p.scale)
                objectArt?.draw(canvas, p, bag ?: return canvas.restore(), k * p.scale, p.placement.viewRectToLocal(local), ink, renderer, BibleBinding.dark(paperArgb), beneath = beneath, held = held, pageArgb = paperArgb)
            }
        }
        canvas.restore()
    }

    companion object {
        /** Where something see-through of [things] lies, what is just beyond [region] shows in its cloudiness too. */
        fun reach(things: List<Placed>, region: MmRect): MmRect =
            if (things.any { it is PlacedObject && !it.look.opaque && it.area(ObjectArt.REACH_MM).intersects(region) }) region.outset(SeeThrough.REACH_MM) else region
    }
}
