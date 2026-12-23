package app.gumpaper.app.pictures

import android.graphics.Bitmap
import android.graphics.BlurMaskFilter
import android.graphics.Canvas
import android.graphics.Paint
import android.graphics.Path
import android.graphics.RectF
import app.gumpaper.core.MmSize
import app.gumpaper.core.model.FrameStyle
import app.gumpaper.core.model.ObjectLook
import app.gumpaper.core.model.Outline
import kotlin.math.hypot
import kotlin.math.max

/**
 * How a cut edge and a frame look (OBJECT-18, OBJECT-19), the same on photos, scraps and
 * clippings: the shadow under the piece, the bevel round a frame's opening, the pale core of a
 * tear and the hairline of the cut. All in the piece's own millimetres at [k] device pixels each;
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

    /** A torn photo or framed piece shows its board's pale core between the tear at [path] and where the printed [face] ends. */
    fun drawTear(c: Canvas, path: Path, face: Path) {
        val p = Paint(Paint.ANTI_ALIAS_FLAG)
        val core = Path(path).apply { fillType = Path.FillType.EVEN_ODD; addPath(face) }
        p.color = 0xFFFCFAF5.toInt(); c.drawPath(core, p)
        // The face lifts a little where it parted from the core.
        p.style = Paint.Style.STROKE; p.strokeJoin = Paint.Join.ROUND
        p.color = 0x59FCFAF5; p.strokeWidth = 0.7f; c.drawPath(face, p)
        p.color = 0x1F000000; p.strokeWidth = 0.14f; c.drawPath(face, p)
    }

    /**
     * The torn edge of a piece of paper that is the same colour all through ([paperArgb]): its own
     * paper worn thin and fluffy toward the tear, a little lighter there, with loose fibres. [path] is
     * [outline], the piece's edge in millimetres. It goes under whatever is printed on the paper, so
     * no word is ever covered. The piece's shape must already clip [c].
     */
    fun drawTornPaper(c: Canvas, path: Path, outline: Outline, paperArgb: Int, k: Double) {
        val dark = 0.299 * (paperArgb shr 16 and 255) + 0.587 * (paperArgb shr 8 and 255) + 0.114 * (paperArgb and 255) < 110
        val p = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.STROKE; strokeJoin = Paint.Join.ROUND; strokeCap = Paint.Cap.ROUND }
        // Lighter toward the tear in a few soft steps: half of each stroke lies outside the piece.
        for ((w, a) in TORN_STEPS) { p.strokeWidth = w; p.color = (if (dark) a / 3 else a) shl 24 or 0xFFFFFF; c.drawPath(path, p) }
        if (k < 3) return
        // Fibres pulled out of the sheet, light and shade by turns. Seeded by the edge itself, so every tile agrees.
        val ring = outline.rings.maxBy { it.size }; val n = ring.size / 2
        val light = FloatArray(n * 4); val shade = FloatArray(n * 4)
        var seed = n * 7919L + 17
        fun next(): Double { seed = (seed * 0x5DEECE66DL + 0xB) and ((1L shl 48) - 1); return (seed ushr 22) / (1L shl 26).toDouble() }
        for (i in 0 until n) {
            val x = ring[2 * i]; val y = ring[2 * i + 1]; val j = (i + 1) % n
            val dx = ring[2 * j] - x; val dy = ring[2 * j + 1] - y; val l = hypot(dx, dy).coerceAtLeast(1e-6)
            // Across the edge at a slant; the part outside the piece is clipped away.
            val long = 0.25 + 0.7 * next(); val lean = (next() - 0.5) * 2.2; val from = next()
            val ax = -dy / l; val ay = dx / l
            val vx = (ax + dx / l * lean) * long; val vy = (ay + dy / l * lean) * long
            val into = if (i % 2 == 0) light else shade
            into[4 * i] = (x + dx * from - vx).toFloat(); into[4 * i + 1] = (y + dy * from - vy).toFloat()
            into[4 * i + 2] = (x + dx * from + vx).toFloat(); into[4 * i + 3] = (y + dy * from + vy).toFloat()
        }
        p.strokeWidth = 0.07f; p.strokeCap = Paint.Cap.BUTT
        p.color = if (dark) 0x40FFFFFF else 0xB0FFFFFF.toInt(); c.drawLines(light, p)
        p.color = if (dark) 0x40000000 else 0x16000000; c.drawLines(shade, p)
    }

    /** How the light of a tear falls off inwards: stroke width in millimetres and its strength. */
    private val TORN_STEPS = listOf(2.6f to 0x1C, 1.7f to 0x2C, 1.0f to 0x48, 0.5f to 0x60)

    /** The cut itself: a hairline of light or shade so pale paper still ends somewhere on pale paper. */
    fun drawCut(c: Canvas, path: Path, k: Double) {
        if (k < 1.5) return
        val p = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.STROKE; strokeWidth = max(0.08f, (0.9 / k).toFloat()); color = 0x22000000 }
        c.drawPath(path, p)
    }
}
