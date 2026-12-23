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
import app.gumpaper.app.AppGraph
import app.gumpaper.app.Ui
import app.gumpaper.app.study.ClipFade
import app.gumpaper.app.surface.StillScene
import app.gumpaper.core.MmRect
import app.gumpaper.core.model.Book
import app.gumpaper.ink.text.PaintMeasurer
import app.gumpaper.ink.text.PaperTexture
import app.gumpaper.ink.text.PrintedText
import app.gumpaper.ink.text.TextColours
import app.gumpaper.store.BibleImport
import app.gumpaper.text.ScriptureItem
import app.gumpaper.text.layout.BibleBinding
import app.gumpaper.text.layout.BibleTypesetter
import app.gumpaper.text.layout.BundledFonts
import app.gumpaper.text.layout.Clipping
import app.gumpaper.text.layout.ColorRole
import app.gumpaper.text.layout.FrozenLayout
import app.gumpaper.text.layout.Markers
import java.util.Random
import kotlin.math.max
import kotlin.math.min

/** The ink colours of a Bible's printed text. */
fun BibleBinding.textColours() = TextColours(bodyArgb, verseNumberArgb, headingArgb, christArgb, chapterNumberArgb)

/**
 * The binding workshop's sample (CREATE-04) and how it is drawn, shared by the sample beside the
 * options and the full-screen try-out. Owner, 2026-12-19: show following chapters of one book
 * (Psalms 23 and 24) as well as a Gospel passage, the magic margin at the width it really takes
 * beside the Bible with sample notes whose clippings are one word, one line and a whole block,
 * and markers that show what they stand for when pressed.
 *
 * Lengths are millimetres. "Spread" millimetres put the sample's sheets one under another with
 * the page's left edge at x = 0; the margin has its own millimetres from its top-left corner.
 */
class SampleArt(private val context: Context, private val graph: AppGraph, private val draft: Book) {
    class SampleBook(val id: String, val name: String, val chapters: List<BibleTypesetter.Chapter>)

    /** One sample sheet: a whole book as one scroll, or one chapter with chapter pages. */
    class Sheet(val layout: FrozenLayout, val book: Int, val caption: String)

    enum class Kind { WORD, LINE, BLOCK }

    /** A sample note: what it marks on [sheet], its clipping fragments and how much is written under it. */
    class Note(val sheet: Int, val kind: Kind, val box: Clipping.Box, val fragments: List<Clipping.Fragment>, val marked: Set<Int>, val rows: Int)

    /** What a pressed marker stands for, and where it was pressed (spread millimetres). */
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

    /** Psalms 23 and 24 and Matthew 5:1-12 when the text has them, else the first chapters there are. */
    private fun loadBooks(): List<SampleBook> {
        val source = draft.textSource ?: return emptyList()
        val all = runCatching { BibleImport.books(graph.reader, source) }.getOrDefault(emptyList())
        fun chapter(book: String, n: Int, maxVerse: Int = 999): BibleTypesetter.Chapter? {
            val json = BibleImport.chapterItems(graph.reader, source, book, n) ?: return null
            val items = ScriptureItem.parseChapter(json)
            val cut = items.indexOfFirst { it is ScriptureItem.Verse && it.verse > maxVerse }.let { if (it < 0) items.size else it }
            return BibleTypesetter.Chapter(n, items.take(cut))
        }
        val out = ArrayList<SampleBook>()
        all.firstOrNull { it.first == "PSA" }?.let { (id, name) ->
            val chs = listOfNotNull(chapter(id, 23), chapter(id, 24)).ifEmpty { listOfNotNull(chapter(id, 1), chapter(id, 2)) }
            if (chs.isNotEmpty()) out += SampleBook(id, name, chs)
        }
        all.firstOrNull { it.first == "MAT" }?.let { (id, name) ->
            (chapter(id, 5, 12) ?: chapter(id, 1, 12))?.let { out += SampleBook(id, name, listOf(it)) }
        }
        if (out.isEmpty()) all.firstOrNull()?.let { (id, name) ->
            val chs = listOfNotNull(chapter(id, 1, 12), chapter(id, 2, 8))
            if (chs.isNotEmpty()) out += SampleBook(id, name, chs)
        }
        return out
    }

