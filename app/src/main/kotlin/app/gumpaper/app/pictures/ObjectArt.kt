package app.gumpaper.app.pictures

import android.graphics.Bitmap
import android.graphics.BlurMaskFilter
import android.graphics.Canvas
import android.graphics.Paint
import android.graphics.Path
import android.graphics.PorterDuff
import android.graphics.PorterDuffXfermode
import android.graphics.Rect
import android.graphics.RectF
import app.gumpaper.core.Id
import app.gumpaper.core.MmRect
import app.gumpaper.core.MmSize
import app.gumpaper.core.cache.CacheBudget
import app.gumpaper.core.model.BrushStyle
import app.gumpaper.core.model.Finish
import app.gumpaper.core.model.FrameStyle
import app.gumpaper.core.model.InkPortion
import app.gumpaper.core.model.ObjectLook
import app.gumpaper.core.model.ObjectShape
import app.gumpaper.core.model.Outline
import app.gumpaper.core.model.PictureSizes
import app.gumpaper.core.model.PlacedObject
import app.gumpaper.core.model.SeeThrough
import app.gumpaper.core.model.Sheet
import app.gumpaper.core.model.Surface
import app.gumpaper.core.model.SurfaceKind
import app.gumpaper.core.model.TapeEnd
import app.gumpaper.core.model.ToolType
import app.gumpaper.ink.Beneath
import app.gumpaper.ink.Flecks
import app.gumpaper.ink.PhotoDetail
import app.gumpaper.ink.ShineArt
import app.gumpaper.ink.Strokes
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
 * animated, so it costs a scroll nothing (FINISH-02). How it catches the light is marked apart ([drawShine]).
 */
class ObjectArt(private val pictures: PictureStore, val letters: LetterArt) {
    /**
     * Draws [o] on [c], whose units are the object's own millimetres at [k] device pixels each,
     * where it meets [region]. [ink] is its own ink; [darkBehind] deepens the shadow on dark paper.
     */
    fun draw(
        c: Canvas, o: PlacedObject, bag: Id, k: Double, region: MmRect,
        ink: List<Pair<InkPortion, BrushStyle>>, renderer: TileRenderer, darkBehind: Boolean, shadow: Boolean = true,
        /** What lies beneath it on its page, for a see-through piece; without it (held in the hand) it is only thinner. */
        beneath: Beneath? = null,
        /** Tape or stickers hold it down: it lies flatter (OBJECT-11). */
        held: Boolean = false,
        /** The colour of the paper it lies on, which thin materials hide first; without it, its own. */
        pageArgb: Int = o.look.paperArgb,
    ) {
        o.look.letters?.let { id -> letters.of(id)?.let { letters.draw(c, it, k, region, pageArgb.takeIf { a -> a ushr 24 != 0 }, darkBehind) }; return }
        val size = o.surface.size!!; val look = o.look
        val outline = o.surface.outline ?: Outline.rect(size.width, size.height)
        val path = outline.toPath()
        val cutOut = cutOut(o, bag)
        if (shadow) {
            val lift = when (o.surface.kind) { SurfaceKind.TAPE -> 0.3f; SurfaceKind.STICKER -> 0.5f; else -> if (held) CutArt.HELD_LIFT else 1f }
            c.save()
            // Its own shadow must not show through it.
            if (look.showsThrough) c.clipOutPath(path)
            if (cutOut == null) CutArt.drawShadow(c, path, k, darkBehind, lift, o.scale, o.rotDeg)
            else CutArt.drawShadow(c, path, k, darkBehind, lift, o.scale, o.rotDeg) { p, blur -> CutArt.drawPictureShadow(c, cutOut, size, p.color, blur) }
            c.restore()
        }
        c.save()
        c.clipPath(path)
        drawTorn(c, look, size, path, k, cutOut != null) { drawFace(c, o, bag, k, region, renderer, cutOut != null, outline, path, beneath, pageArgb) }
        if (ink.isNotEmpty()) renderer.draw(c, region, k, TileContent(null, ink, paperArgb = if (look.shownPicture == null) look.paperArgb else null))
        c.restore()
        if (cutOut == null) CutArt.drawCut(c, path, k, look, outline.bounds)
    }

    /** Draws [face], with the core of its paper beside it where it is torn. */
    private fun drawTorn(c: Canvas, look: ObjectLook, size: MmSize, path: Path, k: Double, cutOut: Boolean, face: () -> Unit) {
        // A film or vellum has no core of another shade, and a picture's own shape was never torn.
        if (cutOut || look.showsThrough) face()
        else TornEdge.draw(c, path, size, look, k, if (look.borderMm > 0) look.borderArgb or OPAQUE else if (look.shownPicture != null) ObjectLook.WHITE else look.paperArgb, face)
        if (look.tapeEnd == TapeEnd.TORN) TornEdge.drawTapeEnds(c, size, look)
    }

