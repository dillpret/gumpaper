package app.gumpaper.app.surface

import android.graphics.Bitmap
import android.graphics.BlurMaskFilter
import android.graphics.Canvas
import android.graphics.Paint
import android.graphics.RectF
import android.os.Handler
import android.os.Looper
import android.util.Log
import app.gumpaper.app.pictures.ObjectArt
import app.gumpaper.app.pictures.TornEdge
import app.gumpaper.app.ui.Ui
import app.gumpaper.core.Id
import app.gumpaper.core.MmRect
import app.gumpaper.core.MmSize
import app.gumpaper.core.model.BrushStyle
import app.gumpaper.core.model.InkPortion
import app.gumpaper.core.model.ObjectLook
import app.gumpaper.core.model.Outline
import app.gumpaper.core.model.PlacedObject
import app.gumpaper.core.model.SurfaceKind
import app.gumpaper.core.model.TapeEnd
import app.gumpaper.core.model.TapeShape
import app.gumpaper.ink.Strokes
import app.gumpaper.ink.TileRenderer
import app.gumpaper.ink.toPath
import java.util.concurrent.Executor
import java.util.concurrent.Executors
import kotlin.math.ceil
import kotlin.math.max
import kotlin.math.min

/**
 * Placed objects off their paper: held, being placed or landing. Each is drawn once whole, as a
 * picture that then follows the finger while it moves, turns and grows. Pages and the bag's
 * close-ups both lift things with it, so they feel the same everywhere.
 */
class Floating(private val art: ObjectArt, private val bag: Id, meshes: Strokes.MeshCache, private val ink: (PlacedObject) -> List<Pair<InkPortion, BrushStyle>>) {
    private class Drawn(val bmp: Bitmap, val area: MmRect, val size: MmSize, val look: ObjectLook, val pxPerMm: Float)
    private val drawn = LinkedHashMap<Id, Drawn>()
    private val renderer = TileRenderer(meshes)
    private val aheadRenderer = TileRenderer(meshes)
    /** Counts what was forgotten, so a picture begun before is not kept after. */
    private var forgotten = 0

    fun forget(id: Id) { drawn.remove(id); forgotten++ }

    /**
     * Draws the pictures of [things] on another thread while a finger still rests on them, so
     * they come up at once when it has rested long enough. The rest is as for [draw].
     */
    fun prepare(things: List<PlacedObject>, k: Float, dark: Boolean, paperArgb: Int) {
        for (o in things.takeLast(MOST_AHEAD)) {
            val piece = pieceOf(o)
            if (kept(o, piece, k * o.scale, moving = false) != null) continue
            val written = inkOf(o); val then = forgotten
            WORKER.execute {
                val d = runCatching { render(o, piece, k * o.scale, dark, paperArgb, written, aheadRenderer) }
                    .onFailure { Log.w("GumPaper", "a picture was not made ahead", it) }.getOrNull() ?: return@execute
                MAIN.post {
                    if (then != forgotten || kept(o, piece, k * o.scale, moving = false) != null) return@post
                    drawn[o.id] = d
                    while (drawn.size > MOST_AHEAD) drawn.remove(drawn.keys.first())
                }
            }
        }
    }
    fun keepOnly(ids: Set<Id>) { drawn.keys.retainAll(ids) }

    /**
     * Draws [o] on [canvas], which is in [o]'s own millimetres, for a view that shows its paper at
     * [k] pixels a millimetre. [lifted] gives it the shadow of being held; while [moving] its
     * picture is kept however large it grows. It lies over a paper coloured [paperArgb].
     */
    fun draw(canvas: Canvas, o: PlacedObject, k: Float, lifted: Boolean, moving: Boolean, dark: Boolean, paperArgb: Int) {
        val f = picture(o, k * o.scale, moving, dark, paperArgb)
        canvas.save()
        if (o.surface.kind == SurfaceKind.TAPE) {
            val cut = (o.surface.outline ?: Outline.rect(o.widthMm, o.heightMm)).toPath()
            if (lifted) {
                // Only round the strip: a see-through one would show its own shadow.
                canvas.save(); canvas.clipOutPath(cut)
                val a = Math.toRadians(-o.rotDeg.toDouble()); val up = 1.1f / o.scale
                canvas.translate((0.35 * up * Math.cos(a) - up * Math.sin(a)).toFloat(), (0.35 * up * Math.sin(a) + up * Math.cos(a)).toFloat())
                canvas.drawPath(cut, tapeLift); canvas.restore()
            }
            canvas.clipPath(cut)
        }
        canvas.drawBitmap(f.bmp, null, RectF(f.area.minX.toFloat(), f.area.minY.toFloat(), f.area.maxX.toFloat(), f.area.maxY.toFloat()), smooth)
        if (o.look.tapeEnd == TapeEnd.TORN) TornEdge.drawTapeEnds(canvas, o.surface.size!!, o.look)
        canvas.restore()
    }