    /** Typesets the sample with [b]. Safe off the main thread; nothing is changed until [use]. */
    fun typeset(b: BibleBinding): Pair<List<Sheet>, List<Note>> {
        if (books.isEmpty()) books = loadBooks()
        val measurer = PaintMeasurer(graph.fonts)
        val setter = { chs: List<BibleTypesetter.Chapter> -> BibleTypesetter(b.copy(bottomMm = 6.0), measurer, fontHashes = BundledFonts.identities(b.bodyFamily, b.headingFamily)).typeset(chs) }
        val out = ArrayList<Sheet>()
        for ((bi, book) in books.withIndex()) {
            if (b.chapterPages) book.chapters.forEach { ch -> out += Sheet(setter(listOf(ch)), bi, "${book.name} ${ch.number}") }
            else out += Sheet(setter(book.chapters), bi, book.name + " " + book.chapters.joinToString("–") { it.number.toString() })
        }
        return out to pickNotes(out)
    }

    fun use(result: Pair<List<Sheet>, List<Note>>) { sheets = result.first; notes = result.second; clips.clear() }

    /** Lines that hold scripture words (not headings). */
    private fun textLines(l: FrozenLayout): List<Int> = l.lines.indices.filter { li ->
        val ln = l.lines[li]
        (ln.firstRun until ln.firstRun + ln.runCount).count { val ru = l.runs[it]; ru.charLength > 0 && l.styles[ru.style].role.let { ro -> ro == ColorRole.BODY || ro == ColorRole.CHRIST } } >= 2
    }

    private fun words(l: FrozenLayout, li: Int) = l.lines[li].let { ln -> (ln.firstRun until ln.firstRun + ln.runCount).filter { l.runs[it].charLength > 0 } }

    /**
     * Three sample notes: one marks a single word (highlighter), one a whole line (pencil
     * underline) and one a block of lines (a pen bracket beside them), so the margin shows a
     * clipping of each size.
     */
    private fun pickNotes(sheets: List<Sheet>): List<Note> {
        if (sheets.isEmpty()) return emptyList()
        val out = ArrayList<Note>()
        fun note(sheet: Int, kind: Kind, runs: List<Int>, rows: Int) {
            val l = sheets[sheet].layout
            if (runs.isEmpty()) return
            val lines = l.lines.indices.filter { li -> val ln = l.lines[li]; runs.any { it >= ln.firstRun && it < ln.firstRun + ln.runCount } }
            val box = Clipping.Box(runs.minOf { l.runs[it].x }, l.lines[lines.first()].top, runs.maxOf { l.runs[it].x + l.runs[it].width }, l.lines[lines.last()].bottom)
            out += Note(sheet, kind, box, Clipping.plan(l, listOf(box)), runs.toSet(), rows)
        }
        val first = sheets[0].layout
        val firstLines = textLines(first)
        // One word: "shepherd" in Psalm 23 when it is there, else a long word near the top.
        val shepherd = first.runs.indices.firstOrNull { first.runs[it].charLength > 0 && first.runs[it].text.trim { c -> !c.isLetter() }.equals("shepherd", true) }
        val word = shepherd ?: firstLines.getOrNull(2)?.let { li -> words(first, li).maxByOrNull { first.runs[it].text.length } }
        if (word != null) note(0, Kind.WORD, listOf(word), 1)
        // A block: four lines further down the first sheet, so all three notes show together.
        val bstart = (firstLines.size * 0.3).toInt().coerceAtLeast(4).coerceAtMost(max(0, firstLines.size - 4))
        val block = firstLines.drop(bstart).take(4)
        if (block.isNotEmpty()) note(0, Kind.BLOCK, block.flatMap { words(first, it) }, 3)
        // One line: from Psalm 24 (its own page, or further down the scroll).
        val lineSheet = if (sheets.size >= 3 && sheets[1].book == sheets[0].book) 1 else 0
        val ll = textLines(sheets[lineSheet].layout)
        val lineAt = if (lineSheet == 0) (ll.size * 0.62).toInt().coerceAtLeast(bstart + 6) else (ll.size * 0.35).toInt()
        ll.getOrNull(lineAt)?.let { note(lineSheet, Kind.LINE, words(sheets[lineSheet].layout, it), 1) }
        return out
    }

    // ---- Layout of the spread ----

