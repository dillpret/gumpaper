package app.gumpaper.ink

import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.PorterDuff
import android.os.Handler
import android.os.Looper
import android.util.Log
import app.gumpaper.core.Id
import app.gumpaper.core.MmRect
import app.gumpaper.core.cache.ByteCache
import app.gumpaper.core.cache.CacheBudget
import app.gumpaper.core.tiles.TileGrid
import app.gumpaper.core.tiles.TileKey
import java.util.concurrent.ConcurrentLinkedQueue
import java.util.concurrent.ExecutorService
import java.util.concurrent.Executors

/** Supplies tile content on a tile thread. Implementations read the document, never the UI. */
fun interface TileSource {
    fun content(key: TileKey): TileContent?
}

/**
 * An optional extra layer attached to a tile and composited at draw time without re-rendering
 * the tile (ENG-12): the hook for finish shine maps in Phase 5. [build] runs on the tile thread.
 */
interface TileOverlay {
    fun build(key: TileKey, content: TileContent): Any?
    fun draw(canvas: Canvas, key: TileKey, data: Any, tile: Bitmap)
}

/**
 * CPU raster tiles of committed content (ADR 0005, ADR 0013: CPU tiles measured best on the
 * SM-P613). Tiles render on background threads into software bitmaps, are copied to hardware
 * bitmaps on the worker so texture upload never lands on the render thread, and count against
 * the shared byte budget (PERF-13).
 *
 * An invalidated tile keeps showing its old bitmap until the new one is ready, so edits never
 * flash. All public methods are called on the main thread.
 */
