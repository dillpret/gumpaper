package app.gumpaper.app.pictures

import android.graphics.BlurMaskFilter
import android.graphics.Canvas
import android.graphics.Paint
import android.graphics.Path
import android.graphics.Rect
import android.graphics.RectF
import app.gumpaper.core.Id
import app.gumpaper.core.MmRect
import app.gumpaper.core.model.BrushStyle
import app.gumpaper.core.model.CutEdge
import app.gumpaper.core.model.FrameStyle
import app.gumpaper.core.model.InkPortion
import app.gumpaper.core.model.ObjectLook
import app.gumpaper.core.model.ObjectShape
import app.gumpaper.core.model.PictureSizes
import app.gumpaper.core.model.PlacedObject
import app.gumpaper.core.model.SurfaceKind
import app.gumpaper.ink.TileContent
import app.gumpaper.ink.TileRenderer
import app.gumpaper.ink.toPath
import kotlin.math.ceil
import kotlin.math.floor
import kotlin.math.max
import kotlin.math.min

/**
 * How a photo, sticker, sticky note or paper scrap looks (Section 9.2, OBJECT-17 to OBJECT-20):
 * its shadow, its paper or frame, the picture in its opening, and its own ink on top. The page
 * tiles, a held object, thumbnails and export all draw it here, on any thread; nothing is
 * animated, so it costs a scroll nothing (FINISH-02).
 */
class ObjectArt(private val pictures: PictureStore) {
    /**
     * Draws [o] on [c], whose units are the object's own millimetres at [k] device pixels each,
     * where it meets [region]. [ink] is its own ink; [darkBehind] deepens the shadow on dark paper.
     */
    fun draw(
        c: Canvas, o: PlacedObject, bag: Id, k: Double, region: MmRect,
        ink: List<Pair<InkPortion, BrushStyle>>, renderer: TileRenderer, darkBehind: Boolean, shadow: Boolean = true,
    ) {
        val size = o.surface.size!!; val look = o.look
        val outline = o.surface.outline ?: app.gumpaper.core.model.Outline.rect(size.width, size.height)
        val path = outline.toPath()
        if (shadow) drawShadow(c, o, path, k, darkBehind)
        c.save()
        c.clipPath(path)
        val framed = look.frame != FrameStyle.NONE && look.frameMm > 0
        val base = if (framed) look.frameArgb else if (look.picture != null && look.borderMm <= 0) 0 else if (look.borderMm > 0) ObjectLook.WHITE else look.paperArgb
        if (base != 0) c.drawColor(base or 0xFF000000.toInt())
        if (framed || look.borderMm > 0) { c.save(); c.clipPath(ObjectShape.window(size, look).toPath()) }
        look.picture?.let { drawPicture(c, bag, it, MmRect(0.0, 0.0, size.width, size.height), region, k) }
        if (framed || look.borderMm > 0) c.restore()
        if (framed && k > 2) drawOpening(c, look, ObjectShape.window(size, look).toPath(), k)
        if (look.edge == CutEdge.TORN) drawTear(c, path)
        if (ink.isNotEmpty()) renderer.draw(c, region, k, TileContent(null, ink))
        c.restore()
        drawCut(c, path, look, k)
    }

    /** The picture filling [at] (the whole of it, IMPORT-02 keeps one original), from the copy that suits [k]. */
    private fun drawPicture(c: Canvas, bag: Id, hash: String, at: MmRect, region: MmRect, k: Double) {
        val (w, h) = pictures.size(bag, hash) ?: return drawMissing(c, at)
        val halving = PictureSizes.halving(w, at.width * k)
        val dst = RectF(at.minX.toFloat(), at.minY.toFloat(), at.maxX.toFloat(), at.maxY.toFloat())
        if (halving == 1 && w.toLong() * h > WHOLE_PIXELS) {
            // Deep zoom: only the part on this tile, at full detail.
            val sx = w / at.width; val sy = h / at.height
            val r = Rect(
                floor((max(region.minX, at.minX) - at.minX) * sx).toInt() - 1, floor((max(region.minY, at.minY) - at.minY) * sy).toInt() - 1,
                ceil((min(region.maxX, at.maxX) - at.minX) * sx).toInt() + 1, ceil((min(region.maxY, at.maxY) - at.minY) * sy).toInt() + 1)
            if (!r.intersect(0, 0, w, h)) return
            val part = if (r.width().toLong() * r.height() <= WHOLE_PIXELS) pictures.part(bag, hash, r) else null
            if (part != null) {
                dst.set((at.minX + r.left / sx).toFloat(), (at.minY + r.top / sy).toFloat(), (at.minX + r.right / sx).toFloat(), (at.minY + r.bottom / sy).toFloat())
                c.drawBitmap(part, null, dst, smooth())
                return
            }
        }
        val bmp = pictures.copy(bag, hash, if (halving == 1 && w.toLong() * h > WHOLE_PIXELS) 2 else halving) ?: return drawMissing(c, at)
        c.drawBitmap(bmp, null, dst, smooth())
    }

