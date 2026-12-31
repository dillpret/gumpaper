package app.gumpaper.app.clip

import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Paint
import android.graphics.Path
import android.graphics.Rect
import app.gumpaper.app.pictures.Crinkle
import app.gumpaper.app.pictures.CutArt
import app.gumpaper.app.pictures.SheetArt
import app.gumpaper.app.pictures.TornEdge
import app.gumpaper.core.Id
import app.gumpaper.core.MmRect
import app.gumpaper.core.MmSize
import app.gumpaper.core.model.BrushStyle
import app.gumpaper.core.model.CutEdge
import app.gumpaper.core.model.FrameStyle
import app.gumpaper.core.model.InkPortion
import app.gumpaper.core.model.ObjectLook
import app.gumpaper.core.model.ObjectShape
import app.gumpaper.core.model.Outline
import app.gumpaper.core.model.PrintedClip
import app.gumpaper.core.model.ScriptureClip
import app.gumpaper.ink.TileContent
import app.gumpaper.ink.TileRenderer
import app.gumpaper.ink.text.AndroidFonts
import app.gumpaper.ink.text.BibleArt
import app.gumpaper.ink.text.PaintMeasurer
import app.gumpaper.ink.text.PrintedText
import app.gumpaper.ink.text.TextColours
import app.gumpaper.ink.toPath
import app.gumpaper.store.BibleImport
import app.gumpaper.store.BibleShelf
import app.gumpaper.store.PendingWrite
import app.gumpaper.store.SaveQueue
import app.gumpaper.store.Store
import app.gumpaper.store.insertPrintedClip
import app.gumpaper.store.pastedText
import app.gumpaper.store.printedClip
import app.gumpaper.text.ScriptureItem
import app.gumpaper.text.layout.BibleBinding
import app.gumpaper.text.layout.BibleTypesetter
import app.gumpaper.text.layout.BundledFonts
import app.gumpaper.text.layout.ClipText
import app.gumpaper.text.layout.Clipping
import app.gumpaper.text.layout.FontRef
import app.gumpaper.text.layout.FrozenLayout
import app.gumpaper.text.paste.PasteStyle
import app.gumpaper.text.paste.PasteTypesetter
import app.gumpaper.text.paste.TypedText
import java.util.concurrent.ConcurrentHashMap
import kotlin.math.abs

/**
 * How a placed clipping looks (CLIP-03, XREF-05, XREF-06): its verses typeset in the
 * source Bible's type at the clipping's width, printed on the source Bible's paper, and cut out
 * with scissors like the margin clippings (ClipFade: uneven straight cuts, a soft shadow), with
 * no fade: every word of a scripture clipping is the point of it. Pasted text (PASTE-03) is
 * printed the same way, from its own stored layout and look instead of a Bible's.
 *
 * Layouts are typeset once per clipping, wording and width; bitmaps are drawn by the views that show them
 * (StudyView on the Bible, MarginView in sections), cached per zoom like margin clippings.
 */
class ClipArt(private val reader: Store, private val saves: SaveQueue, private val fonts: AndroidFonts) {
    class Look(val binding: BibleBinding, val source: Id?)

    private val looks = ConcurrentHashMap<Id, Look>()
    private val layouts = ConcurrentHashMap<Any, FrozenLayout>()
    private val measurer by lazy { PaintMeasurer(fonts) }

    fun look(book: Id): Look = looks.getOrPut(book) {
        val source = bookSource(book)
        // CLIP-11: a thrown-away Bible's clippings keep its text and look as standalone text.
        if (source == null) BibleShelf.ghost(reader, book)?.let { (src, b) -> return@getOrPut Look(b, src) }
        Look(BibleShelf.binding(reader, book) ?: BibleBinding(), source)
    }

    /** Draws the clippings of [book] as if it had [binding], for trying another look on it (CREATE-12). */
    fun pretend(book: Id, binding: BibleBinding) { looks[book] = Look(binding, look(book).source) }

    private fun bookSource(book: Id): Id? = reader.bags().asSequence().flatMap { reader.books(it.id) }.firstOrNull { it.id == book }?.textSource

