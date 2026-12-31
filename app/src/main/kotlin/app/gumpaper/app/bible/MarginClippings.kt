package app.gumpaper.app.bible

import android.animation.ValueAnimator
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Paint
import android.graphics.RectF
import android.os.Process
import android.os.SystemClock
import android.util.Log
import app.gumpaper.app.clip.ClipFade
import app.gumpaper.core.Id
import app.gumpaper.core.MmRect
import app.gumpaper.core.debug.Watch
import app.gumpaper.core.debug.What
import app.gumpaper.ink.TileRenderer
import app.gumpaper.text.layout.Clipping
import java.util.concurrent.Executors
import kotlin.math.max

/**
 * The pictures of the clippings in the margin (MARGIN-06): each fragment as a scrap cut from the
 * Bible page ([ClipFade]): shadow, Bible paper and print inside a scissor-cut outline, faded
 * words, cut edge. Each is a small page of print, ink and grain, several frames' work, so all are
 * drawn on a thread of their own, those just off screen ahead of time. An out-of-date one shows
 * (stretched) until its next is ready; one never drawn leaves its place bare and fades in. So no
 * zooming, writing, landing or margin rebuild stalls a frame (owner 2026-12-20).
 */
internal class MarginClippings(private val view: MarginView, private val page: StudyView) {
    /** A drawn clipping. [since] is when it first showed, or 0 when it took another's place. */
    private class Clip(val bmp: Bitmap, val fragment: Clipping.Fragment, val zoom: Float, val since: Long) { var stale = false }
    private val clips = HashMap<Pair<Id, Int>, Clip>()
    /** Counts changes that put clippings out of date. */
    private var changes = 0L
    private val paint = Paint(Paint.FILTER_BITMAP_FLAG)

    private fun of(s: MarginView.Section, i: Int) = clips[s.note.id to i]

    /** The sections are others now: clippings cut differently are out of date. */
    fun sectionsChanged() { for (s in view.sections) s.fragments.forEachIndexed { i, f -> of(s, i)?.let { if (it.fragment != f) it.stale = true } } }

    /** Ink or text under every clipping may have changed. */
    fun drop() { changes++; clips.values.forEach { it.stale = true } }

    /** Ink changed in [region] of the Bible: only the clippings that show it are drawn again. Whether any do. */
    fun bibleInkChanged(region: MmRect): Boolean {
        changes++
        val hit = clips.values.filter { padded(it.fragment).intersects(region) }
        hit.forEach { it.stale = true }
        return hit.isNotEmpty()
    }

    /** Draws fragment [f], the [i]th of [s], as large as [r], which has room for its shadow. */
    fun draw(canvas: Canvas, s: MarginView.Section, i: Int, f: Clipping.Fragment, r: RectF) {
        val c = of(s, i) ?: return
        val was = c.fragment
        // One of quite another passage (a fragment before it went) is no stand-in.
        if (was.top >= f.bottom || was.bottom <= f.top || was.minX >= f.maxX || was.maxX <= f.minX) return
        // One cut before the note grew or shrank keeps its size, its words where they belong.
        val pad = ClipFade.PAD_MM; val k = view.pxPerMm
        if (was != f) r.set(r.left + ((was.minX - f.minX) * k).toFloat(), r.top + ((was.top - f.top) * k).toFloat(),
            r.left + ((was.maxX - f.minX + 2 * pad) * k).toFloat(), r.top + ((was.bottom - f.top + 2 * pad) * k).toFloat())
        val age = SystemClock.uptimeMillis() - c.since
        paint.alpha = if (age < FADE_MS) (255 * age / FADE_MS).toInt() else 255
        if (age < FADE_MS) view.postInvalidateOnAnimation()
        canvas.drawBitmap(c.bmp, null, r, paint)
    }

    private fun padded(f: Clipping.Fragment): MmRect = ClipFade.PAD_MM.let { MmRect(f.minX - it, f.top - it, f.maxX + it, f.bottom + it) }

    /** One clipping to draw, with everything it needs, so any thread can draw it. */
    private class Job(val key: Pair<Id, Int>, val fragment: Clipping.Fragment, val zoom: Float, val draw: (TileRenderer) -> Bitmap)

