package app.gumpaper.app.clip

import android.graphics.Bitmap
import android.graphics.BlurMaskFilter
import android.graphics.Canvas
import android.graphics.Paint
import android.graphics.Path
import android.graphics.Rect
import android.graphics.RectF
import android.os.Handler
import android.os.Looper
import android.util.Log
import android.view.View
import app.gumpaper.app.ui.Ui
import app.gumpaper.core.Id
import app.gumpaper.core.MmRect
import app.gumpaper.core.model.BrushStyle
import app.gumpaper.core.model.InkPortion
import app.gumpaper.core.model.ObjectLook
import app.gumpaper.core.model.ScriptureClip
import app.gumpaper.ink.Strokes
import app.gumpaper.ink.TileRenderer
import app.gumpaper.text.layout.FrozenLayout
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.Executors

/**
 * Draws placed clippings (scripture and pasted text) for one view (the Bible page, the margin, a notebook), the
 * same way in all. Text is typeset on a worker the first time a clipping shows at a width; the
 * scrap bitmap (with the clipping's own ink, CLIP-07) is drawn at the view's zoom and kept; after
 * a zoom, a new width or an ink change the worker draws it again, the old one shown meanwhile, so
 * nothing done with a clipping in the fingers stalls a frame (as margin clippings do). A clipping is drawn turned and
 * scaled about its top-left (OBJECT-09), with tape across its top corners when taped (CLIP-05).
 */
class ClipPainter(private val view: View, val art: ClipArt, meshes: Strokes.MeshCache) {
    private class Cached(val bmp: Bitmap, val zoom: Float, val layout: FrozenLayout, val look: ObjectLook, val epoch: Long, var stale: Boolean = false)
    private val bitmaps = HashMap<Id, Cached>()
    /** What a clipping says and how wide it is set. */
    private data class Setting(val clip: Id, val words: Any, val widthMm: Double)
    private val layouts = ConcurrentHashMap<Setting, FrozenLayout>()
    private val asked = ConcurrentHashMap.newKeySet<Setting>()
    /** The width each clipping was last drawn at: while a grip is dragged, the ones in between are skipped. */
    private val wanted = ConcurrentHashMap<Id, Setting>()
    /** Each clipping's most recently typeset layout, shown while a new width is typeset (resizing). */
    private val latest = ConcurrentHashMap<Id, FrozenLayout>()
    private val paint = Paint(Paint.FILTER_BITMAP_FLAG)
    private val dst = RectF()
    private val renderer = TileRenderer(meshes)

    /** The clipping's own ink in a region of it, or null where clippings take no ink. */
    var inkOf: ((Id, MmRect) -> List<Pair<InkPortion, BrushStyle>>)? = null
    /** The tile epoch now, so fresh ink knows whether a clipping's bitmap shows it yet. */
    var epochNow: () -> Long = { 0L }

    /** Some clipping still shows a stale or missing bitmap: draw again next frame. */
    var behind = false
        private set

    fun beginFrame() { behind = false }

    /** The clipping's layout at its width if typeset, else null (and typesetting starts). */
    fun layout(c: ScriptureClip): FrozenLayout? {
        val key = Setting(c.id, c.words, c.widthMm)
        wanted[c.id] = key
        layouts[key]?.let { return it }
        if (asked.add(key)) worker.execute {
            if (wanted[c.id] != key) { asked -= key; return@execute }
            art.layout(c)?.let {
                // Widths passed on the way are not needed again.
                if (c.unfinished) for (k in layouts.keys) if (k.clip == c.id) { layouts -= k; asked -= k }
                layouts[key] = it; latest[c.id] = it
            }
            view.postInvalidateOnAnimation()
        }
        return null
    }

    /** [c]'s text at its width if it is already typeset. */
    fun ready(c: ScriptureClip): FrozenLayout? = layouts[Setting(c.id, c.words, c.widthMm)]

    /** Hands over a layout already typeset (the pending or resized clipping's), so it never flashes. */
    fun seed(c: ScriptureClip, l: FrozenLayout) { val key = Setting(c.id, c.words, c.widthMm); layouts[key] = l; asked += key; latest[c.id] = l }

    /** [clip]'s ink changed: redraw its bitmap soon (the stale one shows until then). */
    fun inkChanged(clip: Id) { bitmaps[clip]?.stale = true; if (clip in drawing) dirtied += clip }

    /** The tile epoch [c]'s bitmap was drawn at, or -1 when it has none. */
    fun epochOf(c: Id): Long = (bitmaps[c]?.epoch ?: -1L).let { e -> bands[c]?.let { minOf(e, it.epoch) } ?: e }

