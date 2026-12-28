package app.gumpaper.app.bag

import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Paint
import android.graphics.Path
import android.graphics.PorterDuff
import android.graphics.PorterDuffXfermode
import android.graphics.RectF
import android.graphics.Shader
import app.gumpaper.app.pictures.LetterArt
import app.gumpaper.app.pictures.ObjectArt
import app.gumpaper.app.surface.LyingArtist
import app.gumpaper.core.Id
import app.gumpaper.core.MmRect
import app.gumpaper.core.bag.LabelInk
import app.gumpaper.core.cache.ByteCache
import app.gumpaper.core.cache.CacheBudget
import app.gumpaper.core.ink.Region
import app.gumpaper.core.model.BrushStyle
import app.gumpaper.core.model.Fastening
import app.gumpaper.ink.Beneath
import app.gumpaper.ink.Strokes
import app.gumpaper.ink.TileRenderer
import app.gumpaper.ink.saveWholeLayer
import app.gumpaper.text.decor.Decor
import app.gumpaper.text.layout.BibleBinding
import kotlin.math.ceil
import kotlin.math.log2
import kotlin.math.max
import kotlin.math.min
import kotlin.math.pow

/**
 * Stickers, tape, photos and lettering on the bag's own things (BAG-14, BAG-17, LETTER-01): book
 * covers and spines and the dividers' faces. They are drawn by the very code that draws
 * them on pages, so a sticker looks the same wherever it is stuck, and then kept as one picture
 * for each thing that wears them: the bag redraws often, and a stack of shadows and cut edges is
 * too much to draw each time. Safe on any thread (a Keepsake's crops draw covers on theirs).
 */
object DecorArt {
    /** What draws them; set with the bag's other pictures. */
    class Kit(val bag: Id, val letters: LetterArt, val objects: ObjectArt, val meshes: Strokes.MeshCache, budget: CacheBudget, styleOf: (Id) -> BrushStyle?) {
        internal val renderer = TileRenderer(meshes)
        internal val ink = BagInkArt(meshes, styleOf)
        internal val pictures = ByteCache<Pair<Id, Int>, Picture>(budget, { it.bmp.byteCount.toLong() })
    }
    @Volatile var kit: Kit? = null

    /**
     * One part of the bag as things lie on it, in its own millimetres from its top left corner.
     * [under] draws it bare, with only its own ink, for what shows through see-through things;
     * [stamp] changes whenever that would look different. [shade] falls over them as over it.
     */
    class Worn(val id: Id, val widthMm: Float, val heightMm: Float, val cornerMm: Float, val argb: Int, val stamp: Int, val shade: Shader? = null, val under: (Canvas) -> Unit)

    internal class Picture(val decor: Decor, val argb: Int, val stamp: Int, val bmp: Bitmap)

    private class Read(val bytes: ByteArray, val decor: Decor)
    private val read = HashMap<Id, Read>()

    /** What is laid on [wearer], from its [bytes]: read once and kept until they change. */
    fun decor(wearer: Id, bytes: ByteArray?): Decor = synchronized(read) {
        if (bytes == null) { read.remove(wearer); return Decor.NONE }
        read[wearer]?.takeIf { it.bytes === bytes || it.bytes.contentEquals(bytes) }?.decor ?: Decor.decode(bytes, wearer).also { read[wearer] = Read(bytes, it) }
    }

    /** Something that changes with [ink], for [Worn.stamp]. */
    fun stampOf(ink: LabelInk): Int = ink.strokes.fold(ink.strokes.size) { h, s -> (h * 31 + s.points) * 31 + (s.xy[0] * 100).toInt() * 7 + (s.xy[s.xy.size - 1] * 100).toInt() + s.argb }

    /** Whether ink written on it now goes over things: then the pen's line shows on top of them. */
    fun takesInk(decor: Decor) = decor.pieces.any { it.lettering == null }

    /** Draws [decor] on [canvas], which is in the millimetres of what wears it, at [pxPerMm] pixels each. */
    fun draw(canvas: Canvas, on: Worn, decor: Decor, pxPerMm: Float) {
        val kit = kit ?: return
        if (decor.pieces.isEmpty()) return
        // Letters alone are few and thin; a press also takes its shade from what is right under it.
        if (!takesInk(decor)) { for (p in decor.pieces) letters(canvas, p, on.argb, pxPerMm); return }
        val picture = synchronized(kit) { picture(kit, on, decor, pxPerMm) }
        canvas.drawBitmap(picture.bmp, null, RectF(0f, 0f, on.widthMm, on.heightMm), smooth)
    }

    private val smooth = Paint(Paint.FILTER_BITMAP_FLAG or Paint.ANTI_ALIAS_FLAG)