    /** A pasted clipping's stored words: once finished, [layout] is drawn as it was frozen, never set again (ENG-16). */
    private class Pasted(val layout: FrozenLayout, val style: PasteStyle, val text: Lazy<TypedText>) { val look = style.look() }
    private val pasted = ConcurrentHashMap<Id, Pasted>()

    private fun pasted(text: Id): Pasted? = pasted[text] ?: reader.pastedText(text)
        ?.let { Pasted(FrozenLayout.decode(it.layout), PasteStyle.decode(it.look), lazy { TypedText.decode(it.content) }) }?.also { pasted[text] = it }

    /** Hands over pasted text just placed, so it draws before it is saved. */
    fun keep(text: Id, words: TypedText, layout: FrozenLayout, style: PasteStyle) { pasted[text] = Pasted(layout, style, lazyOf(words)) }

    private val printed = ConcurrentHashMap<Id, FrozenLayout>()

    /**
     * [c] finished (CLIP-14): its words never move again. A scripture clipping's lines are kept as
     * they stand now, before the edit that shows them; pasted text has its own already.
     */
    fun finished(c: ScriptureClip): ScriptureClip {
        val done = c.copy(unfinished = false)
        if (c.pasted != null) return done
        val l = layout(c) ?: return done
        val row = PrintedClip(Id.new(), c.book, l.encode())
        printed[row.id] = l
        saves.submit(PendingWrite("printed clipping") { it.insertPrintedClip(row) })
        return done.copy(printed = row.id)
    }

    /** What pasted clipping [c] says and how it is set, to change it before it is finished (PASTE-02). */
    fun words(c: ScriptureClip): Pair<TypedText, PasteStyle>? = c.pasted?.let(::pasted)?.let { it.text.value to it.style }

    /** The source line under a pasted clipping (PASTE-01), empty when it has none. */
    fun sourceLine(c: ScriptureClip): String = c.pasted?.let(::pasted)?.style?.source.orEmpty()

    /** Sets pasted text for its preview and for placing (safe on any thread). */
    fun typesetPaste(text: TypedText, style: PasteStyle): FrozenLayout = PasteTypesetter(PaintMeasurer(fonts)).typeset(text, style)

    /** The paper and colours [c] is printed with: its own when pasted, else its Bible's. */
    fun binding(c: ScriptureClip): BibleBinding = c.pasted?.let { pasted(it)?.look ?: PasteStyle().look() } ?: look(c.sourceBook).binding

    /**
     * The clipping's text at [widthMm] (null when its Bible's text is gone). Pasted text keeps its
     * stored layout; only while it is unfinished, at a width it was not stored at, is it set again.
     */
    fun layout(c: ScriptureClip, widthMm: Double = c.widthMm): FrozenLayout? {
        c.pasted?.let { id ->
            val p = pasted(id) ?: return null
            return if (!c.unfinished || abs(p.layout.widthMm - widthMm) < 0.01) p.layout else typesetPaste(p.text.value, p.style.copy(widthMm = widthMm))
        }
        // Finished: the lines kept then, whatever this version would make of them (ENG-01).
        c.printed?.let { id -> (printed[id] ?: reader.printedClip(id)?.let { FrozenLayout.decode(it.layout) }?.also { printed[id] = it })?.let { return it } }
        val key = Triple(c.id, c.words, widthMm)
        layouts[key]?.let { return it }
        // One at a time: neighbouring tiles all want the same clipping, and the measurer is shared.
        return synchronized(layouts) { layouts[key] ?: typeset(c.sourceBook, c.bookCode, c.fromChapter, c.fromVerse, c.toChapter, c.toVerse, widthMm)?.also { layouts[key] = it } }
    }

    /** Typesets verses for a clipping or its preview (safe off the main thread). */
    fun typeset(book: Id, code: String, fc: Int, fv: Int, tc: Int, tv: Int, widthMm: Double): FrozenLayout? {
        val look = look(book)
        val source = look.source ?: return null
        val b = ClipText.binding(look.binding, widthMm)
        val chs = ClipText.chapters(fc, fv, tc, tv) { ch -> BibleImport.chapterItems(reader, source, code, ch)?.let(ScriptureItem::parseChapter) }
        if (chs.isEmpty()) return null
        return BibleTypesetter(b, measurer, fontHashes = BundledFonts.identities(b.bodyFamily, b.headingFamily)).typeset(chs)
    }

