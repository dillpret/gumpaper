package app.gumpaper.app.create

import android.content.Context
import android.graphics.Bitmap
import android.graphics.BlendMode
import android.graphics.BlurMaskFilter
import android.graphics.Canvas
import android.graphics.Paint
import android.graphics.Path
import android.graphics.RectF
import android.text.Layout
import android.text.StaticLayout
import android.text.TextPaint
import app.gumpaper.app.bible.MarginSheet
import app.gumpaper.app.bible.textColours
import app.gumpaper.app.clip.ClipFade
import app.gumpaper.app.graph.AppGraph
import app.gumpaper.app.surface.CoverPeek
import app.gumpaper.app.surface.StillScene
import app.gumpaper.app.ui.Ui
import app.gumpaper.core.MmRect
import app.gumpaper.core.model.Book
import app.gumpaper.ink.text.PaintMeasurer
import app.gumpaper.ink.text.PaperTexture
import app.gumpaper.ink.text.PrintedText
import app.gumpaper.store.BibleImport
import app.gumpaper.store.SamplePassages
import app.gumpaper.text.ScriptureItem
import app.gumpaper.text.layout.BibleBinding
import app.gumpaper.text.layout.BibleTypesetter
import app.gumpaper.text.layout.BundledFonts
import app.gumpaper.text.layout.Clipping
import app.gumpaper.text.layout.FrozenLayout
import app.gumpaper.text.layout.Markers
import app.gumpaper.text.layout.SampleNotes
import java.util.Random
import kotlin.math.max
import kotlin.math.min

/**
 * The Bible workshop's sample (CREATE-04) and how it is drawn. Owner, 2026-12-19: show following
 * chapters of one book (Psalms 23 and 24) as well as a Gospel passage, the magic margin at the
 * width it really takes beside the Bible with sample notes whose clippings are one word, one line
 * and a whole block, and markers that show what they stand for when pressed. Dillon, 2026-12-30:
 * one page at a time, as the reader turns them.
 *
 * Lengths are millimetres from the page's top left corner; the margin has its own from its corner.
 */
class SampleArt(private val context: Context, private val graph: AppGraph, private val draft: Book) {
    class SampleBook(val id: String, val name: String, val chapters: List<BibleTypesetter.Chapter>)

    /** One page to turn to: a book as one scroll, or one chapter with chapter pages. */
    class Sheet(val layout: FrozenLayout, val book: SampleBook, val name: String)

    /** A sample note: what it marks, and its clipping. */
    class Note(val pick: SampleNotes.Pick, val fragments: List<Clipping.Fragment>)

    /** What a pressed marker stands for, and where it was pressed on its page. */
    class Slip(val xMm: Float, val yMm: Float, val title: String, val body: String)

    @Volatile var books: List<SampleBook> = emptyList()
        private set
    var sheets: List<Sheet> = emptyList()
        private set
    var notes: List<Note> = emptyList()
        private set