    private fun picture(kit: Kit, on: Worn, decor: Decor, pxPerMm: Float): Picture {
        // Drawn a little larger than asked for, in steps, so zooming and opening the bag reuse it.
        val step = ceil(log2(max(pxPerMm, 0.5f)) * 2).toInt(); val key = on.id to step
        // Only what shows through changes with what is beneath.
        val stamp = if (decor.pieces.any { !it.item.look.opaque }) on.stamp else 0
        val shown = kit.pictures[key]?.takeIf { it.argb == on.argb && it.stamp == stamp }
        if (shown?.decor === decor) return shown
        // The one before is kept as well: laying something down, lifting it and letting it go again
        // move between what lies there with it and without it.
        val spare = on.id to step + SPARE
        val before = kit.pictures[spare]?.takeIf { it.argb == on.argb && it.stamp == stamp }
        val fastening = Fastening(decor.pieces.map { it.item })
        val base = listOfNotNull(shown, before).filter { beneath(it.decor, decor, fastening) }.maxByOrNull { it.decor.pieces.size }
        if (shown != null && base !== before) kit.pictures.put(spare, shown)
        val k = min(2f.pow(step / 2f), MOST_PX / max(on.widthMm, on.heightMm))
        val bmp = if (base != null && base.decor.pieces.size == decor.pieces.size) base.bmp else render(kit, on, decor, fastening, k, base)
        return Picture(decor, on.argb, stamp, bmp).also { it.bmp.prepareToDraw(); kit.pictures.put(key, it) }
    }

    /** Whether what [was] lay there is now the lowest of [now], looking just the same, so the rest can be drawn over its picture. */
    private fun beneath(was: Decor, now: Decor, fastening: Fastening): Boolean {
        if (was.pieces.isEmpty() || was.pieces.size > now.pieces.size || now.pieces.any { !it.item.look.opaque }) return false
        // Pressed letters take their shade from what is right under them.
        if (now.pieces.drop(was.pieces.size).any { it.lettering != null }) return false
        for ((i, p) in was.pieces.withIndex()) { val q = now.pieces[i]; if (p.item != q.item || p.ink !== q.ink && stampOf(p.ink) != stampOf(q.ink)) return false }
        // What has just been fastened down lies flatter.
        val flat = Fastening(was.pieces.map { it.item }).held
        return was.pieces.all { (it.id in flat) == (it.id in fastening.held) }
    }

    /** Draws [decor], over the picture of the lowest of it when there is one ([base]). */
    private fun render(kit: Kit, on: Worn, decor: Decor, fastening: Fastening, k: Float, base: Picture?): Bitmap {
        val w = ceil(on.widthMm * k).toInt(); val h = ceil(on.heightMm * k).toInt()
        val area = MmRect(0.0, 0.0, on.widthMm.toDouble(), on.heightMm.toDouble())
        val out = base?.bmp?.copy(Bitmap.Config.ARGB_8888, true) ?: Bitmap.createBitmap(w, h, Bitmap.Config.ARGB_8888); val c = Canvas(out); c.scale(k, k)
        // The shade falls on each thing once: what is new gets it by itself, before it joins the rest.
        if (base != null) c.saveWholeLayer(null)
        // What lies beneath is drawn along with it, for whatever shows it through.
        val scratch = if (decor.pieces.any { !it.item.look.opaque }) Bitmap.createBitmap(w, h, Bitmap.Config.ARGB_8888) else null
        val below = scratch?.let { b -> Canvas(b).apply { drawColor(on.argb); scale(k, k); on.under(this) } }
        val all = listOfNotNull(c, below)
        val edge = Path().apply { addRoundRect(0f, 0f, on.widthMm, on.heightMm, on.cornerMm, on.cornerMm, Path.Direction.CW) }
        all.forEach { it.clipPath(edge) }
        val by = decor.pieces.associateBy { it.id }
        val items = decor.pieces.map { it.item }
        val art = LyingArtist(null, kit.objects, kit.bag, on.argb) { id, _ -> kit.ink.portions(by.getValue(id).ink) }
        for (o in items.drop(base?.decor?.pieces?.size ?: 0)) {
            val p = by.getValue(o.id)
            if (p.lettering != null) { all.forEach { letters(it, p, on.argb, k) }; continue }
            for (lying in art.art(listOf(o), fastening, area)) {
                val beneath = if (lying.seeThrough) scratch?.let { Beneath(it, area, k.toDouble()) } else null
                all.forEach { cv -> lying.draw(cv, area, k.toDouble(), kit.renderer, beneath) }
            }
        }
        on.shade?.let { s -> c.drawRect(0f, 0f, on.widthMm, on.heightMm, Paint().apply { shader = s; xfermode = PorterDuffXfermode(PorterDuff.Mode.SRC_ATOP) }) }
        if (base != null) c.restore()
        scratch?.recycle()
        return out
    }

    /** Lettering [p] where it lies on something coloured [onArgb]. A blind press lets what it is pressed into show through. */
    fun letters(canvas: Canvas, p: Decor.Piece, onArgb: Int, pxPerMm: Float) {
        val art = kit?.letters ?: return; val o = p.item
        canvas.save()
        canvas.translate(o.xMm.toFloat(), o.yMm.toFloat()); canvas.rotate(o.rotDeg); canvas.scale(o.scale, o.scale)
        art.draw(canvas, piece(p), (pxPerMm * o.scale).toDouble(), ALL, null, BibleBinding.dark(onArgb))
        canvas.restore()
    }

    /** The shapes of lettering [p]. */
    fun piece(p: Decor.Piece): LetterArt.Piece = kit!!.letters.of(p.item.letters!!) { p.lettering!! }

    /** Where the letters of [p] are, in its own millimetres. */
    fun onLetters(p: Decor.Piece) = Region { x, y -> piece(p).shapes.on(x, y) }

    /** The longest side of a kept picture. */
    private const val MOST_PX = 3000f
    /** Added to the size step in the key of the picture before the one shown. */
    private const val SPARE = 1000
    private val ALL = MmRect(-1e4, -1e4, 1e4, 1e4)
}