    private fun job(s: MarginView.Section, i: Int, f: Clipping.Fragment): Job? {
        val scroll = page.surface ?: return null
        val layout = page.layout ?: return null
        val art = page.artFor(scroll) ?: return null
        val pad = ClipFade.PAD_MM
        val zoom = view.pxPerMm
        val k = minOf(zoom, (4096 / (maxOf(f.width, f.height) + 2 * pad)).toFloat())
        val marks = view.noteMarks; val note = s.note.id; val marginPaper = view.paperArgb; val biblePaper = view.bibleArgb
        return Job(note to i, f, zoom) { r ->
            val w = ((f.width + 2 * pad) * k).toInt().coerceIn(1, 4096); val h = ((f.height + 2 * pad) * k).toInt().coerceIn(1, 4096)
            Bitmap.createBitmap(w, h, Bitmap.Config.ARGB_8888).also {
                ClipFade.drawScrap(Canvas(it), k, f, r, art, layout, page.inkFor(scroll, padded(f)), marks(note), marginPaper, biblePaper)
            }
        }
    }

    private val worker = Executors.newSingleThreadExecutor { r -> Thread({ Process.setThreadPriority(5); r.run() }, "gumpaper-clippings") }
    private val renderer by lazy { TileRenderer(page.meshes) }
    private var busy = false
    private val ask = Runnable { next() }

    /** Has the next clipping drawn that needs it: on screen first, then up to a screen above and below. */
    fun next() {
        view.removeCallbacks(ask)
        if (busy || worker.isShutdown || !view.ready()) return
        // While pinching or gliding, clippings only stretch: each would be out of date before it was done.
        // One with none at all to show does not wait.
        if (view.moving && !bare()) { view.postDelayed(ask, MarginView.CLIP_REST_MS); return }
        val (s, i) = wanted() ?: return letGo()
        start(job(s, i, s.fragments[i]) ?: return)
    }

    /** Whether some place on screen has no clipping yet. */
    private fun bare(): Boolean {
        val end = view.scrollY + view.height / view.pxPerMm
        return view.sections.any { s -> view.shownEnd(s) > view.scrollY && view.shownTop(s) < end && s.fragments.indices.any { of(s, it) == null } }
    }

    /** The sections within [screens] of what is shown. */
    private fun within(screens: Int): List<MarginView.Section> {
        val screen = view.height / view.pxPerMm.toDouble(); val top = view.scrollY
        return view.sections.filter { it.placed.bottom > top - screens * screen && it.placed.top < top + (screens + 1) * screen }
    }

    /** The clipping most in need of drawing, by its section and place there. */
    private fun wanted(): Pair<MarginView.Section, Int>? {
        val middle = view.scrollY + view.height / view.pxPerMm.toDouble() / 2
        return within(1).sortedBy { max(0.0, max(it.placed.top - middle, middle - it.placed.bottom)) }
            .firstNotNullOfOrNull { s -> s.fragments.indices.firstOrNull { i -> of(s, i).let { it == null || it.stale || it.zoom != view.pxPerMm } }?.let { s to it } }
    }

    private fun start(job: Job) {
        // Cleared now, not when it is done: a change that lands while it is drawn marks it again.
        clips[job.key]?.stale = false
        val asked = changes
        busy = true
        worker.execute {
            val bmp = runCatching { Watch.time(What.CLIPPING_DRAWN) { job.draw(renderer) }.let { b -> b.copy(Bitmap.Config.HARDWARE, false)?.also { b.recycle() } ?: b } }
                .onFailure { Log.w("GumPaper", "margin clipping failed", it) }.getOrNull()
            view.post { busy = false; if (bmp != null) drawn(job, bmp, asked) }
        }
    }

    private fun drawn(job: Job, bmp: Bitmap, asked: Long) {
        if (worker.isShutdown) return
        val s = view.sections.firstOrNull { it.note.id == job.key.first }
        if (s != null && s.fragments.getOrNull(job.key.second) == job.fragment) {
            val had = clips[job.key]
            val since = had?.since ?: if (ValueAnimator.areAnimatorsEnabled()) SystemClock.uptimeMillis() else 0L
            // A change since it was asked for leaves it out of date, but newer than what is there.
            clips[job.key] = Clip(bmp, job.fragment, job.zoom, since).also { it.stale = had?.stale ?: (asked != changes) }
            view.invalidate()
        }
        next()
    }

    /** All are drawn: those far away are let go. */
    private fun letGo() {
        if (clips.size < KEEP) return
        clips.keys.retainAll(within(KEEP_SCREENS).flatMapTo(HashSet()) { s -> s.fragments.indices.map { s.note.id to it } })
    }

    fun release() { view.removeCallbacks(ask); worker.shutdown(); clips.clear() }

    private companion object {
        /** How long a clipping new to the margin takes to fade in. */
        const val FADE_MS = 120L
        /** With fewer clippings than this none are let go. */
        const val KEEP = 48
        /** Clippings further than this many screens away are let go. */
        const val KEEP_SCREENS = 3
    }
}
