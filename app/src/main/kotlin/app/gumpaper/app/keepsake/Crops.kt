package app.gumpaper.app.keepsake

import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Paint
import app.gumpaper.app.clip.reference
import app.gumpaper.app.bag.BagArt
import app.gumpaper.app.bag.BagFace
import app.gumpaper.app.bag.BookArt
import app.gumpaper.app.bag.BookCover
import app.gumpaper.app.bible.MarginView
import app.gumpaper.app.bible.textColours
import app.gumpaper.app.graph.AppGraph
import app.gumpaper.app.notebook.NotebookArt
import app.gumpaper.app.notebook.pageContent
import app.gumpaper.app.surface.LyingArtist
import app.gumpaper.app.ui.Ui
import app.gumpaper.core.Id
import app.gumpaper.core.MmRect
import app.gumpaper.core.StrokeCodec
import app.gumpaper.core.keepsake.WrittenNear
import app.gumpaper.core.model.BookKind
import app.gumpaper.core.model.BrushStyle
import app.gumpaper.core.model.Fastening
import app.gumpaper.core.model.Heading
import app.gumpaper.core.model.InkPortion
import app.gumpaper.core.model.Placed
import app.gumpaper.core.model.PlacedObject
import app.gumpaper.core.model.SurfaceKind
import app.gumpaper.core.model.ToolType
import app.gumpaper.ink.PageDrawing
import app.gumpaper.ink.PaperEdge
import app.gumpaper.ink.SurfaceArt
import app.gumpaper.ink.TileContent
import app.gumpaper.ink.TileRenderer
import app.gumpaper.ink.text.BibleArt
import app.gumpaper.ink.text.PaperTexture
import app.gumpaper.ink.text.PrintedText
import app.gumpaper.store.BibleShelf
import app.gumpaper.store.KeepsakeUses
import app.gumpaper.store.NotebookShelf
import app.gumpaper.text.layout.BibleBinding
import app.gumpaper.text.layout.Clipping
import app.gumpaper.text.layout.FrozenLayout
import app.gumpaper.text.layout.NotebookBinding
import app.gumpaper.text.layout.VerseMarks
import java.util.concurrent.ConcurrentHashMap
import kotlin.math.floor

/**
 * Draws a Keepsake's clippings (TAG-07, TAG-08) from the pages as they are saved now: the piece of
 * paper round each use at a readable size, with the same page drawing as the tiles, and the words
 * under it. Nothing is kept beyond the open collection. Any thread, each with its own renderer.
 */
class Crops(private val graph: AppGraph, private val art: BagArt, private val covers: List<BookCover>) {
    /** What is written under a clipping: [title] where it is, [where] which book it is in. */
    class Caption(val title: String, val where: String)

    /** One paper that carries uses: how it is drawn and what lies on it, read once. */
    private class Paper(
        val art: SurfaceArt, val argb: Int, val size: Pair<Double, Double>?, val lying: List<Placed>,
        val layout: FrozenLayout? = null, val binding: NotebookBinding? = null, val heads: List<Heading> = emptyList(),
    ) {
        val fastening by lazy { Fastening(lying) }
        val titles = ConcurrentHashMap<Id, WrittenNear.Title>()
        /** Where the printed lines start. */
        val textLeft by lazy { layout?.runs?.minOfOrNull { it.x } }
    }

    private val clipArt = graph.clipArt()
    private val styles = ConcurrentHashMap<Id, BrushStyle>()
    private val names = ConcurrentHashMap<Id, Map<String, String>>()
    private val papers = Recent<Paper>()
    private val layouts = Recent<FrozenLayout>()

    /** The papers used last: a long scroll's layout is read once for all its clippings. */
    private class Recent<T> : LinkedHashMap<Id, T>(16, 0.75f, true) {
        override fun removeEldestEntry(eldest: MutableMap.MutableEntry<Id, T>) = size > PAPERS_KEPT
    }

    private fun ink(surface: Id, region: MmRect): List<Pair<InkPortion, BrushStyle>> = graph.reader.inkIn(surface, region).mapNotNull { (p, st) ->
        (styles[st] ?: graph.reader.style(st)?.also { styles[st] = it })?.let { p to it }
    }

    private fun paper(r: KeepsakeUses.Result): Paper = synchronized(papers) { papers.getOrPut(r.paper!!.id) { read(r) } }

