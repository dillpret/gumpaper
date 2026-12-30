package app.gumpaper.core.export

import app.gumpaper.core.MmRect
import app.gumpaper.core.model.PictureSizes
import kotlin.math.ceil
import kotlin.math.floor
import kotlin.math.max
import kotlin.math.min
import kotlin.math.sqrt

/**
 * What an export (EXPORT-01) contains and how big it is drawn, worked out without Android so it
 * can be tested on the JVM. The drawing itself is the page-drawing code (ENG-15).
 */
object ExportPlan {
    enum class Format(val extension: String, val mime: String) {
        PDF("pdf", "application/pdf"),
        PNG("png", "image/png"),
    }

    /**
     * How sharp photos are in an export (EXPORT-03). Ink, text and lines stay vector in a PDF
     * either way. PRINT keeps what is stored, up to 600 dots an inch at the size it lies on the
     * page (finer than any printer shows); SHARE makes photos about 150 dots an inch, and PNGs
     * half the size, so the file is small to send.
     */
    enum class Quality(val dpi: Double) { PRINT(600.0), SHARE(150.0) }

    /**
     * The most pixels one photo may take in a PDF holding [photos] of them: Android keeps every
     * picture of a PDF in memory until the file is written, so a notebook with hundreds of photos
     * shares [PHOTO_PIXELS] between them, never less than sharing quality needs.
     */
    fun photoPixels(photos: Int): Long = (PHOTO_PIXELS / photos.coerceAtLeast(1)).coerceIn(MIN_PHOTO_PIXELS, PictureSizes.MAX_PIXELS)
    private const val PHOTO_PIXELS = 75_000_000L
    private const val MIN_PHOTO_PIXELS = 100_000L

    /** Points per millimetre in a PDF (1 pt = 1/72 inch). */
    const val PT_PER_MM = 72.0 / 25.4

    /**
     * Drawing density for exports, about 300 dots per inch. PDF pages are drawn at this density
     * too and scaled down to points, so every hairline, grain and fade looks as it does in a
     * print-quality picture, while ink, text and ruling stay vector (EXPORT-03).
     */
    const val PX_PER_MM = 300.0 / 25.4

    /** The largest picture a PNG export makes, in pixels: about 40 megapixels, 16384 a side. */
    const val MAX_PNG_PIXELS = 40_000_000.0
    const val MAX_PNG_SIDE = 16_384

    /** PDF pages can be at most 200 inches a side; tall endless canvases split below that. */
    const val MAX_SHEET_MM = 5000.0

    /** Paper left around the writing when an endless canvas is exported. */
    const val ENDLESS_PAD_MM = 10.0

    /** Pixels per millimetre for a PNG of [widthMm] by [heightMm]: [PX_PER_MM] unless that is too big. */
    fun pngPxPerMm(widthMm: Double, heightMm: Double): Double {
        if (widthMm <= 0 || heightMm <= 0) return PX_PER_MM
        val byArea = sqrt(MAX_PNG_PIXELS / (widthMm * heightMm))
        val bySide = MAX_PNG_SIDE / max(widthMm, heightMm)
        return min(PX_PER_MM, min(byArea, bySide))
    }

    /** Pixel size of a PNG of [r] at [pxPerMm], at least 1 by 1. */
    fun pngSize(r: MmRect, pxPerMm: Double): Pair<Int, Int> =
        max(1, ceil(r.width * pxPerMm).toInt()) to max(1, ceil(r.height * pxPerMm).toInt())

    /**
     * The sheets an endless or very large canvas exports as: the written area (the union of
     * [ink], padded), cut into pieces no taller or wider than [MAX_SHEET_MM]. A canvas with a
     * fixed size in a direction uses that size ([widthMm], [heightMm]), and one endless side
     * never reaches past the paper's top or left edge; with no writing at all
     * an endless canvas exports one A5-sized sheet of empty paper from its origin.
     */
    fun canvasSheets(ink: MmRect, widthMm: Double?, heightMm: Double?): List<MmRect> {
        val padded = if (ink.isEmpty) MmRect.EMPTY else ink.outset(ENDLESS_PAD_MM)
        val x0 = if (widthMm != null) 0.0 else if (padded.isEmpty) 0.0 else max(0.0, floor(padded.minX))
        val x1 = widthMm ?: if (padded.isEmpty) A5_W else ceil(padded.maxX)
        val y0 = if (heightMm != null) 0.0 else if (padded.isEmpty) 0.0 else max(0.0, floor(padded.minY))
        val y1 = heightMm ?: if (padded.isEmpty) A5_H else ceil(padded.maxY)
        val out = ArrayList<MmRect>()
        var y = y0
        while (y < y1) {
            val yb = min(y1, y + MAX_SHEET_MM)
            var x = x0
            while (x < x1) {
                val xb = min(x1, x + MAX_SHEET_MM)
                out += MmRect(x, y, xb, yb)
                x = xb
            }
            y = yb
        }
        return out
    }

