package app.gumpaper.app.surface

import android.animation.ValueAnimator
import android.graphics.Canvas
import android.graphics.Path
import android.graphics.RectF
import android.os.SystemClock
import android.view.View
import app.gumpaper.core.Id
import app.gumpaper.core.MmRect
import app.gumpaper.core.StrokeCodec
import app.gumpaper.core.debug.Watch
import app.gumpaper.core.debug.What
import app.gumpaper.core.model.BrushStyle
import app.gumpaper.core.model.DarkPaper
import app.gumpaper.core.model.InkPortion
import app.gumpaper.core.model.Placed
import app.gumpaper.core.model.ToolType
import app.gumpaper.ink.Brushes
import app.gumpaper.ink.Gleam
import app.gumpaper.ink.ShineArt
import app.gumpaper.ink.Strokes
import app.gumpaper.ink.TileContent
import app.gumpaper.ink.TileRenderer
import app.gumpaper.ink.TintBlend
import app.gumpaper.ink.WetGrain
import app.gumpaper.ink.toPath
import java.util.concurrent.Executors

/**
 * Ink that is not in the tiles yet, drawn the same way on every tiled surface (owner 2026-12-20:
 * writing on the Bible, the margin and the bag should behave the same, so a pen fix fixes all):
 *
 * - Wet ink: the stroke under the pen when the surface draws it itself instead of Jetpack Ink's
 *   wet layer ([WetInk]: tints beneath the print, pencil and wax with grain), and finished strokes
 *   still showing until their dry ink draws in the same frame.
 * - Fresh ink: just-committed dry ink, drawn directly wherever what is on screen (a tile, a
 *   stand-in or the last whole frame) was rendered before it, until every tile of its surface at
 *   every level has caught up. Nothing blinks at the hand-off, on a pan or on a zoom.
 *
 * Tints go on blended, matched to the paper ([paperArgb]), so the print and ink already in the
 * tiles show through as if on top (W1) and the tint is the colour it will dry to. Main thread only, except the mesh worker.
 */
class LiveInk(private val host: View, private val meshes: Strokes.MeshCache, private val painter: TilePainter?) {
    private val renderer = TileRenderer(meshes)
    private val meshWorker = Executors.newSingleThreadExecutor { r -> Thread(r, "gumpaper-mesh") }

    /**
     * The paper beneath (opaque ARGB). Wet and fresh tints go on top of tiles that already hold the
     * print and ink, matched to this paper so they are exactly the colour they will dry to.
     */
    var paperArgb: Int
        get() = tint.paperArgb
        set(v) { tint.paperArgb = v or 0xFF000000.toInt() }
    private val tint = TintBlend()

    private val area = RectF()

    /** Draws tints that lie in [r] (surface millimetres), matched to the paper. */
    private inline fun tinted(canvas: Canvas, r: MmRect, draw: () -> Unit) {
        // A little over the stored bounds, for texture beyond a stroke's edge.
        area.set((r.minX - TINT_ROOM_MM).toFloat(), (r.minY - TINT_ROOM_MM).toFloat(), (r.maxX + TINT_ROOM_MM).toFloat(), (r.maxY + TINT_ROOM_MM).toFloat())
        tint.draw(canvas, area, draw)
    }

    private fun drawWet(canvas: Canvas, w: WetInk, k: Float, grid: WetGrain.Grid) {
        if (w.isEmpty) return
        // Every page in view draws the ink of the pages beside it, in case it has run onto it. Mostly
        // it hasn't, and preparing it for each of them made a frame cost two or three times as much.
        w.boundsTo(area)
        @Suppress("DEPRECATION") // The one without an edge type is newer than the oldest Android this runs on.
        if (canvas.quickReject(area, Canvas.EdgeType.AA)) return
        val clip = w.clip
        if (clip != null) { canvas.save(); canvas.clipPath(clip) }
        if (w.under) { w.boundsTo(area); tint.draw(canvas, area) { w.draw(canvas, paperArgb, k.toDouble(), grid) } } else w.draw(canvas, pxPerMm = k.toDouble(), grid = grid)
        if (clip != null) canvas.restore()
    }

