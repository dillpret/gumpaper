package app.gumpaper.app.study

import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Paint
import android.graphics.RectF
import android.view.View
import app.gumpaper.core.Id
import app.gumpaper.core.model.ScriptureClip
import app.gumpaper.text.layout.FrozenLayout
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.Executors

/**
 * Draws placed scripture clippings for one view (the Bible page or the margin), the same way in
 * both. Text is typeset on a worker the first time a clipping shows; the scrap bitmap is drawn at
 * the view's zoom and kept, a few re-rendered per frame after a zoom, the stale one shown
 * stretched meanwhile, so a zoom or a scroll never stalls a frame (as margin clippings do).
 */
class ClipPainter(private val view: View, private val art: ClipArt) {
    private class Cached(val bmp: Bitmap, val zoom: Float)
    private val bitmaps = HashMap<Id, Cached>()
    private val layouts = ConcurrentHashMap<Id, FrozenLayout>()
    private val asked = ConcurrentHashMap.newKeySet<Id>()
    private val paint = Paint(Paint.FILTER_BITMAP_FLAG)
    private val dst = RectF()
    private var renders = 0
    /** Some clipping still shows a stale or missing bitmap: draw again next frame. */
    var behind = false
        private set

    fun beginFrame() { renders = RENDERS_PER_FRAME; behind = false }

    /** The clipping's layout if typeset, else null (and typesetting starts). */
    fun layout(c: ScriptureClip): FrozenLayout? {
        layouts[c.id]?.let { return it }
        if (asked.add(c.id)) worker.execute {
            art.layout(c)?.let { layouts[c.id] = it }
            view.postInvalidateOnAnimation()
        }
        return null
    }

    /** Hands over a layout already typeset (the pending clipping's), so placing never flashes. */
    fun seed(c: ScriptureClip, l: FrozenLayout) { layouts[c.id] = l; asked += c.id }

    /** Draws [c] with its top-left at view ([x], [y]) at [k] px/mm, on paper [behindArgb] (for the shadow). */
    fun draw(canvas: Canvas, c: ScriptureClip, x: Float, y: Float, k: Float, behindArgb: Int) {
        val l = layout(c) ?: run { behind = true; return }
        val have = bitmaps[c.id]
        val bmp = if (have != null && (have.zoom == k || renders <= 0)) { if (have.zoom != k) behind = true; have.bmp } else {
            renders--
            art.render(l, c.sourceBook, k, behindArgb).also { have?.bmp?.recycle(); bitmaps[c.id] = Cached(it, k) }
        }
        val pad = (ClipFade.PAD_MM * k).toFloat()
        dst.set(x - pad, y - pad, x + (l.widthMm * k).toFloat() + pad, y + (l.heightMm * k).toFloat() + pad)
        canvas.drawBitmap(bmp, null, dst, paint)
    }

    /** Drops bitmaps of clippings no longer shown. */
    fun keepOnly(ids: Set<Id>) {
        val it = bitmaps.entries.iterator()
        while (it.hasNext()) { val e = it.next(); if (e.key !in ids) { e.value.bmp.recycle(); it.remove() } }
    }

    fun release() { bitmaps.values.forEach { it.bmp.recycle() }; bitmaps.clear() }

    companion object {
        const val RENDERS_PER_FRAME = 2
        private val worker = Executors.newSingleThreadExecutor { r -> Thread(r, "clip-typeset").apply { isDaemon = true } }
    }
}