class TileCache(
    budget: CacheBudget,
    private val source: TileSource,
    private val meshes: Strokes.MeshCache,
    private val overlay: TileOverlay? = null,
    /** A tile of [TileKey]'s surface is ready (or failed): only views showing that surface redraw. */
    private val onReady: (TileKey) -> Unit,
) {
    class Tile(val bitmap: Bitmap, val overlayData: Any?, val epoch: Long)

    private val main = Handler(Looper.getMainLooper())
    private val threads = (Runtime.getRuntime().availableProcessors() - 2).coerceIn(2, 4)
    // Java priority 4 is Android's background nice level: frames always win over tiles.
    private val workers: ExecutorService = Executors.newFixedThreadPool(threads) { r ->
        Thread(r, "gumpaper-tile").apply { priority = Thread.NORM_PRIORITY - 1 }
    }
    private val renderers = ThreadLocal.withInitial { TileRenderer(meshes) }
    private val scratch = ConcurrentLinkedQueue<Bitmap>()

    private val tiles = ByteCache<TileKey, Tile>(budget, { it.bitmap.allocationByteCount.toLong() })
    private val wanted = HashMap<TileKey, Long>() // epoch each key must reach to be fresh
    private val inFlight = HashSet<TileKey>()
    // What the views want rendered, most urgent first (TilePlan ranks); stale wants drop out, so
    // rapid zooming or a fling never queues behind tiles nobody looks at any more.
    private val queue = app.gumpaper.core.tiles.TileQueue<TileKey>()
    private var frame = 0L
    private var epoch = 0L

    /** Tiles rendering at once: one per worker, so the most urgent want is chosen as late as possible. */
    val maxInFlight get() = threads
    /** Tiles rendering or waiting to render. */
    val busy get() = inFlight.size + queue.prune(System.nanoTime())

    /** Starts a new frame: wants made from now on replace the ranks of earlier frames. */
    fun beginFrame() { frame++ }

    /** The newest bitmap for [key], fresh or stale, or null. */
    fun get(key: TileKey): Tile? = tiles[key]

    fun isFresh(key: TileKey): Boolean = tiles.peek(key)?.let { it.epoch >= (wanted[key] ?: 0L) } ?: false

    /** The current epoch: a tile rendered from a request made now or later shows every edit so far. */
    val epochNow get() = epoch

    /**
     * True when no cached tile of [surface] that meets [local], at any level, was rendered before
     * [since]: any of them that is drawn, even as a stand-in, already shows what changed then.
     */
    fun showsSince(surface: Id, local: MmRect, since: Long): Boolean =
        knownKeys(surface).none { TileGrid.touched(it, local) && (tiles.peek(it)?.epoch ?: Long.MAX_VALUE) < since }

    /** Marks tiles of [surface] that meet [local] stale at every level. */
    fun invalidate(surface: Id, local: MmRect) {
        epoch++
        val e = epoch
        for (key in knownKeys(surface)) if (TileGrid.touched(key, local)) wanted[key] = e
    }

    fun invalidateSurface(surface: Id) {
        epoch++
        for (key in knownKeys(surface)) wanted[key] = epoch
    }

    fun clear() { tiles.removeIf { true }; wanted.clear(); queue.clear(); epoch++ }

    private fun knownKeys(surface: Id): List<TileKey> {
        // Forget keys whose bitmap was evicted and that are not rendering: they start fresh.
        wanted.keys.removeAll { tiles.peek(it) == null && it !in inFlight }
        return wanted.keys.filter { it.surface == surface }
    }

    /**
     * Asks for [key] to be rendered if it is missing or stale, at [rank] (lower is sooner, see
     * TilePlan). Returns true if it is queued or rendering.
     */
    fun request(key: TileKey, rank: Double = 1.0): Boolean {
        val need = wanted.getOrPut(key) { epoch }
        val have = tiles.peek(key)
        if (have != null && have.epoch >= need) { queue.remove(key); return false }
        if (key in inFlight) return true
        queue.want(key, rank, frame, System.nanoTime())
        pump()
        return true
    }

    /** Starts the most urgent wants while a worker is free. */
    private fun pump() {
        // The view was released while tiles were rendering: their results still post back here.
        if (workers.isShutdown) return
        while (inFlight.size < threads) {
            val key = queue.next(System.nanoTime()) ?: return
            if (key in inFlight || isFresh(key)) continue
            start(key)
        }
    }

    private fun start(key: TileKey) {
        inFlight += key
        val jobEpoch = epoch
        workers.execute {
            val result = try { render(key, jobEpoch) } catch (t: Throwable) { Log.e("GumPaper", "tile render failed for $key", t); null }
            main.post {
                inFlight -= key
                if (workers.isShutdown) return@post
                if (result != null) tiles.put(key, result)
                pump()
                onReady(key)
            }
        }
    }

    /** Where tile render time goes (debug overlay, HeavyScrollTest): reading, drawing, uploading. */
    val timing = RenderTiming()

    private fun render(key: TileKey, jobEpoch: Long): Tile? {
        val t0 = System.nanoTime()
        val content = source.content(key) ?: return null
        val t1 = System.nanoTime()
        // A tile with nothing on it (most of a margin section) costs no memory: one shared pixel.
        if (content.art == null && content.ink.isEmpty() && content.lying.isEmpty()) { timing.add(key.level, content.ink.size, t1 - t0, 0, 0); return Tile(EMPTY, null, jobEpoch) }
        val bmp = scratch.poll() ?: Bitmap.createBitmap(TileGrid.PX, TileGrid.PX, Bitmap.Config.ARGB_8888)
        // Opaque paper: the tile is drawn without blending (scratch bitmaps are reused, so set both ways).
        bmp.setHasAlpha(!(PerfFlags.tuned && content.art?.opaque == true && (content.outline == null || content.outline.isRectangle)))
        val c = Canvas(bmp)
        c.drawColor(Color.TRANSPARENT, PorterDuff.Mode.CLEAR)
        val r = key.rect
        val scale = key.pxPerMm.toFloat()
        c.scale(scale, scale)
        c.translate(-r.minX.toFloat(), -r.minY.toFloat())
        c.clipRect(r.minX.toFloat(), r.minY.toFloat(), r.maxX.toFloat(), r.maxY.toFloat())
        renderers.get()!!.draw(c, r, key.pxPerMm, content)
        val extra = overlay?.build(key, content)
        val t2 = System.nanoTime()
        val hw = bmp.copy(Bitmap.Config.HARDWARE, false)
        timing.add(key.level, content.ink.size, t1 - t0, t2 - t1, System.nanoTime() - t2)
        return if (hw != null) {
            if (scratch.size < 2 * threads) scratch.add(bmp) else bmp.recycle()
            Tile(hw, extra, jobEpoch)
        } else {
            Tile(bmp, extra, jobEpoch)
        }
    }

    fun drawOverlay(canvas: Canvas, key: TileKey, tile: Tile) {
        val o = overlay ?: return
        val d = tile.overlayData ?: return
        o.draw(canvas, key, d, tile.bitmap)
    }

    fun shutdown() = workers.shutdownNow()

    private companion object {
        val EMPTY: Bitmap = Bitmap.createBitmap(1, 1, Bitmap.Config.ARGB_8888)
    }

}

/** Rolling tile render timings, written by tile threads and read for the debug overlay. */
class RenderTiming {
    private val n = 64
    private val read = LongArray(n); private val draw = LongArray(n); private val upload = LongArray(n)
    private val inks = IntArray(n); private val levels = IntArray(n)
    private var count = 0L

    @Synchronized fun add(level: Int, ink: Int, readNs: Long, drawNs: Long, uploadNs: Long) {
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