    /**
     * The clipping as a scrap bitmap at [k] px/mm: [ClipFade.PAD_MM] of shadow room on every side.
     * [ink] is the clipping's own handwriting (CLIP-05, CLIP-07), drawn with [renderer] in the
     * fixed tile order: tints beneath the print, pen and pencil on top (ADR 0017).
     */
    fun render(
        layout: FrozenLayout, look: BibleBinding, k0: Float, behindArgb: Int,
        ink: List<Pair<InkPortion, BrushStyle>> = emptyList(),
        renderer: TileRenderer? = null, cut: ObjectLook = PLAIN, reference: String? = null,
    ): Bitmap {
        val f = Clipping.Fragment(0, (layout.lines.size - 1).coerceAtLeast(0), 0.0, 0.0, layout.widthMm, layout.heightMm)
        val pad = padOf(cut)
        val k = minOf(k0, sharpest(layout, cut))
        val w = ((f.width + 2 * pad) * k).toInt().coerceIn(1, 4096); val h = ((f.height + 2 * pad) * k).toInt().coerceIn(1, 4096)
        val bmp = Bitmap.createBitmap(w, h, Bitmap.Config.ARGB_8888)
        drawScrap(Canvas(bmp), layout, look, k, behindArgb, ink, renderer, cut, reference = reference)
        return bmp
    }

    /** The most pixels per millimetre one whole bitmap of [layout] can have; a long paste needs [renderBand] beyond it. */
    fun sharpest(layout: FrozenLayout, cut: ObjectLook = PLAIN): Float = (4096 / (maxOf(layout.widthMm, layout.heightMm) + 2 * padOf(cut))).toFloat()

    /** Room round a clipping's text on every side: its shadow, and its frame when it has one (OBJECT-19). */
    fun padOf(cut: ObjectLook): Double = ClipFade.PAD_MM + when (cut.frame) {
        FrameStyle.NONE -> cut.borderMm
        FrameStyle.POLAROID -> cut.frameMm * ObjectLook.POLAROID_FOOT
        else -> cut.frameMm
    }

    /**
     * The scrap between [topMm] and [bottomMm] (from its padded top) at the full [k], for the part
     * of a clipping too long for one sharp bitmap (PASTE-04). Safe off the main thread.
     */
    fun renderBand(
        layout: FrozenLayout, look: BibleBinding, k: Float, behindArgb: Int, topMm: Double, bottomMm: Double,
        ink: List<Pair<InkPortion, BrushStyle>>, renderer: TileRenderer, cut: ObjectLook = PLAIN,
        reference: String? = null,
    ): Bitmap {
        val w = ((layout.widthMm + 2 * padOf(cut)) * k).toInt().coerceIn(1, 4096); val h = ((bottomMm - topMm) * k).toInt().coerceIn(1, 4096)
        return Bitmap.createBitmap(w, h, Bitmap.Config.ARGB_8888).also { b ->
            val c = Canvas(b); c.translate(0f, -(topMm * k).toFloat())
            drawScrap(c, layout, look, k, behindArgb, ink, renderer, cut, reference = reference)
        }
    }

