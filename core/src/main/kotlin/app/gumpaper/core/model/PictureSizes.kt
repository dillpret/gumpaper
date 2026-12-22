package app.gumpaper.core.model

import kotlin.math.floor
import kotlin.math.sqrt

/** How big pictures are kept and how much of one to decode for a drawing (IMPORT-01, IMPORT-03). */
object PictureSizes {
    /** The stored maximum: about a 12 MP phone photo (IMPORT-01, final value from the tablet). */
    const val MAX_PIXELS = 12_200_000L

    /** The stored size of a [w] by [h] picture: itself, or scaled to fit [max] pixels. */
    fun stored(w: Int, h: Int, max: Long = MAX_PIXELS): Pair<Int, Int> {
        val px = w.toLong() * h
        if (px <= max) return w to h
        val k = sqrt(max.toDouble() / px)
        return floor(w * k).toInt().coerceAtLeast(1) to floor(h * k).toInt().coerceAtLeast(1)
    }

    /**
     * The halving (1, 2, 4, ... [COARSEST]) to decode at so a picture [widthPx] wide has at least
     * the pixels a drawing [wantPx] wide needs, within a tenth.
     */
    fun halving(widthPx: Int, wantPx: Double): Int {
        var s = 1
        while (s < COARSEST && widthPx / (s * 2) >= wantPx * 0.9) s *= 2
        return s
    }

    /** The same for a [w] by [h] picture that may take no more than [maxPixels] (a PDF full of photos). */
    fun halving(w: Int, h: Int, wantPx: Double, maxPixels: Long): Int {
        var s = halving(w, wantPx)
        while (s < COARSEST && (w / s).toLong() * (h / s) > maxPixels) s *= 2
        return s
    }

    const val COARSEST = 32
}
