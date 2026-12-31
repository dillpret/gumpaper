package app.gumpaper.app.create

import android.annotation.SuppressLint
import android.content.Context
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Paint
import android.util.Log
import app.gumpaper.app.bible.MarginPaper
import app.gumpaper.app.bible.textColours
import app.gumpaper.app.clip.ClipArt
import app.gumpaper.app.graph.AppGraph
import app.gumpaper.app.notebook.NotebookPlace
import app.gumpaper.app.notebook.PageThumbs
import app.gumpaper.app.notebook.SavedPage
import app.gumpaper.app.surface.LyingArtist
import app.gumpaper.app.ui.Ui
import app.gumpaper.core.Id
import app.gumpaper.core.MmRect
import app.gumpaper.core.model.Book
import app.gumpaper.core.model.BrushStyle
import app.gumpaper.core.model.Fastening
import app.gumpaper.core.model.InkPortion
import app.gumpaper.core.model.Placed
import app.gumpaper.core.model.SurfaceKind
import app.gumpaper.core.nav.NavHistory
import app.gumpaper.ink.PageDrawing
import app.gumpaper.ink.TileContent
import app.gumpaper.ink.TileRenderer
import app.gumpaper.ink.text.BibleArt
import app.gumpaper.ink.text.PrintedText
import app.gumpaper.store.BibleShelf
import app.gumpaper.store.NotebookShelf
import app.gumpaper.store.Settings
import app.gumpaper.text.layout.BibleBinding
import app.gumpaper.text.layout.NotebookBinding
import java.util.concurrent.Executors
import kotlin.math.ceil
import kotlin.math.max
import kotlin.math.min

/**
 * The sample of a book that is bound already: its own page with everything on it, looking as it
 * would with the choices made (CREATE-12, CREATE-14). The page is drawn off the main thread at each
 * choice, and the last picture stays until the next is ready.
 */
@SuppressLint("ViewConstructor")
internal abstract class OwnPages<B : Any>(context: Context, protected val graph: AppGraph, protected val binding: () -> B) : SamplePane(context) {
    /** A picture of page [of], [widthMm] by [heightMm]. */
    protected class Drawn(val of: Int, bmp: Bitmap, val widthMm: Double, val heightMm: Double) {
        private val wide = bmp.width.toFloat()
        private val high = bmp.height.toFloat()

        /** The picture and halves of it: shrunk by more than half at once, thin ruled lines would fall between the pixels. */
        private val sizes = generateSequence(bmp) { b -> if (min(b.width, b.height) < LEAST_PX) null else halved(b) }.toList()

        /** Draws it over [widthMm] by [heightMm], where a millimetre is [s] pixels. */
        fun draw(c: Canvas, s: Float) {
            val i = sizes.indexOfLast { it.width >= widthMm * s }.coerceAtLeast(0)
            c.save()
            c.scale(widthMm.toFloat() / wide * (1 shl i), heightMm.toFloat() / high * (1 shl i)); c.drawBitmap(sizes[i], 0f, 0f, SMOOTH)
            c.restore()
        }
    }

    /** Draws page [i] as [b] makes it. On the worker. */
    protected abstract fun picture(i: Int, b: B): Drawn
    protected abstract val dark: Boolean

    private val worker = Executors.newSingleThreadExecutor()
    protected val renderer = TileRenderer(graph.meshes)
    protected val clips: ClipArt = graph.clipArt()
    @Volatile private var turn = 0
    private var asked = -1
    protected var drawn: Drawn? = null
        private set
    /** The last picture is of the choices as they are (tests). */
    internal val settled: Boolean get() = drawn != null && ready == turn
    private var ready = -1

    protected fun ink(on: Id, r: MmRect): List<Pair<InkPortion, BrushStyle>> = graph.reader.inkIn(on, r).mapNotNull { (p, st) -> graph.reader.style(st)?.let { p to it } }

    /** The choices or the page changed: draws it again. */
    fun again() {
        val b = binding(); val t = ++turn; val i = page
        asked = i
        worker.execute {
            if (t != turn) return@execute
            val d = runCatching { picture(i, b) }.onFailure { Log.w("GumPaper", "the page was not drawn", it) }.getOrNull() ?: return@execute
            post { if (t == turn) { drawn = d; ready = t; invalidate() } }
        }
        invalidate()
    }

    /** Pixels per millimetre for a picture of [w] by [h] millimetres: sharp at actual size and somewhat closer. */
    protected fun sharp(w: Double, h: Double): Double = min(actualPxPerMm * 1.5, MOST_PX / max(w, h))

