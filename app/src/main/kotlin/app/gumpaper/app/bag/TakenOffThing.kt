package app.gumpaper.app.bag

import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Paint
import android.graphics.RectF
import app.gumpaper.app.AppGraph
import app.gumpaper.app.pictures.ObjectArt
import app.gumpaper.app.study.ClipArt
import app.gumpaper.app.surface.LyingArtist
import app.gumpaper.core.Id
import app.gumpaper.core.MmRect
import app.gumpaper.core.model.BrushStyle
import app.gumpaper.core.model.Fastening
import app.gumpaper.core.model.InkPortion
import app.gumpaper.core.model.Placed
import app.gumpaper.core.model.SurfaceKind
import app.gumpaper.ink.TileRenderer
import kotlin.math.ceil
import kotlin.math.min

/** Something taken off a page, a Bible, a note or part of the bag, as the wastebasket shows it (SAFE-16). */
class TakenOffThing(
    val thing: Placed, val at: Long,
    /** What it is and where it lay, such as "Photo" and "From page 3 of a notebook". */
    val title: String, val where: String,
    /** The colour it lay on. */
    val paperArgb: Int,
    /** Set when it was taken off part of the bag. */
    val onBag: app.gumpaper.store.Workshop.TakenOff? = null,
    /** Its page or note is gone, so it is handed back to be laid down anew. */
    val homeless: Boolean = false,
) {
    val id: Id get() = thing.id

    companion object {
        fun nameOf(kind: SurfaceKind) = when (kind) {
            SurfaceKind.PHOTO -> "Photo"; SurfaceKind.STICKER -> "Sticker"; SurfaceKind.STICKY_NOTE -> "Sticky note"; SurfaceKind.TAPE -> "Tape"
            SurfaceKind.LETTERING -> "Lettering"; SurfaceKind.TEXT_CLIPPING -> "Pasted text"; SurfaceKind.SCRIPTURE_CLIPPING -> "Clipping"; else -> "Paper scrap"
        }
    }
}

/**
 * Draws things in the wastebasket as they looked, with their ink, on a little of the paper they
 * lay on: by the very code that draws them on their page. For one worker thread.
 */
class TakenOffArt(private val graph: AppGraph, private val bag: Id, private val clipArt: ClipArt) {
    private val renderer = TileRenderer(graph.meshes)
    private val styles = HashMap<Id, BrushStyle?>()
    private fun style(id: Id) = styles.getOrPut(id) { graph.reader.style(id) }
    /** Its own, as the bag's draws on the main thread. */
    private val bagInk = BagInkArt(graph.meshes, ::style)

    /** [t] no larger than [w] by [h] pixels, nor than life at [lifePx] pixels a millimetre. */
    fun draw(t: TakenOffThing, w: Int, h: Int, lifePx: Float): Bitmap {
        val whole = t.thing.area(ROUND_MM)
        // Of a long clipping the beginning shows, large enough to know it by.
        val area = MmRect(whole.minX, whole.minY, whole.maxX, min(whole.maxY, whole.minY + whole.width * TALLEST))
        val k = min(min(w / area.width, h / area.height), lifePx.toDouble())
        val bmp = Bitmap.createBitmap(ceil(area.width * k).toInt().coerceAtLeast(1), ceil(area.height * k).toInt().coerceAtLeast(1), Bitmap.Config.ARGB_8888)
        val c = Canvas(bmp)
        val round = 1.2f * k.toFloat()
        c.drawRoundRect(RectF(0f, 0f, bmp.width.toFloat(), bmp.height.toFloat()), round, round, Paint(Paint.ANTI_ALIAS_FLAG).apply { color = t.paperArgb or OPAQUE })
        c.scale(k.toFloat(), k.toFloat()); c.translate(-area.minX.toFloat(), -area.minY.toFloat())
        val piece = t.onBag?.piece
        when {
            piece == null -> lay(c, t, area, k) { id, r -> graph.reader.inkIn(id, r).mapNotNull { (p, st) -> style(st)?.let { p to it } } }
            piece.lettering != null -> DecorArt.letters(c, piece, t.paperArgb, k.toFloat())
            else -> lay(c, t, area, k) { _, _ -> bagInk.portions(piece.ink) }
        }
        return bmp
    }

    private fun lay(c: Canvas, t: TakenOffThing, area: MmRect, k: Double, ink: (Id, MmRect) -> List<Pair<InkPortion, BrushStyle>>) {
        val alone = listOf(t.thing)
        for (a in LyingArtist(clipArt, graph.objectArt, bag, t.paperArgb, ink).art(alone, Fastening(alone), area)) a.draw(c, area, k, renderer, null)
    }

    private companion object {
        /** Paper shown round it. */
        const val ROUND_MM = 2.5
        const val TALLEST = 1.1
        val OPAQUE = 0xFF000000.toInt()
    }
}
