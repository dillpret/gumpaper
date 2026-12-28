package app.gumpaper.ink

// Spec: ENG-04, OBJECT-09

import android.graphics.Canvas
import android.graphics.Color
import android.os.SystemClock
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import app.gumpaper.core.Id
import app.gumpaper.core.MmRect
import app.gumpaper.core.cache.CacheBudget
import app.gumpaper.core.tiles.TileKey
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith

/** Tiles an edit made stale: those on the screen show until they are redrawn, the others never again. */
@RunWith(AndroidJUnit4::class)
class TileCacheTest {
    private val page = Id.new()
    private val near = TileKey(page, 6, 0, 0)
    private val far = TileKey(page, 7, 0, 0)
    private val spot = MmRect(0.5, 0.5, 1.5, 1.5)
    @Volatile private var colour = Color.RED
    /** Holds up the drawing of a tile, once it has read what to draw. */
    @Volatile private var gate: CountDownLatch? = null
    @Volatile private var begun = 0

    private val source = TileSource { _, _ ->
        val argb = colour
        begun++
        gate?.await(20, TimeUnit.SECONDS)
        TileContent(object : SurfaceArt { override fun drawPaper(canvas: Canvas, local: MmRect, pxPerMm: Double) = canvas.drawColor(argb) }, emptyList())
    }

    private fun <T> main(f: () -> T): T { var r: Result<T>? = null; InstrumentationRegistry.getInstrumentation().runOnMainSync { r = runCatching(f) }; return r!!.getOrThrow() }
    private fun waitFor(what: String, f: () -> Boolean) { val end = SystemClock.uptimeMillis() + 20_000; while (!f()) { check(SystemClock.uptimeMillis() < end) { "timed out waiting for $what" }; Thread.sleep(20) } }

    private fun withTiles(f: (TileCache) -> Unit) {
        val budget = CacheBudget(64L shl 20)
        val tiles = main { TileCache(budget, source, Strokes.MeshCache(budget)) {} }
        try { f(tiles) } finally { gate?.countDown(); main { tiles.shutdown() } }
    }
    private fun TileCache.drawn(vararg keys: TileKey) { main { keys.forEach { request(it) } }; waitFor("tiles") { main { keys.all { isFresh(it) } } } }

    /** Owner, 2026-12-27: a removed clipping was there again for a moment after zooming back in. */
    @Test fun atAnotherZoomNothingOldIsLeftToShow() = withTiles { tiles ->
        tiles.drawn(near, far)
        main { tiles.shown(page) += near; tiles.invalidate(page, spot) }
        assertNotNull("on screen it shows until it is redrawn", main { tiles.get(near) })
        assertFalse(main { tiles.isFresh(near) })
        assertNull("at the other zoom it is gone", main { tiles.get(far) })
        tiles.drawn(near, far)
        main { tiles.hidden(page); tiles.written(page, spot) }
        assertNull(main { tiles.get(near) }); assertNull(main { tiles.get(far) })
    }

    @Test fun whatWasBeingDrawnMeanwhileIsNotKept() = withTiles { tiles ->
        gate = CountDownLatch(1)
        main { tiles.request(far) }
        waitFor("drawing begun") { begun == 1 }
        main { colour = Color.BLUE; tiles.invalidate(page, spot) }
        gate!!.countDown()
        waitFor("done") { main { tiles.busy == 0 } }
        assertNull("the picture from before the edit", main { tiles.get(far) })
        tiles.drawn(far)
        assertEquals(Color.BLUE, main { tiles.get(far)!!.bitmap.copy(android.graphics.Bitmap.Config.ARGB_8888, false).getPixel(5, 5) })
        assertTrue(main { tiles.isFresh(far) })
    }
}
