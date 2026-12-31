package app.gumpaper.app.bible

import android.animation.ValueAnimator
import android.content.Context
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Matrix
import android.graphics.Paint
import android.graphics.RectF
import android.os.Process
import android.os.SystemClock
import android.util.Log
import android.view.HapticFeedbackConstants
import android.view.MotionEvent
import android.view.View
import android.view.animation.DecelerateInterpolator
import app.gumpaper.app.clip.ClipFade
import app.gumpaper.app.clip.ClipPainter
import app.gumpaper.app.clip.reference
import app.gumpaper.app.export.Sheet
import app.gumpaper.app.surface.ClipGestures
import app.gumpaper.app.surface.Fingers
import app.gumpaper.app.surface.LiveInk
import app.gumpaper.app.surface.LyingLayer
import app.gumpaper.app.surface.TilePainter
import app.gumpaper.app.surface.TouchRule
import app.gumpaper.app.ui.PressRipple
import app.gumpaper.app.ui.Ui
import app.gumpaper.core.Id
import app.gumpaper.core.MmRect
import app.gumpaper.core.debug.Watch
import app.gumpaper.core.debug.What
import app.gumpaper.core.model.Annotation
import app.gumpaper.core.model.BrushStyle
import app.gumpaper.core.model.InkPortion
import app.gumpaper.core.notes.MarginLayout
import app.gumpaper.core.tiles.TileGrid
import app.gumpaper.core.tiles.TileKey
import app.gumpaper.ink.PageDrawing
import app.gumpaper.ink.SurfaceArt
import app.gumpaper.ink.TileContent
import app.gumpaper.ink.TileRenderer
import app.gumpaper.store.Document
import app.gumpaper.text.layout.BibleBinding
import app.gumpaper.text.layout.Clipping
import java.util.concurrent.Executors
import kotlin.math.abs
import kotlin.math.max

/**
 * The magic margin (Section 6, ADR 0016, WU-13 first part): one section per note of the scroll
 * on screen, in reading order, each under a ruled line with a live 1:1 clipping of the Bible
 * around the note's marks at the divider-side corner and a ruled vertical line beside it. The
 * margin scrolls and zooms on its own (MARGIN-04, MARGIN-05); positions are derived, never
 * stored (MARGIN-10).
 *
 * Coordinates: margin millimetres with x = 0 at the divider and y = 0 at the margin's top.
 */
class MarginView(context: Context, private val page: StudyView, private val renderer: TileRenderer, private val doc: Document) : View(context) {
    class Section(
        val note: Annotation,
        val placed: MarginLayout.Placed,
        val fragments: List<Clipping.Fragment>,
        /** Ink written in the section, in section-local mm (origin at the vertical rule and ruled line). */
        val ink: List<Pair<InkPortion, BrushStyle>> = emptyList(),
        /**
         * MARGIN-06 (owner, 2026-12-19): true puts the clipping above the writing, which then runs
         * across the margin's full width; false puts the writing beside the clipping.
         */
        val stacked: Boolean = false,
    ) {
        val clipLeft get() = CLIP_INSET_MM
        val clipTop get() = placed.top + MarginLayout.HEADER_MM
        val clipWidth get() = fragments.maxOfOrNull { it.width } ?: 0.0
        /** Section-local x of the vertical rule (the writing area starts right of it). */
        val ruleX get() = clipLeft + clipWidth + 2.0
        /**
         * Margin x and y of the section surface's local origin (MARGIN-10): the top-left of its
         * writing area, at the divider under the clipping when stacked, or at the vertical rule
         * and ruled line when beside it.
         */
        val originX get() = if (stacked) 0.0 else ruleX
        val originY get() = if (stacked) clipTop + clipHeight(fragments) + MarginLayout.STACK_GAP_MM else placed.top
        /** True when margin point ([x], [y]) is in the section's writing area. */
        fun writable(x: Double, y: Double) = y > originY && y < placed.bottom && x > originX
        /** Margin y of each fragment's top, stacked with a small gap (the skip marker). */
        fun fragmentTops(): List<Double> {
            var y = clipTop
            return fragments.map { f -> y.also { y += f.height + REF_MM + FRAGMENT_GAP_MM } }
        }
    }

    var sections: List<Section> = emptyList()
        private set

    var pxPerMm = 0f
        private set
    var scrollY = 0.0
        private set
    var ox = 0.0
        private set

    /** The note whose section is focused (drawn with a soft tint, ANNO-14). */
    var focused: Id? = null
        set(v) { if (field != v) { field = v; invalidate() } }

    /** A long press on a section's ruled line (MARGIN-14), with the view point. */
    var onRuledLineLongPress: ((Section, Float, Float) -> Unit)? = null
    private val longPress = Runnable {
        ripple.stop()
        if (moved || multi) return@Runnable
        val y = scrollY + downY / pxPerMm
        val s = sections.firstOrNull { abs(y - it.placed.top) * pxPerMm < RULE_GRAB_PX }
        val done = if (s != null) { onRuledLineLongPress?.invoke(s, downX, downY); true } else holdAt(downX, downY)
        if (done) { longPressed = true; performHapticFeedback(HapticFeedbackConstants.LONG_PRESS) }
    }

    /**
     * XREF-01: a finger held on a margin clipping opens cross references for the verse under it;
     * on something laid in a section (a clipping, photo, sticker, note), its menu. Returns true when
     * something opened.
     */
    private fun holdAt(sx: Float, sy: Float): Boolean {
        val (sec, hit) = holdTarget(sx, sy) ?: return false
        return when (hit) {
            is HoldHit.Fragment -> onClippingHold?.invoke(sec, hit.index, hit.scrollX, hit.scrollY, sx, sy) == true
            // The shared clipping gestures: its menu, and a loose one is picked up (OBJECT-09).
            is HoldHit.Placed -> clipGestures.hold(sx, sy) != null
        }
    }

