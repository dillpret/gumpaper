package app.gumpaper.app.create

import android.annotation.SuppressLint
import android.content.Context
import android.graphics.Canvas
import android.util.Log
import app.gumpaper.app.ui.Ui
import app.gumpaper.text.layout.BibleBinding
import app.gumpaper.text.layout.FrozenLayout
import app.gumpaper.text.layout.Markers
import java.util.concurrent.Executors
import kotlin.math.abs
import kotlin.math.max
import kotlin.math.min
import kotlin.math.roundToInt

/**
 * The sample of a Bible being bound (CREATE-04): a page with the magic margin beside it, as wide as
 * it really is there (owner, 2026-12-19). With chapter pages every chapter is a page to turn to, as
 * in the reader, and never one under another (Dillon, 2026-12-30).
 */
@SuppressLint("ViewConstructor")
class BibleSample(context: Context, private val art: SampleArt, private val binding: () -> BibleBinding, startShare: Double) : SamplePane(context) {
    /** The magic margin's share of the screen, as its edge was last dragged here or its divider in the try-out. */
    var marginShare = startShare.coerceIn(MIN_SHARE, MAX_SHARE)
        set(v) { field = v.coerceIn(MIN_SHARE, MAX_SHARE); invalidate() }

    private val worker = Executors.newSingleThreadExecutor()
    @Volatile private var generation = 0
    /** Every page of the sample, as it is set. */
    val pages: List<FrozenLayout> get() = art.sheets.map { it.layout }
    override val places: List<String> get() = art.sheets.map { it.name }
    /** A pressed marker's slip, until the next touch. */
    private var slip: SampleArt.Slip? = null
    private var touchedEdge = false
    private val grip = Ui.dp(context, 22f)
    override val beside get() = grip
    override val inkArgb get() = if (binding().night) 0xFFF7F4EC.toInt() else 0xFF1F2A44.toInt()
    override val closed get() = binding().let { Closed("Your Bible, closed", it.coverArgb, it.coverMaterial, it.pageEdges, it.edgeArgb, 0.7f, 1f) }

    // ---- Setting the type ----

    /** Typesets the sample off the main thread; a newer change makes older work skip itself. */
    fun retypeset() {
        val b = binding()
        val g = ++generation
        worker.execute {
            if (g != generation) return@execute
            val result = runCatching { art.typeset(b) }.onFailure { Log.w("GumPaper", "the sample page was not set", it) }.getOrNull() ?: return@execute
            post { if (g == generation) use(result) }
        }
    }

    private fun use(result: Pair<List<SampleArt.Sheet>, List<SampleArt.Note>>) {
        val was = art.sheets.getOrNull(page)
        val names = places
        art.use(result)
        val book = wanted ?: was?.book?.id
        // Another way to divide the same book starts at its first page; otherwise the page stays where it is.
        if (wanted != null || places != names) turnTo(art.sheets.indexOfFirst { it.book.id == book }) else invalidate()
        wanted = null
    }

    private var wanted: String? = null

    /** Turns to [book], where a choice just made shows, unless it is open already. */
    fun show(book: String) {
        if (art.sheets.getOrNull(page)?.book?.id == book) return
        wanted = book
        art.sheets.indexOfFirst { it.book.id == book }.let { if (it >= 0) turnTo(it) }
    }

    /** The Bible book and chapter that is open. */
    val place: Pair<String, Int>? get() = art.sheets.getOrNull(page)?.let { it.book.id to (it.layout.runs.firstOrNull()?.chapter ?: 1) }

    override fun release() { worker.shutdownNow() }

    // ---- What is where ----

    private val pageMm get() = binding().pageWidthMm.toFloat()
    /** The zoom the reader starts at beside this margin, and the margin's width there. */
    private val studyZoom get() = art.studyZoom(binding(), marginShare)
    private val marginMm get() = art.marginMm(marginShare, studyZoom)
    private val marginLeft get() = pageMm + 7f
    private val pageHeight get() = art.sheets.getOrNull(page)?.layout?.heightMm?.toFloat() ?: 60f

    override fun reach() = marginLeft + marginMm to pageHeight
    override fun whole(w: Float, h: Float) = w / (marginLeft + marginMm)

