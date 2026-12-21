package app.gumpaper.app.study

import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Paint
import android.graphics.RectF
import android.view.View
import app.gumpaper.core.Id
import app.gumpaper.core.MmRect
import app.gumpaper.core.model.BrushStyle
import app.gumpaper.core.model.InkPortion
import app.gumpaper.core.model.ScriptureClip
import app.gumpaper.text.layout.FrozenLayout
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.Executors

/**
 * Draws placed scripture clippings for one view (the Bible page, the margin, a notebook), the
 * same way in all. Text is typeset on a worker the first time a clipping shows at a width; the
 * scrap bitmap (with the clipping's own ink, CLIP-07) is drawn at the view's zoom and kept, a few
 * re-rendered per frame after a zoom or an ink change, the stale one shown meanwhile, so a zoom
 * or a scroll never stalls a frame (as margin clippings do). A clipping is drawn turned and
 * scaled about its top-left (OBJECT-09), with tape across its top corners when taped (CLIP-05).
 */
class ClipPainter(private val view: View, val art: ClipArt, meshes: app.gumpaper.ink.Strokes.MeshCache) {
    private class Cached(val bmp: Bitmap, val zoom: Float, val widthMm: Double, val epoch: Long, var stale: Boolean = false)
    private val bitmaps = HashMap<Id, Cached>()
    private val layouts = ConcurrentHashMap<Pair<Id, Double>, FrozenLayout>()
    private val asked = ConcurrentHashMap.newKeySet<Pair<Id, Double>>()
    /** Each clipping's most recently typeset layout, shown while a new width is typeset (resizing). */
    private val latest = ConcurrentHashMap<Id, FrozenLayout>()
    private val paint = Paint(Paint.FILTER_BITMAP_FLAG)
    private val dst = RectF()
    private var renders = 0
    private val renderer = app.gumpaper.ink.TileRenderer(meshes)

    /** The clipping's own ink in a region of it, or null where clippings take no ink. */
    var inkOf: ((Id, MmRect) -> List<Pair<InkPortion, BrushStyle>>)? = null
    /** The tile epoch now, so fresh ink knows whether a clipping's bitmap shows it yet. */
    var epochNow: () -> Long = { 0L }

    /** Some clipping still shows a stale or missing bitmap: draw again next frame. */
    var behind = false
        private set

    fun beginFrame() { renders = RENDERS_PER_FRAME; behind = false }

    /** The clipping's layout at its width if typeset, else null (and typesetting starts). */
    fun layout(c: ScriptureClip): FrozenLayout? {
        val key = c.id to c.widthMm
        layouts[key]?.let { return it }
        if (asked.add(key)) worker.execute {
            art.layout(c)?.let { layouts[key] = it; latest[c.id] = it }
            view.postInvalidateOnAnimation()
        }
        return null
    }

    /** Hands over a layout already typeset (the pending or resized clipping's), so it never flashes. */
    fun seed(c: ScriptureClip, l: FrozenLayout) { val key = c.id to c.widthMm; layouts[key] = l; asked += key; latest[c.id] = l }

    /** [clip]'s ink changed: redraw its bitmap soon (the stale one shows until then). */
    fun inkChanged(clip: Id) { bitmaps[clip]?.stale = true }

    /** The tile epoch [c]'s bitmap was drawn at, or -1 when it has none. */
    fun epochOf(c: Id): Long = bitmaps[c]?.epoch ?: -1L