    private sealed class HoldHit {
        class Fragment(val index: Int, val scrollX: Double, val scrollY: Double) : HoldHit()
        class Placed(val lying: List<app.gumpaper.core.model.Placed>) : HoldHit()
    }

    private fun holdTarget(sx: Float, sy: Float): Pair<Section, HoldHit>? {
        if (!ready()) return null
        val x = ox + sx / pxPerMm; val y = scrollY + sy / pxPerMm
        val s = sections.firstOrNull { y >= it.placed.top && y < it.placed.bottom } ?: return null
        layer.at(s.note.section, x - s.originX, y - s.originY).takeIf { it.isNotEmpty() }?.let { return s to HoldHit.Placed(it) }
        val tops = s.fragmentTops()
        for (i in s.fragments.indices) {
            val f = s.fragments[i]
            if (x >= s.clipLeft && x <= s.clipLeft + f.width && y >= tops[i] && y <= tops[i] + f.height)
                return s to HoldHit.Fragment(i, f.minX + (x - s.clipLeft), f.top + (y - tops[i]))
        }
        return null
    }

    /** Whether a finger held here would open something (the ripple shows only then). */
    private fun canHold(sx: Float, sy: Float): Boolean =
        holdTarget(sx, sy) != null || sections.any { abs(scrollY + sy / pxPerMm - it.placed.top) * pxPerMm < RULE_GRAB_PX }

    /** A finger held on a margin clipping: section, fragment, the Bible point under it (scroll mm), view point. */
    var onClippingHold: ((Section, Int, Double, Double, Float, Float) -> Boolean)? = null
    /** The section a clipping lies in, or null. */
    fun sectionOf(c: app.gumpaper.core.model.Placed): Section? = sections.firstOrNull { it.note.section == c.parent }

    /** Clippings laid in sections, for the shared finger gestures (move, twist, resize, menu). */
    val clipHost = object : ClipGestures.Host {
        override val view get() = this@MarginView
        override val pxPerMm get() = this@MarginView.pxPerMm
        override fun clipAt(x: Float, y: Float) = clipsAt(x, y).firstOrNull()
        override fun clipsAt(x: Float, y: Float) = (holdTarget(x, y)?.second as? HoldHit.Placed)?.lying.orEmpty()
        override fun clipById(id: Id) = layer.item(id)
        override fun fixed(c: app.gumpaper.core.model.Placed) = layer.fixed(c)
        override fun toParent(c: app.gumpaper.core.model.Placed, x: Float, y: Float): Pair<Double, Double> {
            val s = sectionOf(c) ?: return (ox + x / pxPerMm) to (scrollY + y / pxPerMm)
            return toSection(s, x, y)
        }
        override fun toView(c: app.gumpaper.core.model.Placed, xMm: Double, yMm: Double): Pair<Float, Float> {
            val s = sectionOf(c) ?: return screenX(xMm) to screenY(yMm)
            return screenX(s.originX + xMm) to screenY(s.originY + yMm)
        }
        override var held: app.gumpaper.core.model.Placed?
            get() = layer.held
            set(v) { layer.carry(v) }
        override fun ready(c: app.gumpaper.core.model.Placed) = layer.ready(c)
        override var selected: Id?
            get() = layer.selected
            set(v) { layer.selected = v }
        override val loose get() = layer.loose
    }

    /** Holding, carrying, twisting and resizing clippings: the same gestures as on the Bible and in notebooks. */
    val clipGestures = ClipGestures(clipHost)
    private val ripple = PressRipple(this)
    private val rippleStart = Runnable { if (!moved && !multi && canHold(downX, downY)) { ripple.start(downX, downY, TouchRule.HOLD_MS - TouchRule.RIPPLE_DELAY_MS); clipGestures.resting(downX, downY) } }
    private var longPressed = false

    /** Sets the margin scroll directly (restoring a book's remembered position, MARGIN-13). */
    fun scrollToY(y: Double) { glide?.cancel(); scrollY = y; clamp(); invalidate() }

    /** A finger tap on a section: its note, and the clipping fragment if the tap was on one. */
    var onSectionTapped: ((Section, Int?) -> Unit)? = null

    private var sheet = MarginSheet(MARGIN_PAPER, "smooth")
    /** The margin's grain (MARGIN-15), one of PaperTexture.KINDS. */
    var texture = "smooth"
        set(v) { field = v; sheet = MarginSheet(paperArgb, v); invalidate() }

    /** The margin paper and ruling chosen at binding (MARGIN-15): "blank", "dots" or "lines". */
    var ruling: String = "lines"
        set(v) { field = v; invalidate() }
    var paperArgb: Int = MARGIN_PAPER
        set(v) { if (field != v) dropClips(); field = v; page.marginPaperArgb = v; sheet = MarginSheet(v, texture); chrome.on(v); live.paperArgb = v or 0xFF000000.toInt(); layer.paperArgb = v or 0xFF000000.toInt(); invalidate() }
    /** Draws section chrome on screen; export makes its own, since Paints are not shared across threads. */
    private val chrome = SectionChrome(context).on(MARGIN_PAPER)

