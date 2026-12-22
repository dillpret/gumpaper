package app.gumpaper.app.pictures

import android.graphics.BlurMaskFilter
import android.graphics.Canvas
import android.graphics.Paint
import android.graphics.Path
import app.gumpaper.core.model.FrameStyle
import app.gumpaper.core.model.ObjectLook
import kotlin.math.max

/**
 * How a cut edge and a frame look (OBJECT-18, OBJECT-19), the same on photos, scraps and
 * clippings: the shadow under the piece, the bevel round a frame's opening, the pale core of a
 * tear and the hairline of the cut. All in the piece's own millimetres at [k] device pixels each;
 * nothing is kept between calls, so tile threads can share it.
 */
object CutArt {
    /** The shadow of a piece cut to [path], resting [lift] (1 = a sheet of paper) off what it lies on. */
    fun drawShadow(c: Canvas, path: Path, k: Double, dark: Boolean, lift: Float, scale: Float, rotDeg: Float) {
        if (k < 0.8) return
        val p = Paint(Paint.ANTI_ALIAS_FLAG)
        p.color = if (dark) 0x80000000.toInt() else 0x40322515
        // In the object's millimetres, but a big enlarged photo does not float higher off the page.
        val mm = lift / scale
        p.maskFilter = BlurMaskFilter((0.6f * mm).coerceAtLeast((0.7 / k).toFloat()), BlurMaskFilter.Blur.NORMAL)
        c.save()
        // The light stays at the top of the page however the object is turned.
        val a = Math.toRadians(-rotDeg.toDouble()); val dx = 0.15f * mm; val dy = 0.42f * mm
        c.translate((dx * Math.cos(a) - dy * Math.sin(a)).toFloat(), (dx * Math.sin(a) + dy * Math.cos(a)).toFloat())
        c.drawPath(path, p)
        c.restore()
    }

    /** The frame's inner edge: the board's own thickness catches a little shade round the opening. */
    fun drawOpening(c: Canvas, look: ObjectLook, window: Path, k: Double) {
        val p = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.STROKE }
        if (look.frame == FrameStyle.MAT) {
            // A mat is thick card cut on a bevel: a pale lip, shaded along its outside.
            p.strokeWidth = 1.1f; p.color = 0xFFF7F4EC.toInt(); c.drawPath(window, p)
        }
        p.strokeWidth = max(0.12f, (1 / k).toFloat()); p.color = 0x30000000; c.drawPath(window, p)
    }

    /** A torn edge shows the paper's white core along the tear. */
    fun drawTear(c: Canvas, path: Path) {
        val p = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.STROKE; strokeJoin = Paint.Join.ROUND }
        p.color = 0xB3FBF9F4.toInt(); p.strokeWidth = 2.2f; c.drawPath(path, p)
        p.color = 0xFFFDFCF9.toInt(); p.strokeWidth = 1.1f; c.drawPath(path, p)
    }

    /** The cut itself: a hairline of light or shade so pale paper still ends somewhere on pale paper. */
    fun drawCut(c: Canvas, path: Path, k: Double) {
        if (k < 1.5) return
        val p = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.STROKE; strokeWidth = max(0.08f, (0.9 / k).toFloat()); color = 0x22000000 }
        c.drawPath(path, p)
    }
}
