package app.gumpaper.app.pictures

import android.graphics.Bitmap
import android.graphics.BlurMaskFilter
import android.graphics.Canvas
import android.graphics.Paint
import android.graphics.Path
import android.graphics.RectF
import app.gumpaper.core.MmRect
import app.gumpaper.core.MmSize
import app.gumpaper.core.model.CutEdge
import app.gumpaper.core.model.FrameStyle
import app.gumpaper.core.model.ObjectLook
import kotlin.math.max

/**
 * How a cut edge and a frame look (OBJECT-18, OBJECT-19), the same on photos, scraps and
 * clippings: the shadow under the piece, the bevel round a frame's opening and the hairline of the
 * cut ([TornEdge] is the torn one). All in the piece's own millimetres at [k] device pixels each;
 * nothing is kept between calls, so tile threads can share it.
 */
object CutArt {
    /** What tape or stickers hold down lies this much closer to its paper than what is loose (OBJECT-11). */
    const val HELD_LIFT = 0.45f

    /** The shadow of a piece cut to [path], resting [lift] (1 = a sheet of paper) off what it lies on. */
    fun drawShadow(
        c: Canvas, path: Path, k: Double, dark: Boolean, lift: Float, scale: Float, rotDeg: Float,
        /** Draws the shape with the shadow's paint, when it is not simply [path]. */
        cast: (Paint, blurMm: Float) -> Unit = { p, _ -> c.drawPath(path, p) },
    ) {
        if (k < 0.8) return
        val p = Paint(Paint.ANTI_ALIAS_FLAG)
        p.color = if (dark) 0x80000000.toInt() else 0x40322515
        // In the object's millimetres, but a big enlarged photo does not float higher off the page.
        val mm = lift / scale
        val blur = (0.6f * mm).coerceAtLeast((0.7 / k).toFloat())
        p.maskFilter = BlurMaskFilter(blur, BlurMaskFilter.Blur.NORMAL)
        c.save()
        // The light stays at the top of the page however the object is turned.
        val a = Math.toRadians(-rotDeg.toDouble()); val dx = 0.15f * mm; val dy = 0.42f * mm
        c.translate((dx * Math.cos(a) - dy * Math.sin(a)).toFloat(), (dx * Math.sin(a) + dy * Math.cos(a)).toFloat())
        cast(p, blur)
        c.restore()
    }

    /**
     * The shadow of a picture with clear parts, filling [size]: it follows what is solid in [picture]
     * (any small copy of it), so a cut-out leaf throws a leaf's shadow and not its rectangle's.
     */
    fun drawPictureShadow(c: Canvas, picture: Bitmap, size: MmSize, argb: Int, blurMm: Float) {
        val s = picture.width / size.width.toFloat(); val at = IntArray(2)
        val soft = picture.extractAlpha(Paint().apply { maskFilter = BlurMaskFilter((blurMm * s).coerceAtLeast(0.5f), BlurMaskFilter.Blur.NORMAL) }, at)
        // Coloured here, because a PDF does not take a bare mask.
        val shade = Bitmap.createBitmap(soft.width, soft.height, Bitmap.Config.ARGB_8888)
        Canvas(shade).drawBitmap(soft, 0f, 0f, Paint().apply { color = argb })
        c.drawBitmap(shade, null, RectF(at[0] / s, at[1] / s, (at[0] + shade.width) / s, (at[1] + shade.height) / s), Paint(Paint.FILTER_BITMAP_FLAG))
    }

    /** The frame's inner edge: the board's own thickness catches a little shade round the opening. */
    fun drawOpening(c: Canvas, look: ObjectLook, window: Path, k: Double) {
        val p = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.STROKE }
        c.save(); c.clipPath(window)
        if (look.frame == FrameStyle.MAT) {
            // A mat is thick card cut on a bevel: a pale lip just inside, shading the picture a little.
            p.strokeWidth = 2.6f; p.color = 0x26000000; c.drawPath(window, p)
            p.strokeWidth = 1.5f; p.color = 0xFFFBF9F3.toInt(); c.drawPath(window, p)
        }
        c.restore()
        p.strokeWidth = max(0.12f, (1 / k).toFloat()); p.color = 0x38000000; c.drawPath(window, p)
    }

    /**
     * The clean cut of [look], along [path] round [bounds]: a tear has none to show, so where only
     * some sides are torn (OBJECT-32) the line leaves those out.
     */
    fun drawCut(c: Canvas, path: Path, k: Double, look: ObjectLook, bounds: MmRect) {
        val sides = look.cutSides
        if (sides == null || !look.opaque) { if (look.edge != CutEdge.TORN || !look.opaque || sides != null) drawCut(c, path, k); return }
        c.save()
        val b = RectF(bounds.minX.toFloat(), bounds.minY.toFloat(), bounds.maxX.toFloat(), bounds.maxY.toFloat())
        if (sides.top == CutEdge.TORN) c.clipOutRect(b.left - 1, b.top - 1, b.right + 1, b.top + TEAR_MM)
        if (sides.bottom == CutEdge.TORN) c.clipOutRect(b.left - 1, b.bottom - TEAR_MM, b.right + 1, b.bottom + 1)
        if (sides.left == CutEdge.TORN) c.clipOutRect(b.left - 1, b.top - 1, b.left + TEAR_MM, b.bottom + 1)
        if (sides.right == CutEdge.TORN) c.clipOutRect(b.right - TEAR_MM, b.top - 1, b.right + 1, b.bottom + 1)
        drawCut(c, path, k)
        c.restore()
    }
    /** No tear reaches further in than this. */
    private const val TEAR_MM = 2.7f

    /** The cut itself: a hairline of light or shade so pale paper still ends somewhere on pale paper. */
    fun drawCut(c: Canvas, path: Path, k: Double) {
        if (k < 1.5) return
        val p = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.STROKE; strokeWidth = max(0.08f, (0.9 / k).toFloat()); color = 0x22000000 }
        c.drawPath(path, p)
    }
}