    /**
     * The clipping's scrap on [c] in canvas pixels at [k] per millimetre, its padded top-left
     * ([padOf] of shadow and frame room) at the origin: the screen's bitmaps and export
     * (EXPORT-01) draw it the same way. [cut] is its shape, edge and frame (OBJECT-17).
     */
    fun drawScrap(
        c: Canvas, layout: FrozenLayout, look: BibleBinding, k: Float, behindArgb: Int,
        ink: List<Pair<InkPortion, BrushStyle>> = emptyList(),
        renderer: TileRenderer? = null, cut: ObjectLook = PLAIN,
        /** How far it stands off the paper; what tape holds lies flatter. */
        lift: Float = 1f,
        /** Scripture's reference, printed small under its last verse (CLIP-13); null for pasted text. */
        reference: String? = null,
    ) {
        val clip = Rect()
        val f = Clipping.Fragment(0, (layout.lines.size - 1).coerceAtLeast(0), 0.0, 0.0, layout.widthMm, layout.heightMm)
        val pad = padOf(cut)
        val size = MmSize(layout.widthMm, layout.heightMm)
        // What is printed on its paper leaves its cut alone.
        val plain = cut.copy(paperArgb = PLAIN.paperArgb, texture = 0f, crinkled = false, ruling = PLAIN.ruling, rulingMm = PLAIN.rulingMm, pattern = PLAIN.pattern, patternArgb = PLAIN.patternArgb, patternMm = PLAIN.patternMm, seed = 0) == PLAIN
        val framed = cut.frame != FrameStyle.NONE && cut.frameMm > 0
        // A plain scrap keeps its uneven scissor cut; a chosen shape, edge or frame is drawn as chosen, in millimetres.
        val shape = if (plain) null else ObjectShape.outline(size, cut) ?: Outline.rect(size.width, size.height)
        val outline = shape?.toPath()
        val dark = BibleBinding.dark(look.paperArgb)
        if (outline == null) ClipFade.drawShadow(c, f, k, behindArgb, lift)
        c.save()
        if (outline == null) c.clipPath(ClipFade.scrapPath(f, k))
        c.translate((pad * k).toFloat(), (pad * k).toFloat())
        c.scale(k, k)
        if (outline != null) {
            CutArt.drawShadow(c, outline, k.toDouble(), BibleBinding.dark(behindArgb), lift, 1f, 0f)
            c.save(); c.clipPath(outline)
        }
        val colours = TextColours(look.bodyArgb, look.verseNumberArgb, look.headingArgb, look.christArgb, look.chapterNumberArgb)
        val art = BibleArt(PrintedText(layout, fonts, colours), look.paperArgb, look.paperTexture)
        var region = MmRect(-pad, -pad, f.width + pad, f.height + pad)
        // A scrap metres long is drawn only where [c] shows it.
        if (f.height > TALL_MM && c.getClipBounds(clip)) region = MmRect(region.minX, maxOf(region.minY, clip.top - 2.0), region.maxX, maxOf(clip.top - 1.0, minOf(region.maxY, clip.bottom + 2.0)))
        val window = if (framed) ObjectShape.window(size, cut).toPath() else null
        val paper = { drawPaper(c, art, cut, window, MmRect(-pad, -pad, f.width + pad, f.height + pad), region, k.toDouble(), dark) }
        // OBJECT-18: only the paper is torn, never the words on it.
        if (outline == null) paper() else TornEdge.draw(c, outline, size, cut, k.toDouble(), look.paperArgb, paper)
        val (tints, inks) = if (renderer == null) emptyList<Pair<InkPortion, BrushStyle>>() to emptyList() else written(ink, look).partition { it.second.isTint }
        if (tints.isNotEmpty()) renderer!!.draw(c, region, k.toDouble(), TileContent(null, tints, paperArgb = look.paperArgb))
        c.save(); window?.let(c::clipPath)
        art.drawPrinted(c, region, k.toDouble()); reference?.let { drawReference(c, layout, look, it, plain) }
        c.restore()
        if (window != null && k > 2) CutArt.drawOpening(c, cut, window, k.toDouble())
        // Ink on the frame is the clipping's own, like a caption under a photo (OBJECT-19).
        if (inks.isNotEmpty()) renderer!!.draw(c, region, k.toDouble(), TileContent(null, inks))
        if (outline != null) { c.restore(); if (cut.edge != CutEdge.TORN) CutArt.drawCut(c, outline, k.toDouble()) }
        c.restore()
        if (outline == null) ClipFade.drawEdge(c, f, k, look.paperArgb)
    }

    /** A clipping's own [ink] as it shows on the paper of [look] (CREATE-14). */
    private fun written(ink: List<Pair<InkPortion, BrushStyle>>, look: BibleBinding) = look.ink.let { on -> ink.map { (p, s) -> p to on.of(s) } }