    override val inkArgb get() = if (dark) 0xFFF7F4EC.toInt() else 0xFF1F2A44.toInt()
    override fun reach() = drawn?.let { it.widthMm.toFloat() to it.heightMm.toFloat() } ?: (148f to 210f)
    override fun whole(w: Float, h: Float) = reach().let { (rw, rh) -> min(w / (rw + 2f), h / (rh + 2f)) }
    override fun hint() = if (writing) null else "Try your pen on the page: this writing is never kept. Pinch to zoom."

    override fun drawSample(c: Canvas, left: Float, top: Float, s: Float) {
        if (asked != page) again()
        val d = drawn ?: return
        c.save(); c.translate(left, top); c.scale(s, s)
        behind(c, d.widthMm.toFloat(), d.heightMm.toFloat())
        d.draw(c, s)
        c.restore()
    }

    /** What shows round the page, in millimetres. */
    protected abstract fun behind(c: Canvas, w: Float, h: Float)

    override fun release() { turn++; worker.shutdownNow(); drawn = null }

    protected companion object {
        /** The longest side of a picture, in pixels. */
        const val MOST_PX = 2400.0
        /** Pictures smaller than this are not halved again. */
        const val LEAST_PX = 600
        const val OPAQUE = 0xFF000000.toInt()
        private val SMOOTH = Paint(Paint.FILTER_BITMAP_FLAG)
        /** By exactly half, so that every pixel is made of the four it stands for. */
        private fun halved(b: Bitmap): Bitmap = Bitmap.createBitmap((b.width + 1) / 2, (b.height + 1) / 2, Bitmap.Config.ARGB_8888).also { Canvas(it).apply { scale(0.5f, 0.5f); drawBitmap(b, 0f, 0f, SMOOTH) } }
        fun blank(w: Double, h: Double, k: Double): Bitmap = Bitmap.createBitmap(ceil(w * k).toInt().coerceAtLeast(1), ceil(h * k).toInt().coerceAtLeast(1), Bitmap.Config.ARGB_8888)
    }
}

/** The pages of a notebook, from the one that was open. */
@SuppressLint("ViewConstructor")
internal class OwnNotebook(context: Context, graph: AppGraph, private val book: Book, binding: () -> NotebookBinding) : OwnPages<NotebookBinding>(context, graph, binding) {
    private val leaves = graph.reader.surfaces(book.id).filter { it.kind == SurfaceKind.PAGE }
    override val places = leaves.indices.map { "Page ${it + 1}" }
    override val dark get() = binding().night
    override val closed get() = binding().let { Closed("Your notebook, closed", it.coverArgb or OPAQUE, it.coverMaterial, it.widthMm?.toFloat() ?: 148f, it.heightMm?.toFloat() ?: 210f) }
    private val number = PageNumber(context)

    init {
        val open = graph.reader.meta(Settings.notebookPlace(book.id))?.let(NotebookPlace::decode)?.page
        turnTo(leaves.indexOfFirst { it.id == open }.coerceAtLeast(0))
    }

    override fun picture(i: Int, b: NotebookBinding): Drawn {
        val saved = SavedPage(graph.reader, graph.objectArt, clips, book.bag, leaves[i], ::ink)
        val area = PageThumbs.region(b) { saved.written }
        val k = sharp(area.width, area.height)
        val bmp = blank(area.width, area.height, k)
        PageDrawing.draw(Canvas(bmp), renderer, area, k, saved.content(b, area))
        if (b.heightMm != null && b.pageNumbers) Canvas(bmp).let { c -> c.scale(k.toFloat(), k.toFloat()); c.translate(-area.minX.toFloat(), -area.minY.toFloat()); number.draw(c, b, i + 1, area.maxY.toFloat()) }
        return Drawn(i, bmp, area.width, area.height)
    }

    override fun behind(c: Canvas, w: Float, h: Float) = BindSample.openBook(c, w, h, binding().coverArgb or OPAQUE, binding().coverMaterial)
}