    /**
     * Draws [c] with its top-left at view ([x], [y]) at [k] px/mm, turned and scaled as placed,
     * on paper [behindArgb] (for the shadow). [lifted] draws it raised off the paper (held).
     */
    fun draw(canvas: Canvas, c: ScriptureClip, x: Float, y: Float, k: Float, behindArgb: Int, lifted: Boolean = false) {
        // While a new width is typeset (the grip being dragged), the last layout shows: it never vanishes.
        val l = layout(c) ?: latest[c.id]?.also { behind = true } ?: run { behind = true; return }
        val zoom = k * c.scale
        val have = bitmaps[c.id]
        val usable = have != null && have.widthMm == l.widthMm
        val bmp = if (usable && ((have!!.zoom == zoom && !have.stale) || renders <= 0)) { if (have.zoom != zoom || have.stale) behind = true; have.bmp } else {
            renders--
            val epoch = epochNow()
            val ink = inkOf?.invoke(c.id, MmRect(0.0, 0.0, l.widthMm, l.heightMm)).orEmpty()
            art.render(l, c.sourceBook, zoom, behindArgb, ink, renderer).also { have?.bmp?.recycle(); bitmaps[c.id] = Cached(it, zoom, l.widthMm, epoch) }
        }
        canvas.save()
        canvas.translate(x, y)
        if (c.rotDeg != 0f) canvas.rotate(c.rotDeg)
        if (lifted) {
            // Held up off the page: a deeper, offset shadow and a hair larger (OBJECT-09).
            liftShadow.maskFilter = liftBlur(k)
            canvas.drawRect(0.6f * k, 1.6f * k, (l.widthMm * zoom).toFloat() + 0.6f * k, (l.heightMm * zoom).toFloat() + 1.6f * k, liftShadow)
        }
        val pad = (ClipFade.PAD_MM * zoom).toFloat()
        dst.set(-pad, -pad, (l.widthMm * zoom).toFloat() + pad, (l.heightMm * zoom).toFloat() + pad)
        canvas.drawBitmap(bmp, null, dst, paint)
        if (c.taped) drawTape(canvas, (l.widthMm * zoom).toFloat(), zoom)
        canvas.restore()
    }

    private val liftShadow = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = 0x40000000 }
    private var blurFor = -1f
    private var blur: android.graphics.BlurMaskFilter? = null
    private fun liftBlur(k: Float): android.graphics.BlurMaskFilter {
        if (k != blurFor || blur == null) { blurFor = k; blur = android.graphics.BlurMaskFilter((1.4f * k).coerceAtLeast(2f), android.graphics.BlurMaskFilter.Blur.NORMAL) }
        return blur!!
    }

    /** Drops bitmaps of clippings no longer shown. */
    fun keepOnly(ids: Set<Id>) {
        val it = bitmaps.entries.iterator()
        while (it.hasNext()) { val e = it.next(); if (e.key !in ids) { e.value.bmp.recycle(); it.remove() } }
        latest.keys.retainAll(ids)
    }

    fun release() { bitmaps.values.forEach { it.bmp.recycle() }; bitmaps.clear() }

    companion object {
        const val RENDERS_PER_FRAME = 2
        const val TAPE_LEN_MM = 13.0
        const val TAPE_W_MM = 4.6

        /**
         * Two short strips of matte tape across the top corners, each bridging the scrap's edge onto
         * the paper (CLIP-05, OBJECT-10's cue): see-through, faintly yellowed, with torn ends. [wPx] is
         * the scrap's width and [k] pixels per millimetre; the screen and export draw it the same way.
         */
        fun drawTape(canvas: Canvas, wPx: Float, k: Float) {
            val tape = Paint(Paint.ANTI_ALIAS_FLAG)
            val tapeEdge = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.STROKE }
            val tapePath = android.graphics.Path()
            val len = TAPE_LEN_MM.toFloat() * k; val th = TAPE_W_MM.toFloat() * k
            tape.color = 0x66EFE6C8
            tapeEdge.color = 0x30A08A5A; tapeEdge.strokeWidth = (0.12f * k).coerceAtLeast(1f)
            for ((cx, angle) in listOf(0f to -38f, wPx to 38f)) {
                canvas.save()
                canvas.translate(cx, 0f)
                canvas.rotate(angle)
                tapePath.reset()
                // Torn ends: a few small zigzags across each short side.
                val teeth = 5
                tapePath.moveTo(-len / 2, -th / 2)
                tapePath.lineTo(len / 2, -th / 2)
                for (i in 1..teeth) tapePath.lineTo(len / 2 + (if (i % 2 == 1) 0.35f * k else 0f), -th / 2 + th * i / teeth)
                tapePath.lineTo(-len / 2, th / 2)
                for (i in 1..teeth) tapePath.lineTo(-len / 2 - (if (i % 2 == 1) 0.35f * k else 0f), th / 2 - th * i / teeth)
                tapePath.close()
                canvas.drawPath(tapePath, tape)
                canvas.drawPath(tapePath, tapeEdge)
                canvas.restore()
            }
        }

        private val worker = Executors.newSingleThreadExecutor { r -> Thread(r, "clip-typeset").apply { isDaemon = true } }
    }
}
