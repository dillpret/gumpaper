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
        if (moved || multi) return@Runnable
        val y = scrollY + downY / pxPerMm
        val s = sections.firstOrNull { abs(y - it.placed.top) * pxPerMm < RULE_GRAB_PX } ?: return@Runnable
        longPressed = true
        performHapticFeedback(android.view.HapticFeedbackConstants.LONG_PRESS)
        onRuledLineLongPress?.invoke(s, downX, downY)
    }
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
        set(v) { if (paper.color != v) dropClips(); paper.color = v; invalidate() }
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

    /** Rendered clippings keyed by note and fragment, at [cacheZoom]. */
    private val clips = HashMap<Pair<Id, Int>, Bitmap>()
    private var cacheZoom = 0f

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
        dropClips()
        clamp(); invalidate()
    }

    private var offsets: Map<Id, Double> = emptyMap()
    private var moveProgress = 0f
    private var moveGlide: ValueAnimator? = null
    private fun currentOffset(note: Id): Double = (offsets[note] ?: 0.0) * moveProgress

    /** Ink or text under a clipping changed: render it again. */
    fun dropClips() { clips.values.forEach { it.recycle() }; clips.clear() }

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
        if (cacheZoom != pxPerMm && glide?.isRunning != true) { dropClips(); cacheZoom = pxPerMm }
        val viewBottom = scrollY + height / pxPerMm
        val art = page.surface?.let { page.artFor(it) }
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
            // The section's writing, clipped to its writable area (MARGIN-06): its stored ink, ink
            // just written that the section does not hold yet, and the stroke being written.
            val ink = withFresh(s)
            val wets = wetsIn(s.note.id)
            if (ink.isNotEmpty() || wets.isNotEmpty()) {
                canvas.save()
                canvas.clipRect(maxOf(rx, 0f), ry, width.toFloat(), bottom)
                canvas.translate(rx, ry)
                canvas.scale(pxPerMm, pxPerMm)
                for (w in wets) if (w.under) { canvas.saveLayer(null, underInk); w.draw(canvas); canvas.restore() }
                val local = MmRect(ox - s.originX, scrollY - s.originY, ox - s.originX + width / pxPerMm, scrollY - s.originY + height / pxPerMm)
                if (ink.isNotEmpty()) renderer.draw(canvas, local, pxPerMm.toDouble(), TileContent(null, ink))
                for (w in wets) if (!w.under) w.draw(canvas)
                canvas.restore()
            }
            canvas.restore()
        }
        eraser?.let { (x, y, r) -> canvas.drawCircle(x, y, r, cursorPaint) }
    }

    // ---- Wet and fresh ink (owner 2026-12-19: ink blinked as it dried, tints went over the text) ----

    /** The stroke being written in a section when the margin draws it itself (WetInk), with its section. */
    var wet: WetInk? = null
        private set
    private var wetSection: Section? = null
    private val handing = ArrayList<Pair<Id, WetInk>>()
    private val fresh = HashMap<Id, List<Pair<app.gumpaper.core.model.InkPortion, app.gumpaper.core.model.BrushStyle>>>()
    /** Tints blend into the paper and its ruling, deeper on light paper and lighter on dark (W1). */
    private val underInk = Paint()

    fun startWet(s: Section, style: app.gumpaper.core.model.BrushStyle) {
        wet = WetInk(style); wetSection = s
        val c = paper.color
        val dark = (0.299 * ((c shr 16) and 255) + 0.587 * ((c shr 8) and 255) + 0.114 * (c and 255)) < 110
        underInk.blendMode = if (dark) android.graphics.BlendMode.SCREEN else android.graphics.BlendMode.MULTIPLY
    }

    /** Adds a pen position in view pixels to the wet stroke, in its section's millimetres. */
    fun addWet(vx: Float, vy: Float, pressure: Float, timeMs: Long) {
        val w = wet ?: return; val s = wetSection ?: return
        w.add((ox + vx / pxPerMm - s.originX).toFloat(), (scrollY + vy / pxPerMm - s.originY).toFloat(), pressure, timeMs)
        invalidate()
    }

    fun endWet() { if (wet != null) { wet = null; wetSection = null; invalidate() } }

    /** The pen lifted: the wet stroke keeps drawing until [dropWet], while a new one may start. */
    fun releaseWet(): WetInk? {
        val w = wet ?: return null; val s = wetSection ?: return null
        handing += s.note.id to w; wet = null; wetSection = null
        return w
    }

    fun dropWet(w: WetInk?) { if (w != null && handing.removeAll { it.second === w }) invalidate() }

    private fun wetsIn(note: Id): List<WetInk> {
        val out = handing.filter { it.first == note }.map { it.second }
        val w = wet
        return if (w != null && wetSection?.note?.id == note) out + w else out
    }

    /** Ink just committed to [note]'s section, drawn until the section is rebuilt holding it. */
    fun addFresh(note: Id, ink: List<Pair<app.gumpaper.core.model.InkPortion, app.gumpaper.core.model.BrushStyle>>) {
        fresh[note] = fresh[note].orEmpty() + ink
        invalidate()
    }

    private fun withFresh(s: Section): List<Pair<app.gumpaper.core.model.InkPortion, app.gumpaper.core.model.BrushStyle>> {
        val f = fresh[s.note.id] ?: return s.ink
        val have = s.ink.mapTo(HashSet()) { it.first.id }
        val missing = f.filter { it.first.id !in have }
        if (missing.isEmpty()) { fresh.remove(s.note.id); return s.ink }
        if (missing.size < f.size) fresh[s.note.id] = missing
        return s.ink + missing
    }

    /** After undo, redo or erasing, the document is the truth again. */
    fun clearFresh() { if (fresh.isNotEmpty()) { fresh.clear(); invalidate() } }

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
        clips[key]?.let { return it }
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
        clips[key] = bmp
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
                longPressed = false; removeCallbacks(longPress); postDelayed(longPress, android.view.ViewConfiguration.getLongPressTimeout().toLong())
            }
            MotionEvent.ACTION_POINTER_DOWN -> { multi = true; lastSpan = span(e); centre(e).let { (x, y) -> lastX = x; lastY = y } }
            MotionEvent.ACTION_POINTER_UP -> { lastSpan = 0f; centre(e, e.actionIndex).let { (x, y) -> lastX = x; lastY = y } }
            MotionEvent.ACTION_MOVE -> {
                val (x, y) = centre(e)
                if (abs(e.x - downX) + abs(e.y - downY) > TAP_SLOP) moved = true
                panBy(x - lastX, y - lastY)
                if (e.pointerCount >= 2) { val sp = span(e); if (lastSpan > 0f && sp > 0f) zoomBy(sp / lastSpan, x, y); lastSpan = sp }
                lastX = x; lastY = y
            }
            MotionEvent.ACTION_UP -> { removeCallbacks(longPress); if (!moved && !multi && !longPressed) tap(e.x, e.y) }
            MotionEvent.ACTION_CANCEL -> removeCallbacks(longPress)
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

    fun release() { glide?.cancel(); moveGlide?.cancel(); dropClips() }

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
    }
}
