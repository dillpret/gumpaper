package app.gumpaper.app.keepsake

import android.annotation.SuppressLint
import android.content.Context
import android.graphics.Canvas
import android.graphics.ColorFilter
import android.graphics.PixelFormat
import android.graphics.RectF
import android.graphics.drawable.Drawable
import android.util.Log
import android.view.Gravity
import android.view.View
import android.widget.FrameLayout
import android.widget.HorizontalScrollView
import android.widget.LinearLayout
import android.widget.TextView
import app.gumpaper.app.AppGraph
import app.gumpaper.app.Ui
import app.gumpaper.app.bag.BookArt
import app.gumpaper.app.bag.BookCover
import app.gumpaper.app.bag.DecorArt
import app.gumpaper.app.bag.KeepsakeArt
import app.gumpaper.app.bag.ToolArt
import app.gumpaper.app.bag.keepsakeTitle
import app.gumpaper.core.Id
import app.gumpaper.core.model.BookKind
import app.gumpaper.core.model.Stationery
import app.gumpaper.store.KeepsakeUses
import java.util.concurrent.Executors

/**
 * A Keepsake's collection (Section 11): its clipping pocket emptied out over the whole screen, a
 * print of every place it was used. Everything is read from the pages each time it opens
 * (TAG-13). A row of the bag's books narrows it to one of them, and under a Bible a second row
 * narrows it to one of its books (TAG-11).
 */