    // ---- Wet ink ----

    /** The stroke being written when the surface draws it itself, else null. */
    var wet: WetInk? = null
        private set
    private val handing = ArrayList<WetInk>()

    fun startWet(surface: Id, style: BrushStyle) { wet = WetInk(surface, style) }

    /** Adds a pen position in [wet]'s surface millimetres. */
    fun addWet(xMm: Float, yMm: Float, pressure: Float, timeMs: Long) {
        val w = wet ?: return
        w.add(xMm, yMm, pressure, timeMs)
        host.invalidate()
    }

    /** Adds a predicted pen position after the real ones: drawn until the next real one ([WetInk.addPredicted]). */
    fun addPredicted(xMm: Float, yMm: Float, pressure: Float, timeMs: Long) { wet?.addPredicted(xMm, yMm, pressure, timeMs) }

    /** Stops drawing the wet stroke (cancelled). */
    fun endWet() { if (wet != null) { wet = null; host.invalidate() } }

    /** The pen lifted: the wet stroke keeps drawing until [dropWet], while a new one may start. */
    fun releaseWet(): WetInk? { val w = wet ?: return null; w.finish(); wet = null; handing += w; return w }

    /** Draws [w], just finished in Ink's wet layer, from this frame on until [dropWet]. */
    fun holdWet(w: WetInk) { handing += w; host.invalidate() }

    fun dropWet(w: WetInk?) { if (w != null && handing.remove(w)) host.invalidate() }

    // ---- Fresh ink ----

    /** Ink committed at tile epoch [epoch]: tiles rendered at that epoch or later already show it. */
    private class Fresh(val surface: Id, var ink: List<Pair<InkPortion, BrushStyle>>, val region: MmRect, val epoch: Long) {
        /** When every tile on screen first showed it. */
        var shownAt = 0L
    }
    private val fresh = ArrayList<Fresh>()
    private val clip = Path()

    /**
     * Takes over drawing of just-committed [ink] (on one or more surfaces): its meshes are built off the
     * UI thread, then [ready] runs (the caller drops the wet stroke) and the ink draws here in the
     * same frame. The document must already have invalidated the tiles.
     */
    fun addFresh(ink: List<Pair<InkPortion, BrushStyle>>, ready: () -> Unit) {
        val painter = painter
        if (ink.isEmpty() || painter == null || meshWorker.isShutdown) { ready(); return }
        val paper = paperArgb
        meshWorker.execute {
            for ((p, st) in ink) if (st.tool != ToolType.PENCIL && st.tool != ToolType.WAX) Watch.time(What.MESH) {
                val shown = DarkPaper.on(paper, st)
                meshes.get(p.id, Brushes.argb(shown)) { Strokes.build(shown, StrokeCodec.decode(p.points)) }
            }
            host.post {
                // A stroke across pages draws on each page it reached.
                for ((surface, part) in ink.groupBy { it.first.surface })
                    fresh += Fresh(surface, part, part.map { it.first.bounds }.reduce { a, b -> a.union(b) }, painter.tiles.epochNow)
                while (fresh.size > MAX_FRESH) fresh.removeAt(0)
                ready()
                host.invalidate()
            }
        }
    }

    /** Drops fresh ink (after undo or redo, the tiles are the truth again). */
    fun clearFresh() { if (fresh.isNotEmpty()) { fresh.clear(); host.invalidate() } }

    /** The eraser took [gone] and left [pieces]: fresh ink is cut the same way, so what is left of it never blinks. */
    fun rub(gone: Set<Id>, pieces: List<Pair<InkPortion, BrushStyle>>) {
        for (f in fresh) if (f.ink.any { it.first.id in gone }) {
            val marks = f.ink.mapTo(HashSet()) { it.first.mark }
            f.ink = f.ink.filter { it.first.id !in gone } + pieces.filter { it.first.surface == f.surface && it.first.mark in marks }
        }
        if (fresh.removeAll { it.ink.isEmpty() }) host.invalidate()
    }

    /** Any wet ink still shows, on whatever surface. */
    val wetAnywhere: Boolean get() = wet != null || handing.isNotEmpty()