    /** The paper of a clipping, [whole] with its padding, and its frame round [window], for the part in [region]. */
    private fun drawPaper(c: Canvas, art: BibleArt, cut: ObjectLook, window: Path?, whole: MmRect, region: MmRect, k: Double, dark: Boolean) {
        c.save()
        if (window != null) { c.drawColor(cut.frameArgb or 0xFF000000.toInt()); c.clipPath(window) }
        art.drawPaper(c, region, k)
        // A scrap lifted off paper like its own catches a little more light, so it reads as a
        // separate piece even on the page it was cut from (CI screenshot 2026-12-21: dark on dark).
        c.drawColor(if (dark) 0x14FFFFFF else 0x0AFFFFFF)
        // Printed on one of the bag's papers: its pattern, ruling and fibres lie under the words (PASTE-01).
        SheetArt.draw(c, cut, whole, region, k) { _, _ -> null }
        c.restore()
        Crinkle.draw(c, cut.copy(paperArgb = art.paperArgb), whole, region, k)
    }

    /**
     * Draws placed clipping [clip] with its top-left at canvas pixel ([x], [y]) at [k] px/mm,
     * turned and scaled as it lies, with its own [ink] and its tape (export draws every clipping,
     * Bible, margin or notebook, this one way). Typesets it if needed.
     */
    fun drawPlaced(
        c: Canvas, clip: ScriptureClip, x: Float, y: Float, k: Float, behindArgb: Int,
        ink: List<Pair<InkPortion, BrushStyle>> = emptyList(),
        renderer: TileRenderer? = null,
        /** Held down by tape: it lies flatter (OBJECT-11). */
        held: Boolean = false,
    ) {
        val l = layout(clip) ?: return
        val pad = (padOf(clip.look) * k).toFloat()
        c.save()
        c.translate(x, y)
        if (clip.rotDeg != 0f) c.rotate(clip.rotDeg)
        if (clip.scale != 1f) c.scale(clip.scale, clip.scale)
        c.save(); c.translate(-pad, -pad)
        drawScrap(c, l, binding(clip), k, behindArgb, ink, renderer, clip.look, lift = if (held) CutArt.HELD_LIFT else 1f, reference = referenceLine(clip))
        c.restore()
        if (clip.taped) ClipPainter.drawTape(c, (l.widthMm * k).toFloat(), k)
        c.restore()
    }

    /**
     * The reference in the strip kept for it under the text (CLIP-13), in millimetres: at the right,
     * like the source under a quotation, or in the middle of a clipping cut to a shape, whose
     * corners may be gone. A long one shrinks to fit.
     */
    private fun drawReference(c: Canvas, layout: FrozenLayout, look: BibleBinding, text: String, plain: Boolean) {
        val p = Paint(Paint.ANTI_ALIAS_FLAG or Paint.SUBPIXEL_TEXT_FLAG or Paint.LINEAR_TEXT_FLAG)
        p.typeface = fonts.typeface(FontRef(look.bodyFamily))
        p.color = look.verseNumberArgb
        // Set at the size text is measured at everywhere, then scaled: tiny sizes round their advances.
        p.textSize = PaintMeasurer.REF_SIZE
        val room = (layout.widthMm - 2 * ClipText.PAD_MM).toFloat()
        val w = p.measureText(text)
        val s = minOf((ClipText.REFERENCE_SIZE_MM / PaintMeasurer.REF_SIZE).toFloat(), room / w)
        c.save()
        c.translate((ClipText.PAD_MM + if (plain) room - w * s else (room - w * s) / 2).toFloat(), (layout.heightMm - ClipText.PAD_MM - 0.4).toFloat())
        c.scale(s, s)
        c.drawText(text, 0f, 0f, p)
        c.restore()
    }

    private val bookNames = ConcurrentHashMap<Id, Map<String, String>>()

    /** What [c] prints under its text: "Romans 8:28-30" with its own Bible's book name, or null for pasted text. */
    fun referenceLine(c: ScriptureClip): String? {
        if (c.pasted != null) return null
        val source = look(c.sourceBook).source ?: return c.reference(c.bookCode)
        return c.reference(bookNames.getOrPut(source) { BibleImport.books(reader, source).toMap() }[c.bookCode] ?: c.bookCode)
    }

    /** Forgets a Bible's look (after a cover or colour change). */
    fun forget(book: Id) { looks.remove(book) }

    private companion object {
        val PLAIN = ObjectLook()
        /** Taller than this, only the part of a clipping on the canvas is drawn. */
        const val TALL_MM = 300.0
    }
}