    /** What the reader's starting zoom beside this margin means for the print, in words. */
    override fun remark(): String {
        val share = (studyZoom / actualPxPerMm * 100).roundToInt()
        return if (share >= 98) "Beside the magic margin, the text starts at full print size."
            else "Beside the magic margin, the text starts at $share% of print size. A narrower column or margin keeps it bigger."
    }

    override fun hint() = when {
        writing -> null
        !touchedEdge -> "Drag the margin's edge to try it wider or narrower. Your pen writes on the page; nothing is kept."
        (binding().footnoteMarkers || binding().xrefLetters) && slip == null -> "Press and hold a small raised letter to read it."
        else -> "Try your pen on the page: this writing is never kept."
    }

    override fun drawSample(c: Canvas, left: Float, top: Float, s: Float) {
        val b = binding()
        art.showPage(c, b, page, left, top, s)
        val ml = left + marginLeft * s
        art.showMargin(c, b, page, ml, top, marginMm, s)
        caption.color = Ui.INK; caption.alpha = 150
        c.drawText("Magic margin", ml, top - 1.5f * s - Ui.dp(context, 10f), caption)
        drawGrip(c, ml + marginMm * s, max(top, above), min(top + pageHeight * s, height.toFloat()))
    }

    /** The margin's outer edge: a tab with a grip, dragged to make the margin wider or narrower. */
    private fun drawGrip(c: Canvas, x: Float, y0: Float, y1: Float) {
        if (y1 <= y0) return
        val cy = (y0 + min(y1, height - pad * 3)) / 2
        val h = Ui.dp(context, 64f); val w = grip * 0.7f; val off = Ui.dp(context, 2f)
        r.set(x + off, cy - h / 2, x + off + w, cy + h / 2)
        fill.color = Ui.CARD; c.drawRoundRect(r, w / 2, w / 2, fill)
        line.color = Ui.palette.line; line.strokeWidth = Ui.dp(context, 1f); c.drawRoundRect(r, w / 2, w / 2, line)
        fill.color = Ui.INK; fill.alpha = 140
        for (d in -1..1) c.drawCircle(r.centerX(), cy + d * Ui.dp(context, 9f), off, fill)
        fill.alpha = 255
    }

    private val edgeX get() = toView(marginLeft + marginMm, 0f).first

    override fun drawOver(c: Canvas) {
        if (edgeX + grip > width) plate(c, "Drag with a finger to see more", width - pad, true)
        slip?.let { val (x, y) = toView(it.xMm, it.yMm); art.drawSlip(c, it, x, y, width, height) }
    }

    // ---- Touch ----

    override fun touched() { if (slip != null) { slip = null; invalidate() } }
    override fun grabs(x: Float, y: Float) = (abs(x - (edgeX + grip * 0.4f)) < Ui.dp(context, 28f)).also { if (it) touchedEdge = true }
    override fun pulled(byMm: Float) { marginShare = shareFor(marginMm + byMm) }

    /** The margin share whose width at the reader's zoom is [targetMm] (wider share, wider margin). */
    private fun shareFor(targetMm: Float): Double {
        var lo = MIN_SHARE; var hi = MAX_SHARE
        repeat(30) { val mid = (lo + hi) / 2; if (art.marginMm(mid, art.studyZoom(binding(), mid)) < targetMm) lo = mid else hi = mid }
        return (lo + hi) / 2
    }

    /** Shows the slip of the marker there, if there is one. */
    override fun holdAt(xMm: Float, yMm: Float): Boolean {
        slip = art.markerAt(page, xMm, yMm) ?: return false
        invalidate(); return true
    }

    /** For checks and screenshots: presses the first marker on the page. */
    internal fun pressFirstMarker(): Boolean {
        val l = art.sheets.getOrNull(page)?.layout ?: return false
        val run = l.runs.firstOrNull { Markers.isMarker(l, it) } ?: return false
        return holdAt((run.x + run.width / 2).toFloat(), run.baseline.toFloat() - 1f)
    }

    companion object {
        /** The narrowest and widest the sample's magic margin goes, as shares of the screen. */
        const val MIN_SHARE = 0.15
        const val MAX_SHARE = 0.8
    }
}
