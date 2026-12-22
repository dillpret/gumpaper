package app.gumpaper.core.model

import kotlin.math.abs
import kotlin.math.max
import kotlin.math.min

/**
 * What a see-through material does to what lies beneath it (OBJECT-22, OBJECT-23): plastic tints
 * it like coloured glass, paper mixes it towards its own colour; both can blur it, and thin paper
 * lets only the strongest marks through. Pure arithmetic on opaque pixels, done once per tile.
 */
object SeeThrough {
    /** How far full cloudiness spreads what is beneath, in millimetres on the page. */
    const val BLUR_MM = 1.8

    /** Nothing further than this from a point can change how it looks through a see-through piece. */
    const val REACH_MM = 3.0

    /** The blur of [look] at [pxPerMm], in pixels each way: none when it is finer than a pixel, so far-out views are not smeared. */
    fun blurPx(look: ObjectLook, pxPerMm: Double): Int = (look.cloud * BLUR_MM * pxPerMm + 0.2).toInt()

    /**
     * Filters [px] ([w] by [h], ARGB, what is beneath over [backdrop] where nothing is) in place
     * into what is seen through [look]. How strong a mark is, is how far it stands out from
     * [page], the paper everything lies on: dark washi over a white page hides the page as well as
     * pale washi does.
     */
    fun filter(px: IntArray, w: Int, h: Int, look: ObjectLook, pxPerMm: Double, backdrop: Int, page: Int = look.paperArgb) {
        for (i in px.indices) if (px[i] ushr 24 != 255) px[i] = over(px[i], backdrop)
        val c = look.paperArgb; val cr = c shr 16 and 255; val cg = c shr 8 and 255; val cb = c and 255
        val s = look.seeThrough
        val own = light(page shr 16 and 255, page shr 8 and 255, page and 255)
        // Most of a page is one colour, so a pixel like the one before it is not worked out again.
        var last = px.firstOrNull()?.inv() ?: return; var seen = 0
        for (i in px.indices) {
            val p = px[i]
            if (p == last) { px[i] = seen; continue }
            last = p
            val pr = p shr 16 and 255; val pg = p shr 8 and 255; val pb = p and 255
            // Thinness: only marks that stand out from the paper show, fading in just past the cut-off.
            var a = s
            if (look.cutOff > 0f) { val t = ((abs(light(pr, pg, pb) - own) - look.cutOff) / 0.25f).coerceIn(0f, 1f); a *= t * t * (3 - 2 * t) }
            seen = if (look.material.plastic)
                rgb(cr * (1 - a + a * pr / 255f), cg * (1 - a + a * pg / 255f), cb * (1 - a + a * pb / 255f))
            else rgb(cr + (pr - cr) * a, cg + (pg - cg) * a, cb + (pb - cb) * a)
            px[i] = seen
        }
        // Blurred last: a mark is as strong as it was made, so fine print does not fade away for being spread.
        val r = blurPx(look, pxPerMm)
        // Three box blurs are as good as a round one.
        if (r > 0) { val t = IntArray(px.size); val each = max(1, (r + 1) / 2); repeat(if (r < 2) 1 else 3) { box(px, t, w, h, each); box(t, px, h, w, each) } }
    }

    private fun light(r: Int, g: Int, b: Int) = (0.299f * r + 0.587f * g + 0.114f * b) / 255f
    private fun rgb(r: Float, g: Float, b: Float) = (255 shl 24) or (min(255, (r + 0.5f).toInt()) shl 16) or (min(255, (g + 0.5f).toInt()) shl 8) or min(255, (b + 0.5f).toInt())

    /** Straight-alpha [p] over opaque [b]. */
    private fun over(p: Int, b: Int): Int {
        val a = (p ushr 24) / 255f
        fun m(s: Int) = (p shr s and 255) * a + (b shr s and 255) * (1 - a)
        return rgb(m(16), m(8), m(0))
    }

    /** Averages each row of [a] over 2[r]+1 pixels and writes it turned on its side into [b]. */
    private fun box(a: IntArray, b: IntArray, w: Int, h: Int, r: Int) {
        val n = 2 * r + 1
        // Multiplying is much quicker than dividing, and never more than one step of 255 out.
        val each = (1 shl 20) / n + 1
        for (y in 0 until h) {
            val o = y * w
            var sr = 0; var sg = 0; var sb = 0
            for (k in -r..r) { val p = a[o + k.coerceIn(0, w - 1)]; sr += p shr 16 and 255; sg += p shr 8 and 255; sb += p and 255 }
            for (x in 0 until w) {
                b[x * h + y] = (255 shl 24) or (sr * each ushr 20 shl 16) or (sg * each ushr 20 shl 8) or (sb * each ushr 20)
                val p = a[o + min(w - 1, x + r + 1)]; val q = a[o + max(0, x - r)]
                sr += (p shr 16 and 255) - (q shr 16 and 255); sg += (p shr 8 and 255) - (q shr 8 and 255); sb += (p and 255) - (q and 255)
            }
        }
    }
}
