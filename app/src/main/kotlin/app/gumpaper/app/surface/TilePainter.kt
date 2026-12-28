package app.gumpaper.app.surface

import android.animation.ValueAnimator
import android.graphics.Canvas
import android.graphics.Paint
import android.graphics.Rect
import android.graphics.RectF
import android.os.SystemClock
import app.gumpaper.core.Id
import app.gumpaper.core.MmRect
import app.gumpaper.core.cache.CacheBudget
import app.gumpaper.core.tiles.TileGrid
import app.gumpaper.core.tiles.TileKey
import app.gumpaper.core.tiles.TilePlan
import app.gumpaper.ink.Gleam
import app.gumpaper.ink.Light
import app.gumpaper.ink.TileCache
import kotlin.math.ceil
import kotlin.math.floor
import kotlin.math.max
import kotlin.math.min

/**
 * Draws any tiled surface the same way wherever it appears: Bible pages, margin sections, and
 * later notebook pages and bag faces (owner 2026-12-20: "loading and flashing seems a bit
 * different on the Bible and the margin"). One painter per view; it may draw several surfaces
 * in a frame (one per margin section).
 *
 * What a frame shows, so a page is never bare and nothing pops (the prototype's feel):
 * - [TilePlan] asks for coarse stand-ins under and ahead of the screen before sharp tiles.
 * - A missing tile shows its nearest coarser tile, upscaled (blurry), with any finer tiles on
 *   top; while any is missing, the last whole frame of the surface is laid under them.
 * - A tile that arrives where a stand-in was showing fades in over [FADE_MS] instead of popping
 *   (instant with reduced motion).
 * - What shines on a tile is lit as it moves on the screen (FINISH-03). Stand-ins are not: they
 *   are only there while the page flies past.
 *
 * The caller sets the transform: screen = (surface mm - [ox], [oy]) * [k], and clips the canvas
 * to the surface. Main thread only.
 */
class TilePainter(val tiles: TileCache, private val budget: CacheBudget) {
    /** What one surface's draw showed. */
    class Frame {
        var missing = 0; var blank = 0
        /** Each visible tile's area and the tile epoch of what it shows there (for fresh ink). */
        val covered = ArrayList<Pair<MmRect, Long>>()
        /** Every visible tile is present and current. */
        var settled = false
        fun reset() { missing = 0; blank = 0; covered.clear(); settled = false }
    }

    /** Where the light stands over this view. */
    val light = Light()
    private val gleam = Gleam.orNull()
    /** Off only to measure what the light costs (GATE-08). */
    internal var gleams = true
    private class Seen(val k: Float, val ox: Double, val oy: Double)
    private var seenBefore = HashMap<Id, Seen>()
    private var seenNow = HashMap<Id, Seen>()
    private var lit = false

    private val paint = Paint(Paint.FILTER_BITMAP_FLAG)
    private val fade = Paint(Paint.FILTER_BITMAP_FLAG)
    private val src = Rect()
    private val dst = RectF()
    private var k = 1f; private var ox = 0.0; private var oy = 0.0
    /** What the surface being drawn is drawn from, for [TileCache.shown]. */
    private var from: MutableSet<TileKey> = HashSet()

    private var frameNo = 0L
    private var missingBefore = HashSet<TileKey>()
    private var missingNow = HashSet<TileKey>()
    private val appeared = HashMap<TileKey, Long>()
    /** True when a tile is still fading in: the view must draw another frame. */
    var animating = false
        private set

    /** Starts a frame: call once per onDraw, before drawing any surface. */
    fun beginFrame() {
        tiles.beginFrame()
        frameNo++
        val t = missingBefore; missingBefore = missingNow; missingNow = t; missingNow.clear()
        animating = false
        for (id in seenBefore.keys) if (id !in seenNow) tiles.hidden(id)
        val s = seenBefore; seenBefore = seenNow; seenNow = s; seenNow.clear()
        lit = false
        val now = SystemClock.uptimeMillis()
        appeared.values.removeAll { now - it > FADE_MS }
        snaps.values.removeAll { it.usedAt < frameNo - 2 }
        if (asked.size > 64) asked.clear()
    }