    /** What [o] is made of, without its ink: its paper or film, frame and picture, and its finish. [c] is clipped to its shape [path]. */
    private fun drawFace(
        c: Canvas, o: PlacedObject, bag: Id, k: Double, region: MmRect, renderer: TileRenderer,
        cutOut: Boolean, outline: Outline, path: Path, beneath: Beneath?, pageArgb: Int,
    ) {
        val look = o.look; val size = o.surface.size!!
        // A picture that is clear in places is finished only where there is something of it.
        val apart = cutOut && look.coated
        if (apart) c.saveLayer(0f, 0f, size.width.toFloat(), size.height.toFloat(), null)
        val framed = look.framed; val edged = look.edged
        if (edged) { val window = ObjectShape.window(size, look).toPath(); drawEdging(c, look, window); c.save(); c.clipPath(window) }
        val open = look.openInside && look.coated
        if (open) c.saveLayer(null, null)
        drawSheet(c, o, bag, k, region, renderer, outline, path, beneath, pageArgb)
        val layered = apart || open
        if (layered) c.saveLayer(null, ATOP)
        drawFinish(c, look, outline.bounds, region, k)
        if (layered) { c.restore(); c.restore() }
        if (edged) c.restore()
        if (framed && k > 2) CutArt.drawOpening(c, look, ObjectShape.window(size, look).toPath(), k)
        // Creases run across a frame too.
        if (edged && !look.openInside) Crinkle.draw(c, look, outline.bounds, region, k)
    }