    /** True while anything here still draws on [surface]. */
    fun drawsOn(surface: Id) = fresh.any { it.surface == surface } || handing.any { it.surface == surface } || wet?.surface == surface

    // ---- Drawing ----

    /**
     * Draws [surface]'s fresh and wet ink. The canvas is in screen pixels; surface millimetres map
     * by screen = (mm - [ox], [oy]) * [k]. [covered] is the painter's frame for this surface.
     */
    fun draw(canvas: Canvas, surface: Id, k: Float, ox: Double, oy: Double, covered: List<Pair<MmRect, Long>>) {
        if (fresh.isEmpty() && handing.isEmpty() && wet == null) return
        canvas.save()
        canvas.scale(k, k)
        canvas.translate(-ox.toFloat(), -oy.toFloat())
        drawFresh(canvas, surface, k, covered)
        // Wet tints under the print and ink (W1), then wet pencil on top with its grain.
        val list = wets(surface); val grid = WetGrain.Grid.of(k, ox, oy)
        for (w in list) if (w.under) drawWet(canvas, w, k, grid)
        for (w in list) if (!w.under) drawWet(canvas, w, k, grid)
        canvas.restore()
    }

    /**
     * Draws the fresh ink of [item], which lies on [page] and is drawn by that page's tiles
     * (OBJECT-01: ink on a turned or scaled photo stays with it). The canvas is in screen pixels;
     * the page's millimetres map by screen = (mm - [ox], [oy]) * [k]; [covered] is the painter's
     * frame for the page. Tints blend against [paperArgb], the item's own paper, or go on plainly
     * over a picture (null).
     */
    fun drawOn(canvas: Canvas, item: Placed, page: Id, k: Float, ox: Double, oy: Double, covered: List<Pair<MmRect, Long>>, itemPaper: Int?) {
        val it = fresh.iterator()
        while (it.hasNext()) {
            val f = it.next()
            if (f.surface != item.id) continue
            // Where the ink lies on the page (an upright box round it when the item is turned).
            val r = f.region; val pl = item.placement
            val at = listOf(pl.toView(r.minX, r.minY), pl.toView(r.maxX, r.minY), pl.toView(r.maxX, r.maxY), pl.toView(r.minX, r.maxY))
            val area = MmRect(at.minOf { p -> p.x }, at.minOf { p -> p.y }, at.maxOf { p -> p.x }, at.maxOf { p -> p.y })
            clip.reset()
            var any = false
            for ((c, e) in covered) if (e < f.epoch && c.intersects(area)) {
                clip.addRect(c.minX.toFloat(), c.minY.toFloat(), c.maxX.toFloat(), c.maxY.toFloat(), Path.Direction.CW); any = true
            }
            if (!any) {
                val painter = painter ?: run { it.remove(); continue }
                val snap = painter.snapEpoch(page)
                if (painter.tiles.showsSince(page, area, f.epoch) && (snap == TilePainter.NOTHING || snap >= f.epoch)) it.remove()
                continue
            }
            canvas.save()
            canvas.scale(k, k)
            canvas.translate(-ox.toFloat(), -oy.toFloat())
            canvas.clipPath(clip)
            canvas.translate(item.xMm.toFloat(), item.yMm.toFloat())
            canvas.rotate(item.rotDeg); canvas.scale(item.scale, item.scale)
            item.surface.outline?.let { o -> canvas.clipPath(o.toPath()) }
            val px = (k * item.scale).toDouble()
            val (tints, inks) = f.ink.partition { p -> p.second.isTint }
            if (tints.isNotEmpty()) {
                if (itemPaper == null) renderer.draw(canvas, r, px, TileContent(null, tints))
                else {
                    val was = paperArgb; paperArgb = itemPaper
                    tinted(canvas, r) { renderer.draw(canvas, r, px, TileContent(null, tints, paperArgb = itemPaper)) }
                    paperArgb = was
                }
            }
            if (inks.isNotEmpty()) renderer.draw(canvas, r, px, TileContent(null, inks))
            canvas.restore()
        }
    }