    private val clips = HashMap<String, Bitmap>()
    private val fill = Paint(Paint.ANTI_ALIAS_FLAG)
    private val line = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.STROKE; strokeCap = Paint.Cap.ROUND; strokeJoin = Paint.Join.ROUND }
    private val tint = Paint(Paint.ANTI_ALIAS_FLAG)
    // Linear text: it is drawn at a size of a few millimetres on a scaled canvas, where hinting spaces letters badly.
    private val label = Paint(Paint.ANTI_ALIAS_FLAG or Paint.LINEAR_TEXT_FLAG or Paint.SUBPIXEL_TEXT_FLAG).apply { typeface = Ui.font(context) }
    private val r = RectF()

    // ---- Typesetting (worker thread) ----

    private fun loadBooks(): List<SampleBook> {
        val source = draft.textSource ?: return emptyList()
        return SamplePassages.of(graph.reader, source).map { p ->
            SampleBook(p.book, p.name, p.chapters.mapNotNull { ch ->
                val items = ScriptureItem.parseChapter(BibleImport.chapterItems(graph.reader, source, p.book, ch.number) ?: return@mapNotNull null)
                val cut = items.indexOfFirst { it is ScriptureItem.Verse && it.verse > ch.toVerse }
                BibleTypesetter.Chapter(ch.number, if (cut < 0) items else items.take(cut))
            })
        }
    }

    /** Typesets the sample with [b]. Safe off the main thread; nothing is changed until [use]. */
    fun typeset(b: BibleBinding): Pair<List<Sheet>, List<Note>> {
        if (books.isEmpty()) books = loadBooks()
        val measurer = PaintMeasurer(graph.fonts)
        val setter = { chs: List<BibleTypesetter.Chapter> -> BibleTypesetter(b.copy(bottomMm = 6.0), measurer, fontHashes = BundledFonts.identities(b.bodyFamily, b.headingFamily)).typeset(chs) }
        val out = ArrayList<Sheet>()
        for (book in books) {
            if (b.chapterPages) book.chapters.forEach { ch -> out += Sheet(setter(listOf(ch)), book, "${book.name} ${ch.number}") }
            else out += Sheet(setter(book.chapters), book, book.name + " " + book.chapters.joinToString("–") { it.number.toString() })
        }
        return out to SampleNotes.pick(out.map { it.layout to it.book.id }).map { Note(it, Clipping.plan(out[it.sheet].layout, listOf(it.box))) }
    }

    fun use(result: Pair<List<Sheet>, List<Note>>) { sheets = result.first; notes = result.second; clips.clear() }

    // ---- Beside the magic margin ----

    /** The left and right of the printed text, as the reader's starting zoom measures it. */
    private fun textSpan(): Pair<Double, Double> {
        val rs = sheets.firstOrNull()?.layout?.runs?.asSequence()?.take(400)
        val a = rs?.minOfOrNull { it.x } ?: 0.0
        val b = rs?.maxOfOrNull { it.x + it.width } ?: 120.0
        return a to b
    }

    /** Actual size on this screen, in pixels per millimetre. */
    val actualPxPerMm: Float get() = context.resources.displayMetrics.xdpi / 25.4f
    private val screenW: Float get() = context.resources.displayMetrics.widthPixels.toFloat()

    /**
     * The zoom the reader starts at beside a magic margin taking [share] of the screen (as
     * StudyView.fitZoom): the text column with a little paper either side fills the Bible's part of
     * the screen, never more than 1.25 times actual size.
     */
    fun studyZoom(b: BibleBinding, share: Double): Float {
        val (a, c) = textSpan()
        val panel = (screenW * (1 - share)).toFloat() - Ui.dp(context, 18f)
        val fit = (panel / (c - a + 8.0)).toFloat().coerceAtMost(actualPxPerMm * 1.25f)
        return max(fit, panel / b.pageWidthMm.toFloat())
    }

    /** The magic margin's width at [share], in millimetres at the reader's zoom [z]. */
    fun marginMm(share: Double, z: Float): Float = (screenW * share).toFloat() / z

    // ---- Drawing ----

    private fun colours(b: BibleBinding) = b.textColours()

    // The print and the margin beside it, kept as drawn: scrolling the sample, writing on it and
    // pulling the margin's edge then only move them, instead of setting every word again.
    private val pageShown = StillScene("sample page", picture = false)
    private val marginShown = StillScene("sample margin", picture = false)

    /** Draws page [i] with its top left corner at ([x], [y]) of [c], at [s] pixels per millimetre. */
    fun showPage(c: Canvas, b: BibleBinding, i: Int, x: Float, y: Float, s: Float) {
        val sheet = sheets.getOrNull(i) ?: return
        val pad = 4f * s
        c.save(); c.translate(x - pad, y - pad)
        val w = b.pageWidthMm.toFloat() * s + 2 * pad; val h = sheet.layout.heightMm.toFloat() * s + 2 * pad
        pageShown.draw(c, w.toInt() + 1, h.toInt() + 1, listOf(b, s, System.identityHashCode(sheet))) { it.translate(pad, pad); it.scale(s, s); drawPage(it, b, i) }
        c.restore()
    }

    /** Draws the magic margin beside page [i] with its top left corner at ([x], [y]) of [c], as [drawMargin]. */
    fun showMargin(c: Canvas, b: BibleBinding, i: Int, x: Float, y: Float, widthMm: Float, s: Float) {
        val sheet = sheets.getOrNull(i) ?: return
        val pad = s; val heightMm = sheet.layout.heightMm.toFloat()
        c.save(); c.translate(x - pad, y - pad)
        marginShown.draw(c, ((widthMm + 2) * s).toInt() + 1, ((heightMm + 2) * s).toInt() + 1, listOf(b, s, widthMm, System.identityHashCode(sheet))) { it.translate(pad, pad); it.scale(s, s); drawMargin(it, b, i, widthMm, heightMm, s) }
        c.restore()
    }

    /** Draws page [i] on [c], which is in millimetres. */
    private fun drawPage(c: Canvas, b: BibleBinding, i: Int) {
        val l = sheets[i].layout
        val w = b.pageWidthMm.toFloat(); val h = l.heightMm.toFloat()
        // The cover peeks out behind the page and the page block's edge shows down its side (CREATE-08).
        BindSample.openBook(c, w, h, b.coverArgb, b.coverMaterial, CoverPeek.edge(b.pageEdges, b.edgeArgb))
        fill.color = b.paperArgb
        c.drawRect(0f, 0f, w, h, fill)
        PaperTexture.paint(b.paperTexture)?.let { c.drawRect(0f, 0f, w, h, it) }
        marks(c, b, i, under = true)
        PrintedText(l, graph.fonts, colours(b)).draw(c, MmRect(0.0, 0.0, l.widthMm, l.heightMm))
        marks(c, b, i, under = false)
    }

    /** Light writing ink on dark paper, dark on light (owner, 2026-12-18). */
    private fun penInk(paper: Int) = if (BibleBinding.dark(paper)) 0xFFF7F4EC.toInt() else 0xFF1F2A44.toInt()
    private fun pencilInk(paper: Int) = if (BibleBinding.dark(paper)) 0xFFC9CCD2.toInt() else 0xFF5A5A60.toInt()

    /** The sample notes' marks on sheet [sheet], in sheet millimetres: highlighter under the text, pencil and pen over it. */
    private fun marks(c: Canvas, b: BibleBinding, sheet: Int, under: Boolean) {
        for (n in notes) {
            if (n.pick.sheet != sheet) continue
            val bx = n.pick.box
            when (n.pick.kind) {
                SampleNotes.Kind.WORD -> if (under) {
                    // Tints go beneath the print (ADR 0017): multiply on light paper, screen on dark.
                    tint.color = 0xFFFFDA4A.toInt(); tint.alpha = if (b.night) 120 else 200
                    tint.blendMode = if (b.night) BlendMode.SCREEN else BlendMode.MULTIPLY
                    val h = bx.maxY - bx.minY
                    r.set((bx.minX - 0.4).toFloat(), (bx.minY + h * 0.12).toFloat(), (bx.maxX + 0.4).toFloat(), (bx.maxY - h * 0.05).toFloat())
                    c.drawRect(r, tint)
                }
                SampleNotes.Kind.LINE -> if (!under) {
                    line.color = pencilInk(b.paperArgb); line.strokeWidth = 0.32f
                    val y = (bx.maxY - (bx.maxY - bx.minY) * 0.12).toFloat()
                    val p = Path(); var x = bx.minX.toFloat(); p.moveTo(x, y)
                    var k = 0
                    while (x < bx.maxX) { x += 3f; p.lineTo(min(x, bx.maxX.toFloat()), y + if (k++ % 2 == 0) 0.18f else -0.12f) }
                    c.drawPath(p, line)
                }
                SampleNotes.Kind.BLOCK -> if (!under) {
                    line.color = penInk(b.paperArgb); line.strokeWidth = 0.4f
                    val x = (bx.minX - 2.6).toFloat()
                    val p = Path().apply { moveTo(x + 1.2f, bx.minY.toFloat() + 0.6f); lineTo(x, bx.minY.toFloat() + 1.2f); lineTo(x - 0.2f, bx.maxY.toFloat() - 1.2f); lineTo(x + 1.2f, bx.maxY.toFloat() - 0.5f) }
                    c.drawPath(p, line)
                }
            }
        }
    }

    /**
     * Draws the magic margin beside page [sheet] on [c], which is in margin millimetres ([widthMm] wide) at [s]
     * pixels per millimetre: its paper, then each sample note as a section with a ruled top, its
     * clipping as a scrap cut from the page with the marked words at full strength (ClipFade),
     * the reference, and a few lines of writing. Clippings are full size (MARGIN-06) and the
     * margin cuts off whatever is wider than it, as the real margin does.
     */
    private fun drawMargin(c: Canvas, b: BibleBinding, sheet: Int, widthMm: Float, heightMm: Float, s: Float) {
        c.save()
        c.clipRect(0f, 0f, widthMm, heightMm)
        MarginSheet(b.marginPaperArgb, b.marginTexture).draw(c, 0f, 0f, widthMm, heightMm, 0.0, 0.0, 1f)
        val night = BibleBinding.dark(b.marginPaperArgb)
        val ruleColour = if (night) 0x55C9D6F0 else 0x553B5B8C
        var y = 0f
        val l = sheets[sheet].layout
        for ((i, n) in notes.withIndex()) {
            if (n.pick.sheet != sheet) continue
            val top = max(y, n.pick.box.minY.toFloat() - 2f)
            line.color = ruleColour; line.strokeWidth = 0.2f
            c.drawLine(0f, top, widthMm, top, line)
            var fy = top + 2.5f
            for ((fi, f) in n.fragments.withIndex()) {
                val pad = ClipFade.PAD_MM.toFloat()
                clip(b, i, fi, n, f, l, s)?.let { bmp ->
                    r.set(1.5f - pad, fy - pad, 1.5f + f.width.toFloat() + pad, fy + f.height.toFloat() + pad)
                    c.drawBitmap(bmp, null, r, null)
                }
                fy += f.height.toFloat()
                Clipping.reference(l, f, sheets[sheet].book.name)?.let { ref ->
                    label.textSize = 2.3f; label.color = if (night) 0xAAC9D6F0.toInt() else 0x996B5B4A.toInt()
                    c.drawText(ref, 2.1f, fy + 2.8f, label)
                }
                fy += 4.2f
            }
            // The writing under the clipping, on the margin's ruling.
            val rows = n.pick.rows
            for (k in 0 until rows) ruling(c, b, widthMm, fy + 5.5f + k * 7f, ruleColour)
            line.color = penInk(b.marginPaperArgb); line.strokeWidth = 0.32f
            c.drawPath(scribble(i, rows, widthMm - 6f, fy + 5f), line)
            y = fy + rows * 7f + 3f
        }
        var ry = y + 7f
        while (ry < heightMm) { ruling(c, b, widthMm, ry, ruleColour); ry += 7f }
        c.restore()
        line.color = 0x30000000; line.strokeWidth = 0.15f
        c.drawRect(0f, 0f, widthMm, heightMm, line)
    }

    private fun ruling(c: Canvas, b: BibleBinding, widthMm: Float, y: Float, colour: Int) {
        when (b.marginRuling) {
            "lines" -> { line.color = colour; line.strokeWidth = 0.15f; c.drawLine(3f, y, widthMm - 3f, y, line) }
            "dots" -> { fill.color = colour; var x = 4f; while (x < widthMm - 3f) { c.drawCircle(x, y, 0.3f, fill); x += 5f } }
        }
    }

    /** The clipping as a scrap cut from the page (as MarginView.clip), cached at [s] pixels per millimetre. */
    private fun clip(b: BibleBinding, note: Int, fi: Int, n: Note, f: Clipping.Fragment, l: FrozenLayout, s: Float): Bitmap? {
        val res = s.coerceIn(2f, 24f)
        val key = "$note/$fi/${(res * 4).toInt()}"
        clips[key]?.let { return it }
        val pad = ClipFade.PAD_MM
        val k = min(res, (4096 / (max(f.width, f.height) + 2 * pad)).toFloat())
        val w = ((f.width + 2 * pad) * k).toInt().coerceIn(1, 4096); val h = ((f.height + 2 * pad) * k).toInt().coerceIn(1, 4096)
        val bmp = Bitmap.createBitmap(w, h, Bitmap.Config.ARGB_8888)
        val c = Canvas(bmp)
        ClipFade.drawShadow(c, f, k, b.marginPaperArgb)
        c.save()
        c.clipPath(ClipFade.scrapPath(f, k))
        c.translate((pad * k).toFloat(), (pad * k).toFloat())
        c.scale(k, k)
        c.translate(-f.minX.toFloat(), -f.top.toFloat())
        fill.color = b.paperArgb
        c.drawRect((f.minX - pad).toFloat(), (f.top - pad).toFloat(), (f.maxX + pad).toFloat(), (f.bottom + pad).toFloat(), fill)
        marks(c, b, n.pick.sheet, under = true)
        // The print fades in a layer of its own, so marks never fade (owner 2026-12-19).
        c.saveLayer((f.minX - pad).toFloat(), (f.top - pad).toFloat(), (f.maxX + pad).toFloat(), (f.bottom + pad).toFloat(), null)
        PrintedText(l, graph.fonts, colours(b)).draw(c, MmRect(f.minX - pad, f.top - pad, f.maxX + pad, f.bottom + pad))
        ClipFade.applyMarked(c, l, f, n.pick.runs)
        c.restore()
        marks(c, b, n.pick.sheet, under = false)
        c.restore()
        ClipFade.drawEdge(c, f, k, b.paperArgb)
        clips[key] = bmp
        return bmp
    }

    /** Forgets cached clippings when [now] prints them otherwise than [was]: the cover, page edges and ruling are none of theirs. */
    fun dropClips(was: BibleBinding, now: BibleBinding) { if (clipLook(was) != clipLook(now)) clips.clear() }

    private fun clipLook(b: BibleBinding) = listOf(b.paperArgb, b.marginPaperArgb, b.bodyArgb, b.verseNumberArgb, b.headingArgb, b.christArgb, b.chapterNumberArgb)

    /**
     * Stand-in handwriting: joined loops of varied height grouped into words, like cursive seen
     * from arm's length. Seeded per note so it never changes between frames.
     */
    private fun scribble(seed: Int, rows: Int, widthMm: Float, firstBase: Float): Path {
        val rnd = Random(seed * 7919L + 13)
        val p = Path()
        for (row in 0 until rows) {
            val base = firstBase + row * 7f
            // The last row of a note stops short, as writing does.
            val end = if (row == rows - 1) widthMm * (if (rows == 1 && seed == 0) 0.32f else 0.55f + rnd.nextFloat() * 0.3f) else widthMm - rnd.nextFloat() * 6f
            var x = 3f
            while (x < end) {
                val letters = 2 + rnd.nextInt(6)
                var t = 0.0
                val cw = 0.24; val step = 0.35
                p.moveTo(x, base)
                repeat(letters) {
                    val tall = rnd.nextFloat() < 0.22f
                    val rad = if (tall) 1.55 else 0.85 + rnd.nextFloat() * 0.15
                    val t0 = t
                    while (t < t0 + 2 * Math.PI) {
                        t += step
                        val px = x + cw * (t - 0.0) - rad * 0.55 * Math.sin(t) - (rad * (1 - Math.cos(t))) * 0.22
                        val py = base - rad * (1 - Math.cos(t))
                        p.lineTo(px.toFloat(), py.toFloat())
                    }
                }
                x += (cw * t).toFloat() + 1.8f + rnd.nextFloat() * 0.8f
            }
        }
        return p
    }

    // ---- Markers (footnotes and cross-reference letters) ----

    /** What the marker nearest point ([x], [y]) of page [i] stands for, or null when no marker is near. */
    fun markerAt(i: Int, x: Float, y: Float): Slip? {
        val sheet = sheets.getOrNull(i) ?: return null
        val run = Markers.at(sheet.layout, x.toDouble(), y.toDouble()) ?: return null
        val items = sheet.book.chapters.firstOrNull { it.number == run.chapter }?.items ?: return null
        val found = Markers.find(run, items) ?: return null
        val where = "${sheet.book.name} ${found.chapter}:${found.verse}"
        val footnote = found.footnote
        return if (footnote != null) Slip(x, y, "Footnote ${found.letter}, $where", footnote)
            else Slip(x, y, "Related verses ${found.letter}, $where", found.refs.joinToString("; ").ifEmpty { "None listed." })
    }

    private val slipText = TextPaint(Paint.ANTI_ALIAS_FLAG).apply { typeface = Ui.font(context); color = Ui.PAPER_INK }
    private val slipShadow = BlurMaskFilter(Ui.dp(context, 6f), BlurMaskFilter.Blur.NORMAL)

    /**
     * A small paper slip beside screen point ([px], [py]) with what a marker stands for, like a
     * note tucked into a reference Bible. Kept on screen inside [w] by [h].
     */
    fun drawSlip(c: Canvas, slip: Slip, px: Float, py: Float, w: Int, h: Int) {
        val maxW = Ui.dp(context, 300f).toInt()
        val pad = Ui.dp(context, 12f)
        slipText.textSize = Ui.dp(context, 13f); slipText.alpha = 160
        val title = StaticLayout.Builder.obtain(slip.title, 0, slip.title.length, slipText, maxW).build()
        slipText.textSize = Ui.dp(context, 15f); slipText.alpha = 255
        val body = StaticLayout.Builder.obtain(slip.body, 0, slip.body.length, TextPaint(slipText), maxW).setAlignment(Layout.Alignment.ALIGN_NORMAL).build()
        val sw = maxW + 2 * pad; val sh = title.height + body.height + pad * 2.6f
        val left = (px - sw / 2).coerceAtMost(w - sw - pad).coerceAtLeast(pad)
        val top = (py + Ui.dp(context, 18f)).let { if (it + sh > h - pad) py - Ui.dp(context, 18f) - sh else it }
        r.set(left, top, left + sw, top + sh)
        fill.color = 0x40000000; fill.maskFilter = slipShadow
        c.save(); c.translate(Ui.dp(context, 2f), Ui.dp(context, 4f)); c.drawRect(r, fill); c.restore()
        fill.maskFilter = null
        // Paper, slightly warm, whatever the theme: it is a slip of paper (UX-11).
        fill.color = 0xFFFBF6EA.toInt(); c.drawRect(r, fill)
        line.color = 0x336B4A2A; line.strokeWidth = Ui.dp(context, 1f); c.drawRect(r, line)
        c.save(); c.translate(left + pad, top + pad)
        slipText.textSize = Ui.dp(context, 13f); slipText.alpha = 160; title.draw(c)
        c.translate(0f, title.height + pad * 0.6f); body.draw(c)
        c.restore()
    }
}