    /** The frame or the border of [look], round its [window]. */
    private fun drawEdging(c: Canvas, look: ObjectLook, window: Path) {
        val edge = (if (look.framed) look.frameArgb else look.borderArgb) or OPAQUE
        c.save()
        // What lies beneath is read from the picture this is drawn into: a border must not be painted over what shows through.
        if (look.showsThrough) c.clipOutPath(window)
        c.drawColor(edge)
        c.restore()
        // Under the drawing's own soft edge, or a hairline of the page would show between the two.
        if (look.openInside) c.drawPath(window, Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.STROKE; strokeWidth = SEAM_MM; color = edge })
    }

    private val ObjectLook.framed get() = frame != FrameStyle.NONE && frameMm > 0
    /** Has a frame or a sticker's border round its face. */
    private val ObjectLook.edged get() = framed || borderMm > 0
    private val ObjectLook.coated get() = finish != Finish.MATTE || crinkled

    /** The paper, film or picture itself. */
    private fun drawSheet(
        c: Canvas, o: PlacedObject, bag: Id, k: Double, region: MmRect, renderer: TileRenderer,
        outline: Outline, path: Path, beneath: Beneath?, pageArgb: Int,
    ) {
        val look = o.look; val size = o.surface.size!!; val picture = look.shownPicture
        // The paper or film first; a photo has none of its own, so what is clear in it stays clear.
        if (!look.opaque) film(c, o, look, beneath, pageArgb)
        else if (o.surface.kind != SurfaceKind.PHOTO && picture == null) c.drawColor(look.paperArgb or OPAQUE)
        // An inside never chosen has only the border's own colour behind it, as before there was a choice.
        else if (picture != null && look.inside != null) look.insideFill?.let { c.drawColor(it or OPAQUE) }
        if (picture == null) SheetArt.draw(c, look, outline.bounds, region, k) { hash, wide -> tile(bag, hash, wide * k) }
        else drawPicture(c, bag, picture, MmRect(0.0, 0.0, size.width, size.height), region, k, renderer.photos?.let { p -> PhotoDetail(p.pxPerMm * o.scale, p.maxPixels) })
        look.art?.let { StickerArt.draw(c, it, size, look.paperArgb) }
        if (!look.opaque || look.material.plastic) SheetArt.film(c, look, path, k)
    }

    private fun drawFinish(c: Canvas, look: ObjectLook, b: MmRect, region: MmRect, k: Double) {
        if (look.finish == Finish.GLOSSY) { if (look.tapeEnd != null) SheetArt.tapeGloss(c, b, region) else SheetArt.gloss(c, b) }
        else if (look.finish != Finish.MATTE) Flecks.surface(c, RectF(b.minX.toFloat(), b.minY.toFloat(), b.maxX.toFloat(), b.maxY.toFloat()), look.finish, k)
        if (!look.edged) Crinkle.draw(c, look, b, region, k)
    }

    /** A small copy of [o]'s picture when parts of it are clear and nothing lies behind it, so its own shape is what one sees; else null. */
    private fun cutOut(o: PlacedObject, bag: Id): Bitmap? {
        val look = o.look; val hash = look.shownPicture ?: return null
        if (!look.opaque || look.insideFill != null || look.borderMm > 0 || (look.frame != FrameStyle.NONE && look.frameMm > 0)) return null
        return small(look, bag)?.takeIf { it.hasAlpha() }
    }

    private fun small(look: ObjectLook, bag: Id): Bitmap? = look.shownPicture?.let { hash -> pictures.size(bag, hash)?.let { (w, _) -> pictures.copy(bag, hash, PictureSizes.halving(w, SHADOW_PX)) } }

    /** Whether the picture [look] shows is clear in places, so that its inside can be filled (TOOL-15). */
    fun clearInPlaces(look: ObjectLook, bag: Id) = small(look, bag)?.hasAlpha() == true

    /** Whether the surface of [o] itself catches the light (FINISH-01, LETTER-02). */
    fun shines(o: PlacedObject) = o.look.finish != Finish.MATTE || o.look.letters?.let { letters.of(it)?.foil } == true

    /** Marks on [c], in the millimetres of [o] with its outline [shape], how it catches the light and hides what is beneath it. */
    fun drawShine(c: Canvas, o: PlacedObject, bag: Id, shape: Path, art: ShineArt) {
        val look = o.look
        look.letters?.let { id -> letters.of(id)?.let { letters.drawShine(c, it, art) }; return }
        val b = cutOut(o, bag)
        if (b != null) art.surface(c, b, o.surface.size!!.width.toFloat(), o.surface.size!!.height.toFloat(), look.finish)
        else if (look.openInside) {
            val size = o.surface.size!!
            c.save(); c.clipOutPath(ObjectShape.window(size, look).toPath()); art.surface(c, shape, Finish.MATTE); c.restore()
            small(look, bag)?.let { art.surface(c, it, size.width.toFloat(), size.height.toFloat(), look.finish) }
        } else {
            // On a photo it is kept faint (FINISH-04).
            val share = if (o.surface.kind == SurfaceKind.PHOTO) 0.7f else 1f
            val edged = look.borderMm > 0 || (look.frame != FrameStyle.NONE && look.frameMm > 0)
            if (!edged || look.finish == Finish.MATTE) { art.surface(c, shape, look.finish, share); return }
            // Its border or frame is plain paper.
            art.surface(c, shape, Finish.MATTE)
            c.save(); c.clipPath(shape); art.surface(c, ObjectShape.window(o.surface.size!!, look).toPath(), look.finish, share); c.restore()
        }
    }

    /** The deeper shadow of [o] held in the hand, in its own millimetres. */
    fun drawLift(c: Canvas, o: PlacedObject, bag: Id, argb: Int, blurMm: Float) {
        o.look.letters?.let { id -> letters.of(id)?.let { letters.drawLift(c, it, argb, blurMm) }; return }
        val b = cutOut(o, bag)
        if (b != null) { CutArt.drawPictureShadow(c, b, o.surface.size!!, argb, blurMm); return }
        val path = (o.surface.outline ?: Outline.rect(o.widthMm, o.heightMm)).toPath()
        c.drawPath(path, Paint(Paint.ANTI_ALIAS_FLAG).apply { color = argb; maskFilter = BlurMaskFilter(blurMm, BlurMaskFilter.Blur.NORMAL) })
    }

    /** One piece as it comes off its pad or sheet, for the bag and the bench. */
    fun drawPiece(
        c: Canvas, sheet: Sheet, kind: SurfaceKind, bag: Id, k: Double,
        /** Where it lies on [beneath], when it is shown over something. */
        xMm: Double = 0.0, yMm: Double = 0.0, beneath: Beneath? = null, pageArgb: Int = sheet.look.paperArgb,
    ) {
        val s = Surface(PIECE, PIECE, kind, parent = PIECE, orderKey = "", size = sheet.size, createdAt = 0, modifiedAt = 0)
        val o = PlacedObject(s, sheet.look, xMm, yMm).looking(sheet.look)
        c.save(); c.translate(xMm.toFloat(), yMm.toFloat())
        draw(c, o, bag, k, o.visible, emptyList(), noInk, darkBehind = false, shadow = false, beneath = beneath, pageArgb = pageArgb)
        c.restore()
    }
    private val noInk by lazy { TileRenderer(Strokes.MeshCache(CacheBudget(1))) }

    /**
     * The see-through body of a piece: what is beneath, filtered by its material (OBJECT-22 to
     * OBJECT-24). [c] is clipped to the piece and in its own millimetres.
     */
    private fun film(c: Canvas, o: PlacedObject, look: ObjectLook, beneath: Beneath?, pageArgb: Int) {
        if (beneath == null) {
            // Held in the hand: without the cloud until it is laid down (OBJECT-26). Thin paper lets
            // only strong marks through, so most of what is beneath stays hidden here too.
            val thin = 1 - (look.cutOff * 4f).coerceAtMost(0.7f)
            val a = ((1 - look.seeThrough * (1 - look.cloud * 0.4f) * thin) * 255).toInt().coerceIn(0, 255)
            c.drawColor((a shl 24) or (look.paperArgb and 0xFFFFFF))
            if (look.material.plastic) c.drawColor(((255 - a) * 0.35f * tint(look.paperArgb)).toInt() shl 24 or (look.paperArgb and 0xFFFFFF))
            return
        }
        // Only the part of the picture under this piece is worked on.
        val r = o.area(SeeThrough.REACH_MM)
        val b = beneath.picture; val k = beneath.pxPerMm
        val x0 = floor((r.minX - beneath.area.minX) * k).toInt().coerceIn(0, b.width - 1); val y0 = floor((r.minY - beneath.area.minY) * k).toInt().coerceIn(0, b.height - 1)
        val w = (ceil((r.maxX - beneath.area.minX) * k).toInt().coerceIn(x0 + 1, b.width)) - x0; val h = (ceil((r.maxY - beneath.area.minY) * k).toInt().coerceIn(y0 + 1, b.height)) - y0
        val px = IntArray(w * h); b.getPixels(px, 0, w, x0, y0, w, h)
        SeeThrough.filter(px, w, h, look, k, beneath.behindArgb ?: pageArgb, pageArgb)
        val out = Bitmap.createBitmap(px, w, h, Bitmap.Config.ARGB_8888)
        // Back from the piece's own millimetres to its page's, where the picture was taken.
        c.save()
        c.scale(1 / o.scale, 1 / o.scale); c.rotate(-o.rotDeg); c.translate(-o.xMm.toFloat(), -o.yMm.toFloat())
        val l = (beneath.area.minX + x0 / k).toFloat(); val t = (beneath.area.minY + y0 / k).toFloat()
        c.drawBitmap(out, null, RectF(l, t, l + (w / k).toFloat(), t + (h / k).toFloat()), smooth())
        c.restore()
    }

    private fun tint(argb: Int): Float { val r = argb shr 16 and 255; val g = argb shr 8 and 255; val b = argb and 255; return (max(r, max(g, b)) - min(r, min(g, b))) / 255f }

    /** One tile of a pattern made from a picture, about [px] pixels wide. */
    private fun tile(bag: Id, hash: String, px: Double): Bitmap? = pictures.size(bag, hash)?.let { (w, _) -> pictures.copy(bag, hash, PictureSizes.halving(w, px)) }

    /** The picture filling [at] (the whole of it, IMPORT-02 keeps one original), from the copy that suits [k]. */
    private fun drawPicture(c: Canvas, bag: Id, hash: String, at: MmRect, region: MmRect, k: Double, detail: PhotoDetail? = null) {
        val (w, h) = pictures.size(bag, hash) ?: return drawMissing(c, at)
        val dst = RectF(at.minX.toFloat(), at.minY.toFloat(), at.maxX.toFloat(), at.maxY.toFloat())
        if (detail != null) {
            // Export: the whole picture at the detail asked for, read past the cache when it is large.
            val s = PictureSizes.halving(w, h, at.width * detail.pxPerMm, detail.maxPixels)
            val bmp = (if (s == 1 && w.toLong() * h > WHOLE_PIXELS) pictures.part(bag, hash, Rect(0, 0, w, h)) else null)
                ?: pictures.copy(bag, hash, if (w.toLong() * h > WHOLE_PIXELS) max(s, 2) else s) ?: return drawMissing(c, at)
            c.drawBitmap(bmp, null, dst, smooth())
            return
        }
        val halving = PictureSizes.halving(w, at.width * k)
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
        private const val SEAM_MM = 0.24f
        /** Wide enough for a soft shadow's shape. */
        private const val SHADOW_PX = 240.0
        private val PIECE = Id.new()
        /** What a piece from each kind of pad is once it is laid down. */
        fun kindOf(tool: ToolType): SurfaceKind = when (tool) {
            ToolType.STICKY_NOTE -> SurfaceKind.STICKY_NOTE
            ToolType.STICKER -> SurfaceKind.STICKER
            ToolType.TAPE -> SurfaceKind.TAPE
            else -> SurfaceKind.SCRAP
        }
        private val ATOP = Paint().apply { xfermode = PorterDuffXfermode(PorterDuff.Mode.SRC_ATOP) }
        private const val OPAQUE = 0xFF000000.toInt()
        /** Up to this many pixels a picture is decoded whole even at full detail. */
        const val WHOLE_PIXELS = 3_200_000L
        /** Millimetres past an object's outline its shadow (or a clipping's tape) can reach. */
        const val REACH_MM = 9.0
    }
}