    private fun picture(o: PlacedObject, want: Float, moving: Boolean, dark: Boolean, paperArgb: Int): Drawn {
        val piece = pieceOf(o)
        return kept(o, piece, want, moving) ?: render(o, piece, want, dark, paperArgb, inkOf(o), renderer).also { drawn[o.id] = it }
    }

    private fun inkOf(o: PlacedObject) = if (o.surface.kind == SurfaceKind.LETTERING) emptyList() else ink(o)

    private fun kept(o: PlacedObject, piece: PlacedObject, want: Float, moving: Boolean): Drawn? =
        drawn[o.id]?.takeIf { it.look == o.look && it.size == piece.surface.size && (want < it.pxPerMm * 1.6f || moving) }

    private fun pieceOf(o: PlacedObject): PlacedObject =
        // Tape is drawn as a longer square-ended piece and cut to length as it goes on screen, so
        // pulling it out does not draw it again for every millimetre.
        if (o.surface.kind != SurfaceKind.TAPE) o else TapeShape.lengthened(o.looking(o.look.copy(tapeEnd = TapeEnd.SQUARE)), ceil(o.widthMm / TAPE_PIECE_MM) * TAPE_PIECE_MM)

    /** Draws [o], whose picture is of [piece], at up to [want] pixels a millimetre. Any thread, with its own [renderer]. */
    private fun render(o: PlacedObject, piece: PlacedObject, want: Float, dark: Boolean, paperArgb: Int, written: List<Pair<InkPortion, BrushStyle>>, renderer: TileRenderer): Drawn {
        val tape = o.surface.kind == SurfaceKind.TAPE; val letters = o.surface.kind == SurfaceKind.LETTERING
        val area = if (tape) piece.visible else o.visible.outset(LIFT_MM / o.scale)
        val px = min(want, MOST_PX / max(area.width, area.height).toFloat())
        val bmp = Bitmap.createBitmap(ceil(area.width * px).toInt().coerceAtLeast(1), ceil(area.height * px).toInt().coerceAtLeast(1), Bitmap.Config.ARGB_8888)
        val c = Canvas(bmp)
        c.scale(px, px); c.translate(-area.minX.toFloat(), -area.minY.toFloat())
        if (!tape) {
            c.save()
            // Its own shadow must not show through it.
            if (o.look.showsThrough) c.clipOutPath((o.surface.outline ?: Outline.rect(o.widthMm, o.heightMm)).toPath())
            c.translate(0.6f / o.scale, 1.7f / o.scale); art.drawLift(c, o, bag, 0x46000000, 1.5f / o.scale); c.restore()
        }
        art.draw(c, piece, bag, px.toDouble(), area, written, renderer, dark, shadow = false, pageArgb = if (letters) paperArgb else o.look.paperArgb)
        return Drawn(bmp, area, piece.surface.size!!, o.look, px)
    }

    private val smooth = Paint(Paint.FILTER_BITMAP_FLAG)
    private val tapeLift = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = 0x3C000000; maskFilter = BlurMaskFilter(0.9f, BlurMaskFilter.Blur.NORMAL) }

    private companion object {
        /** Room round a floating object's picture for its shadow, and the picture's longest side. */
        const val LIFT_MM = 5.0
        const val MOST_PX = 1800f
        const val TAPE_PIECE_MM = 60.0
        /** How many pictures may wait for a finger that has not picked them up yet: they are large. */
        const val MOST_AHEAD = 5
        val WORKER: Executor by lazy { Executors.newSingleThreadExecutor { r -> Ui.worker("gumpaper-lift", r).apply { isDaemon = true } } }
        val MAIN = Handler(Looper.getMainLooper())
    }
}
