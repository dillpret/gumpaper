package app.gumpaper.ink

import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.PorterDuff
import android.os.Handler
import android.os.Looper
import android.os.Process
import android.os.SystemClock
import android.util.Log
import app.gumpaper.core.Id
import app.gumpaper.core.MmRect
import app.gumpaper.core.cache.ByteCache
import app.gumpaper.core.cache.CacheBudget
import app.gumpaper.core.debug.Watch
import app.gumpaper.core.debug.What
import app.gumpaper.core.tiles.TileGrid
import app.gumpaper.core.tiles.TileKey
import app.gumpaper.core.tiles.TilePlan
import app.gumpaper.core.tiles.TileQueue
import java.util.concurrent.ConcurrentLinkedQueue
import java.util.concurrent.ExecutorService
import java.util.concurrent.Executors
import kotlin.math.ceil
import kotlin.math.floor
import kotlin.math.max
import kotlin.math.min

/** Supplies tile content on a tile thread. Implementations read the document, never the UI. */
fun interface TileSource {
    /** What tile [key] shows in [region], all of the tile or a part of it. */
    fun content(key: TileKey, region: MmRect): TileContent?
}

/**
 * CPU raster tiles of committed content (ADR 0005, ADR 0013: CPU tiles measured best on the
 * SM-P613). Tiles render on background threads into software bitmaps, are copied to hardware
 * bitmaps on the worker so texture upload never lands on the render thread, and count against
 * the shared byte budget (PERF-13).
 *
 * An invalidated tile on the screen keeps showing its old bitmap until the new one is ready, so
 * edits never flash. One nobody sees, such as at another zoom, goes at once ([shown]). The coarsest stand-ins ([TilePlan.FLOOR_LEVEL]) have a small budget of their own, so a
 * screenful of sharp tiles never pushes them out, and [ahead] keeps them ready round the screen:
 * that is what a fling faster than the tiles shows instead of bare paper.
 * All public methods are called on the main thread.
 */