    private fun read(r: KeepsakeUses.Result): Paper {
        val s = r.paper!!; val db = graph.reader
        val lying = (db.clipsOn(s.id).filter { it.trashedAt == null } + db.objectsOn(s.id).filter { it.trashedAt == null }).sortedWith(Placed.STACK)
        if (s.kind == SurfaceKind.PAGE) {
            val b = NotebookShelf.binding(db, r.book.id) ?: NotebookBinding()
            return Paper(NotebookArt(b), b.paperArgb or OPAQUE, (b.widthMm ?: FAR) to (b.heightMm ?: FAR), lying, binding = b,
                heads = db.headings(r.book.id).filter { it.page == s.id && it.trashedAt == null })
        }
        val b = BibleShelf.binding(db, r.book.id) ?: BibleBinding()
        if (s.kind == SurfaceKind.MARGIN_SECTION) return Paper(MarginPaper(b.marginPaperArgb or OPAQUE, b.marginRuling, b.marginTexture), b.marginPaperArgb or OPAQUE, null, lying)
        val l = synchronized(layouts) { layouts.getOrPut(s.id) { BibleShelf.layout(db, s) ?: error("a Bible scroll has no layout") } }
        return Paper(BibleArt(PrintedText(l, graph.fonts, b.textColours()), b.paperArgb or OPAQUE, b.paperTexture), b.paperArgb or OPAQUE, l.widthMm to l.heightMm, lying, layout = l)
    }

    /** The piece of paper shown for [r]: its uses with what is round them, wide enough to read, never off the paper. */
    private fun region(r: KeepsakeUses.Result, size: Pair<Double, Double>?, aspect: Double, textLeft: Double? = null, box: MmRect = r.box): MmRect {
        val least = if (r.paper == null) BookArt.W + 4.0 else READABLE_MM
        // Lines of a verse are never cut short: a wide column shows whole, a little smaller.
        val most = if (box == r.box) MOST_MM else maxOf(MOST_MM, box.width + 2 * TEXT_EDGE_MM)
        val w = maxOf(least, box.width + 2 * ROUND_MM, (box.height + 2 * ROUND_MM) * aspect).coerceAtMost(most)
        val h = w / aspect
        fun start(from: Double, to: Double, want: Double, end: Double?): Double {
            // Something longer than the picture shows from its beginning.
            val at = if (to - from + ROUND_MM > want) from - ROUND_MM / 2 else (from + to - want) / 2
            return if (end == null || end >= FAR) at else if (end < want) (end - want) / 2
                // On the paper, unless the uses are on something hanging off its edge (OBJECT-27).
                else at.coerceIn(minOf(0.0, from - ROUND_MM / 3), maxOf(end - want, to + ROUND_MM / 3 - want))
        }
        val open = r.paper?.kind == SurfaceKind.PAGE
        var x = start(box.minX, box.maxX, w, size?.first); var y = start(box.minY, box.maxY, h, size?.second)
        // Verses taller than the picture show from their start, but never without the thing beside them.
        if (box != r.box) y = maxOf(y, minOf(r.box.maxY + ROUND_MM / 3 - h, r.box.minY - ROUND_MM / 3))
        // The lines of a Bible page or a clipping read from their start where the uses leave room for it.
        textLeft?.let { l -> val text = l - TEXT_EDGE_MM; if (x > text && box.maxX + ROUND_MM / 3 < text + w) x = text.coerceAtLeast(0.0) }
        if (size == null && !open) { x = x.coerceAtLeast(minOf(0.0, box.minX)); y = y.coerceAtLeast(minOf(0.0, box.minY)) }
        return MmRect(x, y, x + w, y + h)
    }

    /**
     * What a clipping of [r] must show: its uses and what they stand for. For a sticker laid on a
     * Bible page that is all of the verses it stands beside; elsewhere the title or lines (TAG-17).
     */
    private fun whole(r: KeepsakeUses.Result, p: Paper): MmRect {
        val l = p.layout ?: return written(r, p)
        val things = p.lying.filterIsInstance<PlacedObject>().mapTo(HashSet()) { it.id }
        return r.uses.filter { it.on == r.paper!!.id && it.id in things }.fold(r.box) { a, u ->
            VerseMarks.withVerses(l, Clipping.Box(u.box.minX, u.box.minY, u.box.maxX, u.box.maxY)).let { a.union(MmRect(it.minX, it.minY, it.maxX, it.maxY)) }
        }
    }

    /** The uses of [r] with the title or the lines of handwriting each stands for. */
    private fun written(r: KeepsakeUses.Result, p: Paper): MmRect {
        val own = r.uses.mapTo(HashSet()) { it.id }
        val box = r.uses.groupBy { it.on }.entries.fold(r.box) { a, (on, uses) ->
            val near = near(on, r, p, own) ?: return@fold a
            uses.fold(a) { b, u -> b.union(near.of(u.box)) }
        }
        // Along an endless page, no more than can still be read.
        return MmRect(maxOf(box.minX, minOf(r.box.minX, r.box.maxX - LINE_MM)), box.minY, minOf(box.maxX, maxOf(box.minX, r.box.minX) + LINE_MM).coerceAtLeast(r.box.maxX), box.maxY)
    }

