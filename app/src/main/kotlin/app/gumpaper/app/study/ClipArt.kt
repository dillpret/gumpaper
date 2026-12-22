package app.gumpaper.app.study

import android.graphics.Bitmap
import android.graphics.Canvas
import app.gumpaper.app.AppGraph
import app.gumpaper.core.Id
import app.gumpaper.core.MmRect
import app.gumpaper.core.model.ScriptureClip
import app.gumpaper.ink.text.BibleArt
import app.gumpaper.ink.text.PaintMeasurer
import app.gumpaper.ink.text.PrintedText
import app.gumpaper.ink.text.TextColours
import app.gumpaper.store.BibleImport
import app.gumpaper.store.BibleShelf
import app.gumpaper.text.ScriptureItem
import app.gumpaper.text.layout.BibleBinding
import app.gumpaper.text.layout.BibleTypesetter
import app.gumpaper.text.layout.BundledFonts
import app.gumpaper.text.layout.ClipText
import app.gumpaper.text.layout.Clipping
import app.gumpaper.text.layout.FrozenLayout
import java.util.concurrent.ConcurrentHashMap

/**
 * How a placed scripture clipping looks (CLIP-03, XREF-05, XREF-06): its verses typeset in the
 * source Bible's type at the clipping's width, printed on the source Bible's paper, and cut out
 * with scissors like the margin clippings (ClipFade: uneven straight cuts, a soft shadow), with
 * no fade: every word of a scripture clipping is the point of it.
 *
 * Layouts are typeset once per clipping and width; bitmaps are drawn by the views that show them
 * (StudyView on the Bible, MarginView in sections), cached per zoom like margin clippings.
 */
class ClipArt(private val graph: AppGraph) {
    class Look(val binding: BibleBinding, val source: Id?)

    private val looks = ConcurrentHashMap<Id, Look>()
    private val layouts = ConcurrentHashMap<Pair<Id, Double>, FrozenLayout>()
    private val measurer by lazy { PaintMeasurer(graph.fonts) }

    fun look(book: Id): Look = looks.getOrPut(book) {
        val source = bookSource(book)
        // CLIP-11: a thrown-away Bible's clippings keep its text and look as standalone text.
        if (source == null) BibleShelf.ghost(graph.reader, book)?.let { (src, b) -> return@getOrPut Look(b, src) }
        Look(BibleShelf.binding(graph.reader, book) ?: BibleBinding(), source)
    }

    private fun bookSource(book: Id): Id? = graph.reader.bags().asSequence().flatMap { graph.reader.books(it.id) }.firstOrNull { it.id == book }?.textSource

    /** The clipping's frozen text at [widthMm] (null when its Bible's text is gone). */
    fun layout(c: ScriptureClip, widthMm: Double = c.widthMm): FrozenLayout? {
        val key = c.id to widthMm
        layouts[key]?.let { return it }
        // One at a time: neighbouring tiles all want the same clipping, and the measurer is shared.
        return synchronized(layouts) { layouts[key] ?: typeset(c.sourceBook, c.bookCode, c.fromChapter, c.fromVerse, c.toChapter, c.toVerse, widthMm)?.also { layouts[key] = it } }
    }

    /** Typesets verses for a clipping or its preview (safe off the main thread). */
    fun typeset(book: Id, code: String, fc: Int, fv: Int, tc: Int, tv: Int, widthMm: Double): FrozenLayout? {
        val look = look(book)
        val source = look.source ?: return null
        val b = ClipText.binding(look.binding, widthMm)
        val chs = ClipText.chapters(fc, fv, tc, tv) { ch -> BibleImport.chapterItems(graph.reader, source, code, ch)?.let(ScriptureItem::parseChapter) }
        if (chs.isEmpty()) return null
        return BibleTypesetter(b, measurer, fontHashes = BundledFonts.identities(b.bodyFamily, b.headingFamily)).typeset(chs)
    }