class TileCache(
    budget: CacheBudget,
    private val source: TileSource,
    val meshes: Strokes.MeshCache,
    /** Where the coarsest stand-ins are kept (PERF-13: bounded by bytes too). */
    private val standIns: CacheBudget = budget,
    /** How far a surface's paper reaches, when known: its stand-ins are drawn no larger than that. */
    private val extent: (Id) -> MmRect? = { null },
    /** A tile of [TileKey]'s surface is ready (or failed): only views showing that surface redraw. */
    private val onReady: (TileKey) -> Unit,
) {
    /**
     * [area] is the part of the surface the bitmap covers, or null for the tile's whole square.
     * [shine] says where it catches the light, when anything on it does (ENG-12).
     */
    class Tile(val bitmap: Bitmap, val shine: Shine?, val epoch: Long, val area: MmRect? = null) {
        val bytes get() = bitmap.allocationByteCount.toLong() + (shine?.bytes ?: 0L)
    }

    private val main = Handler(Looper.getMainLooper())
    private val threads = (Runtime.getRuntime().availableProcessors() - 2).coerceIn(2, 4)
    // Well below the UI and render threads, so frames always win over tiles, but above Android's
    // background level (nice 10, which Java priority 4 maps to): threads there are moved to the
    // background group, which gets the slow cores and a sliver of time even when the rest are idle.
    private val workers: ExecutorService = Executors.newFixedThreadPool(threads) { r ->
        Thread({ Process.setThreadPriority(TILE_NICE); r.run() }, "gumpaper-tile")
    }
    private val renderers = ThreadLocal.withInitial { TileRenderer(meshes) }
    private val shines = ThreadLocal.withInitial { ShineArt(meshes) }
    private val scratch = ConcurrentLinkedQueue<Bitmap>()

    private val sharp = ByteCache<TileKey, Tile>(budget, { it.bytes })
    private val floor = ByteCache<TileKey, Tile>(standIns, { it.bytes })
    private fun tilesOf(key: TileKey) = if (key.level == TilePlan.FLOOR_LEVEL) floor else sharp
    private val wanted = HashMap<TileKey, Long>() // epoch each key must reach to be fresh
    /** Tiles rendering now, and the epoch each began at: it will show every edit up to then. */
    private val inFlight = HashMap<TileKey, Long>()
    // What the views want rendered, most urgent first (TilePlan ranks); stale wants drop out, so
    // rapid zooming or a fling never queues behind tiles nobody looks at any more.
    private val queue = TileQueue<TileKey>()
    private var frame = 0L
    private var epoch = 0L
    /** The tiles of each surface its last frame was drawn from, stand-ins too. */
    private val onScreen = HashMap<Id, HashSet<TileKey>>()
    /** Tiles that went while they were being drawn, and the epoch from which a drawing of them is good again. */
    private val gone = HashMap<TileKey, Long>()

    /** Tiles rendering at once: one per worker, so the most urgent want is chosen as late as possible. */
    val maxInFlight get() = threads
    /** Tiles rendering or waiting to render. */
    val busy get() = inFlight.size - (if (drawingAhead != null) 1 else 0) + queue.prune(System.nanoTime())

    /** Starts a new frame: wants made from now on replace the ranks of earlier frames. */
    fun beginFrame() { frame++ }

    /** The newest bitmap for [key], fresh or stale, or null. */
    fun get(key: TileKey): Tile? = tilesOf(key)[key]

    fun isFresh(key: TileKey): Boolean = tilesOf(key).peek(key)?.let { it.epoch >= (wanted[key] ?: 0L) } ?: false

    /** The current epoch: a tile rendered from a request made now or later shows every edit so far. */
    val epochNow get() = epoch

    /**
     * True when no cached tile of [surface] that meets [local], at any level, was rendered before
     * [since]: any of them that is drawn, even as a stand-in, already shows what changed then.
     */
    fun showsSince(surface: Id, local: MmRect, since: Long): Boolean =
        wanted.keys.none { it.surface == surface && TileGrid.touched(it, local) && (tilesOf(it).peek(it)?.epoch ?: Long.MAX_VALUE) < since }

    /**
     * Lets go of the tiles of [surface] that meet [local] and were rendered before [since], once
     * those on screen are newer: ones off screen or at another zoom are not asked for again until
     * they are looked at, and until then would keep [showsSince] waiting for ever.
     */
    fun dropBefore(surface: Id, local: MmRect, since: Long) {
        for (key in wanted.keys) if (key.surface == surface && TileGrid.touched(key, local) && (tilesOf(key).peek(key)?.epoch ?: Long.MAX_VALUE) < since) tilesOf(key).remove(key)
    }

    /** What happened to the ink somewhere, which decides how much of a tile is drawn again. */
    enum class Change { WRITTEN, RUBBED, OTHER }

    fun changed(surface: Id, local: MmRect, how: Change) = when (how) {
        Change.WRITTEN -> written(surface, local)
        Change.RUBBED -> rubbed(surface, local)
        Change.OTHER -> invalidate(surface, local)
    }

    /** Marks tiles of [surface] that meet [local] stale at every level. */
    fun invalidate(surface: Id, local: MmRect) {
        epoch++
        val e = epoch
        for (key in knownKeys(surface)) if (TileGrid.touched(key, local)) { wanted[key] = e; worn.remove(key); dropStale(key) }
        edited()
    }

    /**
     * A frame of [surface] is about to be drawn: the set returned is to be filled with the tiles it
     * is drawn from. Only those keep their old picture when an edit makes them stale. Any other
     * would show the paper as it was when it is next looked at: a clipping thrown away came back
     * for a moment after zooming (owner, 2026-12-27).
     */
    fun shown(surface: Id): MutableSet<TileKey> = alsoShown(surface).also { it.clear() }

    /** The same for more of [surface] in the frame it was already drawn in. */
    fun alsoShown(surface: Id): MutableSet<TileKey> = onScreen.getOrPut(surface) { HashSet() }

    /** [surface] is no longer on the screen. */
    fun hidden(surface: Id) { onScreen.remove(surface) }

    /** [key] was just made stale: it goes, unless it is on the screen, where it shows until it is redrawn. */
    private fun dropStale(key: TileKey) {
        dropStandIn(key)
        if (onScreen[key.surface]?.contains(key) == true) return
        tilesOf(key).remove(key); worn.remove(key)
        if (key in inFlight) gone[key] = epoch
    }

    // ---- Writing and rubbing out: drawing again only what changed ----

    /**
     * The part of a stale tile that has to be drawn again, given a bitmap that shows every edit up
     * to [since]. [rubbed]: the eraser was there, not only the pen.
     */
    private class Wear(val area: MmRect, val since: Long, val rubbed: Boolean)
    private val worn = HashMap<TileKey, Wear>()
    /** Tiles the eraser had drawn again in part since they were last drawn whole. */
    private val mended = HashSet<TileKey>()
    /** True while some tile was drawn again only in part, and is still to be drawn whole. */
    val mending: Boolean get() = mended.isNotEmpty()
    /** The drawable copies of tiles being written on or rubbed out, so the next bit of the same tile needn't read it back. Used by tile threads. */
    private class Base(val bitmap: Bitmap, val epoch: Long)
    private val bases = object : LinkedHashMap<TileKey, Base>() {
        override fun removeEldestEntry(eldest: Map.Entry<TileKey, Base>) = size > MAX_BASES
    }
    private val redrawMended = Runnable { drawMendedWhole() }

    /**
     * The eraser changed [local] of [surface], and nothing else. Tiles that were up to date are
     * drawn again only there, which is quick enough to keep up with the eraser; drawing every
     * whole tile a rubbed stroke crosses was not (owner, 2026-12-25). Once the eraser has rested
     * a moment they are drawn whole, since a cut can change the grain of what is left of a stroke.
     */
    fun rubbed(surface: Id, local: MmRect) {
        wear(surface, local, rubbed = true)
        // The eraser is on the screen, so these are too: begun now, they are often ready for the very next frame.
        for (key in worn.keys.filter { it.surface == surface && it.level == shownLevel && TileGrid.touched(it, local) }) request(key, 0.0)
        if (mended.isNotEmpty()) redrawMendedLater()
    }

    /**
     * Whole strokes were written, or taken back, in [local] of [surface], and nothing else changed.
     * A tile is drawn whole for the first of them, and for those that follow only where they are:
     * on a full page a whole tile for each word kept every tile thread busy beside the pen.
     */
    fun written(surface: Id, local: MmRect) = wear(surface, local.outset(EDGE_ROOM_MM), rubbed = false)

    private fun wear(surface: Id, local: MmRect, rubbed: Boolean) {
        epoch++
        for (key in knownKeys(surface)) if (TileGrid.touched(key, local)) {
            val need = wanted[key] ?: 0L
            val before = worn[key]
            if (before != null) worn[key] = Wear(before.area.union(local), before.since, before.rubbed || rubbed)
            else if (isFresh(key) || (inFlight[key] ?: -1L) >= need) worn[key] = Wear(local, need, rubbed)
            wanted[key] = epoch; dropStale(key)
        }
        edited()
    }

    private fun redrawMendedLater() { main.removeCallbacks(redrawMended); main.postDelayed(redrawMended, QUIET_MS) }

    private fun drawMendedWhole() {
        if (workers.isShutdown) return
        epoch++
        val keys = mended.filter { it in wanted }
        mended.clear(); synchronized(bases) { bases.clear() }
        for (key in keys) { wanted[key] = epoch; worn.remove(key) }
        keys.forEach(onReady)
    }

    fun invalidateSurface(surface: Id) {
        epoch++
        for (key in knownKeys(surface)) { wanted[key] = epoch; worn.remove(key); dropStale(key) }
        edited()
    }

    fun clear() { sharp.removeIf { true }; floor.removeIf { true }; wanted.clear(); worn.clear(); mended.clear(); gone.clear(); synchronized(bases) { bases.clear() }; queue.clear(); epoch++ }

    // ---- Stand-ins drawn ahead of time ----

    /** The level the views draw at: above the floor, its tiles are only stand-ins. */
    var shownLevel = TileGrid.MAX_LEVEL
    private var aheadKeys: List<TileKey> = emptyList()
    /** The next of [aheadKeys] to look at: each is drawn at most once per round, so two books sharing the budget cannot keep pushing each other out. */
    private var aheadAt = 0
    private var drawingAhead: TileKey? = null
    private var editedAt = 0L
    private val later = Runnable { pump() }

    /**
     * A stand-in that an edit made stale goes at once (the sharp tile keeps showing until it is
     * redrawn), so nothing waits for it: fresh ink and things just laid down stay drawn over the
     * page until every tile there shows them ([showsSince]).
     */
    private fun dropStandIn(key: TileKey) { if (key.level == TilePlan.FLOOR_LEVEL && shownLevel > key.level) floor.remove(key) }

    private fun edited() { editedAt = SystemClock.uptimeMillis(); aheadAt = 0; if (aheadKeys.isNotEmpty()) wakeLater(QUIET_MS) }

    private fun wakeLater(ms: Long) { main.removeCallbacks(later); main.postDelayed(later, ms) }

    /**
     * Keeps stand-ins ready for [keys] ([TilePlan.FLOOR_LEVEL], nearest first): one at a time, only
     * while nothing on or near the screen is wanted and no edit was just made, as many as fit in
     * three quarters of their budget. Never counted in [busy], as nobody waits for them.
     */
    fun ahead(keys: List<TileKey>) {
        var room = standIns.maxBytes * 3 / 4
        aheadKeys = keys.takeWhile { k -> room -= sizeOf(k); room >= 0 }
        // Most recently used, nearest last, so what drops out first is what lies furthest off.
        for (k in aheadKeys.asReversed()) floor[k]
        aheadAt = 0
        pump()
    }

    private fun sizeOf(key: TileKey): Long = (areaOf(key) ?: key.rect).let { ceil(it.width * key.pxPerMm).toLong() * ceil(it.height * key.pxPerMm).toLong() * 4 }

    /** The part of stand-in [key] its paper reaches, in whole pixels, or null for all of it. */
    private fun areaOf(key: TileKey): MmRect? {
        if (key.level != TilePlan.FLOOR_LEVEL) return null
        val e = extent(key.surface) ?: return null
        val r = key.rect; val px = key.pxPerMm
        val x0 = max(r.minX, e.minX); val y0 = max(r.minY, e.minY); val x1 = min(r.maxX, e.maxX); val y1 = min(r.maxY, e.maxY)
        if (x1 <= x0 || y1 <= y0) return null
        return MmRect(x0, y0, x0 + ceil((x1 - x0) * px) / px, y0 + ceil((y1 - y0) * px) / px)
    }

    /** True once every stand-in asked for with [ahead] is drawn. */
    val aheadReady: Boolean get() = drawingAhead == null && aheadAt >= aheadKeys.size

    private fun nextAhead(): TileKey? {
        while (aheadAt < aheadKeys.size && aheadKeys[aheadAt].let { isFresh(it) || it in inFlight }) aheadAt++
        if (drawingAhead != null || aheadAt >= aheadKeys.size) return null
        val wait = editedAt + QUIET_MS - SystemClock.uptimeMillis()
        if (wait > 0) { wakeLater(wait); return null }
        val key = aheadKeys[aheadAt++]
        wanted.getOrPut(key) { epoch }
        drawingAhead = key
        return key
    }

    private fun knownKeys(surface: Id): List<TileKey> {
        // Forget keys whose bitmap was evicted and that are not rendering: they start fresh.
        wanted.keys.removeAll { tilesOf(it).peek(it) == null && it !in inFlight }
        worn.keys.retainAll(wanted.keys)
        return wanted.keys.filter { it.surface == surface }
    }

    /**
     * Asks for [key] to be rendered if it is missing or stale, at [rank] (lower is sooner, see
     * TilePlan). Returns true if it is queued or rendering.
     */
    fun request(key: TileKey, rank: Double = 1.0): Boolean {
        val need = wanted.getOrPut(key) { epoch }
        val have = tilesOf(key).peek(key)
        if (have != null && have.epoch >= need) { queue.remove(key); return false }
        // Now somebody waits for it: they hear when it is ready.
        if (key in inFlight) { if (key == drawingAhead) drawingAhead = null; return true }
        queue.want(key, rank, frame, System.nanoTime())
        pump()
        return true
    }

    /** Starts the most urgent wants while a worker is free. */
    private fun pump() {
        // The view was released while tiles were rendering: their results still post back here.
        if (workers.isShutdown) return
        while (inFlight.size < threads) {
            val key = queue.next(System.nanoTime(), TilePlan.PREFETCH_RANK) ?: nextAhead() ?: queue.next(System.nanoTime()) ?: return
            if (key in inFlight || isFresh(key)) continue
            start(key)
        }
    }

    /** The tile of [key] on screen, when only what [wear] names of it needs drawing again. */
    private fun mendable(key: TileKey, wear: Wear): Tile? {
        val t = tilesOf(key).peek(key) ?: return null
        if (t.area != null || t.epoch < wear.since || t.bitmap.width != TileGrid.PX) return null
        // Reading a tile back holds up the thread that draws frames. The eraser can't wait for a
        // whole tile; the pen's stroke shows meanwhile, so the first tile is drawn whole and kept.
        return t.takeIf { wear.rubbed || synchronized(bases) { bases[key]?.epoch == t.epoch } }
    }

    private fun start(key: TileKey) {
        val jobEpoch = epoch; val area = areaOf(key)
        inFlight[key] = jobEpoch
        val wear = worn.remove(key)
        val was = if (wear == null || area != null) null else mendable(key, wear)
        if (was == null) mended -= key else if (wear!!.rubbed) mended += key
        workers.execute {
            val result = try {
                was?.let { mend(key, jobEpoch, it, wear!!) } ?: render(key, jobEpoch, area, keep = wear != null)
            } catch (t: Throwable) { Log.e("GumPaper", "tile render failed for $key", t); null }
            main.post { drawn(key, jobEpoch, result, rubbed = was != null && wear!!.rubbed) }
        }
    }

    private fun drawn(key: TileKey, jobEpoch: Long, result: Tile?, rubbed: Boolean) {
        inFlight -= key
        val ahead = key == drawingAhead
        if (ahead) drawingAhead = null
        if (workers.isShutdown) return
        // A stand-in that an edit overtook is not kept (see dropStandIn), nor any tile an edit took away meanwhile.
        val overtaken = jobEpoch < (gone.remove(key) ?: 0L) || key.level == TilePlan.FLOOR_LEVEL && shownLevel > key.level && jobEpoch < (wanted[key] ?: 0L)
        if (result != null && !overtaken) tilesOf(key).put(key, result)
        if (rubbed) redrawMendedLater()
        pump()
        if (!ahead) onReady(key)
    }

    /** Where tile render time goes (debug overlay, HeavyScrollTest): reading, drawing, uploading. */
    val timing = RenderTiming()

    /** Draws [key] whole. [keep]: more is likely to be written there soon, so its drawable copy is kept. */
    private fun render(key: TileKey, jobEpoch: Long, area: MmRect?, keep: Boolean): Tile? {
        val t0 = System.nanoTime()
        val content = source.content(key, key.rect) ?: return null
        val t1 = System.nanoTime()
        // A tile with nothing on it (most of a margin section) costs no memory: one shared pixel.
        if ((content.art == null || content.edge?.paper?.intersects(key.rect) == false) && content.ink.isEmpty() && content.lying.isEmpty()) { timing.add(key.level, content.ink.size, t1 - t0, 0, 0); return Tile(EMPTY, null, jobEpoch) }
        val r = area ?: key.rect
        val bmp = if (area != null) Bitmap.createBitmap(Math.round(r.width * key.pxPerMm).toInt(), Math.round(r.height * key.pxPerMm).toInt(), Bitmap.Config.ARGB_8888)
            else scratch.poll() ?: Bitmap.createBitmap(TileGrid.PX, TileGrid.PX, Bitmap.Config.ARGB_8888)
        // Opaque paper: the tile is drawn without blending (scratch bitmaps are reused, so set both ways).
        bmp.setHasAlpha(!(content.art?.opaque == true && (content.outline == null || content.outline.isRectangle) && content.edge?.covers(r) != false))
        val c = Canvas(bmp)
        c.drawColor(Color.TRANSPARENT, PorterDuff.Mode.CLEAR)
        val scale = key.pxPerMm.toFloat()
        c.scale(scale, scale)
        c.translate(-r.minX.toFloat(), -r.minY.toFloat())
        c.clipRect(r.minX.toFloat(), r.minY.toFloat(), r.maxX.toFloat(), r.maxY.toFloat())
        renderers.get()!!.draw(c, r, key.pxPerMm, content)
        val shine = if (Gleam.supported) shines.get()!!.of(content, r, key.pxPerMm) else null
        val t2 = System.nanoTime()
        val hw = bmp.copy(Bitmap.Config.HARDWARE, false)
        timing.add(key.level, content.ink.size, t1 - t0, t2 - t1, System.nanoTime() - t2)
        return if (hw != null) {
            if (area != null) bmp.recycle() else spare(key, bmp, jobEpoch, keep)
            Tile(hw, shine, jobEpoch, area)
        } else {
            Tile(bmp, shine, jobEpoch, area)
        }
    }

    /** The drawable copy [bmp] of a whole tile just drawn: kept for more to be drawn on it, or used for another. */
    private fun spare(key: TileKey, bmp: Bitmap, jobEpoch: Long, keep: Boolean) {
        if (keep) synchronized(bases) { bases[key] = Base(bmp, jobEpoch) } else if (scratch.size < 2 * threads) scratch.add(bmp) else bmp.recycle()
    }

    /**
     * [was] with only the part [wear] names drawn again, or null when that is most of the tile, or
     * the tile can't be read back, and drawing it whole is as good.
     */
    private fun mend(key: TileKey, jobEpoch: Long, was: Tile, wear: Wear): Tile? {
        val t0 = System.nanoTime(); val part = wear.area
        val px = key.pxPerMm; val whole = key.rect
        // Whole pixels, so what is drawn again meets the rest without a seam.
        val x0 = floor((part.minX - whole.minX) * px).toInt().coerceIn(0, TileGrid.PX); val x1 = ceil((part.maxX - whole.minX) * px).toInt().coerceIn(0, TileGrid.PX)
        val y0 = floor((part.minY - whole.minY) * px).toInt().coerceIn(0, TileGrid.PX); val y1 = ceil((part.maxY - whole.minY) * px).toInt().coerceIn(0, TileGrid.PX)
        if ((x1 - x0) * (y1 - y0) > TileGrid.PX * TileGrid.PX / 2) return null
        if (x1 <= x0 || y1 <= y0) {
            synchronized(bases) { bases[key]?.takeIf { it.epoch == was.epoch }?.let { bases[key] = Base(it.bitmap, jobEpoch) } }
            return Tile(was.bitmap, was.shine, jobEpoch)
        }
        val r = MmRect(whole.minX + x0 / px, whole.minY + y0 / px, whole.minX + x1 / px, whole.minY + y1 / px)
        // All the ink that shows here, as far as it may reach past its bounds, though no more than the whole tile is drawn from.
        val near = MmRect(maxOf(whole.minX, r.minX - EDGE_ROOM_MM), maxOf(whole.minY, r.minY - EDGE_ROOM_MM), minOf(whole.maxX, r.maxX + EDGE_ROOM_MM), minOf(whole.maxY, r.maxY + EDGE_ROOM_MM))
        val content = source.content(key, near) ?: return null
        val bmp = synchronized(bases) { bases.remove(key) }?.takeIf { it.epoch == was.epoch }?.bitmap
            ?: was.bitmap.copy(Bitmap.Config.ARGB_8888, true) ?: return null
        val t1 = System.nanoTime()
        val c = Canvas(bmp)
        c.clipRect(x0, y0, x1, y1)
        c.drawColor(Color.TRANSPARENT, PorterDuff.Mode.CLEAR)
        c.scale(px.toFloat(), px.toFloat())
        c.translate(-whole.minX.toFloat(), -whole.minY.toFloat())
        renderers.get()!!.draw(c, r, px, content)
        // What shines is one small map for the whole tile. Rubbing out never adds to it.
        val shine = if (!Gleam.supported || was.shine == null && (wear.rubbed || content.ink.none { ShineArt.shines(it.second) })) null else source.content(key, whole)?.let { shines.get()!!.of(it, whole, px) }
        val t2 = System.nanoTime()
        val hw = bmp.copy(Bitmap.Config.HARDWARE, false) ?: return null
        synchronized(bases) { bases[key] = Base(bmp, jobEpoch) }
        timing.add(key.level, content.ink.size, t1 - t0, t2 - t1, System.nanoTime() - t2)
        return Tile(hw, shine, jobEpoch)
    }

    /** The memory all sharp tiles take, and how much of it is their shine maps. */
    fun bytes(): Pair<Long, Long> = wanted.keys.mapNotNull { sharp.peek(it) }.let { t -> t.sumOf { it.bytes } to t.sumOf { it.shine?.bytes ?: 0L } }

    fun shutdown() { main.removeCallbacks(later); main.removeCallbacks(redrawMended); aheadKeys = emptyList(); floor.removeIf { true }; workers.shutdownNow() }

    private companion object {
        const val TILE_NICE = 5
        /** How long after an edit stand-ins wait before they are drawn again, so writing is never slowed. */
        const val QUIET_MS = 600L
        /** Drawable copies kept of tiles being changed, a megabyte each: a line of writing crosses three or four, twice that near a tile's edge. */
        const val MAX_BASES = 6
        /** How far ink may show past a stroke's stored bounds: specks beyond a textured edge, a nib's corners. */
        const val EDGE_ROOM_MM = 2.0
        val EMPTY: Bitmap = Bitmap.createBitmap(1, 1, Bitmap.Config.ARGB_8888)
    }

}

