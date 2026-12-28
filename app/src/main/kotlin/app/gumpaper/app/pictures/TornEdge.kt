package app.gumpaper.app.pictures

import android.graphics.Bitmap
import android.graphics.BlurMaskFilter
import android.graphics.Canvas
import android.graphics.Paint
import android.graphics.Path
import android.graphics.PorterDuff
import android.graphics.PorterDuffXfermode
import android.graphics.RectF
import app.gumpaper.core.MmRect
import app.gumpaper.core.MmSize
import app.gumpaper.core.model.ObjectLook
import app.gumpaper.core.model.ObjectShape
import app.gumpaper.core.model.Outline
import app.gumpaper.ink.saveWholeLayer
import app.gumpaper.ink.toPath
import kotlin.math.ceil
import kotlin.math.hypot
import kotlin.math.sqrt

/**
 * A torn edge (OBJECT-18), the same on photos, scraps and clippings: toward the tear the piece is
 * worn thin, unevenly and with loose fibres, and what lies beneath shows through. It never adds a
 * colour of its own (owner, 2026-12-27: a pale core looked like a white border).
 * In the piece's own millimetres; nothing is kept between calls, so tile threads can share it.
 */
object TornEdge {
    /**
     * Lets [face] draw a piece of [size] and [look], worn thin along its torn edge [outline]. The
     * piece's shape must already clip [c]. [picturePxPerMm]: how finely to draw it as a picture first,
     * for a PDF, which can't thin what is already on its page.
     */
    fun draw(c: Canvas, outline: Outline, size: MmSize, look: ObjectLook, k: Double, picturePxPerMm: Double?, face: (Canvas) -> Unit) {
        val whole = ObjectShape.tornFace(size, look).toPath()
        if (picturePxPerMm == null) {
            c.saveWholeLayer(null)
            face(c); wear(c, outline, whole, k)
            c.restore()
            return
        }
        val b = outline.bounds
        val px = picturePxPerMm * minOf(1.0, sqrt(MAX_PX / (b.width * b.height * picturePxPerMm * picturePxPerMm)))
        val bmp = Bitmap.createBitmap(ceil(b.width * px).toInt().coerceAtLeast(1), ceil(b.height * px).toInt().coerceAtLeast(1), Bitmap.Config.ARGB_8888)
        val into = Canvas(bmp)
        into.scale((bmp.width / b.width).toFloat(), (bmp.height / b.height).toFloat()); into.translate(-b.minX.toFloat(), -b.minY.toFloat())
        face(into); wear(into, outline, whole, px)
        // Not recycled: a PDF page may read its pixels until the page is finished.
        c.drawBitmap(bmp, null, b.toRectF(), Paint(Paint.FILTER_BITMAP_FLAG))
    }

    private fun MmRect.toRectF() = RectF(minX.toFloat(), minY.toFloat(), maxX.toFloat(), maxY.toFloat())

    /** Takes the edge of what is drawn on [c] away: softly from where [face] ends, and more and more toward the tear itself. */
    private fun wear(c: Canvas, outline: Outline, face: Path, k: Double) {
        val p = Paint(Paint.ANTI_ALIAS_FLAG).apply { xfermode = PorterDuffXfermode(PorterDuff.Mode.DST_OUT) }
        val b = outline.bounds
        // Everything outside a line, so nothing beyond it is ever thicker than what is just inside it.
        fun beyond(line: Path, argb: Int, mm: Float) {
            p.color = argb; p.maskFilter = BlurMaskFilter(maxOf(mm, (0.5 / k).toFloat()), BlurMaskFilter.Blur.NORMAL)
            c.drawPath(Path(line).apply {
                fillType = Path.FillType.EVEN_ODD
                addRect(b.minX.toFloat() - ROOM, b.minY.toFloat() - ROOM, b.maxX.toFloat() + ROOM, b.maxY.toFloat() + ROOM, Path.Direction.CW)
            }, p)
        }
        beyond(face, STRIP, 0.8f)
        beyond(outline.toPath(), RIM, 0.6f)
        if (k < 3) return
        p.maskFilter = null; p.style = Paint.Style.STROKE; p.strokeWidth = 0.06f; p.color = FIBRE
        c.drawLines(fibres(outline), p)
    }

    /** Short slanted lines across [outline] where fibres came away with the other half. Seeded by the edge itself, so every tile agrees. */
    private fun fibres(outline: Outline): FloatArray {
        val ring = outline.rings.maxBy { it.size }; val n = ring.size / 2
        val out = FloatArray(n * 4)
        var seed = n * 7919L + 17
        fun next(): Double { seed = (seed * 0x5DEECE66DL + 0xB) and ((1L shl 48) - 1); return (seed ushr 22) / (1L shl 26).toDouble() }
        for (i in 0 until n) {
            val x = ring[2 * i]; val y = ring[2 * i + 1]; val j = (i + 1) % n
            val dx = ring[2 * j] - x; val dy = ring[2 * j + 1] - y; val l = hypot(dx, dy).coerceAtLeast(1e-6)
            // The part outside the piece is clipped away.
            val long = 0.2 + 0.5 * next(); val lean = (next() - 0.5) * 2.2; val from = next()
            val vx = (-dy / l + dx / l * lean) * long; val vy = (dx / l + dy / l * lean) * long
            out[4 * i] = (x + dx * from - vx).toFloat(); out[4 * i + 1] = (y + dy * from - vy).toFloat()
            out[4 * i + 2] = (x + dx * from + vx).toFloat(); out[4 * i + 3] = (y + dy * from + vy).toFloat()
        }
        return out
    }

    private const val STRIP = 0x78000000
    private const val RIM = 0xD0000000.toInt()
    private const val FIBRE = 0x48000000
    /** How far beyond the piece its surroundings are taken away, more than any blur reaches. */
    private const val ROOM = 5f
    /** The largest picture made for a PDF. */
    private const val MAX_PX = 12e6
}