    /**
     * Draws only the wet ink of [surface] (no fresh ink), mapped by screen = (mm - [ox], [oy]) * [k]:
     * a stroke that runs off its page onto the next shows there while still wet, as it will
     * when dry (owner 2026-12-21: wet ink stopped at the page edge, then appeared on drying).
     */
    fun drawWet(canvas: Canvas, surface: Id, k: Float, ox: Double, oy: Double) {
        val list = wets(surface); val grid = WetGrain.Grid.of(k, ox, oy)
        if (list.isEmpty()) return
        canvas.save()
        canvas.scale(k, k)
        canvas.translate(-ox.toFloat(), -oy.toFloat())
        for (w in list) if (w.under) drawWet(canvas, w, k, grid)
        for (w in list) if (!w.under) drawWet(canvas, w, k, grid)
        canvas.restore()
    }

    /** Draws [w] at the top left of [canvas] as it would draw under the pen ([Rehearsal]). */
    fun rehearse(canvas: Canvas, w: WetInk, k: Float) { canvas.scale(k, k); drawWet(canvas, w, k, WetGrain.Grid.of(k, 0.0, 0.0)) }

    private fun wets(surface: Id): List<WetInk> {
        val w = wet
        val out = handing.filter { it.surface == surface }
        return if (w != null && w.surface == surface) out + w else out
    }

    private fun drawFresh(canvas: Canvas, surface: Id, k: Float, covered: List<Pair<MmRect, Long>>) {
        val it = fresh.iterator()
        while (it.hasNext()) {
            val f = it.next()
            if (f.surface != surface) continue
            // Only where what is on screen predates the ink.
            clip.reset()
            var any = false
            for ((r, e) in covered) if (e < f.epoch && r.intersects(f.region)) {
                clip.addRect(r.minX.toFloat(), r.minY.toFloat(), r.maxX.toFloat(), r.maxY.toFloat(), Path.Direction.CW); any = true
            }
            if (!any && settling(canvas, f, k)) continue
            if (!any) {
                // Retired once no tile of the surface, at any level, is older than it.
                val painter = painter ?: run { it.remove(); continue }
                val snap = painter.snapEpoch(surface)
                if (painter.tiles.showsSince(surface, f.region, f.epoch) && (snap == TilePainter.NOTHING || snap >= f.epoch)) it.remove()
                continue
            }
            canvas.save()
            canvas.clipPath(clip)
            val (tints, inks) = f.ink.partition { p -> p.second.isTint }
            if (tints.isNotEmpty()) tinted(canvas, f.region) { renderer.draw(canvas, f.region, k.toDouble(), TileContent(null, tints, paperArgb = paperArgb)) }
            if (inks.isNotEmpty()) renderer.draw(canvas, f.region, k.toDouble(), TileContent(null, inks))
            canvas.restore()
        }
    }

    /**
     * Shiny ink is in the light as soon as its tiles show it. It is drawn over them a moment longer,
     * fading, so the light comes up on it instead of flicking on as it dries (owner, 2026-12-11).
     */
    private fun settling(canvas: Canvas, f: Fresh, k: Float): Boolean {
        if (!Gleam.supported || !ValueAnimator.areAnimatorsEnabled() || f.ink.none { ShineArt.shines(it.second) }) return false
        val now = SystemClock.uptimeMillis()
        if (f.shownAt == 0L) f.shownAt = now
        val left = 1f - (now - f.shownAt) / SETTLE_MS
        if (left <= 0f) return false
        val r = f.region
        canvas.saveLayerAlpha(r.minX.toFloat(), r.minY.toFloat(), r.maxX.toFloat(), r.maxY.toFloat(), (255 * left).toInt())
        renderer.draw(canvas, r, k.toDouble(), TileContent(null, f.ink.filter { !it.second.isTint }))
        canvas.restore()
        host.postInvalidateOnAnimation()
        return true
    }

    fun release() { meshWorker.shutdownNow() }

    private companion object {
        const val TINT_ROOM_MM = 1.5
        /** Fresh ink entries kept at most (each is retired once every tile has caught up). */
        const val MAX_FRESH = 64
        const val SETTLE_MS = 200f
    }
}