    /**
     * Draws [c] with its top-left at view ([x], [y]) at [k] px/mm, turned and scaled as placed,
     * on paper [behindArgb] (for the shadow). [lifted] draws it raised off the paper (held).
     */
    fun draw(canvas: Canvas, c: ScriptureClip, x: Float, y: Float, k: Float, behindArgb: Int, lifted: Boolean = false) {
        val zoom = k * c.scale
        // While a new width is typeset (the grip being dragged), the last layout shows: it never vanishes.
        val set = layout(c) ?: latest[c.id]?.also { behind = true }
        val shown = current(c, set, zoom, behindArgb, lifted) ?: run { behind = true; return }
        val l = shown.layout; val bmp = shown.bmp
        val sharp = minOf(zoom, art.sharpest(l, c.look))
        canvas.save()
        canvas.translate(x, y)
        if (c.rotDeg != 0f) canvas.rotate(c.rotDeg)
        if (lifted) {
            // Held up off the page: a deeper, offset shadow and a hair larger (OBJECT-09).
            liftShadow.maskFilter = liftBlur(k)
            val v = c.visible; val right = v.maxX + l.widthMm - c.widthMm
            canvas.drawRect((v.minX * zoom).toFloat() + 0.6f * k, (v.minY * zoom).toFloat() + 1.6f * k, (right * zoom).toFloat() + 0.6f * k, (v.maxY * zoom).toFloat() + 1.6f * k, liftShadow)
        }
        val pad = (art.padOf(c.look) * zoom).toFloat()
        dst.set(-pad, -pad, (l.widthMm * zoom).toFloat() + pad, (l.heightMm * zoom).toFloat() + pad)
        canvas.drawBitmap(bmp, null, dst, paint)
        if (sharp < zoom && (l.widthMm + 2 * art.padOf(c.look)) * zoom <= 4096) drawBand(canvas, c, l, zoom, pad, behindArgb)
        if (c.taped) drawTape(canvas, (l.widthMm * zoom).toFloat(), zoom)
        canvas.restore()
    }

    /**
     * The picture of [c] to show now. Only one never drawn before is drawn here; one that is out
     * of date ([set] anew, another size, new ink) shows while [worker] draws the next, because
     * drawing it takes about two frames' time and a drag or a pinch asks for it at every one.
     */
    private fun current(c: ScriptureClip, set: FrozenLayout?, zoom: Float, behindArgb: Int, lifted: Boolean): Cached? {
        val have = bitmaps[c.id]
        if (set == null) return have
        val sharp = minOf(zoom, art.sharpest(set, c.look))
        if (have == null) return Cached(art.render(set, art.binding(c), sharp, behindArgb, inkOf?.invoke(c.id, c.visible).orEmpty(), renderer, c.look, art.referenceLine(c)), sharp, set, c.look, epochNow()).also { bitmaps[c.id] = it }
        // Held, it is only stretched a little until it is put down.
        val near = have.zoom == sharp || lifted && sharp < have.zoom * STRETCH && sharp > have.zoom / STRETCH
        if (near && !have.stale && have.layout === set && have.look == c.look) return have
        behind = true
        ask(c, set, sharp, behindArgb)
        return have
    }

    /** The clippings whose picture is being drawn on the worker. */
    private val drawing = HashSet<Id>()
    /** Those of them written on since it was begun. */
    private val dirtied = HashSet<Id>()

    /** Has the picture of [c] drawn on the worker, one at a time: sizes passed on the way are skipped. */
    private fun ask(c: ScriptureClip, set: FrozenLayout, sharp: Float, behindArgb: Int) {
        if (!drawing.add(c.id)) return
        val had = bitmaps[c.id]
        val epoch = epochNow(); val ink = inkOf?.invoke(c.id, c.visible).orEmpty()
        val look = art.binding(c); val reference = art.referenceLine(c)
        worker.execute {
            val b = runCatching { art.render(set, look, sharp, behindArgb, ink, workerRenderer, c.look, reference).let { b -> b.copy(Bitmap.Config.HARDWARE, false)?.also { b.recycle() } ?: b } }
                .onFailure { Log.w("GumPaper", "a clipping was not drawn", it) }.getOrNull()
            MAIN.post {
                drawing -= c.id; val again = dirtied.remove(c.id)
                val old = bitmaps[c.id]
                // Taken away meanwhile: its picture goes too.
                if (b == null || released || (had != null && old == null)) { b?.recycle(); return@post }
                bitmaps[c.id] = Cached(b, sharp, set, c.look, epoch, stale = again)
                old?.bmp?.recycle()
                view.invalidate()
            }
        }
    }

    /** A finger rests on [c] and may be about to lift it: its picture is drawn ahead. */
    fun prepare(c: ScriptureClip, k: Float, behindArgb: Int) {
        if (bitmaps[c.id] != null) return
        val set = layout(c) ?: return
        ask(c, set, minOf(k * c.scale, art.sharpest(set, c.look)), behindArgb)
    }