/** Rolling tile render timings, written by tile threads and read for the debug overlay; debug mode notes them too. */
class RenderTiming {
    private val n = 64
    private val read = LongArray(n); private val draw = LongArray(n); private val upload = LongArray(n)
    private val inks = IntArray(n); private val levels = IntArray(n)
    private var count = 0L

    fun add(level: Int, ink: Int, readNs: Long, drawNs: Long, uploadNs: Long) {
        Watch.took(What.TILE_READ, readNs, ink.toLong(), level.toLong())
        Watch.took(What.TILE_DRAWN, drawNs, ink.toLong(), level.toLong())
        Watch.took(What.TILE_UPLOADED, uploadNs, ink.toLong(), level.toLong())
        keep(level, ink, readNs, drawNs, uploadNs)
    }

    @Synchronized private fun keep(level: Int, ink: Int, readNs: Long, drawNs: Long, uploadNs: Long) {
        val i = (count % n).toInt()
        read[i] = readNs; draw[i] = drawNs; upload[i] = uploadNs; inks[i] = ink; levels[i] = level
        count++
    }

    @Synchronized fun summary(): String {
        val m = minOf(count, n.toLong()).toInt()
        if (m == 0) return "tiles: none rendered"
        fun med(a: LongArray) = a.copyOf(m).sorted()[m / 2] / 1e6
        fun p95(a: LongArray) = a.copyOf(m).sorted()[((m - 1) * 0.95).toInt()] / 1e6
        return "tiles %d: read %.1f/%.1f draw %.1f/%.1f upload %.1f/%.1f ms (median/p95), ink %d/tile".format(
            count, med(read), p95(read), med(draw), p95(draw), med(upload), p95(upload), inks.copyOf(m).sorted()[m / 2])
    }
}