    /**
     * Everything of a section except its writing (MARGIN-06, MARGIN-07): the focus tint, the ruled
     * line across its top, the clipping fragments (drawn by [clip] into the rectangle each takes,
     * shadow padding included) with their reference lines and skip marks, the writing area's
     * ruling and the vertical rule. Drawn in canvas pixels at [k] per millimetre with margin point
     * ([left], [top]) at the canvas origin: by the screen, and by export at print density
     * (EXPORT-01), so a shared note looks as it does in the margin.
     */
    class SectionChrome(context: Context) {
        private val faint = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = 0x22000000; strokeWidth = 1f }
        private val dot = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = 0x33000000 }
        private val rule = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = 0x553B5B8C; strokeWidth = 2f }
        private val tint = Paint()
        private val skip = Paint(Paint.ANTI_ALIAS_FLAG)
        private val refPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply { typeface = Ui.font(context) }
        /** The margin's paper: the reference lines and skip marks are light on a dark one. */
        fun on(paper: Int) = apply { val dark = BibleBinding.dark(paper); refPaint.color = if (dark) 0xCCE6E1D6.toInt() else 0x995C5F77.toInt(); skip.color = if (dark) 0x66FFFFFF else 0x66000000 }
        private val dst = RectF()
        private val into = RectF()

        fun draw(
            canvas: Canvas, s: Section, k: Float, left: Double, top: Double, widthPx: Float, focused: Boolean,
            ruling: String, reference: (Clipping.Fragment) -> String?, clip: (Int, Clipping.Fragment, RectF) -> Unit,
            /** Screen pixels per detail pixel: 1 on screen; export passes its density over a tablet's. */
            px: Float = 1f,
            /** Where the section ends as drawn: on screen, while it grows, where the next one is on its way down. */
            end: Double = s.placed.bottom,
        ) {
            fun y(v: Double) = ((v - top) * k).toFloat()
            fun x(v: Double) = ((v - left) * k).toFloat()
            val sTop = y(s.placed.top); val sBottom = y(end)
            if (focused) {
                tint.color = (s.note.argb and 0x00FFFFFF) or 0x1A000000
                canvas.drawRect(0f, sTop, widthPx, sBottom, tint)
            }
            // Ruled line across the section's top (MARGIN-06).
            rule.strokeWidth = 2f * px
            rule.color = if (focused) (s.note.argb and 0x00FFFFFF) or 0xCC000000.toInt() else 0x553B5B8C
            canvas.drawLine(0f, sTop, widthPx, sTop, rule)
            // The clipping fragments, live views of the Bible (MARGIN-07).
            val tops = s.fragmentTops()
            s.fragments.forEachIndexed { i, f ->
                val fy = y(tops[i]); val fx = x(s.clipLeft)
                val pad = (ClipFade.PAD_MM * k).toFloat()
                dst.set(fx - pad, fy - pad, fx + (f.width * k).toFloat() + pad, fy + (f.height * k).toFloat() + pad)
                into.set(dst)
                clip(i, f, into)
                dst.inset(pad, pad)
                // The verse reference line beneath the clipping (MARGIN-07).
                reference(f)?.let { ref ->
                    refPaint.textSize = (2.3 * k).toFloat()
                    canvas.drawText(ref, fx + (0.6 * k).toFloat(), dst.bottom + (2.6 * k).toFloat(), refPaint)
                }
                if (i < s.fragments.lastIndex) {
                    val cy = dst.bottom + ((REF_MM + FRAGMENT_GAP_MM / 2) * k).toFloat()
                    for (d in -1..1) canvas.drawCircle(dst.centerX() + d * 8f * px, cy, 2.5f * px, skip)
                }
            }
            // The writing area's ruling: across the full width under a clipping that sits above,
            // or beside the clipping behind a ruled vertical line down to the section's bottom.
            rule.color = 0x553B5B8C
            val rx = x(s.originX)
            drawRuling(canvas, s, k, ruling, if (s.stacked) 0f else rx, widthPx, px, end, ::y)
            if (!s.stacked) canvas.drawLine(rx, y(s.clipTop), rx, sBottom, rule)
        }

        /** Writing lines or dots across a section's writable area, every [RULING_PITCH_MM], fixed to the section. */
        private fun drawRuling(canvas: Canvas, s: Section, k: Float, ruling: String, left: Float, right: Float, px: Float, end: Double, y: (Double) -> Float) {
            if (ruling == "blank") return
            faint.strokeWidth = (0.15 * k).toFloat().coerceAtLeast(px)
            val r = (0.25 * k).toFloat().coerceAtLeast(1.2f * px)
            val inset = 3f * px
            var v = s.originY + RULING_PITCH_MM
            while (v < end - 1.0) {
                val sy = y(v)
                if (ruling == "lines") canvas.drawLine(left + inset, sy, right - inset, sy, faint)
                else { var x = left + (2.0 * k).toFloat(); val step = (5.0 * k).toFloat(); while (x < right - inset) { canvas.drawCircle(x, sy, r, dot); x += step } }
                v += RULING_PITCH_MM
            }
        }
    }

    private val hint = Paint(Paint.ANTI_ALIAS_FLAG).apply { typeface = Ui.font(context); textAlign = Paint.Align.CENTER }

    /**
     * An empty margin says what it is for (critique 2026-12-19: a blank panel with no clue): two
     * faint lines in the middle, gone as soon as the first note is made.
     */
    private fun drawEmptyHint(canvas: Canvas) {
        hint.color = if (BibleBinding.dark(paperArgb)) 0x99E6E1D6.toInt() else 0x885C5F77.toInt()
        val cx = width / 2f; val cy = height * 0.42f
        val w = width - 2 * resources.displayMetrics.density * 24
        hint.textSize = 17 * resources.displayMetrics.scaledDensity
        fun line(t: String, y: Float, size: Float) { hint.textSize = size; var sz = size; while (hint.measureText(t) > w && sz > 8f) { sz -= 1f; hint.textSize = sz }; canvas.drawText(t, cx, y, hint) }
        line("Your notes gather here", cy, 18 * resources.displayMetrics.scaledDensity)
        line("Tap the note button, then write on or beside a verse", cy + 30 * resources.displayMetrics.density, 14 * resources.displayMetrics.scaledDensity)
    }

    /** The Bible's paper colour, which unmarked words in clippings fade into. */
    var bibleArgb: Int = 0xFFFBF6EA.toInt()

    /** The book whose notes are shown, for clipping reference lines ("Psalm 23:1-3"). */
    var bookName: String = ""
        set(v) { if (field != v) { field = v; invalidate() } }

    /** The marks of a note on the scroll, so its clipping can tell marked words from the rest (GATE-09). */
    var noteMarks: (Id) -> Set<Id> = { emptySet() }
    private val bmpPaint = Paint(Paint.FILTER_BITMAP_FLAG)

    /**
     * Rendered clippings keyed by note and fragment. A clipping whose zoom or content is out of
     * date keeps showing (stretched) until [clipWorker] has drawn it again, so zooming, writing or
     * a margin rebuild never stalls a frame (owner 2026-12-20).
     */
    private class Clip(val bmp: Bitmap, val fragment: Clipping.Fragment, val zoom: Float) { var stale = false }
    private val clips = HashMap<Pair<Id, Int>, Clip>()
    /** Counts changes that put clippings out of date. */
    private var clipChanges = 0L
    private var lastZoomAt = 0L

    // ---- Content ----

    /** Rebuilds sections from the notes of the scroll on screen; keeps what is in view still (MARGIN-16). */
    fun setSections(next: List<Section>) {
        val anchor = sections.firstOrNull { it.placed.bottom > scrollY }?.note?.id
        val before = scrollY
        scrollY = MarginLayout.compensate(sections.map { it.placed }, next.map { it.placed }, scrollY, anchor)
        // UX-05: sections that moved glide from where they were drawn (screen terms) to their new place.
        val oldTops = sections.associate { it.note.id to it.placed.top + currentOffset(it.note.id) }
        val oldEnds = sections.associate { it.note.id to shownEnd(it) }
        val shift = scrollY - before
        val moves = HashMap<Id, Double>()
        for (n in next) oldTops[n.note.id]?.let { old -> val d = (old + shift) - n.placed.top; if (abs(d) > 0.05) moves[n.note.id] = d }
        // A section's end glides with the one below it: its writing room and the next clipping move as one.
        val ends = HashMap<Id, Double>()
        for (n in next) oldEnds[n.note.id]?.let { old -> val d = (old + shift) - n.placed.bottom; if (abs(d) > 0.05) ends[n.note.id] = d }
        if ((moves.isNotEmpty() || ends.isNotEmpty()) && ValueAnimator.areAnimatorsEnabled()) {
            offsets = moves; endOffsets = ends
            moveGlide?.cancel()
            moveGlide = ValueAnimator.ofFloat(1f, 0f).apply {
                duration = GLIDE_MS; interpolator = DecelerateInterpolator(1.6f)
                addUpdateListener { moveProgress = it.animatedValue as Float; invalidate() }
                start()
            }
        }
        sections = next
        for (n in next) page.inkOnly += n.note.section
        for (n in next) n.fragments.forEachIndexed { i, f -> clips[n.note.id to i]?.let { if (it.fragment != f) it.stale = true } }
        clamp(); invalidate()
    }

    private var offsets: Map<Id, Double> = emptyMap()
    /** The same for where each section ends. */
    private var endOffsets: Map<Id, Double> = emptyMap()
    private var moveProgress = 0f
    private var moveGlide: ValueAnimator? = null
    private fun currentOffset(note: Id): Double = (offsets[note] ?: 0.0) * moveProgress
    /** Where [s] begins and ends in the margin as drawn now, while sections glide. */
    internal fun shownTop(s: Section): Double = s.placed.top + currentOffset(s.note.id)
    internal fun shownEnd(s: Section): Double = s.placed.bottom + (endOffsets[s.note.id] ?: 0.0) * moveProgress

    /** Ink or text under a clipping changed: render it again. */
    fun dropClips() { clipChanges++; clips.values.forEach { it.stale = true }; invalidate() }

    /** Ink changed in [region] of the Bible on screen: only the clippings that show it are drawn again. */
    fun bibleInkChanged(region: MmRect) {
        clipChanges++
        val pad = ClipFade.PAD_MM
        var any = false
        for (c in clips.values) {
            val f = c.fragment
            if (MmRect(f.minX - pad, f.top - pad, f.maxX + pad, f.bottom + pad).intersects(region)) { c.stale = true; any = true }
        }
        if (any) invalidate()
    }

    /** The first time a book's margin opens it uses the Bible's zoom, then keeps its own (MARGIN-05). */
    fun ensureZoom(fallback: Float) { if (pxPerMm <= 0f) pxPerMm = fallback }

    /**
     * The margin's zoom, taking the Bible's when it has none yet: a margin that was left open
     * when the app closed reopens open, and must draw and pan from its first frame.
     */
    private fun ready(): Boolean {
        if (pxPerMm <= 0f && page.pxPerMm > 0f) pxPerMm = page.pxPerMm
        return pxPerMm > 0f
    }

    // ---- Camera ----

    fun panBy(dxPx: Float, dyPx: Float) {
        if (!ready()) return
        ox -= dxPx / pxPerMm; scrollY -= dyPx / pxPerMm
        clamp(); invalidate()
    }

    fun zoomBy(factor: Float, fx: Float, fy: Float) {
        if (!ready()) return
        val mx = ox + fx / pxPerMm; val my = scrollY + fy / pxPerMm
        pxPerMm = (pxPerMm * factor).coerceIn(MIN_ZOOM, MAX_ZOOM)
        lastZoomAt = SystemClock.uptimeMillis()
        ox = mx - fx / pxPerMm; scrollY = my - fy / pxPerMm
        clamp(); invalidate()
    }

    private var glide: ValueAnimator? = null

    /** Glides (UX-05) so margin y [yMm] sits at screen y [screenY]; instant with reduced motion. */
    fun glideTo(yMm: Double, screenY: Float) {
        if (!ready()) return
        val target = yMm - screenY / pxPerMm
        glide?.cancel()
        if (!ValueAnimator.areAnimatorsEnabled()) { scrollY = target; clamp(); invalidate(); return }
        val from = scrollY
        glide = ValueAnimator.ofFloat(0f, 1f).apply {
            duration = GLIDE_MS; interpolator = DecelerateInterpolator(1.6f)
            addUpdateListener { scrollY = from + (target - from) * (it.animatedValue as Float); clamp(); invalidate() }
            start()
        }
    }

    private fun clamp() {
        if (!ready()) return
        val bottom = sections.lastOrNull()?.placed?.bottom ?: 0.0
        scrollY = scrollY.coerceIn(-height / pxPerMm * 0.5, max(0.0, bottom - height / pxPerMm * 0.3))
        ox = ox.coerceAtLeast(0.0) // the margin is infinitely wide to the right only
    }

    fun screenY(yMm: Double): Float = ((yMm - scrollY) * pxPerMm).toFloat()
    private fun isDark(c: Int) = (0.299 * ((c shr 16) and 255) + 0.587 * ((c shr 8) and 255) + 0.114 * (c and 255)) < 110

    fun screenX(xMm: Double): Float = ((xMm - ox) * pxPerMm).toFloat()

    // ---- Drawing ----

    /** Each draw, for what follows the picture on screen (screen readers). */
    var onDrawn: (() -> Unit)? = null

    override fun onDraw(canvas: Canvas) = Watch.time(What.DRAW_MARGIN) { onDrawn?.invoke(); drawAll(canvas) }

    private fun drawAll(canvas: Canvas) {
        sheet.draw(canvas, 0f, 0f, width.toFloat(), height.toFloat(), ox, scrollY, pxPerMm)
        if (sections.isEmpty()) drawEmptyHint(canvas)
        if (!ready()) return
        clipPainter?.beginFrame()
        val viewBottom = scrollY + height / pxPerMm
        val art = page.surface?.let { page.artFor(it) }
        painter.beginFrame()
        val level = TileGrid.levelFor(pxPerMm.toDouble())
        if (scrollY != lastScrollY) { dirY = if (scrollY > lastScrollY) 1 else -1; lastScrollY = scrollY }
        var waiting = false
        for (s in sections) {
            val off = currentOffset(s.note.id)
            if (max(s.placed.bottom + off, shownEnd(s)) < scrollY || s.placed.top + off > viewBottom) continue
            canvas.save()
            canvas.translate(0f, (off * pxPerMm).toFloat())
            val end = shownEnd(s) - off
            val bottom = screenY(end)
            chrome.draw(canvas, s, pxPerMm, ox, scrollY, width.toFloat(), s.note.id == focused, ruling,
                reference = { f -> page.layout?.let { l -> Clipping.reference(l, f, bookName) } },
                clip = { i, f, r -> (if (art != null) clip(s, i, f, art) else null)?.let { c ->
                    // One cut before the note grew or shrank keeps its size, its words where they belong.
                    val was = c.fragment; val pad = ClipFade.PAD_MM
                    if (was != f) r.set(r.left + ((was.minX - f.minX) * pxPerMm).toFloat(), r.top + ((was.top - f.top) * pxPerMm).toFloat(),
                        r.left + ((was.maxX - f.minX + 2 * pad) * pxPerMm).toFloat(), r.top + ((was.bottom - f.top + 2 * pad) * pxPerMm).toFloat())
                    canvas.drawBitmap(c.bmp, null, r, bmpPaint)
                } }, end = end)
            val rx = screenX(s.originX); val ry = screenY(s.originY)
            // The section's writing, clipped to its writable area (MARGIN-06): the section's own
            // tiles, drawn by the same painter and live-ink layer as the Bible page, so loading,
            // stand-ins, fresh ink and the stroke under the pen behave the same in both.
            val sid = s.note.section
            val lox = ox - s.originX; val loy = scrollY - s.originY
            val depth = s.placed.bottom - s.originY
            val visible = MmRect(max(0.0, lox), max(0.0, loy), lox + width / pxPerMm, minOf(depth, end - s.originY, loy + height / pxPerMm))
            if (!visible.isEmpty) {
                canvas.save()
                canvas.clipRect(maxOf(rx, 0f), ry, width.toFloat(), bottom)
                painter.draw(canvas, sid, MmRect(0.0, 0.0, visible.maxX, depth), visible, level, pxPerMm, lox, loy, dirY, frame)
                live.draw(canvas, sid, pxPerMm, lox, loy, frame.covered)
                // What is laid in the section is in its tiles; here only its fresh ink and what has just landed.
                layer.drawExtras(canvas, sid, pxPerMm, lox, loy, frame.covered)
                canvas.restore()
                // Tiles still showing how it was are asked for again until they are drawn: a busy moment drops requests.
                if (frame.missing > 0 || page.tiles.busy > 0) waiting = true
            }
            canvas.restore()
        }
        // The selected thing's grip, the carried one and one still being placed, over everything in the margin.
        layer.drawHeld(canvas, pxPerMm)
        eraser?.let { (x, y, r) -> canvas.drawCircle(x, y, r, cursorPaint) }
        nextClip()
        val growing = ripple.draw(canvas, BibleBinding.dark(paperArgb))
        if (waiting || painter.animating || growing || clipPainter?.behind == true) postInvalidateOnAnimation()
    }

    // ---- Wet and fresh ink: the same LiveInk as the Bible page (owner 2026-12-20) ----

    private val painter = TilePainter(page.tiles, page.budget)
    /** Wet and fresh ink in the sections: the same layer type as the Bible page's. */
    val live = LiveInk(this, page.meshes, painter)
    /** What is laid in the sections (XREF-05, MARGIN-09): the same layer as on the Bible page and in notebooks. */
    val layer = LyingLayer(this, page.tiles, painter, live, doc, { page.style(it) }, { paper, x, y ->
        sections.firstOrNull { it.note.section == paper }?.let { s -> screenX(s.originX + x) to screenY(s.originY + y) }
    })
    /** Draws a held clipping; set by the study screen. */
    var clipPainter: ClipPainter? by layer::clipPainter
    private val frame = TilePainter.Frame()
    private var dirY = 0
    private var lastScrollY = 0.0
    private val tilesReady: (TileKey) -> Unit = { key ->
        if (sections.any { it.note.section == key.surface }) postInvalidateOnAnimation()
    }
    init { page.tileListeners += tilesReady; page.otherLayers += layer }

    /** The stroke being written in a section when the margin draws it itself (WetInk). */
    val wet get() = live.wet

    /** After undo, redo or erasing, the document is the truth again. */
    fun clearFresh() = live.clearFresh()


    /** View x, y and radius of the eraser while erasing in a section. */
    var eraser: Triple<Float, Float, Float>? = null
    private val cursorPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.STROKE; strokeWidth = 2f; color = 0x88000000.toInt() }

    /**
     * The fragment as a scrap cut from the Bible page (ClipFade): shadow, Bible paper and print
     * inside a scissor-cut outline, faded words, cut edge. The bitmap is [ClipFade.PAD_MM] larger
     * than the fragment on every side, for the shadow. One that was never drawn is drawn at once,
     * so a section never shows without its clipping; an out-of-date one shows until [clipWorker]
     * has drawn it again.
     */
    private fun clip(s: Section, i: Int, f: Clipping.Fragment, art: SurfaceArt): Clip? {
        // One of quite another passage (a fragment before it went) is no stand-in.
        clips[s.note.id to i]?.let { c -> if (c.fragment.top < f.bottom && c.fragment.bottom > f.top && c.fragment.minX < f.maxX && c.fragment.maxX > f.minX) return c }
        val job = clipJob(s, i, f, art) ?: return null
        return Clip(job.draw(renderer), f, pxPerMm).also { clips[job.key] = it }
    }

    /** One clipping to draw, with everything it needs, so any thread can draw it. */
    private class ClipJob(val key: Pair<Id, Int>, val fragment: Clipping.Fragment, val zoom: Float, val draw: (TileRenderer) -> Bitmap)

    private fun clipJob(s: Section, i: Int, f: Clipping.Fragment, art: SurfaceArt): ClipJob? {
        val scroll = page.surface ?: return null
        val layout = page.layout ?: return null
        val pad = ClipFade.PAD_MM
        val zoom = pxPerMm
        val k = minOf(zoom, (4096 / (maxOf(f.width, f.height) + 2 * pad)).toFloat())
        val marks = noteMarks; val note = s.note.id; val marginPaper = paperArgb; val biblePaper = bibleArgb
        return ClipJob(note to i, f, zoom) { r ->
            val w = ((f.width + 2 * pad) * k).toInt().coerceIn(1, 4096); val h = ((f.height + 2 * pad) * k).toInt().coerceIn(1, 4096)
            val region = MmRect(f.minX - pad, f.top - pad, f.maxX + pad, f.bottom + pad)
            Bitmap.createBitmap(w, h, Bitmap.Config.ARGB_8888).also {
                ClipFade.drawScrap(Canvas(it), k, f, r, art, layout, page.inkFor(scroll, region), marks(note), marginPaper, biblePaper)
            }
        }
    }

    // Clippings are drawn again, and those just off screen drawn ahead, on a thread of their own:
    // each is a small page of print, ink and grain, too slow to draw inside a frame while writing.
    private val clipWorker = Executors.newSingleThreadExecutor { r -> Thread({ Process.setThreadPriority(5); r.run() }, "gumpaper-clippings") }
    private val workerRenderer by lazy { TileRenderer(page.meshes) }
    private var clipBusy = false
    private val askClips = Runnable { nextClip() }

    /** Has the next clipping drawn that needs it: on screen first, then up to a screen above and below. */
    private fun nextClip() {
        removeCallbacks(askClips)
        if (clipBusy || clipWorker.isShutdown || !ready()) return
        val art = page.surface?.let { page.artFor(it) } ?: return
        // While pinching or gliding, clippings only stretch: each would be out of date before it was done.
        if (glide?.isRunning == true || SystemClock.uptimeMillis() - lastZoomAt < CLIP_REST_MS) { postDelayed(askClips, CLIP_REST_MS); return }
        val screen = height / pxPerMm.toDouble(); val middle = scrollY + screen / 2
        val near = sections.filter { it.placed.bottom > scrollY - screen && it.placed.top < scrollY + 2 * screen }
            .sortedBy { max(0.0, max(it.placed.top - middle, middle - it.placed.bottom)) }
        for (s in near) for ((i, f) in s.fragments.withIndex()) {
            val have = clips[s.note.id to i]
            if (have != null && !have.stale && have.zoom == pxPerMm) continue
            val job = clipJob(s, i, f, art) ?: return
            // Cleared now, not when it is done: a change that lands while it is drawn marks it again.
            have?.stale = false
            val asked = clipChanges
            clipBusy = true
            clipWorker.execute {
                val bmp = runCatching { Watch.time(What.CLIPPING_DRAWN) { job.draw(workerRenderer) }.let { b -> b.copy(Bitmap.Config.HARDWARE, false)?.also { b.recycle() } ?: b } }.onFailure { Log.w("GumPaper", "margin clipping failed", it) }.getOrNull()
                post { clipBusy = false; if (bmp != null) clipDrawn(job, bmp, asked) }
            }
            return
        }
        // All done: those far away are let go.
        if (clips.size < KEEP_CLIPS) return
        clips.keys.retainAll(sections.filter { it.placed.bottom > scrollY - KEEP_SCREENS * screen && it.placed.top < scrollY + (KEEP_SCREENS + 1) * screen }
            .flatMapTo(HashSet()) { s -> s.fragments.indices.map { s.note.id to it } })
    }

    private fun clipDrawn(job: ClipJob, bmp: Bitmap, asked: Long) {
        if (clipWorker.isShutdown) return
        val s = sections.firstOrNull { it.note.id == job.key.first }
        if (s != null && s.fragments.getOrNull(job.key.second) == job.fragment) {
            val had = clips[job.key]
            // A change since it was asked for leaves it out of date, but newer than what is there.
            clips[job.key] = Clip(bmp, job.fragment, job.zoom).also { it.stale = had?.stale ?: (asked != clipChanges) }
            invalidate()
        }
        nextClip()
    }

    // ---- Export (EXPORT-01) ----

    /**
     * Note [s] as one export sheet: its section as the margin shows it (ruled line, clipping
     * scraps with references, ruling, writing), as wide as the margin is now or as far right as
     * the writing reaches. Gathered on the UI thread; [Sheet.draw] runs on the export thread
     * with its own paints and the export's renderer.
     */
    fun exportSheet(s: Section): Sheet? =
        exportSection(s)?.let { e -> Sheet(e.widthMm, e.heightMm, "note") { c, r, k -> e.draw(c, r, k) } }

    /** A section ready to draw off the UI thread at its top-left: [widthMm] by [heightMm]. */
    class SectionExport(val widthMm: Double, val heightMm: Double, val draw: (Canvas, TileRenderer, Double) -> Unit)

    /** The margin's width on screen in millimetres (a note or the notes beside a Bible page are this wide). */
    val shownWidthMm: Double get() = if (pxPerMm > 0f && width > 0) width / pxPerMm.toDouble() else 90.0

    /**
     * Gathers section [s] for drawing on another thread: at least [minWidthMm] wide (default: the
     * margin as shown) or as far right as its writing reaches.
     */
    fun exportSection(s: Section, minWidthMm: Double = shownWidthMm): SectionExport? {
        val scroll = page.surface ?: return null
        val art = page.artFor(scroll) ?: return null
        val layout = page.layout ?: return null
        val book = bookName; val marks = noteMarks(s.note.id); val paperArgb = paperArgb; val sheet = MarginSheet(paperArgb, texture); val bible = bibleArgb; val rule = ruling
        val sid = s.note.section
        val everywhere = MmRect(0.0, 0.0, 1e7, 1e7)
        val writing = page.inkFor(sid, everywhere)
        val laidRight = layer.on(sid).maxOfOrNull { it.area(1.0).maxX } ?: 0.0
        val inkRight = writing.fold(MmRect.EMPTY) { a, i -> a.union(i.first.bounds) }.let { if (it.isEmpty) 0.0 else it.maxX }
        val widthMm = maxOf(minWidthMm, s.originX + maxOf(inkRight, laidRight) + 4.0, s.clipLeft + s.clipWidth + 4.0)
        val heightMm = s.placed.bottom - s.placed.top
        val chrome = SectionChrome(context).on(paperArgb)
        return SectionExport(widthMm, heightMm) { c, renderer, k ->
            val kf = k.toFloat()
            c.save()
            c.clipRect(0f, 0f, (widthMm * k).toFloat(), (heightMm * k).toFloat())
            sheet.draw(c, 0f, 0f, (widthMm * k).toFloat(), (heightMm * k).toFloat(), 0.0, s.placed.top, kf)
            chrome.draw(c, s, kf, 0.0, s.placed.top, (widthMm * k).toFloat(), focused = false, ruling = rule,
                reference = { f -> Clipping.reference(layout, f, book) },
                clip = { _, f, r ->
                    val pad = ClipFade.PAD_MM
                    val region = MmRect(f.minX - pad, f.top - pad, f.maxX + pad, f.bottom + pad)
                    c.save(); c.translate(r.left, r.top)
                    ClipFade.drawScrap(c, kf, f, renderer, art, layout, page.inkFor(scroll, region), marks, paperArgb, bible)
                    c.restore()
                },
                px = (kf / EXPORT_DETAIL_PX_PER_MM).coerceAtLeast(1f))
            // The writing, clipped to the writable area like the screen's section tiles.
            val depth = s.placed.bottom - s.originY
            val wx = s.originX; val wy = s.originY - s.placed.top
            c.translate((wx * k).toFloat(), (wy * k).toFloat())
            PageDrawing.draw(c, renderer, MmRect(0.0, 0.0, widthMm - wx, depth), k,
                TileContent(null, writing, lying = layer.art(sid, everywhere, preview = false, lifted = emptySet()), paperArgb = paperArgb))
            c.restore()
        }
    }

    // ---- Writing in sections (MARGIN-06, MARGIN-09, MARGIN-10) ----

    /** The section whose writable area holds view point ([sx], [sy]), or null (ruled lines and the clipping are not writable). */
    fun writableAt(sx: Float, sy: Float): Section? {
        if (!ready()) return null
        val x = ox + sx / pxPerMm; val y = scrollY + sy / pxPerMm
        val s = sections.firstOrNull { y > it.placed.top && y < it.placed.bottom } ?: return null
        return if (s.writable(x, y)) s else null
    }

    /** View point to [s]'s section-local millimetres (where a clipping is laid, XREF-05). */
    fun toSection(s: Section, sx: Float, sy: Float): Pair<Double, Double> = (ox + sx / pxPerMm - s.originX) to (scrollY + sy / pxPerMm - s.originY)

    /** Width in mm from section-local x [x] to the margin's right edge on screen. */
    fun widthFrom(s: Section, x: Double): Double = ox + width / pxPerMm - s.originX - x

    /** View pixels to [s]'s section-local millimetres, as Ink's wet-stroke transform. */
    fun viewToSection(s: Section, viewLeft: Float): Matrix = Matrix().apply {
        setTranslate(-viewLeft, 0f)
        postScale(1f / pxPerMm, 1f / pxPerMm)
        postTranslate((ox - s.originX).toFloat(), (scrollY - s.originY).toFloat())
    }

    // ---- Touch: fingers pan and zoom, a tap focuses (ANNO-13) ----

    private var downX = 0f; private var downY = 0f; private var moved = false; private var multi = false
    private val fingers = Fingers()

    /** One finger has begun to pan the paper (CTRL-05). */
    var onFingerDrag: (() -> Unit)? = null

    /** Whatever a resting finger was about to hold is left alone. */
    fun cancelHold() { removeCallbacks(longPress); removeCallbacks(rippleStart); ripple.stop() }

    fun touch(e: MotionEvent): Boolean {
        if (clipGestures.carrying) {
            cancelHold()
            return clipGestures.touch(e)
        }
        if (e.actionMasked == MotionEvent.ACTION_DOWN && (clipGestures.gripDown(e.x, e.y) || clipGestures.grabPending(layer.pending, e.x, e.y) || clipGestures.grabLoose(e.x, e.y))) { glide?.cancel(); return true }
        when (e.actionMasked) {
            MotionEvent.ACTION_DOWN -> {
                glide?.cancel(); downX = e.x; downY = e.y; fingers.track(e); moved = false; multi = false
                longPressed = false; cancelHold()
                postDelayed(longPress, TouchRule.HOLD_MS); postDelayed(rippleStart, TouchRule.RIPPLE_DELAY_MS)
            }
            MotionEvent.ACTION_POINTER_DOWN -> { multi = true; ripple.stop(); fingers.track(e) }
            MotionEvent.ACTION_POINTER_UP -> fingers.track(e, leaving = e.actionIndex)
            MotionEvent.ACTION_MOVE -> {
                if (TouchRule.moved(context, downX, downY, e.x, e.y)) { if (!moved && !multi && !longPressed) onFingerDrag?.invoke(); moved = true; ripple.stop() }
                val x = fingers.x; val y = fingers.y; val span = fingers.span
                fingers.track(e)
                panBy(fingers.x - x, fingers.y - y)
                if (span > 0f && fingers.span > 0f) zoomBy(fingers.span / span, fingers.x, fingers.y)
            }
            MotionEvent.ACTION_UP -> { cancelHold(); if (!moved && !multi && !longPressed) tap(e.x, e.y) }
            MotionEvent.ACTION_CANCEL -> { cancelHold() }
        }
        return true
    }

    /** A finger tapped the margin beside any unfinished clipping, whatever else the tap does. */
    var onTapElsewhere: (() -> Unit)? = null

    private fun tap(sx: Float, sy: Float) {
        if (clipGestures.tapLoose(sx, sy)) return
        onTapElsewhere?.invoke()
        val y = scrollY + sy / pxPerMm; val x = ox + sx / pxPerMm
        val s = sections.firstOrNull { y >= it.placed.top && y < it.placed.bottom } ?: return
        val tops = s.fragmentTops()
        val hit = s.fragments.indices.firstOrNull { i -> x >= s.clipLeft && x <= s.clipLeft + s.fragments[i].width && y >= tops[i] && y <= tops[i] + s.fragments[i].height }
        onSectionTapped?.invoke(s, hit)
    }

    fun release() { glide?.cancel(); moveGlide?.cancel(); removeCallbacks(askClips); clipWorker.shutdown(); clips.clear(); page.tileListeners -= tilesReady; page.otherLayers -= layer; live.release() }

    companion object {
        const val MARGIN_PAPER = 0xFFFDFAF2.toInt()
        const val CLIP_INSET_MM = 3.0
        const val RULING_PITCH_MM = 7.0
        const val FRAGMENT_GAP_MM = 3.0
        /** Room under each clipping fragment for its verse reference line (MARGIN-07). */
        const val REF_MM = 3.6
        /** The height a note's clipping takes in its section: fragments, reference lines and skip gaps. */
        fun clipHeight(fragments: List<Clipping.Fragment>) =
            fragments.sumOf { it.height + REF_MM } + (fragments.size - 1).coerceAtLeast(0) * FRAGMENT_GAP_MM
        const val GLIDE_MS = 320L
        const val MIN_ZOOM = 2f
        const val MAX_ZOOM = 64f
        const val RULE_GRAB_PX = 36f
        /** How long after a pinch clippings are drawn at the new zoom. */
        const val CLIP_REST_MS = 150L
        /** With fewer clippings than this none are let go. */
        const val KEEP_CLIPS = 48
        /** Clippings further than this many screens away are let go. */
        const val KEEP_SCREENS = 3
        /** About a tablet's density at 1:1: export scales pixel-sized details (rule widths, dots) from it. */
        const val EXPORT_DETAIL_PX_PER_MM = 10f
    }
}
