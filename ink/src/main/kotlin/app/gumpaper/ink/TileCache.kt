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
    private val onReady: () -> Unit,
) {
    class Tile(val bitmap: Bitmap, val overlayData: Any?, val epoch: Long)

    private val main = Handler(Looper.getMainLooper())
    private val threads = (Runtime.getRuntime().availableProcessors() - 2).coerceIn(2, 4)
    private val workers: ExecutorService = Executors.newFixedThreadPool(threads) { r ->
        Thread(r, "gumpaper-tile").apply { priority = Thread.NORM_PRIORITY - 1 }
    }
    private val renderers = ThreadLocal.withInitial { TileRenderer(meshes) }
    private val scratch = ConcurrentLinkedQueue<Bitmap>()

    private val tiles = ByteCache<TileKey, Tile>(budget, { it.bitmap.allocationByteCount.toLong() })
    private val wanted = HashMap<TileKey, Long>() // epoch each key must reach to be fresh
    private val inFlight = HashSet<TileKey>()
    // When each key was last asked for. A queued render nobody has asked for lately (the view
    // zoomed on past its level) is skipped, so rapid zooming never queues behind stale levels.
    private val lastAsked = java.util.concurrent.ConcurrentHashMap<TileKey, Long>()
    private var epoch = 0L

    val maxInFlight get() = threads * 2
    val busy get() = inFlight.size

    /** The newest bitmap for [key], fresh or stale, or null. */
    fun get(key: TileKey): Tile? = tiles[key]

    fun isFresh(key: TileKey): Boolean = tiles[key]?.let { it.epoch >= (wanted[key] ?: 0L) } ?: false

    /** The current epoch: a tile rendered from a request made now or later shows every edit so far. */
    val epochNow get() = epoch

    /**
     * True when no cached tile of [surface] that meets [local], at any level, was rendered before
     * [since]: any of them that is drawn, even as a stand-in, already shows what changed then.
     */
    fun showsSince(surface: Id, local: MmRect, since: Long): Boolean =
        knownKeys(surface).none { TileGrid.touched(it, local) && (tiles[it]?.epoch ?: Long.MAX_VALUE) < since }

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

    fun clear() { tiles.removeIf { true }; wanted.clear(); epoch++ }

    private fun knownKeys(surface: Id): List<TileKey> {
        // Forget keys whose bitmap was evicted and that are not rendering: they start fresh.
        wanted.keys.removeAll { tiles[it] == null && it !in inFlight }
        return wanted.keys.filter { it.surface == surface }
    }

    /** Schedules a render of [key] if it is missing or stale. Returns true if scheduled. */
    fun request(key: TileKey): Boolean {
        lastAsked[key] = System.nanoTime()
        val need = wanted.getOrPut(key) { epoch }
        val have = tiles[key]
        if (have != null && have.epoch >= need) return false
        if (key in inFlight || inFlight.size >= maxInFlight) return false
        inFlight += key
        val jobEpoch = epoch
        workers.execute {
            val asked = lastAsked[key] ?: 0L
            val stale = System.nanoTime() - asked > STALE_REQUEST_NS
            val result = if (stale) null else try { render(key, jobEpoch) } catch (t: Throwable) { Log.e("GumPaper", "tile render failed for $key", t); null }
            main.post {
                inFlight -= key
                if (stale) lastAsked.remove(key)
                // A dropped stale job still asks for a frame: if its tile is on screen again by
                // now, that frame asks afresh (without it, the page could wait on blank tiles).
                if (result != null) tiles.put(key, result)
                onReady()
            }
        }
        return true
    }

    private fun render(key: TileKey, jobEpoch: Long): Tile? {
        val content = source.content(key) ?: return null
        val bmp = scratch.poll() ?: Bitmap.createBitmap(TileGrid.PX, TileGrid.PX, Bitmap.Config.ARGB_8888)
        val c = Canvas(bmp)
        c.drawColor(Color.TRANSPARENT, PorterDuff.Mode.CLEAR)
        val r = key.rect
        val scale = key.pxPerMm.toFloat()
        c.scale(scale, scale)
        c.translate(-r.minX.toFloat(), -r.minY.toFloat())
        c.clipRect(r.minX.toFloat(), r.minY.toFloat(), r.maxX.toFloat(), r.maxY.toFloat())
        renderers.get()!!.draw(c, r, key.pxPerMm, content)
        val extra = overlay?.build(key, content)
        val hw = bmp.copy(Bitmap.Config.HARDWARE, false)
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
        const val STALE_REQUEST_NS = 250_000_000L
    }
}