    /** The writing on the surface [on] round [r], as it lies on the paper; null for a clipping, whose own words are what it shows. */
    private fun near(on: Id, r: KeepsakeUses.Result, p: Paper, own: Set<Id>): WrittenNear? {
        p.heads.firstOrNull { it.id == on }?.let { return WrittenNear(emptyList(), listOf(p.title(it))) }
        if (on == r.paper!!.id) return WrittenNear(words(on, r.box.outset(NEAR_MM).let { MmRect(r.box.minX - LINE_MM, it.minY, r.box.maxX + LINE_MM, it.maxY) }, own), p.heads.map { p.title(it) })
        // On a sticky note or a scrap: what is written on that same piece.
        val piece = p.lying.firstOrNull { it.id == on } as? PlacedObject ?: return null
        val size = piece.surface.size ?: return null
        return WrittenNear(words(on, MmRect(0.0, 0.0, size.width, size.height), own).map { piece.placement.viewBox(it) })
    }

    /** Where the pen and pencil strokes on [surface] within [region] lie, without a Keepsake's [own] marks. */
    private fun words(surface: Id, region: MmRect, own: Set<Id> = emptySet()): List<MmRect> =
        ink(surface, region).filter { (i, style) -> (style.tool == ToolType.PEN || style.tool == ToolType.PENCIL) && i.id !in own }.map { it.first.bounds }

    private fun Paper.title(h: Heading): WrittenNear.Title = titles.getOrPut(h.id) {
        val words = words(h.id, MmRect(0.0, 0.0, h.widthMm, h.heightMm))
        WrittenNear.Title(h.rect, if (words.isEmpty()) h.rect else words.reduce(MmRect::union).offset(h.xMm, h.yMm))
    }

    /** The piece of its paper that a clipping of [r], [aspect] times as wide as it is high, shows. */
    internal fun shown(r: KeepsakeUses.Result, aspect: Double): MmRect = paper(r).let { region(r, it.size, aspect, r.clip?.xMm ?: it.textLeft, whole(r, it)) }

    /** [r] as a picture [w] by [h] pixels. */
    fun draw(r: KeepsakeUses.Result, w: Int, h: Int, renderer: TileRenderer): Bitmap {
        val bmp = Bitmap.createBitmap(w, h, Bitmap.Config.ARGB_8888)
        val c = Canvas(bmp)
        val surface = r.paper ?: run { cover(c, r, w, h); return bmp }
        val p = paper(r)
        val area = shown(r, w.toDouble() / h); val k = w / area.width
        val reach = LyingArtist.reach(p.lying, area)
        val lying = LyingArtist(clipArt, graph.objectArt, art.bag, p.argb, ::ink).art(p.lying, p.fastening, area)
        // Beyond the edge of a small page is the desk, not more page.
        c.drawColor(Ui.DESK)
        val edge = p.size?.takeIf { (pw, ph) -> pw < FAR && ph < FAR }?.let { (pw, ph) -> PaperEdge(MmRect(0.0, 0.0, pw, ph), Ui.DESK) }
        val content = if (p.binding != null) pageContent(surface.id, p.art as NotebookArt, p.binding, area, p.heads, lying, reach, surface.outline, edge, ::ink)
            else TileContent(p.art, ink(surface.id, reach), lying = lying, edge = edge)
        PageDrawing.draw(c, renderer, area, k, content)
        return bmp
    }

    /** TAG-14: a decorated book shows the part of its cover with the writing on it. */
    private fun cover(c: Canvas, r: KeepsakeUses.Result, w: Int, h: Int) {
        val b = covers.firstOrNull { it.book.id == r.book.id } ?: return
        val area = region(r, BookArt.W.toDouble() to BookArt.H.toDouble(), w.toDouble() / h); val k = (w / area.width).toFloat()
        c.drawColor(Ui.DESK)
        c.scale(k, k); c.translate(-area.minX.toFloat(), -area.minY.toFloat())
        BookArt.draw(c, b, 0f, 0f, art.decor, BagFace(art).apply { pxPerMm = k })
    }

    /** What to call [book]: "Bible", or "Bible 2" when there are more. */
    fun bookName(book: Id): String {
        val b = covers.firstOrNull { it.book.id == book } ?: return ""
        val same = covers.filter { it.book.kind == b.book.kind }
        return (if (b.book.kind == BookKind.BIBLE) "Bible" else "Notebook") + if (same.size > 1) " ${same.indexOf(b) + 1}" else ""
    }

    private fun scriptureName(r: KeepsakeUses.Result, code: String): String {
        val bible = r.clip?.sourceBook ?: r.book.id
        return names.getOrPut(bible) { graph.reader.books(art.bag).firstOrNull { it.id == bible }?.let { b -> BibleShelf.scrolls(graph.reader, b).associate { it.bookId to it.name } } ?: emptyMap() }[code] ?: code
    }