/** The page of a Bible that was being read, and the writing in its magic margin beside it. */
@SuppressLint("ViewConstructor")
internal class OwnBible(context: Context, graph: AppGraph, private val book: Book, binding: () -> BibleBinding) : OwnPages<BibleBinding>(context, graph, binding) {
    private val at = NavHistory.decode(graph.reader.meta(Settings.position(book.id))).peek()
    private val scroll = BibleShelf.scrolls(graph.reader, book).let { all -> all.firstOrNull { it.key == at?.book } ?: all.first() }
    private val layout by lazy { BibleShelf.layout(graph.reader, scroll.surface) ?: error("a Bible scroll has no layout") }
    override val dark get() = binding().night
    override val closed get() = binding().let { Closed("Your Bible, closed", it.coverArgb or OPAQUE, it.coverMaterial, 0.7f, 1f) }
    private var pageMm = 0f

    /** The part of the page that was on screen. */
    private val seen by lazy {
        val h = min(layout.widthMm * 1.25, layout.heightMm)
        val y = (at?.takeIf { it.book == scroll.key }?.yMm ?: 0.0).coerceIn(0.0, layout.heightMm - h)
        y to y + h
    }

    private fun lying(on: Id): List<Placed> = (graph.reader.clipsOn(on) + graph.reader.objectsOn(on)).filter { it.trashedAt == null }.sortedWith(Placed.STACK)
    private fun art(on: Id, area: MmRect, paper: Int) = lying(on).let { LyingArtist(clips, graph.objectArt, book.bag, paper, ::ink).art(it, Fastening(it), area) }

    override fun picture(i: Int, b: BibleBinding): Drawn {
        clips.pretend(book.id, b)
        val layout = layout.within(b); val area = MmRect(layout.leftMm, seen.first, layout.widthMm, seen.second); val w = area.width + GAP + MARGIN; val k = sharp(w, area.height)
        val bmp = blank(w, area.height, k); val c = Canvas(bmp)
        val page = BibleArt(PrintedText(layout, graph.fonts, b.textColours()), b.paperArgb or OPAQUE, b.paperTexture); val on = b.ink
        PageDrawing.draw(c, renderer, area, k, TileContent(page, ink(scroll.surface.id, area).map { (p, s) -> p to on.of(s) }, lying = art(scroll.surface.id, area, b.paperArgb or OPAQUE)))
        c.translate(((area.width + GAP) * k).toFloat(), 0f)
        margin(c, b, area, k)
        post { pageMm = area.width.toFloat() }
        return Drawn(i, bmp, w, area.height)
    }

    /** The margin's paper with the writing of the notes on what is seen, one under another as in the margin itself. */
    private fun margin(c: Canvas, b: BibleBinding, area: MmRect, k: Double) {
        val paper = b.marginPaperArgb or OPAQUE; val on = b.marginInk
        val whole = MmRect(0.0, 0.0, MARGIN, area.height)
        PageDrawing.draw(c, renderer, whole, k, TileContent(MarginPaper(paper, b.marginRuling, b.marginTexture), emptyList()))
        var y = 0.0
        for (section in notes) {
            val written = ink(section, EVERYWHERE); if (written.isEmpty()) continue
            val h = written.maxOf { it.first.bounds.maxY } + 4.0
            if (y > 0 && y + h > area.height) break
            val part = MmRect(0.0, 0.0, MARGIN, min(h, area.height - y))
            c.save(); c.translate(0f, (y * k).toFloat())
            PageDrawing.draw(c, renderer, part, k, TileContent(null, written.map { (p, s) -> p to on.of(s) }, lying = art(section, part, paper), paperArgb = paper))
            c.restore()
            y += h
        }
    }

    /** The margin sections of the notes on what is seen, and after them the others beside this page. */
    private val notes by lazy {
        val here = graph.reader.inkIn(scroll.surface.id, MmRect(-1e9, seen.first, 1e9, seen.second)).sortedBy { it.first.bounds.minY }.mapNotNull { graph.reader.mark(it.first.mark)?.annotation }.distinct()
        val all = graph.reader.annotations(scroll.surface.id).filter { it.trashedAt == null }
        all.sortedBy { n -> here.indexOf(n.id).let { if (it < 0) Int.MAX_VALUE else it } }.take(MOST_NOTES).map { it.section }
    }

    override fun behind(c: Canvas, w: Float, h: Float) {
        if (pageMm > 0f) BindSample.openBook(c, pageMm, h, binding().coverArgb or OPAQUE, binding().coverMaterial)
    }

    private companion object {
        /** What of the magic margin shows beside the page, and the space between them, in millimetres. */
        const val MARGIN = 70.0
        const val GAP = 7.0
        const val MOST_NOTES = 12
        val EVERYWHERE = MmRect(-1e9, -1e9, 1e9, 1e9)
    }
}