    /**
     * The clipping as a scrap bitmap at [k] px/mm: [ClipFade.PAD_MM] of shadow room on every side.
     * [ink] is the clipping's own handwriting (CLIP-05, CLIP-07), drawn with [renderer] in the
     * fixed tile order: tints beneath the print, pen and pencil on top (ADR 0017).
     */
    fun render(
        layout: FrozenLayout, book: Id, k0: Float, behindArgb: Int,
        ink: List<Pair<app.gumpaper.core.model.InkPortion, app.gumpaper.core.model.BrushStyle>> = emptyList(),
        renderer: app.gumpaper.ink.TileRenderer? = null,
    ): Bitmap {
        val f = Clipping.Fragment(0, (layout.lines.size - 1).coerceAtLeast(0), 0.0, 0.0, layout.widthMm, layout.heightMm)
        val pad = ClipFade.PAD_MM
        val k = minOf(k0, (4096 / (maxOf(f.width, f.height) + 2 * pad)).toFloat())
        val w = ((f.width + 2 * pad) * k).toInt().coerceIn(1, 4096); val h = ((f.height + 2 * pad) * k).toInt().coerceIn(1, 4096)
        val bmp = Bitmap.createBitmap(w, h, Bitmap.Config.ARGB_8888)
        drawScrap(Canvas(bmp), layout, book, k, behindArgb, ink, renderer)
        return bmp
    }

    /**
     * The clipping's scrap on [c] in canvas pixels at [k] per millimetre, its padded top-left
     * ([ClipFade.PAD_MM] of shadow room) at the origin: the screen's bitmaps and export
     * (EXPORT-01) draw it the same way.
     */
    fun drawScrap(
        c: Canvas, layout: FrozenLayout, book: Id, k: Float, behindArgb: Int,
        ink: List<Pair<app.gumpaper.core.model.InkPortion, app.gumpaper.core.model.BrushStyle>> = emptyList(),
        renderer: app.gumpaper.ink.TileRenderer? = null,
    ) {
        val look = look(book).binding
        val f = Clipping.Fragment(0, (layout.lines.size - 1).coerceAtLeast(0), 0.0, 0.0, layout.widthMm, layout.heightMm)
        val pad = ClipFade.PAD_MM
        ClipFade.drawShadow(c, f, k, behindArgb)
        c.save()
        c.clipPath(ClipFade.scrapPath(f, k))
        c.translate((pad * k).toFloat(), (pad * k).toFloat())
        c.scale(k, k)
        val colours = TextColours(look.bodyArgb, look.verseNumberArgb, look.headingArgb, look.christArgb, look.chapterNumberArgb)
        val art = BibleArt(PrintedText(layout, graph.fonts, colours), look.paperArgb, look.paperTexture)
        val region = MmRect(-pad, -pad, f.width + pad, f.height + pad)
        art.drawPaper(c, region, k.toDouble())
        // A scrap lifted off paper like its own catches a little more light, so it reads as a
        // separate piece even on the page it was cut from (CI screenshot 2026-12-21: dark on dark).
        c.drawColor(if (app.gumpaper.text.layout.BibleBinding.dark(look.paperArgb)) 0x14FFFFFF else 0x0AFFFFFF)
        if (ink.isEmpty() || renderer == null) art.drawPrinted(c, region, k.toDouble())
        else {
            val (tints, inks) = ink.partition { it.second.isTint }
            if (tints.isNotEmpty()) renderer.draw(c, region, k.toDouble(), app.gumpaper.ink.TileContent(null, tints))
            art.drawPrinted(c, region, k.toDouble())
            if (inks.isNotEmpty()) renderer.draw(c, region, k.toDouble(), app.gumpaper.ink.TileContent(null, inks))
        }
        c.restore()
        ClipFade.drawEdge(c, f, k, look.paperArgb)
    }

    /**
     * Draws placed clipping [clip] with its top-left at canvas pixel ([x], [y]) at [k] px/mm,
     * turned and scaled as it lies, with its own [ink] and its tape (export draws every clipping,
     * Bible, margin or notebook, this one way). Typesets it if needed.
     */
    fun drawPlaced(
        c: Canvas, clip: app.gumpaper.core.model.ScriptureClip, x: Float, y: Float, k: Float, behindArgb: Int,
        ink: List<Pair<app.gumpaper.core.model.InkPortion, app.gumpaper.core.model.BrushStyle>> = emptyList(),
        renderer: app.gumpaper.ink.TileRenderer? = null,
    ) {
        val l = layout(clip) ?: return
        val pad = (ClipFade.PAD_MM * k).toFloat()
        c.save()
        c.translate(x, y)
        if (clip.rotDeg != 0f) c.rotate(clip.rotDeg)
        if (clip.scale != 1f) c.scale(clip.scale, clip.scale)
        c.save(); c.translate(-pad, -pad)
        drawScrap(c, l, clip.sourceBook, k, behindArgb, ink, renderer)
        c.restore()
        if (clip.taped) ClipPainter.drawTape(c, (l.widthMm * k).toFloat(), k)
        c.restore()
    }

    /** Forgets a Bible's look (after a cover or colour change). */
    fun forget(book: Id) { looks.remove(book) }
}