    /**
     * Draws [visible] (surface mm, inside [bounds], the surface's extent) of [surface] at tile
     * [level], with [dirY] the sign of the last vertical move. Fills [out].
     */
    fun draw(canvas: Canvas, surface: Id, bounds: MmRect, visible: MmRect, level: Int, k: Float, ox: Double, oy: Double, dirY: Int, out: Frame, path: MmRect? = null) {
        out.reset()
        if (visible.isEmpty || k <= 0f) { out.settled = true; return }
        this.k = k; this.ox = ox; this.oy = oy
        // The first surface that was here a frame ago tells how far the paper has moved.
        if (!lit) seenBefore[surface]?.let { was -> light.moved((ox - was.ox) * k, (oy - was.oy) * k, (k / was.k).toDouble()); lit = true }
        seenNow[surface] = Seen(k, ox, oy)
        tiles.shownLevel = level
        val keys = TileGrid.covering(surface, visible, level)
        val complete = keys.all { tiles.get(it) != null }
        request(surface, visible, bounds, level, dirY, path, complete)
        from = tiles.shown(surface); from.addAll(keys)
        if (!complete) drawSnap(canvas, surface, keys)
        val now = SystemClock.uptimeMillis()
        val fading = ValueAnimator.areAnimatorsEnabled()
        var fresh = true
        for (key in keys) {
            val tile = tiles.get(key)
            if (tile == null) {
                out.missing++
                missingNow += key
                val e = drawFallback(canvas, key)
                if (e == NOTHING) out.blank++
                out.covered += key.rect to (if (e == NOTHING) snapEpoch(surface) else e)
                fresh = false
                continue
            }
            if (!tiles.isFresh(key)) fresh = false
            if (fading && key in missingBefore) appeared[key] = now
            val since = appeared[key]
            val a = if (since == null) 1f else ((now - since).toFloat() / FADE_MS).coerceIn(0f, 1f)
            if (a < 1f) {
                // Fade in over the stand-in that was showing, so the page sharpens instead of popping.
                val e = drawFallback(canvas, key)
                fade.alpha = (255 * a).toInt()
                draw(canvas, tile, key, null, fade); gleam(canvas, tile, key, fade.alpha)
                out.covered += key.rect to (if (e == NOTHING) tile.epoch else min(e, tile.epoch))
                animating = true
            } else {
                draw(canvas, tile, key, null, paint); gleam(canvas, tile, key)
                out.covered += key.rect to tile.epoch
            }
        }
        out.settled = complete && fresh
        if (out.settled) keepSnap(surface, keys)
    }

    /** The last whole frame of [surface], where tiles of [keys] are missing. */
    private fun drawSnap(canvas: Canvas, surface: Id, keys: List<TileKey>) {
        val sn = snaps[surface] ?: return
        sn.usedAt = frameNo
        // Only under the missing tiles: drawing the whole last frame under a screen of
        // present tiles was a full screen of extra texture reads on every blurry frame.
        for (key in keys) if (tiles.get(key) == null) {
            val r = key.rect
            canvas.save()
            canvas.clipRect(((r.minX - ox) * k).toFloat(), ((r.minY - oy) * k).toFloat(), ((r.maxX - ox) * k).toFloat(), ((r.maxY - oy) * k).toFloat())
            for ((sk, t) in sn.tiles) if (t.bitmap.width > 1 && sk.rect.intersects(r)) draw(canvas, t, sk, null, paint)
            canvas.restore()
        }
    }

    /**
     * Draws the tiles of [surface] over [area] once more in the same frame as [draw], which has
     * asked for them: what hangs off a page goes over whatever lies beside the page (OBJECT-27),
     * so it is drawn after that, under a clip of its own.
     */
    fun again(canvas: Canvas, surface: Id, area: MmRect, level: Int, k: Float, ox: Double, oy: Double) {
        if (area.isEmpty || k <= 0f) return
        this.k = k; this.ox = ox; this.oy = oy
        val keys = TileGrid.covering(surface, area, level)
        from = tiles.alsoShown(surface); from.addAll(keys)
        drawSnap(canvas, surface, keys)
        val now = SystemClock.uptimeMillis()
        for (key in keys) {
            val tile = tiles.get(key)
            val a = appeared[key]?.let { ((now - it).toFloat() / FADE_MS).coerceIn(0f, 1f) } ?: 1f
            if (tile == null || a < 1f) drawFallback(canvas, key)
            if (tile != null) { draw(canvas, tile, key, null, if (a < 1f) fade.apply { alpha = (255 * a).toInt() } else paint); gleam(canvas, tile, key, (255 * a).toInt()) }
        }
    }

    // ---- Asking for tiles ----

    /** The last plan of a surface, re-sent while the tiles it covers stay the same. */
    private class Asked(val sig: List<Any>, val at: Long, val wants: List<TilePlan.Want>)
    private val asked = HashMap<Id, Asked>()

    /**
     * Asks for the tiles of [TilePlan]. Planning sorts a hundred or so wants; during a scroll the
     * set only changes when a tile row crosses the screen edge, so the last plan is re-sent until
     * then (and at least every [REPLAN_MS], well inside the queue's stale time, so ranks follow
     * the screen centre).
     */
    private fun request(surface: Id, visible: MmRect, bounds: MmRect, level: Int, dirY: Int, path: MmRect?, covered: Boolean) {
        val prefetch = budget.usedBytes < budget.maxBytes * 0.6
        if (path != null) {
            // Flinging: the path shrinks every frame, so plan afresh (only for the fling's length).
            asked.remove(surface)
            for (w in TilePlan.plan(surface, visible, bounds, level, dirY, prefetch, path)) tiles.request(w.key, w.rank)
            return
        }
        val s = TileGrid.mmSize(level)
        val sig = listOf(level, dirY, prefetch, covered, bounds.minX, bounds.minY, bounds.maxX, bounds.maxY,
            floor(visible.minX / s).toInt(), floor(visible.maxX / s).toInt(), floor(visible.minY / s).toInt(), floor(visible.maxY / s).toInt())
        val now = SystemClock.uptimeMillis()
        val last = asked[surface]
        val plan = if (last != null && last.sig == sig && now - last.at < REPLAN_MS) last.wants
            else TilePlan.plan(surface, visible, bounds, level, dirY, prefetch, covered = covered).also { asked[surface] = Asked(sig, now, it) }
        for (w in plan) tiles.request(w.key, w.rank)
    }