    /** Each sheet's top in spread millimetres, [gapMm] apart. */
    fun tops(gapMm: Float): List<Float> {
        var y = 0f
        return sheets.map { s -> val t = y; y += s.layout.heightMm.toFloat() + gapMm; t }
    }

    fun totalMm(gapMm: Float): Float = tops(gapMm).lastOrNull()?.let { it + sheets.last().layout.heightMm.toFloat() } ?: 60f

    /** The left and right of the printed text, as the reader's starting zoom measures it. */
    private fun textSpan(): Pair<Double, Double> {
        val rs = sheets.firstOrNull()?.layout?.runs?.asSequence()?.take(400)
        val a = rs?.minOfOrNull { it.x } ?: 0.0
        val b = rs?.maxOfOrNull { it.x + it.width } ?: 120.0
        return a to b
    }

    /** Actual size on this screen, in pixels per millimetre. */
    val actualPxPerMm: Float get() = context.resources.displayMetrics.xdpi / 25.4f
    val screenW: Float get() = context.resources.displayMetrics.widthPixels.toFloat()
    /** The satchel and its tools at the Bible's outer edge (Satchel's measured width). */
    val chromePx: Float get() = Ui.dp(context, 126f)
    val dividerPx: Float get() = Ui.dp(context, 18f)

    /** The Bible panel's width with the magic margin open at [share] of the screen. */
    fun panelPx(share: Double): Float = (screenW * (1 - share)).toFloat() - dividerPx

    /**
     * The zoom the reader starts at beside a magic margin taking [share] of the screen (as
     * StudyView.fitZoom): the text column with a little paper either side fills the part of the
     * panel clear of the satchel, never more than 1.25 times actual size.
     */
    fun studyZoom(b: BibleBinding, share: Double): Float {
        val (a, c) = textSpan()
        val panel = panelPx(share)
        val clear = panel - chromePx
        val fit = (clear / (c - a + 8.0)).toFloat().coerceAtMost(actualPxPerMm * 1.25f)
        return max(fit, panel / b.pageWidthMm.toFloat())
    }

    /** The page's left edge in the Bible panel at zoom [z], with the text centred clear of the satchel. */
    fun pageLeftPx(share: Double, z: Float): Float {
        val (a, c) = textSpan()
        val clear = panelPx(share) - chromePx
        return chromePx + clear / 2 - ((a + c) / 2).toFloat() * z
    }

    /** The magic margin's width at [share], in millimetres at the reader's zoom [z]. */
    fun marginMm(share: Double, z: Float): Float = (screenW * share).toFloat() / z

    // ---- Drawing ----

    fun colours(b: BibleBinding) = b.textColours()

    private fun edge(b: BibleBinding) = when (b.pageEdges) { "gilt" -> 0xFFC9A54A.toInt(); "coloured" -> b.edgeArgb; else -> 0xFFE7DFCF.toInt() }

    // The print and the margin beside it, kept as drawn: scrolling the sample, writing on it and
    // pulling the margin's edge then only move them, instead of setting every word again.
    private val sheetsShown = StillScene("sample sheets", picture = false)
    private val marginShown = StillScene("sample margin", picture = false)

    /** Draws the sheets with the page's top left corner at ([x], [y]) of [c], at [s] pixels per millimetre. */
    fun showSheets(c: Canvas, b: BibleBinding, x: Float, y: Float, s: Float, tops: List<Float>) {
        val pad = 4f * s
        val w = b.pageWidthMm.toFloat() * s + 2 * pad; val h = ((tops.lastOrNull() ?: 0f) + (sheets.lastOrNull()?.layout?.heightMm?.toFloat() ?: 0f)) * s + 2 * pad
        c.save(); c.translate(x - pad, y - pad)
        sheetsShown.draw(c, w.toInt() + 1, h.toInt() + 1, listOf(b, s, tops, System.identityHashCode(sheets))) { it.translate(pad, pad); it.scale(s, s); drawSheets(it, b, s, tops) }
        c.restore()
    }

    /** Draws the magic margin with its top left corner at ([x], [y]) of [c], as [drawMargin]. */
    fun showMargin(c: Canvas, b: BibleBinding, x: Float, y: Float, widthMm: Float, heightMm: Float, s: Float, tops: List<Float>) {
        val pad = s
        c.save(); c.translate(x - pad, y - pad)
        marginShown.draw(c, ((widthMm + 2) * s).toInt() + 1, ((heightMm + 2) * s).toInt() + 1, listOf(b, s, widthMm, heightMm, tops, System.identityHashCode(notes))) { it.translate(pad, pad); it.scale(s, s); drawMargin(it, b, widthMm, heightMm, tops, s) }
        c.restore()
    }

