package app.gumpaper.app.pictures

import android.graphics.Canvas
import android.graphics.Paint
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
        if (shadow) CutArt.drawShadow(c, path, k, darkBehind, if (o.surface.kind == SurfaceKind.STICKER) 0.5f else 1f, o.scale, o.rotDeg)
        c.save()
        c.clipPath(path)
        val framed = look.frame != FrameStyle.NONE && look.frameMm > 0
        val base = if (framed) look.frameArgb else if (look.picture != null && look.borderMm <= 0) 0 else if (look.borderMm > 0) ObjectLook.WHITE else look.paperArgb
        if (base != 0) c.drawColor(base or 0xFF000000.toInt())
        if (framed || look.borderMm > 0) { c.save(); c.clipPath(ObjectShape.window(size, look).toPath()) }
        look.picture?.let { drawPicture(c, bag, it, MmRect(0.0, 0.0, size.width, size.height), region, k) }
        if (framed || look.borderMm > 0) c.restore()
        if (framed && k > 2) CutArt.drawOpening(c, look, ObjectShape.window(size, look).toPath(), k)
        if (look.edge == CutEdge.TORN) CutArt.drawTear(c, path, ObjectShape.tornFace(size, look).toPath())
        if (ink.isNotEmpty()) renderer.draw(c, region, k, TileContent(null, ink))
        c.restore()
        CutArt.drawCut(c, path, k)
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

    companion object {
        /** Up to this many pixels a picture is decoded whole even at full detail. */
        const val WHOLE_PIXELS = 3_200_000L
        /** Millimetres past an object's outline its shadow (or a clipping's tape) can reach. */
        const val REACH_MM = 9.0
    }
}