    private const val A5_W = 148.0
    private const val A5_H = 210.0

    /**
     * EXPORT-04: cuts the bound scroll from [top] to [bottom] into pages at most [maxHeight] tall,
     * always between lines, never through one. [lineTops] and [lineBottoms] are the scroll's lines
     * in order (millimetres). A single line taller than a page gets a page of its own.
     */
    fun bands(lineTops: DoubleArray, lineBottoms: DoubleArray, top: Double, bottom: Double, maxHeight: Double): List<Pair<Double, Double>> {
        require(maxHeight > 0)
        val out = ArrayList<Pair<Double, Double>>()
        var start = top
        for (i in lineTops.indices) {
            if (lineBottoms[i] <= top || lineTops[i] >= bottom) continue
            if (lineBottoms[i] - start > maxHeight && lineTops[i] > start) {
                out += start to lineTops[i]
                start = lineTops[i]
            }
        }
        if (bottom > start) out += start to bottom
        return out
    }

    /**
     * EXPORT-04 with margin notes: where each note goes beside its page, given the y of its
     * passage on the page ([wantTops], in page order) and its height. Each note sits level with
     * its passage unless the note above pushes it down; returns the tops and the height the
     * notes need (the page grows to hold them).
     */
    fun stackBeside(wantTops: List<Double>, heights: List<Double>, gap: Double): Pair<List<Double>, Double> {
        var cursor = 0.0
        val tops = wantTops.mapIndexed { i, w -> maxOf(w, cursor).also { cursor = it + heights[i] + gap } }
        return tops to (if (tops.isEmpty()) 0.0 else cursor - gap)
    }

    /**
     * EXPORT-02: a file name with no spaces and a sortable local time, for example
     * `gumpaper-prayer-journal-pages-3-5-2026-12-21-0230.pdf`. [parts] are free text (a
     * notebook's label, "page 3"): lower-cased, letters and digits kept, everything else a hyphen.
     */
    fun fileName(parts: List<String>, year: Int, month: Int, day: Int, hour: Int, minute: Int, format: Format): String {
        val words = (listOf("gumpaper") + parts).map(::slug).filter { it.isNotEmpty() }
        val stamp = "%04d-%02d-%02d-%02d%02d".format(year, month, day, hour, minute)
        return (words + stamp).joinToString("-") + "." + format.extension
    }

    /** Lower case, letters and digits (any script) kept, runs of anything else one hyphen, at most 40 characters. */
    fun slug(s: String): String {
        val sb = StringBuilder()
        var hyphen = false
        for (c in s.lowercase()) {
            if (c.isLetterOrDigit()) { if (hyphen && sb.isNotEmpty()) sb.append('-'); hyphen = false; sb.append(c) }
            else hyphen = true
        }
        return sb.toString().take(40).trimEnd('-')
    }

    /** "page-3", "pages-3-5" or "all-pages" for a file name; [range] counts from 1. */
    fun rangeWords(range: IntRange, total: Int): String = when {
        range.first <= 1 && range.last >= total && total > 1 -> "all pages"
        range.first == range.last -> "page ${range.first}"
        else -> "pages ${range.first}-${range.last}"
    }

    /** [from]..[to] (counting from 1, either order) kept inside 1..[total]. */
    fun clampRange(from: Int, to: Int, total: Int): IntRange {
        if (total <= 0) return IntRange.EMPTY
        val a = min(from, to).coerceIn(1, total); val b = max(from, to).coerceIn(1, total)
        return a..b
    }
}