    /** Draws the sheets on [c], which is in spread millimetres at [s] pixels per millimetre. */
    fun drawSheets(c: Canvas, b: BibleBinding, s: Float, tops: List<Float>, cover: Boolean = true) {
        val pw = b.pageWidthMm.toFloat()
        val colours = colours(b)
        for ((i, sh) in sheets.withIndex()) {
            val y0 = tops[i]; val h = sh.layout.heightMm.toFloat()
            if (cover) {
                // The cover peeks out behind the page and the page block's edge shows down its side (CREATE-08).
                fill.color = b.coverArgb
                r.set(-1.5f, y0 - 1.5f, pw + 3f, y0 + h + 1.5f); c.drawRoundRect(r, 1.5f, 1.5f, fill)
                BindSample.grain(c, b.coverMaterial, r)
                fill.color = edge(b)
                r.set(pw - 0.2f, y0 - 0.5f, pw + 1.6f, y0 + h + 0.5f); c.drawRect(r, fill)
                line.color = 0x22000000; line.strokeWidth = 0.12f
                var ly = y0; while (ly < y0 + h) { c.drawLine(pw, ly, pw + 1.6f, ly + 0.4f, line); ly += 0.7f }
            }
            fill.color = b.paperArgb
            c.drawRect(0f, y0, pw, y0 + h, fill)
            c.save(); c.scale(1f / s, 1f / s)
            PaperTexture.paint(b.paperTexture, s, 0f, y0 * s)?.let { c.drawRect(0f, y0 * s, pw * s, (y0 + h) * s, it) }
            c.restore()
            c.save(); c.translate(0f, y0)
            marks(c, b, i, under = true)
            PrintedText(sh.layout, graph.fonts, colours).draw(c, MmRect(0.0, 0.0, sh.layout.widthMm, sh.layout.heightMm))
            marks(c, b, i, under = false)
            c.restore()
        }
    }

    /** Light writing ink on dark paper, dark on light (owner, 2026-12-18). */
    private fun penInk(paper: Int) = if (BibleBinding.dark(paper)) 0xFFF7F4EC.toInt() else 0xFF1F2A44.toInt()
    private fun pencilInk(paper: Int) = if (BibleBinding.dark(paper)) 0xFFC9CCD2.toInt() else 0xFF5A5A60.toInt()

    /** The sample notes' marks on sheet [sheet], in sheet millimetres: highlighter under the text, pencil and pen over it. */
    private fun marks(c: Canvas, b: BibleBinding, sheet: Int, under: Boolean) {
        for (n in notes) {
            if (n.sheet != sheet) continue
            val bx = n.box
            when (n.kind) {
                Kind.WORD -> if (under) {
                    // Tints go beneath the print (ADR 0017): multiply on light paper, screen on dark.
                    tint.color = 0xFFFFDA4A.toInt(); tint.alpha = if (b.night) 120 else 200
                    tint.blendMode = if (b.night) BlendMode.SCREEN else BlendMode.MULTIPLY
                    val h = bx.maxY - bx.minY
                    r.set((bx.minX - 0.4).toFloat(), (bx.minY + h * 0.12).toFloat(), (bx.maxX + 0.4).toFloat(), (bx.maxY - h * 0.05).toFloat())
                    c.drawRect(r, tint)
                }
                Kind.LINE -> if (!under) {
                    line.color = pencilInk(b.paperArgb); line.strokeWidth = 0.32f
                    val y = (bx.maxY - (bx.maxY - bx.minY) * 0.12).toFloat()
                    val p = Path(); var x = bx.minX.toFloat(); p.moveTo(x, y)
                    var k = 0
                    while (x < bx.maxX) { x += 3f; p.lineTo(min(x, bx.maxX.toFloat()), y + if (k++ % 2 == 0) 0.18f else -0.12f) }
                    c.drawPath(p, line)
                }
                Kind.BLOCK -> if (!under) {
                    line.color = penInk(b.paperArgb); line.strokeWidth = 0.4f
                    val x = (bx.minX - 2.6).toFloat()
                    val p = Path().apply { moveTo(x + 1.2f, bx.minY.toFloat() + 0.6f); lineTo(x, bx.minY.toFloat() + 1.2f); lineTo(x - 0.2f, bx.maxY.toFloat() - 1.2f); lineTo(x + 1.2f, bx.maxY.toFloat() - 0.5f) }
                    c.drawPath(p, line)
                }
            }
        }
    }