    /** TAG-08, TAG-10, TAG-16: the verse a result is about, or the page it is on. */
    fun caption(r: KeepsakeUses.Result): Caption {
        val book = bookName(r.book.id)
        val clip = r.clip; val scroll = r.scroll
        val onPage = if (r.page > 0) "Page ${r.page}" else ""
        return when {
            r.paper == null -> Caption("On the cover", book)
            clip != null -> Caption(clip.reference(scriptureName(r, clip.bookCode)),
                if (r.note != null) "Clipping in a note, $book" else if (onPage.isNotEmpty()) "Clipping on ${onPage.lowercase()}, $book" else "Clipping, $book")
            r.note != null -> Caption("Note on ${beside(r)}", book)
            scroll != null -> Caption(VerseMarks.reference(VerseMarks.verses(paper(r).layout!!, marks(r)), scroll.name) ?: scroll.name, book)
            else -> Caption(onPage.ifEmpty { book }, if (onPage.isEmpty()) "" else book)
        }
    }

    /** The verse a note's marks start at. */
    private fun beside(r: KeepsakeUses.Result): String {
        val scroll = r.scroll ?: return "a page"
        val l = synchronized(layouts) { layouts.getOrPut(scroll.surface.id) { BibleShelf.layout(graph.reader, scroll.surface) ?: return scroll.name } }
        val at = VerseMarks.Use(Clipping.Box(0.0, r.noteY + 0.4, l.widthMm, r.noteY + 1.6))
        return VerseMarks.reference(VerseMarks.verses(l, listOf(at)).take(1), scroll.name) ?: scroll.name
    }

    /** Each use as it lies on the scroll: its line when it is ink straight on the page. */
    private fun marks(r: KeepsakeUses.Result): List<VerseMarks.Use> {
        val direct = r.uses.filter { it.on == r.paper!!.id }.map { it.id }.toSet()
        val lines = if (direct.isEmpty()) emptyMap() else graph.reader.inkIn(r.paper!!.id, r.box).filter { it.first.id in direct }.associate { (p, _) ->
            val pts = StrokeCodec.decode(p.points)
            p.id to DoubleArray(pts.size * 2) { i -> if (i % 2 == 0) p.origin.x + pts.xs[i / 2] else p.origin.y + pts.ys[i / 2] }
        }
        return r.uses.map { u -> VerseMarks.Use(Clipping.Box(u.box.minX, u.box.minY, u.box.maxX, u.box.maxY), lines[u.id]) }
    }

    /** The magic margin's own paper and ruling, as its sections show them (MARGIN-15). */
    private class MarginPaper(private val argb: Int, private val ruling: String, texture: String) : SurfaceArt {
        private val grain = PaperTexture.paint(texture)
        private val line = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = 0x22000000; strokeWidth = 0.15f }
        private val dot = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = 0x33000000 }
        override val opaque get() = true
        override val paperArgb get() = argb
        override fun drawPaper(canvas: Canvas, local: MmRect, pxPerMm: Double) {
            canvas.drawColor(argb)
            grain?.let { canvas.drawRect(local.minX.toFloat(), local.minY.toFloat(), local.maxX.toFloat(), local.maxY.toFloat(), it) }
            if (ruling == "blank") return
            var y = (floor(local.minY / MarginView.RULING_PITCH_MM).coerceAtLeast(0.0) + 1) * MarginView.RULING_PITCH_MM
            while (y < local.maxY) {
                if (ruling == "lines") canvas.drawLine(local.minX.toFloat(), y.toFloat(), local.maxX.toFloat(), y.toFloat(), line)
                else { var x = floor(local.minX / 5) * 5 + 2; while (x < local.maxX) { canvas.drawCircle(x.toFloat(), y.toFloat(), 0.25f, dot); x += 5.0 } }
                y += MarginView.RULING_PITCH_MM
            }
        }
    }

    private companion object {
        /** A clipping shows at least this much paper, so its words read about as large as on the page. */
        const val READABLE_MM = 66.0
        /** The most it shows, however far apart one group of uses is. */
        const val MOST_MM = 132.0
        /** What is round the uses comes along (TAG-07). */
        const val ROUND_MM = 9.0
        /** Paper kept left of the lines. */
        const val TEXT_EDGE_MM = 4.0
        /** How far above and below its uses a line of writing is looked for, and how much of one is shown (TAG-17). */
        const val NEAR_MM = 30.0
        const val LINE_MM = 200.0
        const val FAR = 1e8
        const val PAPERS_KEPT = 8
        val OPAQUE = 0xFF000000.toInt()
    }
}
