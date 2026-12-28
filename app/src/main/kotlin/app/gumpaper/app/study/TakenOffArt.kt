package app.gumpaper.app.study

import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Paint
import android.graphics.RectF
import app.gumpaper.app.bag.BagArt
import app.gumpaper.app.bag.BagInkArt
import app.gumpaper.app.bag.Kept
import app.gumpaper.app.bag.TakenOffPage
import app.gumpaper.app.bag.TakenOffThing
import app.gumpaper.app.clip.ClipArt
import app.gumpaper.app.graph.AppGraph
import app.gumpaper.app.notebook.NotebookArt
import app.gumpaper.app.notebook.pageContent
import app.gumpaper.app.surface.LyingArtist
import app.gumpaper.core.Id
import app.gumpaper.core.MmRect
import app.gumpaper.core.MmSize
import app.gumpaper.core.model.BrushStyle
import app.gumpaper.core.model.Fastening
import app.gumpaper.core.model.InkPortion
import app.gumpaper.core.model.Placed
import app.gumpaper.core.model.Surface
import app.gumpaper.ink.PageDrawing
import app.gumpaper.ink.TileRenderer
import app.gumpaper.store.NotebookShelf
import app.gumpaper.text.layout.NotebookBinding
import kotlin.math.ceil
import kotlin.math.min

/**
 * Draws things in the wastebasket as they looked, with their ink, on a little of the paper they
 * lay on: by the very code that draws them on their page. For one worker thread.
 */
class TakenOffArt(private val graph: AppGraph, private val art: BagArt, private val clipArt: ClipArt) {
    private val renderer = TileRenderer(graph.meshes)
    private val styles = HashMap<Id, BrushStyle?>()
    private fun style(id: Id) = styles.getOrPut(id) { graph.reader.style(id) }
    /** Its own, as the bag's draws on the main thread. */
    private val bagInk = BagInkArt(graph.meshes, ::style)

    fun draw(t: Kept, w: Int, h: Int, lifePx: Float): Bitmap = when (t) { is TakenOffThing -> draw(t, w, h, lifePx); is TakenOffPage -> draw(t.binned.page, w, h) }

    private fun inkOn(id: Id, r: MmRect) = graph.reader.inkIn(id, r).mapNotNull { (p, st) -> style(st)?.let { p to it } }

    /** The whole of [page], small, by the page drawing of the notebook itself. */
    private fun draw(page: Surface, w: Int, h: Int): Bitmap {
        val db = graph.reader
        val b = NotebookShelf.binding(db, page.book) ?: NotebookBinding()
        val size = page.size ?: b.surfaceSize ?: MmSize(FALLBACK_MM, FALLBACK_MM)
        val area = MmRect(0.0, 0.0, size.width, size.height); val k = min(w / size.width, h / size.height)
        val bmp = Bitmap.createBitmap(ceil(size.width * k).toInt().coerceAtLeast(1), ceil(size.height * k).toInt().coerceAtLeast(1), Bitmap.Config.ARGB_8888)
        val lies = (db.clipsOn(page.id) + db.objectsOn(page.id)).filter { it.trashedAt == null }.sortedWith(Placed.STACK)
        val lying = LyingArtist(clipArt, art.objects, art.bag, b.paperArgb or OPAQUE, ::inkOn).art(lies, Fastening(lies), area)
        val heads = db.headings(page.book).filter { it.page == page.id && it.trashedAt == null }
        PageDrawing.draw(Canvas(bmp), renderer, area, k, pageContent(page.id, NotebookArt(b), b, area, heads, lying, LyingArtist.reach(lies, area), page.outline, ink = ::inkOn))
        // Its edge, as the paper can be the very colour of the card.
        Canvas(bmp).drawRect(0.5f, 0.5f, bmp.width - 0.5f, bmp.height - 0.5f, Paint().apply { style = Paint.Style.STROKE; strokeWidth = 1.5f; color = 0x59000000 })
        return bmp
    }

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
            piece == null -> lay(c, t, area, k, ::inkOn)
            piece.lettering != null -> art.decor.letters(c, piece, t.paperArgb, k.toFloat())
            else -> lay(c, t, area, k) { _, _ -> bagInk.portions(piece.ink) }
        }
        return bmp
    }

    private fun lay(c: Canvas, t: TakenOffThing, area: MmRect, k: Double, ink: (Id, MmRect) -> List<Pair<InkPortion, BrushStyle>>) {
        val alone = listOf(t.thing)
        for (a in LyingArtist(clipArt, art.objects, art.bag, t.paperArgb, ink).art(alone, Fastening(alone), area)) a.draw(c, area, k, renderer, null)
    }

    private companion object {
        /** Paper shown round it. */
        const val ROUND_MM = 2.5
        const val TALLEST = 1.1
        const val FALLBACK_MM = 200.0
        val OPAQUE = 0xFF000000.toInt()
    }
}