    /**
     * Draws the magic margin on [c], which is in margin millimetres ([widthMm] wide) at [s]
     * pixels per millimetre: its paper, then each sample note as a section with a ruled top, its
     * clipping as a scrap cut from the page with the marked words at full strength (ClipFade),
     * the reference, and a few lines of writing. Clippings are full size (MARGIN-06) and the
     * margin cuts off whatever is wider than it, as the real margin does.
     */
    fun drawMargin(c: Canvas, b: BibleBinding, widthMm: Float, heightMm: Float, tops: List<Float>, s: Float) {
        c.save()
        c.clipRect(0f, 0f, widthMm, heightMm)
        fill.color = b.marginPaperArgb
        c.drawRect(0f, 0f, widthMm, heightMm, fill)
        val night = BibleBinding.dark(b.marginPaperArgb)
        val ruleColour = if (night) 0x55C9D6F0 else 0x553B5B8C
        var y = 0f
        for ((i, n) in notes.withIndex()) {
            val top = max(y, tops.getOrElse(n.sheet) { 0f } + n.box.minY.toFloat() - 2f)
            line.color = ruleColour; line.strokeWidth = 0.2f
            c.drawLine(0f, top, widthMm, top, line)
            var fy = top + 2.5f
            val l = sheets.getOrNull(n.sheet)?.layout ?: continue
            val name = books.getOrNull(sheets[n.sheet].book)?.name ?: ""
            for ((fi, f) in n.fragments.withIndex()) {
                val pad = ClipFade.PAD_MM.toFloat()
                clip(b, i, fi, n, f, l, s)?.let { bmp ->
                    r.set(1.5f - pad, fy - pad, 1.5f + f.width.toFloat() + pad, fy + f.height.toFloat() + pad)
                    c.drawBitmap(bmp, null, r, null)
                }
                fy += f.height.toFloat()
                Clipping.reference(l, f, name)?.let { ref ->
                    label.textSize = 2.3f; label.color = if (night) 0xAAC9D6F0.toInt() else 0x996B5B4A.toInt()
                    c.drawText(ref, 2.1f, fy + 2.8f, label)
                }
                fy += 4.2f
            }
            // The writing under the clipping, on the margin's ruling.
            val rows = n.rows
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
        marks(c, b, n.sheet, under = true)
        // The print fades in a layer of its own, so marks never fade (owner 2026-12-19).
        c.saveLayer((f.minX - pad).toFloat(), (f.top - pad).toFloat(), (f.maxX + pad).toFloat(), (f.bottom + pad).toFloat(), null)
        PrintedText(l, graph.fonts, colours(b)).draw(c, MmRect(f.minX - pad, f.top - pad, f.maxX + pad, f.bottom + pad))
        ClipFade.applyMarked(c, l, f, n.marked)
        c.restore()
        marks(c, b, n.sheet, under = false)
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

    /** What the marker nearest spread point ([x], [y]) stands for, or null when no marker is near. */
    fun markerAt(x: Float, y: Float, tops: List<Float>): Slip? {
        for ((i, sh) in sheets.withIndex()) {
            val t = tops.getOrNull(i) ?: continue
            if (y < t - 3f || y > t + sh.layout.heightMm + 3f) continue
            val run = Markers.at(sh.layout, x.toDouble(), (y - t).toDouble()) ?: continue
            val book = books.getOrNull(sh.book) ?: continue
            val items = book.chapters.firstOrNull { it.number == run.chapter }?.items ?: continue
            val found = Markers.find(run, items) ?: continue
            val where = "${book.name} ${found.chapter}:${found.verse}"
            val footnote = found.footnote
            return if (footnote != null) Slip(x, y, "Footnote ${found.letter}, $where", footnote)
                else Slip(x, y, "Related verses ${found.letter}, $where", found.refs.joinToString("; ").ifEmpty { "None listed." })
        }
        return null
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
