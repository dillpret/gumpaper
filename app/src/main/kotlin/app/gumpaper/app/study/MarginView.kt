package app.gumpaper.app.study

import android.animation.ValueAnimator
import android.content.Context
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Paint
import android.graphics.RectF
import android.view.MotionEvent
import android.view.View
import android.view.animation.DecelerateInterpolator
import app.gumpaper.app.Ui
import app.gumpaper.core.Id
import app.gumpaper.core.MmRect
import app.gumpaper.core.model.Annotation
import app.gumpaper.core.notes.MarginLayout
import app.gumpaper.ink.SurfaceArt
import app.gumpaper.ink.TileContent
import app.gumpaper.ink.TileRenderer
import app.gumpaper.text.layout.Clipping
import kotlin.math.abs
import kotlin.math.hypot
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
class MarginView(context: Context, private val page: StudyView, private val renderer: TileRenderer) : View(context) {
    class Section(
        val note: Annotation,
        val placed: MarginLayout.Placed,
        val fragments: List<Clipping.Fragment>,
        /** Ink written in the section, in section-local mm (origin at the vertical rule and ruled line). */
        val ink: List<Pair<app.gumpaper.core.model.InkPortion, app.gumpaper.core.model.BrushStyle>> = emptyList(),
        /**
         * MARGIN-06 (owner, 2026-12-19): true puts the clipping above the writing, which then runs
         * across the margin's full width; false puts the writing beside the clipping.
         */
        val stacked: Boolean = false,
        /** Scripture clippings laid in the section (XREF-05), in section-local mm like its ink. */
        val clips: List<app.gumpaper.core.model.ScriptureClip> = emptyList(),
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
        if (done) { longPressed = true; performHapticFeedback(android.view.HapticFeedbackConstants.LONG_PRESS) }
    }

    /**
     * XREF-01: a finger held on a margin clipping opens cross references for the verse under it;
     * on a scripture clipping laid in a section, that clipping's object menu. Returns true when
     * something opened.
     */
    private fun holdAt(sx: Float, sy: Float): Boolean {
        val (sec, hit) = holdTarget(sx, sy) ?: return false
        return when (hit) {
            is HoldHit.Fragment -> onClippingHold?.invoke(sec, hit.index, hit.scrollX, hit.scrollY, sx, sy) == true
            is HoldHit.Placed -> onPlacedClipHold?.invoke(sec, hit.clip, sx, sy) == true
        }
    }

    private sealed class HoldHit {
        class Fragment(val index: Int, val scrollX: Double, val scrollY: Double) : HoldHit()
        class Placed(val clip: app.gumpaper.core.model.ScriptureClip) : HoldHit()
    }