@SuppressLint("ViewConstructor")
class CollectionView(
    context: Context, private val graph: AppGraph,
    private val tool: Stationery, private val pocketArgb: Int, private val covers: List<BookCover>,
    /** Which part is shown and how far down, kept for Back (AC-27). */
    from: Place?,
    private val onOpen: (KeepsakeUses.Result) -> Unit,
    private val onClose: () -> Unit,
) : FrameLayout(context) {
    /** A place in a collection: the [book] and Bible book ([scroll], such as "PSA") shown, and how many rows down. */
    class Place(val book: Id?, val scroll: String?, val rows: Double)

    val keepsake: Id = tool.keepsake!!
    private val gap = Ui.dp(context, 12f).toInt()
    private val crops = Crops(graph, tool.bag, covers)
    val grid = CropGrid(context, crops, graph.budget, graph.meshes) { onOpen(it) }
    private val loader = Executors.newSingleThreadExecutor { r -> Thread(r, "gumpaper-collection") }
    private var released = false
    private var all: List<KeepsakeUses.Result> = emptyList()
    private var book: Id? = from?.book
    private var scrollCode: String? = from?.scroll
    private val count = TextView(context).apply { typeface = Ui.font(context); textSize = 14f; setTextColor(Ui.INK); alpha = 0.72f }
    private val books = row(); private val parts = row()
    private val booksRow = strip(books); private val partsRow = strip(parts)
    private val nothing = TextView(context).apply { typeface = Ui.font(context); textSize = 17f; setTextColor(Ui.INK); gravity = Gravity.CENTER; visibility = GONE; setLineSpacing(0f, 1.25f) }
    /** The clippings have been read (tests). */
    var loaded = false
        private set

    val place: Place get() = Place(book, scrollCode, grid.scrollRows)

    private fun row() = LinearLayout(context).apply { orientation = LinearLayout.HORIZONTAL; gravity = Gravity.CENTER_VERTICAL; setPadding(gap * 2, 0, gap * 2, 0) }
    private fun strip(v: View) = HorizontalScrollView(context).apply { addView(v); isHorizontalScrollBarEnabled = false; visibility = GONE; clipToPadding = false }

    init {
        isClickable = true
        setBackgroundColor(Ui.DESK or 0xFF000000.toInt())
        val wrap = LinearLayout.LayoutParams.WRAP_CONTENT; val fill = LinearLayout.LayoutParams.MATCH_PARENT
        val head = LinearLayout(context).apply {
            orientation = LinearLayout.HORIZONTAL; gravity = Gravity.CENTER_VERTICAL; setPadding(gap * 2, gap, gap * 2, gap)
            addView(Pocket(), LinearLayout.LayoutParams(Ui.dp(context, 60f).toInt(), Ui.dp(context, 72f).toInt()).apply { rightMargin = gap })
            addView(LinearLayout(context).apply {
                orientation = LinearLayout.VERTICAL
                addView(TextView(context).apply { typeface = Ui.font(context); textSize = 24f; setTextColor(Ui.INK); text = tool.tool.keepsakeTitle() })
                addView(count)
            }, LinearLayout.LayoutParams(0, wrap, 1f))
            addView(Ui.closePill(context) { onClose() })
        }
        addView(LinearLayout(context).apply {
            orientation = LinearLayout.VERTICAL
            addView(head)
            addView(booksRow, LinearLayout.LayoutParams(fill, wrap).apply { bottomMargin = gap / 2 })
            addView(partsRow, LinearLayout.LayoutParams(fill, wrap).apply { bottomMargin = gap / 2 })
            addView(grid, LinearLayout.LayoutParams(fill, 0, 1f))
        }, LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.MATCH_PARENT))
        addView(nothing, LayoutParams(Ui.dp(context, 520f).toInt(), LayoutParams.WRAP_CONTENT, Gravity.CENTER))
        setOnApplyWindowInsetsListener { v, insets -> @Suppress("DEPRECATION") v.setPadding(insets.systemWindowInsetLeft, insets.systemWindowInsetTop, insets.systemWindowInsetRight, 0); insets }
        load(from?.rows ?: 0.0)
    }

    /** Reads the clippings from what is on the pages now, once everything written so far is saved. */
    private fun load(rows: Double) = graph.saveHandler.post {
        graph.saves.flush()
        if (!released) runCatching { loader.execute {
            val found = runCatching { KeepsakeUses.results(graph.reader, tool.bag, keepsake) }
            post { if (!released) found.onSuccess { all = it; loaded = true; choose(book, scrollCode, rows) }.onFailure { say("The clippings could not be read. Close this and open it again to try once more."); Log.w("GumPaper", "a collection could not be read", it) } }
        } }
    }

    private fun say(text: String) { nothing.text = text; nothing.visibility = VISIBLE }

    /** Shows only [b]'s clippings (null: every book's), and of a Bible only those in [scroll]. */
    internal fun choose(b: Id?, scroll: String?, rows: Double = 0.0) {
        // A part whose last clipping has gone shows everything again.
        book = b?.takeIf { id -> all.any { it.book.id == id } }
        val ofBook = all.filter { book == null || it.book.id == book }
        scrollCode = scroll?.takeIf { s -> book != null && ofBook.any { it.scroll?.bookId == s } }
        val shown = if (scrollCode == null) ofBook else ofBook.filter { it.scroll?.bookId == scrollCode }
        grid.show(shown, rows)
        count.text = when { all.isEmpty() -> ""; shown.size == all.size -> places(all.size); else -> "${shown.size} of ${places(all.size)}" }
        count.visibility = if (all.isEmpty()) GONE else VISIBLE
        nothing.visibility = GONE
        if (all.isEmpty()) say("Nothing here yet.\n\nUse your ${tool.tool.keepsakeTitle()} on any page, in a note or on a book's cover. Each place shows up here by itself, and tapping it takes you back there.")
        fillBooks(); fillParts(ofBook)
    }

    private fun places(n: Int) = if (n == 1) "1 place" else "%,d places".format(n)

    private fun chip(label: String, on: Boolean, cover: BookCover? = null, act: () -> Unit) = Ui.pill(context, label, act).also { v ->
        Ui.selected(v, on)
        if (cover != null) { v.setCompoundDrawablesRelativeWithIntrinsicBounds(Little(cover), null, null, null); v.compoundDrawablePadding = gap * 2 / 3 }
    }

    private fun LinearLayout.put(v: View) = addView(v, LinearLayout.LayoutParams(LinearLayout.LayoutParams.WRAP_CONTENT, LinearLayout.LayoutParams.WRAP_CONTENT).apply { rightMargin = gap * 2 / 3 })

    /** One chip for each book with clippings in it, shown by its own cover; none when there is only one book. */
    private fun fillBooks() {
        val here = all.map { it.book.id }.distinct()
        books.removeAllViews(); booksRow.visibility = if (here.size > 1) VISIBLE else GONE
        if (here.size < 2) return
        books.put(chip("All", book == null) { choose(null, null) })
        for (id in here) books.put(chip(crops.bookName(id), book == id, covers.firstOrNull { it.book.id == id }) { choose(id, null) })
    }

    /** The books of the chosen Bible, or of the only one there is. */
    private fun fillParts(ofBook: List<KeepsakeUses.Result>) {
        val bible = ofBook.map { it.book }.distinctBy { it.id }.singleOrNull()?.takeIf { it.kind == BookKind.BIBLE }
        val here = ofBook.mapNotNull { it.scroll }.distinctBy { it.bookId }
        parts.removeAllViews(); partsRow.visibility = if (bible != null && here.size > 1) VISIBLE else GONE
        if (partsRow.visibility == GONE) return
        val only = all.all { it.book.id == bible!!.id }
        parts.put(chip(if (only) "All" else "Every book", scrollCode == null) { choose(if (only) null else bible!!.id, null) })
        for (s in here) parts.put(chip(s.name, scrollCode == s.bookId) { choose(bible!!.id, s.bookId) })
    }

    /** The pocket the clippings came out of. */
    private inner class Pocket : View(context) {
        private val written = graph.workshop(tool.bag).contents.label(keepsake)
        override fun onDraw(canvas: Canvas) {
            val (w, h) = KeepsakeArt.size(tool.tool); val k = minOf(width / (w + 2f), height / (h + 2f))
            canvas.translate((width - w * k) / 2, (height - h * k) / 2); canvas.scale(k, k)
            KeepsakeArt.draw(canvas, RectF(0f, 0f, w, h), pocketArgb, tool.tool, minOf(all.size, KeepsakeArt.PEEKING),
                write = { c -> DecorArt.kit?.ink?.draw(c, written, k) }) {
                ToolArt.draw(canvas, tool.tool, tool.style?.let { graph.reader.look(it) }); KeepsakeArt.ribbon(canvas, tool.tool)
            }
        }
    }

    /** A book's cover as a chip's icon. */
    private inner class Little(private val b: BookCover) : Drawable() {
        private val h = Ui.dp(context, 26f).toInt()
        override fun getIntrinsicHeight() = h
        override fun getIntrinsicWidth() = (h * 0.72f).toInt()
        override fun draw(canvas: Canvas) {
            // The top of the cover, where its name plate is, in the shape of a real book.
            val k = bounds.width() / (BookArt.W + 3f)
            canvas.save(); canvas.clipRect(bounds); canvas.translate(bounds.left.toFloat(), bounds.top.toFloat()); canvas.scale(k, k); BookArt.draw(canvas, b, 0f, 0f); canvas.restore()
        }
        override fun setAlpha(alpha: Int) = Unit
        override fun setColorFilter(c: ColorFilter?) = Unit
        @Deprecated("Deprecated in Java") override fun getOpacity() = PixelFormat.TRANSLUCENT
    }

    fun release() { released = true; loader.shutdownNow(); grid.release() }
}