    /** The sharp part of a clipping too long for one bitmap: [top] to [bottom] mm from its padded top. */
    private class Band(val bmp: Bitmap, val layout: FrozenLayout, val zoom: Float, val top: Double, val bottom: Double, val epoch: Long, val look: ObjectLook)
    private val bands = HashMap<Id, Band>()
    /** The clippings whose band is being drawn on the worker. */
    private val banding = HashSet<Id>()
    private val seen = Rect()

    /**
     * Draws the sharp band of [c] around what the canvas shows, over its softer whole bitmap. A
     * new band is drawn on a worker when the view nears the end of this one, so scrolling along
     * metres of text never waits (PASTE-04).
     */
    private fun drawBand(canvas: Canvas, c: ScriptureClip, l: FrozenLayout, zoom: Float, pad: Float, behindArgb: Int) {
        if (!canvas.getClipBounds(seen)) return
        val whole = l.heightMm + 2 * art.padOf(c.look)
        val top = ((seen.top + pad) / zoom).toDouble().coerceIn(0.0, whole); val bottom = ((seen.bottom + pad) / zoom).toDouble().coerceIn(0.0, whole)
        if (bottom <= top || (bottom - top) * zoom > 4096) return
        val have = bands[c.id]?.takeIf { it.layout === l && it.look == c.look }
        val epoch = bitmaps[c.id]?.epoch ?: -1L
        // After a zoom or some writing the old band shows until the new one is ready, so the print
        // never flickers softer; fresh ink stays drawn over it meanwhile ([epochOf]).
        if (have != null) { dst.set(-pad, (have.top * zoom).toFloat() - pad, dst.right, (have.bottom * zoom).toFloat() - pad); canvas.drawBitmap(have.bmp, null, dst, paint) }
        val current = have != null && have.zoom == zoom && have.epoch == epoch
        val covered = current && have!!.top <= top && have.bottom >= bottom
        if (covered && !(have!!.top > 0 && top - have.top < (bottom - top) * 0.2) && !(have.bottom < whole && have.bottom - bottom < (bottom - top) * 0.2)) return
        if (!covered) behind = true
        if (!banding.add(c.id)) return
        val room = ((4096 / zoom - (bottom - top)) / 2).coerceIn(0.0, (bottom - top) * 0.6)
        val from = (top - room).coerceAtLeast(0.0); val to = (bottom + room).coerceAtMost(whole)
        val ink = inkOf?.invoke(c.id, MmRect(c.visible.minX, from - art.padOf(c.look), c.visible.maxX, to)).orEmpty()
        val look = art.binding(c); val reference = art.referenceLine(c)
        worker.execute {
            val b = runCatching { art.renderBand(l, look, zoom, behindArgb, from, to, ink, workerRenderer, c.look, reference) }
                .onFailure { Log.w("GumPaper", "part of a clipping was not drawn", it) }.getOrNull()
            view.post {
                banding -= c.id
                if (b != null) { if (released) b.recycle() else { bands.put(c.id, Band(b, l, zoom, from, to, epoch, c.look))?.bmp?.recycle(); view.invalidate() } }
            }
        }
    }
    private val workerRenderer = TileRenderer(meshes)
    private var released = false

    private val liftShadow = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = 0x40000000 }
    private var blurFor = -1f
    private var blur: BlurMaskFilter? = null
    private fun liftBlur(k: Float): BlurMaskFilter {
        if (k != blurFor || blur == null) { blurFor = k; blur = BlurMaskFilter((1.4f * k).coerceAtLeast(2f), BlurMaskFilter.Blur.NORMAL) }
        return blur!!
    }

    /** Drops bitmaps of clippings no longer shown. */
    fun keepOnly(ids: Set<Id>) {
        val it = bitmaps.entries.iterator()
        while (it.hasNext()) { val e = it.next(); if (e.key !in ids) { e.value.bmp.recycle(); it.remove() } }
        bands.keys.filter { it !in ids }.forEach { bands.remove(it)?.bmp?.recycle() }
        latest.keys.retainAll(ids); wanted.keys.retainAll(ids)
    }

    fun release() { bitmaps.values.forEach { it.bmp.recycle() }; bitmaps.clear(); bands.values.forEach { it.bmp.recycle() }; bands.clear(); released = true }

    companion object {
        /** How far a held clipping's picture is stretched or shrunk before it is drawn again. */
        private const val STRETCH = 1.6f
        private val MAIN = Handler(Looper.getMainLooper())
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
            val tapePath = Path()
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

        private val worker = Executors.newSingleThreadExecutor { r -> Ui.worker("clip-typeset", r).apply { isDaemon = true } }
    }
}