    // ---- Drawing tiles ----

    private fun gleam(canvas: Canvas, tile: TileCache.Tile, key: TileKey, alpha: Int = 255) {
        val shine = tile.shine?.takeIf { gleams } ?: return
        gleam?.draw(canvas, shine, tile.bitmap, tile.area ?: key.rect, k, ox, oy, light, alpha)
    }

    /** Draws [tile] of [key], or only what lies in [part] (surface mm). */
    private fun draw(canvas: Canvas, tile: TileCache.Tile, key: TileKey, part: MmRect?, p: Paint) {
        val bmp = tile.bitmap
        if (bmp.width <= 1) return // an empty tile (TileCache shares one transparent pixel)
        val whole = tile.area ?: key.rect
        val r = if (part == null) whole else MmRect(max(part.minX, whole.minX), max(part.minY, whole.minY), min(part.maxX, whole.maxX), min(part.maxY, whole.maxY))
        if (r.isEmpty) return
        dst.set(((r.minX - ox) * k).toFloat(), ((r.minY - oy) * k).toFloat(), ((r.maxX - ox) * k).toFloat(), ((r.maxY - oy) * k).toFloat())
        if (part == null) {
            canvas.drawBitmap(bmp, null, dst, p)
        } else {
            val ppm = key.pxPerMm
            src.set(((r.minX - whole.minX) * ppm).toInt(), ((r.minY - whole.minY) * ppm).toInt(), ceil((r.maxX - whole.minX) * ppm - 1e-6).toInt(), ceil((r.maxY - whole.minY) * ppm - 1e-6).toInt())
            canvas.drawBitmap(bmp, src, dst, p)
        }
    }

    /**
     * Stand-ins while a tile renders, layered so no part of it shows bare paper when anything is
     * cached: the nearest coarser tile (upscaled) first, then any finer tiles one or two levels
     * down on top. Returns the oldest epoch drawn, or [NOTHING].
     */
    private fun drawFallback(canvas: Canvas, key: TileKey): Long {
        var oldest = Long.MAX_VALUE
        var p = key
        for (i in 0 until 6) {
            if (p.level <= TileGrid.MIN_LEVEL) break
            p = p.parent()
            val t = tiles.get(p) ?: continue
            draw(canvas, t, p, key.rect, paint); from += p; oldest = min(oldest, t.epoch)
            break
        }
        for (depth in 2 downTo 1) {
            if (key.level + depth > TileGrid.MAX_LEVEL) continue
            val n = 1 shl depth
            for (dx in 0 until n) for (dy in 0 until n) {
                val c = TileKey(key.surface, key.level + depth, key.tx * n + dx, key.ty * n + dy)
                tiles.get(c)?.let { draw(canvas, it, c, null, paint); from += c; oldest = min(oldest, it.epoch) }
            }
        }
        return if (oldest == Long.MAX_VALUE) NOTHING else oldest
    }

    // ---- Last whole frame (rapid-zoom stand-in) ----

    // Tile bitmaps are hardware bitmaps and are never recycled (an evicted tile is only dropped),
    // so holding the last whole frame's tiles keeps them drawable at little cost: one screenful.
    private class Snap(val tiles: List<Pair<TileKey, TileCache.Tile>>, var usedAt: Long) {
        val epoch = tiles.minOfOrNull { it.second.epoch } ?: NOTHING
    }
    private val snaps = HashMap<Id, Snap>()

    /** The epoch of [surface]'s last whole frame, or [NOTHING] when there is none (bare paper). */
    fun snapEpoch(surface: Id): Long = snaps[surface]?.epoch ?: NOTHING

    /** Forgets [surface]'s last whole frame (its content changed). */
    fun dropSnap(surface: Id) { snaps.remove(surface) }

    fun dropSnaps() = snaps.clear()

    private fun keepSnap(surface: Id, keys: List<TileKey>) {
        snaps[surface] = Snap(keys.map { key -> key to (tiles.get(key) ?: return) }, frameNo)
    }

    companion object {
        /** No content drawn (bare paper). */
        const val NOTHING = -1L
        const val FADE_MS = 140L
        const val REPLAN_MS = 100L
    }
}
