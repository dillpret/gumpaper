package app.gumpaper.app.bag

import android.content.Context
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Rect
import android.os.Handler
import android.os.Looper
import android.util.LruCache
import android.view.View
import app.gumpaper.app.Ui
import app.gumpaper.core.Id
import java.util.concurrent.Executors

/**
 * The pictures on the wastebasket's cards of things taken off paper. Each is drawn on a worker
 * once its card is on screen, and only the recent ones are kept, so a basket with hundreds of
 * photos opens at once and scrolls lightly.
 */
class TakenOffPictures(private val draw: (TakenOffThing, w: Int, h: Int, lifePx: Float) -> Bitmap) {
    private val kept = object : LruCache<Id, Bitmap>(KEPT_BYTES) { override fun sizeOf(key: Id, value: Bitmap) = value.byteCount }
    private val asked = HashSet<Id>()
    /** The card each thing is on now: cards are made anew whenever the basket changes. */
    private val shownOn = HashMap<Id, View>()
    private val main = Handler(Looper.getMainLooper())
    private val worker = Executors.newSingleThreadExecutor { r -> Thread(r, "gumpaper-wastebasket").apply { priority = 4 } }

    fun release() { worker.shutdownNow() }

    /** Whether every card on screen shows its thing (for tests). */
    val settled: Boolean get() = asked.isEmpty()

    fun view(context: Context, t: TakenOffThing): View = object : View(context) {
        private val seen = Rect()
        override fun onDraw(canvas: Canvas) {
            val b = kept[t.id]
            if (b != null) { canvas.drawBitmap(b, (width - b.width) / 2f, (height - b.height) / 2f, null); return }
            if (width == 0 || !getLocalVisibleRect(seen) || !asked.add(t.id)) return
            val w = width; val h = height; val life = Ui.dp(context, LIFE_DP)
            worker.execute {
                val made = runCatching { draw(t, w, h, life) }.onFailure { android.util.Log.w("GumPaper", "a thing in the wastebasket could not be drawn", it) }.getOrNull()
                // One that can't be drawn is not asked for again: its card still says what it is.
                main.post { if (made != null) { asked.remove(t.id); kept.put(t.id, made); shownOn[t.id]?.invalidate() } }
            }
        }
    }.also { it.contentDescription = t.title; shownOn[t.id] = it }

    private companion object {
        const val KEPT_BYTES = 24 shl 20
        /** Life size: 160 dp to the inch. */
        const val LIFE_DP = 160f / 25.4f
    }
}
