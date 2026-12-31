package app.gumpaper.core.model

import app.gumpaper.core.MmSize
import kotlin.math.PI
import kotlin.math.cos
import kotlin.math.sin

/** The shapes a drawn sticker can start from (TOOL-15): its outline, before anything is drawn on it. */
enum class StickerStart(private val size: MmSize) {
    LABEL(MmSize(50.0, 28.0)), TAG(MmSize(27.0, 48.6)), CIRCLE(MmSize(42.0, 42.0)), STAR(MmSize(48.0, 48.0)), HEART(MmSize(46.0, 41.4)), RECTANGLE(MmSize(48.0, 34.0));

    /** Its outline in the middle of a card [cardMm] square, or in as much of it as [share]. */
    fun outline(cardMm: Double, share: Double = 1.0): Outline {
        val w = size.width * share; val h = size.height * share
        val own = when (this) {
            LABEL -> label(w, h, h * 0.15)
            TAG -> fitted(StickerCuts.TAG, w, h)
            STAR -> fitted(StickerCuts.STAR, w, h)
            HEART -> fitted(StickerCuts.HEART, w, h)
            CIRCLE -> Outline(listOf(DoubleArray(144) { i -> val a = 2 * PI * (i / 2) / 72; if (i % 2 == 0) w / 2 + w / 2 * cos(a) else h / 2 + h / 2 * sin(a) }))
            RECTANGLE -> ObjectShape.outline(MmSize(w, h), ObjectLook(shape = CutShape.ROUNDED, cornerMm = h * 0.045))!!
        }
        val dx = (cardMm - w) / 2; val dy = (cardMm - h) / 2
        return Outline(own.rings.map { r -> DoubleArray(r.size) { i -> r[i] + if (i % 2 == 0) dx else dy } })
    }

    private fun fitted(art: String, w: Double, h: Double): Outline {
        val from = StickerCuts.size(art)
        return Outline(StickerCuts.sheet(art, 0).look.cut!!.rings.map { r -> DoubleArray(r.size) { i -> r[i] * if (i % 2 == 0) w / from.width else h / from.height } })
    }

    /** An old jar label: each corner is a round bite inwards. */
    private fun label(w: Double, h: Double, bite: Double): Outline {
        val p = ArrayList<Double>()
        for ((k, corner) in listOf(0.0 to 0.0, w to 0.0, w to h, 0.0 to h).withIndex()) for (i in 0..10) {
            // From the side it comes along to the one it goes on by, through the inside of the corner.
            val a = PI / 2 * (k + 1 - i / 10.0)
            p += corner.first + bite * cos(a); p += corner.second + bite * sin(a)
        }
        return Outline(listOf(p.toDoubleArray()))
    }
}