    private fun smooth() = Paint(Paint.FILTER_BITMAP_FLAG or Paint.DITHER_FLAG)

    /** A picture whose file is gone: a plain grey print, so its place and its ink stay. */
    private fun drawMissing(c: Canvas, at: MmRect) {
        val p = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = 0xFFD9D4CA.toInt() }
        val r = RectF(at.minX.toFloat(), at.minY.toFloat(), at.maxX.toFloat(), at.maxY.toFloat())
        c.drawRect(r, p)
        p.color = 0xFFB9B2A5.toInt(); p.style = Paint.Style.STROKE; p.strokeWidth = 0.6f
        c.drawLine(r.left, r.top, r.right, r.bottom, p); c.drawLine(r.right, r.top, r.left, r.bottom, p)
    }

    /** The frame's inner edge: the board's own thickness catches a little shade round the opening. */
    private fun drawOpening(c: Canvas, look: ObjectLook, window: Path, k: Double) {
        val p = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.STROKE }
        if (look.frame == FrameStyle.MAT) {
            // A mat is thick card cut on a bevel: a pale lip, shaded along its outside.
            p.strokeWidth = 1.1f; p.color = 0xFFF7F4EC.toInt(); c.drawPath(window, p)
        }
        p.strokeWidth = max(0.12f, (1 / k).toFloat()); p.color = 0x30000000; c.drawPath(window, p)
    }

    /** A torn edge shows the paper's white core along the tear. */
    private fun drawTear(c: Canvas, path: Path) {
        val p = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.STROKE; strokeJoin = Paint.Join.ROUND }
        p.color = 0xB3FBF9F4.toInt(); p.strokeWidth = 2.2f; c.drawPath(path, p)
        p.color = 0xFFFDFCF9.toInt(); p.strokeWidth = 1.1f; c.drawPath(path, p)
    }

    /** The cut itself: a hairline of light or shade so pale paper still ends somewhere on pale paper. */
    private fun drawCut(c: Canvas, path: Path, look: ObjectLook, k: Double) {
        if (k < 1.5) return
        val p = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.STROKE; strokeWidth = max(0.08f, (0.9 / k).toFloat()); color = 0x22000000 }
        c.drawPath(path, p)
    }

    private fun drawShadow(c: Canvas, o: PlacedObject, path: Path, k: Double, dark: Boolean) {
        if (k < 0.8) return
        val p = Paint(Paint.ANTI_ALIAS_FLAG)
        // A sticker lies flat; a sheet lifts a little.
        val lift = if (o.surface.kind == SurfaceKind.STICKER) 0.5f else 1f
        p.color = if (dark) 0x80000000.toInt() else 0x40322515
        // In the object's millimetres, but a big enlarged photo does not float higher off the page.
        val mm = lift / o.scale
        p.maskFilter = BlurMaskFilter((0.6f * mm).coerceAtLeast((0.7 / k).toFloat()), BlurMaskFilter.Blur.NORMAL)
        c.save()
        // The light stays at the top of the page however the object is turned.
        val a = Math.toRadians(-o.rotDeg.toDouble()); val dx = 0.15f * mm; val dy = 0.42f * mm
        c.translate((dx * Math.cos(a) - dy * Math.sin(a)).toFloat(), (dx * Math.sin(a) + dy * Math.cos(a)).toFloat())
        c.drawPath(path, p)
        c.restore()
    }

    companion object {
        /** Up to this many pixels a picture is decoded whole even at full detail. */
        const val WHOLE_PIXELS = 3_200_000L
        /** Millimetres past an object's outline its shadow (or a clipping's tape) can reach. */
        const val REACH_MM = 9.0
    }
}