    private fun holdTarget(sx: Float, sy: Float): Pair<Section, HoldHit>? {
        if (!ready()) return null
        val x = ox + sx / pxPerMm; val y = scrollY + sy / pxPerMm
        val s = sections.firstOrNull { y >= it.placed.top && y < it.placed.bottom } ?: return null
        s.clips.lastOrNull { c -> val lx = x - s.originX; val ly = y - s.originY; lx >= c.xMm && lx <= c.xMm + c.widthMm && ly >= c.yMm && ly <= c.yMm + c.heightMm }
            ?.let { return s to HoldHit.Placed(it) }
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
    /** A finger held on a scripture clipping laid in a section (its object menu, XREF-01). */
    var onPlacedClipHold: ((Section, app.gumpaper.core.model.ScriptureClip, Float, Float) -> Boolean)? = null
    private val ripple = PressRipple(this)
    private val rippleStart = Runnable { if (!moved && !multi && canHold(downX, downY)) ripple.start(downX, downY, HOLD_MS - 110L) }
    /** Draws the scripture clippings in sections; set by the study screen. */
    var clipPainter: ClipPainter? = null
    private var longPressed = false

    /** Sets the margin scroll directly (restoring a book's remembered position, MARGIN-13). */
    fun scrollToY(y: Double) { glide?.cancel(); scrollY = y; clamp(); invalidate() }

    /** A finger tap on a section: its note, and the clipping fragment if the tap was on one. */
    var onSectionTapped: ((Section, Int?) -> Unit)? = null

    private val paper = Paint().apply { color = MARGIN_PAPER }

    /** The margin paper and ruling chosen at binding (MARGIN-15): "blank", "dots" or "lines". */
    var ruling: String = "lines"
        set(v) { field = v; invalidate() }
    var paperArgb: Int
        get() = paper.color
        set(v) { if (paper.color != v) dropClips(); paper.color = v; live.paperDark = isDark(v); invalidate() }
    private val faint = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = 0x22000000; strokeWidth = 1f }
    private val dot = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = 0x33000000 }

    /** Writing lines or dots across a section's writable area, every [RULING_PITCH_MM], fixed to the section. */
    private fun drawRuling(canvas: Canvas, s: Section, left: Float, right: Float) {
        if (ruling == "blank") return
        faint.strokeWidth = (0.15 * pxPerMm).toFloat().coerceAtLeast(1f)
        val r = (0.25 * pxPerMm).toFloat().coerceAtLeast(1.2f)
        var y = s.originY + RULING_PITCH_MM
        while (y < s.placed.bottom - 1.0) {
            val sy = screenY(y)
            if (ruling == "lines") canvas.drawLine(left + 3f, sy, right - 3f, sy, faint)
            else { var x = left + (2.0 * pxPerMm).toFloat(); val step = (5.0 * pxPerMm).toFloat(); while (x < right - 3f) { canvas.drawCircle(x, sy, r, dot); x += step } }
            y += RULING_PITCH_MM
        }
    }
    private val rule = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = 0x553B5B8C; strokeWidth = 2f }

    private val hint = Paint(Paint.ANTI_ALIAS_FLAG).apply { typeface = app.gumpaper.app.Ui.font(context); textAlign = Paint.Align.CENTER }

    /**
     * An empty margin says what it is for (critique 2026-12-19: a blank panel with no clue): two
     * faint lines in the middle, gone as soon as the first note is made.
     */
    private fun drawEmptyHint(canvas: Canvas) {
        val c = paper.color
        val dark = (0.299 * ((c shr 16) and 255) + 0.587 * ((c shr 8) and 255) + 0.114 * (c and 255)) < 110
        hint.color = if (dark) 0x99E6E1D6.toInt() else 0x885C5F77.toInt()
        val cx = width / 2f; val cy = height * 0.42f
        val w = width - 2 * resources.displayMetrics.density * 24
        hint.textSize = 17 * resources.displayMetrics.scaledDensity
        fun line(t: String, y: Float, size: Float) { hint.textSize = size; var sz = size; while (hint.measureText(t) > w && sz > 8f) { sz -= 1f; hint.textSize = sz }; canvas.drawText(t, cx, y, hint) }
        line("Your notes gather here", cy, 18 * resources.displayMetrics.scaledDensity)
        line("Tap the note button, then write on or beside a verse", cy + 30 * resources.displayMetrics.density, 14 * resources.displayMetrics.scaledDensity)
    }
    private val refPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = 0x995C5F77.toInt(); typeface = app.gumpaper.app.Ui.font(context) }

    /** The Bible's paper colour, which unmarked words in clippings fade into. */
    var bibleArgb: Int = 0xFFFBF6EA.toInt()

    /** The book whose notes are shown, for clipping reference lines ("Psalm 23:1-3"). */
    var bookName: String = ""
        set(v) { if (field != v) { field = v; invalidate() } }

    /** The marks of a note on the scroll, so its clipping can tell marked words from the rest (GATE-09). */
    var noteMarks: (Id) -> Set<Id> = { emptySet() }
    private val tint = Paint()
    private val bmpPaint = Paint(Paint.FILTER_BITMAP_FLAG)
    private val skip = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = 0x66000000 }
    private val dst = RectF()

    /**
     * Rendered clippings keyed by note and fragment. A clipping whose zoom or content is out of
     * date keeps showing (stretched) while a few are rendered again each frame, so zooming or a
     * margin rebuild never stalls a frame rendering every clipping at once (owner 2026-12-20).
     */
    private class Clip(val bmp: Bitmap, val zoom: Float) { var stale = false }
    private val clips = HashMap<Pair<Id, Int>, Clip>()
    private var clipRenders = 0
    private var clipsBehind = false
    private var lastZoomAt = 0L

    // ---- Content ----

    /** Rebuilds sections from the notes of the scroll on screen; keeps what is in view still (MARGIN-16). */
    fun setSections(next: List<Section>) {
        val anchor = sections.firstOrNull { it.placed.bottom > scrollY }?.note?.id
        val before = scrollY
        scrollY = MarginLayout.compensate(sections.map { it.placed }, next.map { it.placed }, scrollY, anchor)
        // UX-05: sections that moved glide from where they were drawn (screen terms) to their new place.
        val oldTops = sections.associate { it.note.id to it.placed.top + currentOffset(it.note.id) }
        val shift = scrollY - before
        val moves = HashMap<Id, Double>()
        for (n in next) oldTops[n.note.id]?.let { old -> val d = (old + shift) - n.placed.top; if (abs(d) > 0.05) moves[n.note.id] = d }
        if (moves.isNotEmpty() && ValueAnimator.areAnimatorsEnabled()) {
            offsets = moves
            moveGlide?.cancel()
            moveGlide = ValueAnimator.ofFloat(1f, 0f).apply {
                duration = GLIDE_MS; interpolator = DecelerateInterpolator(1.6f)
                addUpdateListener { moveProgress = it.animatedValue as Float; invalidate() }
                start()
            }
        }
        sections = next
        for (n in next) page.inkOnly += n.note.section
        dropClips()
        clamp(); invalidate()
    }

    private var offsets: Map<Id, Double> = emptyMap()
    private var moveProgress = 0f
    private var moveGlide: ValueAnimator? = null
    private fun currentOffset(note: Id): Double = (offsets[note] ?: 0.0) * moveProgress

    /** Ink or text under a clipping changed: render it again. */
    fun dropClips() { clips.values.forEach { it.stale = true }; invalidate() }

    private fun forgetClips() { clips.values.forEach { it.bmp.recycle() }; clips.clear() }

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
        lastZoomAt = android.os.SystemClock.uptimeMillis()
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
    private fun screenX(xMm: Double): Float = ((xMm - ox) * pxPerMm).toFloat()

    // ---- Drawing ----

    override fun onDraw(canvas: Canvas) {
        canvas.drawRect(0f, 0f, width.toFloat(), height.toFloat(), paper)
        if (sections.isEmpty()) drawEmptyHint(canvas)
        if (!ready()) return
        clipRenders = CLIP_RENDERS_PER_FRAME; clipsBehind = false
        clipPainter?.beginFrame()
        val viewBottom = scrollY + height / pxPerMm
        val art = page.surface?.let { page.artFor(it) }
        painter.beginFrame()
        val level = app.gumpaper.core.tiles.TileGrid.levelFor(pxPerMm.toDouble())
        if (scrollY != lastScrollY) { dirY = if (scrollY > lastScrollY) 1 else -1; lastScrollY = scrollY }
        var waiting = false
        for (s in sections) {
            val off = currentOffset(s.note.id)
            if (s.placed.bottom + off < scrollY || s.placed.top + off > viewBottom) continue
            canvas.save()
            canvas.translate(0f, (off * pxPerMm).toFloat())
            val top = screenY(s.placed.top); val bottom = screenY(s.placed.bottom)
            if (s.note.id == focused) {
                tint.color = (s.note.argb and 0x00FFFFFF) or 0x1A000000
                canvas.drawRect(0f, top, width.toFloat(), bottom, tint)
            }
            // Ruled line across the section's top (MARGIN-06).
            rule.color = if (s.note.id == focused) (s.note.argb and 0x00FFFFFF) or 0xCC000000.toInt() else 0x553B5B8C
            canvas.drawLine(0f, top, width.toFloat(), top, rule)
            // The clipping fragments, live views of the Bible (MARGIN-07).
            val tops = s.fragmentTops()
            s.fragments.forEachIndexed { i, f ->
                val y = screenY(tops[i]); val x = screenX(s.clipLeft)
                val pad = (ClipFade.PAD_MM * pxPerMm).toFloat()
                dst.set(x - pad, y - pad, x + (f.width * pxPerMm).toFloat() + pad, y + (f.height * pxPerMm).toFloat() + pad)
                val bmp = if (art != null) clip(s, i, f, art) else null
                if (bmp != null) canvas.drawBitmap(bmp, null, dst, bmpPaint)
                dst.inset(pad, pad)
                // The verse reference line beneath the clipping (MARGIN-07).
                val ref = page.layout?.let { l -> Clipping.reference(l, f, bookName) }
                if (ref != null) {
                    refPaint.textSize = (2.3 * pxPerMm).toFloat()
                    canvas.drawText(ref, x + (0.6 * pxPerMm).toFloat(), dst.bottom + (2.6 * pxPerMm).toFloat(), refPaint)
                }
                if (i < s.fragments.lastIndex) {
                    val cy = dst.bottom + ((REF_MM + FRAGMENT_GAP_MM / 2) * pxPerMm).toFloat()
                    for (d in -1..1) canvas.drawCircle(dst.centerX() + d * 8f, cy, 2.5f, skip)
                }
            }
            // The writing area's ruling: across the full width under a clipping that sits above,
            // or beside the clipping behind a ruled vertical line down to the section's bottom.
            rule.color = 0x553B5B8C
            val rx = screenX(s.originX); val ry = screenY(s.originY)
            drawRuling(canvas, s, if (s.stacked) 0f else rx, width.toFloat())
            if (!s.stacked) canvas.drawLine(rx, screenY(s.clipTop), rx, bottom, rule)
            // The section's writing, clipped to its writable area (MARGIN-06): the section's own
            // tiles, drawn by the same painter and live-ink layer as the Bible page, so loading,
            // stand-ins, fresh ink and the stroke under the pen behave the same in both.
            val sid = s.note.section
            val lox = ox - s.originX; val loy = scrollY - s.originY
            val depth = s.placed.bottom - s.originY
            val visible = MmRect(max(0.0, lox), max(0.0, loy), lox + width / pxPerMm, minOf(depth, loy + height / pxPerMm))
            if (!visible.isEmpty) {
                canvas.save()
                canvas.clipRect(maxOf(rx, 0f), ry, width.toFloat(), bottom)
                painter.draw(canvas, sid, MmRect(0.0, 0.0, visible.maxX, depth), visible, level, pxPerMm, lox, loy, dirY, frame)
                live.draw(canvas, sid, pxPerMm, lox, loy, frame.covered)
                // Scripture clippings laid in the section (XREF-05), above its ink.
                clipPainter?.let { cp -> for (c in s.clips) cp.draw(canvas, c, screenX(s.originX + c.xMm), screenY(s.originY + c.yMm), pxPerMm, paper.color) }
                canvas.restore()
                if (frame.missing > 0) waiting = true
            }
            canvas.restore()
        }
        eraser?.let { (x, y, r) -> canvas.drawCircle(x, y, r, cursorPaint) }
        val growing = ripple.draw(canvas, isDark(paper.color))
        if (waiting || painter.animating || clipsBehind || growing || clipPainter?.behind == true) postInvalidateOnAnimation()
    }

    // ---- Wet and fresh ink: the same LiveInk as the Bible page (owner 2026-12-20) ----

    private val painter = app.gumpaper.app.surface.TilePainter(page.tiles, page.budget)
    /** Wet and fresh ink in the sections: the same layer type as the Bible page's. */
    val live = app.gumpaper.app.surface.LiveInk(this, page.meshes, painter)
    private val frame = app.gumpaper.app.surface.TilePainter.Frame()
    private var dirY = 0
    private var lastScrollY = 0.0
    private val tilesReady: (app.gumpaper.core.tiles.TileKey) -> Unit = { key ->
        if (!app.gumpaper.ink.PerfFlags.tuned || sections.any { it.note.section == key.surface }) postInvalidateOnAnimation()
    }
    init { page.tileListeners += tilesReady }

    /** The stroke being written in a section when the margin draws it itself (WetInk). */
    val wet get() = live.wet

    /** After undo, redo or erasing, the document is the truth again. */
    fun clearFresh() = live.clearFresh()

    private fun isDark(c: Int) = (0.299 * ((c shr 16) and 255) + 0.587 * ((c shr 8) and 255) + 0.114 * (c and 255)) < 110

    /** View x, y and radius of the eraser while erasing in a section. */
    var eraser: Triple<Float, Float, Float>? = null
    private val cursorPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.STROKE; strokeWidth = 2f; color = 0x88000000.toInt() }

    /**
     * The fragment as a scrap cut from the Bible page (ClipFade): shadow, Bible paper and print
     * inside a scissor-cut outline, faded words, cut edge. The bitmap is [ClipFade.PAD_MM] larger
     * than the fragment on every side, for the shadow.
     */
    private fun clip(s: Section, i: Int, f: Clipping.Fragment, art: SurfaceArt): Bitmap? {
        val key = s.note.id to i
        val have = clips[key]
        if (have != null && !have.stale && have.zoom == pxPerMm) return have.bmp
        // An out-of-date clipping shows until its turn; during a pinch or glide, only missing ones render.
        val busy = glide?.isRunning == true || android.os.SystemClock.uptimeMillis() - lastZoomAt < 150
        if (have != null && (clipRenders <= 0 || (busy && !have.stale))) { clipsBehind = true; return have.bmp }
        clipRenders--
        val scroll = page.surface ?: return null
        val pad = ClipFade.PAD_MM
        val k = minOf(pxPerMm, (4096 / (maxOf(f.width, f.height) + 2 * pad)).toFloat())
        val w = ((f.width + 2 * pad) * k).toInt().coerceIn(1, 4096); val h = ((f.height + 2 * pad) * k).toInt().coerceIn(1, 4096)
        val bmp = Bitmap.createBitmap(w, h, Bitmap.Config.ARGB_8888)
        val c = Canvas(bmp)
        ClipFade.drawShadow(c, f, k, paper.color)
        c.save()
        c.clipPath(ClipFade.scrapPath(f, k))
        c.translate((pad * k).toFloat(), (pad * k).toFloat())
        c.scale(k, k)
        c.translate(-f.minX.toFloat(), -f.top.toFloat())
        val region = MmRect(f.minX - pad, f.top - pad, f.maxX + pad, f.bottom + pad)
        val ink = page.inkFor(scroll, region)
        // Paper and tints, then the print in a layer of its own where it fades, then ink on top:
        // ink is never faded (owner 2026-12-19).
        val (tints, inks) = ink.partition { it.second.isTint }
        renderer.draw(c, region, k.toDouble(), TileContent(ClipFade.PaperOnly(art), tints))
        c.saveLayer(null, null)
        art.drawPrinted(c, region, k.toDouble())
        page.layout?.let { layout -> ClipFade.apply(c, layout, f, ink, noteMarks(s.note.id)) }
        c.restore()
        if (inks.isNotEmpty()) renderer.draw(c, region, k.toDouble(), TileContent(null, inks))
        c.restore()
        ClipFade.drawEdge(c, f, k, bibleArgb)
        have?.bmp?.recycle()
        clips[key] = Clip(bmp, pxPerMm)
        return bmp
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
    fun viewToSection(s: Section, viewLeft: Float): android.graphics.Matrix = android.graphics.Matrix().apply {
        setTranslate(-viewLeft, 0f)
        postScale(1f / pxPerMm, 1f / pxPerMm)
        postTranslate((ox - s.originX).toFloat(), (scrollY - s.originY).toFloat())
    }

    // ---- Touch: fingers pan and zoom, a tap focuses (ANNO-13) ----

    private var downX = 0f; private var downY = 0f; private var lastX = 0f; private var lastY = 0f
    private var lastSpan = 0f; private var moved = false; private var multi = false

    fun touch(e: MotionEvent): Boolean {
        when (e.actionMasked) {
            MotionEvent.ACTION_DOWN -> {
                glide?.cancel(); downX = e.x; downY = e.y; lastX = e.x; lastY = e.y; moved = false; multi = false; lastSpan = 0f
                longPressed = false; removeCallbacks(longPress); removeCallbacks(rippleStart)
                postDelayed(longPress, HOLD_MS); postDelayed(rippleStart, 110L)
            }
            MotionEvent.ACTION_POINTER_DOWN -> { multi = true; ripple.stop(); lastSpan = span(e); centre(e).let { (x, y) -> lastX = x; lastY = y } }
            MotionEvent.ACTION_POINTER_UP -> { lastSpan = 0f; centre(e, e.actionIndex).let { (x, y) -> lastX = x; lastY = y } }
            MotionEvent.ACTION_MOVE -> {
                val (x, y) = centre(e)
                if (abs(e.x - downX) + abs(e.y - downY) > TAP_SLOP) { moved = true; ripple.stop() }
                panBy(x - lastX, y - lastY)
                if (e.pointerCount >= 2) { val sp = span(e); if (lastSpan > 0f && sp > 0f) zoomBy(sp / lastSpan, x, y); lastSpan = sp }
                lastX = x; lastY = y
            }
            MotionEvent.ACTION_UP -> { removeCallbacks(longPress); removeCallbacks(rippleStart); ripple.stop(); if (!moved && !multi && !longPressed) tap(e.x, e.y) }
            MotionEvent.ACTION_CANCEL -> { removeCallbacks(longPress); removeCallbacks(rippleStart); ripple.stop() }
        }
        return true
    }

    private fun tap(sx: Float, sy: Float) {
        val y = scrollY + sy / pxPerMm; val x = ox + sx / pxPerMm
        val s = sections.firstOrNull { y >= it.placed.top && y < it.placed.bottom } ?: return
        val tops = s.fragmentTops()
        val hit = s.fragments.indices.firstOrNull { i -> x >= s.clipLeft && x <= s.clipLeft + s.fragments[i].width && y >= tops[i] && y <= tops[i] + s.fragments[i].height }
        onSectionTapped?.invoke(s, hit)
    }

    private fun centre(e: MotionEvent, leaving: Int = -1): Pair<Float, Float> {
        var x = 0f; var y = 0f; var n = 0
        for (i in 0 until e.pointerCount) if (i != leaving) { x += e.getX(i); y += e.getY(i); n++ }
        return if (n == 0) lastX to lastY else x / n to y / n
    }

    private fun span(e: MotionEvent): Float {
        if (e.pointerCount < 2) return 0f
        return hypot(e.getX(0) - e.getX(1), e.getY(0) - e.getY(1))
    }

    fun release() { glide?.cancel(); moveGlide?.cancel(); forgetClips(); page.tileListeners -= tilesReady; live.release() }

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
        const val TAP_SLOP = 18f
        const val RULE_GRAB_PX = 36f
        const val CLIP_RENDERS_PER_FRAME = 2
        /** XREF-01: about half a second, as on the Bible. */
        const val HOLD_MS = 500L
    }
}
