package app.gumpaper.app.bible

import android.content.Context
import android.graphics.Paint
import android.graphics.drawable.GradientDrawable
import android.graphics.drawable.LayerDrawable
import android.util.TypedValue
import android.view.Gravity
import android.view.MotionEvent
import android.view.View
import android.widget.FrameLayout
import android.widget.GridLayout
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.TextView
import app.gumpaper.app.ui.IconDrawable
import app.gumpaper.app.ui.Ui
import app.gumpaper.core.nav.BookGroups
import kotlin.math.abs
import kotlin.math.hypot
import kotlin.math.min

/**
 * The reference pill's grids (NAV-01): Bible books in canonical order under Old and New
 * Testament, each tinted by its genre, then the chosen book's chapters. Tapping outside the card
 * closes it.
 */
class BookPicker(
    context: Context,
    private val books: List<String>,
    /** Package codes of [books] ("GEN"), for testament and genre. */
    private val codes: List<String>,
    private val chapters: (Int) -> List<Int>,
    private val current: Int,
    private val onPick: (book: Int, chapter: Int) -> Unit,
    private val onClose: () -> Unit,
    /**
     * CLIP-02: when set, a chapter opens its verses as a month opens its days in a date picker,
     * and a range of verses is picked instead of a chapter. Returns the chapter's verse numbers.
     */
    private val verses: ((book: Int, chapter: Int) -> List<Int>)? = null,
    /** The chosen range: book, first chapter and verse, last chapter and verse. */
    private val onPickRange: ((book: Int, fc: Int, fv: Int, tc: Int, tv: Int) -> Unit)? = null,
    /** The most verses a range may hold (CLIP-06). */
    private val maxVerses: Int = Int.MAX_VALUE,
    /** A range to start from (changing a clipping's verses): its book's verses open with it chosen. */
    initial: Range? = null,
    /** What the button that takes the range says. */
    private val takeText: String = "Place it",
    /** Shown above the grid (the clipping picker's Bible chooser), or null. */
    header: View? = null,
    titleText: String = "Books",
    /** Shares chapters of the book on screen as PDF or PNG (EXPORT-04). */
    private val onShare: (() -> Unit)? = null,
) : FrameLayout(context) {
    /** A verse range in [books] order: book index, then first and last chapter and verse. */
    data class Range(val book: Int, val fc: Int, val fv: Int, val tc: Int, val tv: Int)

    private val booksTitle = titleText
    private val card = LinearLayout(context).apply {
        orientation = LinearLayout.VERTICAL
        val pad = Ui.dp(context, 18f).toInt()
        setPadding(pad, pad, pad, pad)
        background = GradientDrawable().apply { cornerRadius = Ui.dp(context, 16f); setColor(Ui.CARD) }
        elevation = Ui.dp(context, 8f)
        isClickable = true
    }
    private val title = Ui.title(context, "Books", 20f).apply { minHeight = Ui.dp(context, 48f).toInt() }
    /** In the chapter grid: back to all the books, named (critique 2026-12-19: tapping the title was hidden). */
    private val back = Ui.pill(context, "All books") { showBooks() }
    private val grid = SweepGrid()
    private val hasHeader = header != null
    private val takeLabel = takeText

    private val prevChapter = Ui.pill(context, "‹") { stepChapter(-1) }.apply { contentDescription = "Previous chapter" }
    private val nextChapter = Ui.pill(context, "›") { stepChapter(+1) }.apply { contentDescription = "Next chapter" }
    private val summary = TextView(context).apply { typeface = Ui.font(context); textSize = 15f; setTextColor(Ui.INK); gravity = Gravity.CENTER_VERTICAL }
    private val take = Ui.pill(context, takeText) { takeRange() }.apply { contentDescription = takeText }
    private val footer = LinearLayout(context).apply { orientation = LinearLayout.HORIZONTAL; gravity = Gravity.CENTER_VERTICAL }

    private var rangeBook = -1
    private var start: Pair<Int, Int>? = null
    private var end: Pair<Int, Int>? = null
    /** The first verse is chosen and the next tap chooses the last. */
    private var awaitingEnd = false
    private var capped = false
    private var shownBook = -1
    private var shownChapter = -1
    /** The verse cells on screen, in order, while a chapter's verses show (else empty). */
    private var verseCells: List<TextView> = emptyList()
    private var shownVerses: List<Int> = emptyList()
    private var verseColumns = 10
    /** Wide enough for more columns, so a whole testament or a long psalm shows without scrolling. */
    private val wide = resources.configuration.screenWidthDp > 900

    /** The height there is for all of it. */
    private var roomPx = resources.displayMetrics.heightPixels
    override fun onMeasure(widthMeasureSpec: Int, heightMeasureSpec: Int) {
        MeasureSpec.getSize(heightMeasureSpec).takeIf { it > 0 }?.let { roomPx = it }
        super.onMeasure(widthMeasureSpec, heightMeasureSpec)
    }

    /** A scroll that grows with its grid up to most of the screen, so a short list is a short card. */
    private inner class Scroll : ScrollView(context) {
        override fun onMeasure(widthMeasureSpec: Int, heightMeasureSpec: Int) {
            // CLIP-12: as tall as the screen allows round the card's other rows; hunting for a book
            // or a verse by scrolling costs more time than anything else here.
            val others = TOP_DP + 16f + 36f + 48f + (if (hasHeader) 54f else 0f) + (if (footer.visibility == VISIBLE) 58f else 0f)
            val max = (roomPx - Ui.dp(context, others)).toInt().coerceAtLeast(Ui.dp(context, 160f).toInt())
            super.onMeasure(widthMeasureSpec, MeasureSpec.makeMeasureSpec(max, MeasureSpec.AT_MOST))
        }
    }

    /**
     * The grid of books, chapters or verses. Over verses a finger or pen may slide from the first
     * verse to the last in one go, as days are swept in a calendar; lifting ends the range.
     */
    private inner class SweepGrid : GridLayout(context) {
        private var from = -1
        private var sweeping = false
        private var downX = 0f
        private var downY = 0f
        private var before: Triple<Int, Pair<Int, Int>?, Pair<Int, Int>?>? = null
        private var beforeAwaiting = false

        /** The verse cell under or nearest to a point, or -1 when no verses show. */
        private fun cellAt(x: Float, y: Float): Int = verseCells.indices.minByOrNull { i ->
            val c = verseCells[i]
            val dx = maxOf(c.left - x, x - c.right, 0f); val dy = maxOf(c.top - y, y - c.bottom, 0f)
            dx * dx + dy * dy
        } ?: -1

        private fun follow(e: MotionEvent): Boolean {
            when (e.actionMasked) {
                MotionEvent.ACTION_DOWN -> { downX = e.x; downY = e.y; from = cellAt(e.x, e.y); sweeping = false }
                MotionEvent.ACTION_MOVE -> if (from >= 0) {
                    val at = cellAt(e.x, e.y)
                    // A tap that slips a little over a cell's edge is still a tap.
                    if (!sweeping && at != from && hypot(e.x - downX, e.y - downY) > Ui.dp(context, 24f)) {
                        sweeping = true
                        before = Triple(rangeBook, start, end); beforeAwaiting = awaitingEnd
                        parent?.requestDisallowInterceptTouchEvent(true)
                    }
                    if (sweeping) sweepTo(from, at)
                }
                MotionEvent.ACTION_UP -> { if (sweeping) { sweeping = false; from = -1; finishRange() }; from = -1 }
                MotionEvent.ACTION_CANCEL -> {
                    if (sweeping) before?.let { (b, s, e0) -> rangeBook = b; start = s; end = e0; awaitingEnd = beforeAwaiting; capped = false; paintVerses() }
                    sweeping = false; from = -1
                }
            }
            return sweeping
        }

        override fun onInterceptTouchEvent(e: MotionEvent): Boolean = follow(e)
        @android.annotation.SuppressLint("ClickableViewAccessibility")
        override fun onTouchEvent(e: MotionEvent): Boolean { val mine = from >= 0; follow(e); return mine || from >= 0 }
    }

    init {
        setBackgroundColor(if (Ui.palette.dark) 0x88000000.toInt() else 0x55000000)
        setOnClickListener { onClose() }
        val head = LinearLayout(context).apply { orientation = LinearLayout.HORIZONTAL; gravity = Gravity.CENTER_VERTICAL }
        head.addView(back, LinearLayout.LayoutParams(LinearLayout.LayoutParams.WRAP_CONTENT, LinearLayout.LayoutParams.WRAP_CONTENT))
        val arrow = Ui.dp(context, 8f).toInt()
        head.addView(prevChapter, LinearLayout.LayoutParams(LinearLayout.LayoutParams.WRAP_CONTENT, LinearLayout.LayoutParams.WRAP_CONTENT).apply { leftMargin = arrow })
        head.addView(title, LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f))
        head.addView(nextChapter, LinearLayout.LayoutParams(LinearLayout.LayoutParams.WRAP_CONTENT, LinearLayout.LayoutParams.WRAP_CONTENT).apply { rightMargin = arrow })
        val share = onShare?.let { go -> Ui.iconTextPill(context, IconDrawable.Icon.SHARE, "Share") { go() } }
        if (share != null) head.addView(share, LinearLayout.LayoutParams(LinearLayout.LayoutParams.WRAP_CONTENT, LinearLayout.LayoutParams.WRAP_CONTENT))
        else head.addView(View(context), LinearLayout.LayoutParams(Ui.dp(context, 48f).toInt(), 1))
        card.addView(head)
        header?.let { card.addView(it, LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT).apply { bottomMargin = Ui.dp(context, 6f).toInt() }) }
        card.addView(Scroll().apply { addView(grid) }, LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT))
        footer.addView(summary, LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f))
        footer.addView(take, LinearLayout.LayoutParams(LinearLayout.LayoutParams.WRAP_CONTENT, LinearLayout.LayoutParams.WRAP_CONTENT).apply { leftMargin = Ui.dp(context, 10f).toInt() })
        card.addView(footer, LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT).apply { topMargin = Ui.dp(context, 10f).toInt() })
        val m = Ui.dp(context, 32f).toInt()
        // Hangs from just under the reference pill, as wide as it needs, never a full-screen sheet.
        addView(card, LayoutParams(min(Ui.dp(context, 1040f).toInt(), resources.displayMetrics.widthPixels - 2 * m), LayoutParams.WRAP_CONTENT, Gravity.TOP or Gravity.CENTER_HORIZONTAL).apply { topMargin = Ui.dp(context, TOP_DP).toInt() })
        prevChapter.visibility = GONE; nextChapter.visibility = GONE; footer.visibility = GONE
        if (initial != null && verses != null && initial.book in books.indices) {
            rangeBook = initial.book; start = initial.fc to initial.fv; end = initial.tc to initial.tv; awaitingEnd = false
            showVerses(initial.book, initial.fc)
        } else showBooks()
    }

    // ---- The verse range, chosen like days in a date range picker (owner 2026-12-21) ----

    private fun before(a: Pair<Int, Int>, b: Pair<Int, Int>) = a.first < b.first || (a.first == b.first && a.second < b.second)

    /** The verses from [a] to [b] in book [book], in order (empty when b comes first). */
    private fun versesFrom(book: Int, a: Pair<Int, Int>, b: Pair<Int, Int>, limit: Int = Int.MAX_VALUE): List<Pair<Int, Int>> {
        val out = ArrayList<Pair<Int, Int>>()
        for (ch in chapters(book)) {
            if (ch < a.first) continue
            if (ch > b.first) break
            for (v in verses?.invoke(book, ch).orEmpty()) {
                val here = ch to v
                if (before(here, a) || before(b, here)) continue
                out += here
                if (out.size >= limit) return out
            }
        }
        return out
    }

    /** A tap on verse [v] of [chapter]: the first tap starts a range, the next ends it (a tap before the start starts again there). */
    private fun tapVerse(book: Int, chapter: Int, v: Int) {
        val here = chapter to v
        val s0 = start
        capped = false
        if (!awaitingEnd || rangeBook != book || s0 == null || before(here, s0)) {
            rangeBook = book; start = here; end = here; awaitingEnd = true
        } else {
            // CLIP-06: a practical maximum keeps layout quick; the range stops there.
            val run = versesFrom(book, s0, here, maxVerses + 1)
            end = if (run.size > maxVerses) { capped = true; run[maxVerses - 1] } else here
            awaitingEnd = false
        }
        if (awaitingEnd) paintVerses() else finishRange()
    }

    /** The passage under a finger that slid from verse cell [a] to [b], in either direction. */
    private fun sweepTo(a: Int, b: Int) {
        val i = minOf(a, b); val j = maxOf(a, b)
        capped = j - i + 1 > maxVerses
        rangeBook = shownBook
        start = shownChapter to shownVerses[i]
        end = shownChapter to shownVerses[if (capped) i + maxVerses - 1 else j]
        awaitingEnd = false
        paintVerses()
    }

    /**
     * CLIP-12: both ends are chosen, so the passage is taken at once, with no button to find.
     * Only a range cut short at the most verses waits for the button, so that is noticed.
     */
    private fun finishRange() { if (capped) paintVerses() else takeRange() }

    private fun stepChapter(dir: Int) {
        val list = chapters(shownBook)
        val i = list.indexOf(shownChapter) + dir
        if (i in list.indices) showVerses(shownBook, list[i])
    }

    private fun takeRange() {
        val s0 = start ?: return; val e0 = end ?: return
        if (rangeBook < 0) return
        onPickRange?.invoke(rangeBook, s0.first, s0.second, e0.first, e0.second)
    }

    private fun rangeText(): String {
        val s0 = start ?: return HOW
        val e0 = end ?: s0
        val name = books.getOrElse(rangeBook) { "" }
        val ref = when {
            s0 == e0 -> "$name ${s0.first}:${s0.second}"
            s0.first == e0.first -> "$name ${s0.first}:${s0.second}\u2013${e0.second}"
            else -> "$name ${s0.first}:${s0.second}\u2013${e0.first}:${e0.second}"
        }
        val n = versesFrom(rangeBook, s0, e0).size
        val tail = when {
            capped -> " \u00b7 at most $maxVerses verses"
            awaitingEnd -> " \u00b7 now tap the last verse"
            else -> " \u00b7 $n verse${if (n == 1) "" else "s"}"
        }
        return ref + tail
    }

    private fun cell(label: String, highlighted: Boolean, onTap: () -> Unit): TextView = WholeWords(context).apply {
        typeface = Ui.font(context); text = label
        textSize = 16f
        setTextColor(if (highlighted) Ui.ACCENT else Ui.INK)
        gravity = Gravity.CENTER
        val p = Ui.dp(context, if (label.all { it.isDigit() }) 3f else 7f).toInt(); val v = Ui.dp(context, 4f).toInt()
        setPadding(p, v, p, v)
        minHeight = Ui.dp(context, 48f).toInt() // ACC-01
        background = GradientDrawable().apply { cornerRadius = Ui.dp(context, 10f); setColor(if (highlighted) Ui.palette.cellOn else Ui.palette.cell) }
        setOnClickListener { onTap() }
    }

    private fun fill(columns: Int, cells: List<TextView>, joined: Boolean = false) {
        grid.removeAllViews()
        grid.columnCount = columns
        val gap = Ui.dp(context, 4f).toInt(); val rowGap = Ui.dp(context, 2f).toInt()
        // A range reads as one band across the days of a row, as in a date picker.
        val side = if (joined) 0 else gap
        for (c in cells) grid.addView(c, GridLayout.LayoutParams().apply {
            width = 0; setMargins(side, rowGap, side, rowGap)
            // Cells of a row are as tall as its tallest name, not hung from their first lines.
            rowSpec = GridLayout.spec(GridLayout.UNDEFINED, GridLayout.FILL)
            columnSpec = if (c.tag == HEADING) GridLayout.spec(0, columns, 1f) else GridLayout.spec(GridLayout.UNDEFINED, 1f)
        })
    }

    private fun heading(text: String) = TextView(context).apply {
        typeface = Ui.font(context); this.text = text; tag = HEADING; textSize = 14f; setTextColor(Ui.ACCENT)
        setPadding(Ui.dp(context, 4f).toInt(), Ui.dp(context, 4f).toInt(), 0, Ui.dp(context, 2f).toInt())
    }

    /** Columns for [n] numbers: tens, so a number is found where it is expected; twenties when tens would not fit. */
    private fun numberColumns(n: Int) = if (wide && n > 90) 20 else 10

    private fun showBooks() {
        verseCells = emptyList()
        title.text = booksTitle
        back.visibility = INVISIBLE
        prevChapter.visibility = GONE; nextChapter.visibility = GONE; footer.visibility = GONE
        val cols = if (wide) 8 else if (resources.configuration.screenWidthDp >= 700) 6 else 4
        val (old, new) = BookGroups.testaments(books.indices.toList()) { codes.getOrElse(it) { "" } }
        val cells = ArrayList<TextView>()
        for ((name, group) in listOf("Old Testament" to old, "New Testament" to new)) {
            if (group.isEmpty()) continue
            if (old.isNotEmpty() && new.isNotEmpty()) cells += heading(name)
            for (i in group) cells += cell(books[i], i == current) { showChapters(i) }.also { c ->
                // NAV-01: a soft genre tint, so law, history, wisdom, prophets, gospels and letters stand apart.
                // Each book reads as a little spine: a band of its genre colour down the left edge.
                BookGroups.genre(codes.getOrElse(i) { "" })?.let { g ->
                    if (i != current) (c.background as GradientDrawable).setColor(genreTint(g))
                    val spine = GradientDrawable().apply { cornerRadii = Ui.dp(context, 10f).let { r -> floatArrayOf(r, r, 0f, 0f, 0f, 0f, r, r) }; setColor(GENRE_COLOURS[g.ordinal % GENRE_COLOURS.size]) }
                    c.background = LayerDrawable(arrayOf(c.background, spine)).apply {
                        setLayerGravity(1, Gravity.START or Gravity.FILL_VERTICAL); setLayerWidth(1, Ui.dp(context, 7f).toInt())
                    }
                }
            }
        }
        fill(cols, cells)
    }

    private fun genreTint(g: BookGroups.Genre): Int {
        val hue = GENRE_COLOURS[g.ordinal % GENRE_COLOURS.size]
        val base = Ui.palette.cell
        val t = if (Ui.palette.dark) 0.28f else 0.32f
        fun ch(shift: Int) = (((base shr shift) and 255) * (1 - t) + ((hue shr shift) and 255) * t).toInt()
        return (0xFF shl 24) or (ch(16) shl 16) or (ch(8) shl 8) or ch(0)
    }

    private companion object {
        const val HEADING = "heading"
        const val HOW = "Tap the first verse and the last, or slide across them"
        /** Hangs from just under the reference pill. */
        const val TOP_DP = 84f
        /** Catppuccin accents, one per genre in canonical order. */
        val GENRE_COLOURS = intArrayOf(0xFFDC8A78.toInt(), 0xFFDF8E1D.toInt(), 0xFF40A02B.toInt(), 0xFF8839EF.toInt(), 0xFFEA76CB.toInt(),
            0xFFD20F39.toInt(), 0xFFFE640B.toInt(), 0xFF1E66F5.toInt(), 0xFF179299.toInt(), 0xFF7287FD.toInt())
    }

    private fun showChapters(book: Int) {
        verseCells = emptyList()
        val list = chapters(book)
        if (list.size <= 1 && verses == null) { onPick(book, list.firstOrNull() ?: 1); return }
        if (list.size <= 1) { showVerses(book, list.firstOrNull() ?: 1); return }
        title.text = books[book]
        back.text = "All books"; back.setOnClickListener { showBooks() }
        back.visibility = VISIBLE
        prevChapter.visibility = GONE; nextChapter.visibility = GONE; footer.visibility = GONE
        val cols = if (resources.configuration.screenWidthDp >= 600) numberColumns(list.size) else 6
        // Chapters the chosen range touches stand out, like months holding chosen days.
        fun inRange(n: Int) = verses != null && rangeBook == book && start != null && n in start!!.first..(end ?: start!!).first
        fill(cols, list.map { n -> cell(n.toString(), inRange(n)) { if (verses != null) showVerses(book, n) else onPick(book, n) } })
    }

    /**
     * CLIP-02: the chapter's verses, laid out like the days of a month (ten to a row), with
     * arrows to the chapters either side. The first tap chooses where the passage starts, the
     * next where it ends, in this chapter or a later one, and the passage is taken; sliding from
     * one to the other does both. The range shows as one band, as in a good date range picker.
     * The button takes a single verse, or a range that was already chosen.
     */
    private fun showVerses(book: Int, chapter: Int) {
        shownBook = book; shownChapter = chapter
        val list = verses?.invoke(book, chapter).orEmpty()
        val chs = chapters(book)
        title.text = if (chs.size > 1) "${books[book]} $chapter" else books[book]
        back.text = "Chapters"; back.setOnClickListener { if (chs.size > 1) showChapters(book) else showBooks() }
        back.visibility = VISIBLE
        val i = chs.indexOf(chapter)
        prevChapter.visibility = if (chs.size > 1) VISIBLE else GONE; nextChapter.visibility = prevChapter.visibility
        prevChapter.alpha = if (i > 0) 1f else 0.3f; nextChapter.alpha = if (i in 0 until chs.lastIndex) 1f else 0.3f
        footer.visibility = VISIBLE
        verseColumns = numberColumns(list.size)
        shownVerses = list
        verseCells = list.map { n -> cell(n.toString(), false) { tapVerse(book, chapter, n) } }
        paintVerses()
        fill(verseColumns, verseCells, joined = true)
    }

    /** Shows the chosen range on the verses on screen and in the line below, without rebuilding the grid. */
    private fun paintVerses() {
        val mine = rangeBook == shownBook
        val s0 = start.takeIf { mine }; val e0 = (end ?: s0).takeIf { mine }
        summary.text = if (mine || start == null) rangeText() else HOW
        take.isEnabled = s0 != null
        take.alpha = if (take.isEnabled) 1f else 0.4f
        take.text = if (awaitingEnd && mine) "Just this verse" else takeLabel
        take.contentDescription = take.text
        verseCells.forEachIndexed { idx, c ->
            val here = shownChapter to shownVerses[idx]
            val inside = s0 != null && e0 != null && !before(here, s0) && !before(e0, here)
            paintVerse(c, shownVerses[idx], here == s0, here == e0, inside, rowStart = idx % verseColumns == 0,
                rowEnd = idx % verseColumns == verseColumns - 1 || idx == verseCells.lastIndex)
        }
    }

    /** A verse "day": the range's ends solid, the verses between them a soft band joined across the row. */
    private fun paintVerse(c: TextView, n: Int, first: Boolean, last: Boolean, inside: Boolean, rowStart: Boolean, rowEnd: Boolean) {
        val r = Ui.dp(context, 10f)
        val end = first || last
        val bg = c.background as GradientDrawable
        if (inside) {
            // Rounded only where the band begins or ends, or where a row wraps.
            val l = if (first || rowStart) r else 0f
            val rr = if (last || rowEnd) r else 0f
            bg.cornerRadii = floatArrayOf(l, l, rr, rr, rr, rr, l, l)
            bg.setColor(if (end) Ui.ACCENT else Ui.palette.cellOn)
            c.setTextColor(if (end) Ui.palette.card or 0xFF000000.toInt() else Ui.ACCENT)
        } else {
            bg.cornerRadius = r // also clears the band's own corners
            bg.setColor(Ui.palette.cell)
            c.setTextColor(Ui.INK)
        }
        c.contentDescription = "Verse $n" + when {
            first && last -> ", chosen"
            first -> ", first chosen"
            last -> ", last chosen"
            inside -> ", in the passage"
            else -> ""
        }
    }
}

/**
 * A name that never breaks inside a word (owner 2026-12-19: "Deuteronom / y"): the text shrinks
 * a little until its longest word fits the cell, and only spaces wrap ("Song of / Solomon").
 */
private class WholeWords(context: Context) : TextView(context) {
    private var baseSp = 0f
    private var fitted = 0; private var fittedText: CharSequence? = null
    override fun onMeasure(widthMeasureSpec: Int, heightMeasureSpec: Int) {
        val w = MeasureSpec.getSize(widthMeasureSpec) - paddingLeft - paddingRight
        if (baseSp == 0f) baseSp = textSize / resources.displayMetrics.scaledDensity
        if (w > 0 && MeasureSpec.getMode(widthMeasureSpec) != MeasureSpec.UNSPECIFIED && (w != fitted || text !== fittedText)) {
            // The grid measures each cell several times over as it settles its rows.
            fitted = w; fittedText = text
            val probe = Paint(paint).apply { textSize = baseSp * resources.displayMetrics.scaledDensity }
            val longest = text.split(' ').maxOfOrNull { probe.measureText(it) } ?: 0f
            val sp = if (longest > w) (baseSp * w / longest * 0.97f).coerceAtLeast(10f) else baseSp
            if (abs(textSize - sp * resources.displayMetrics.scaledDensity) > 0.5f) setTextSize(TypedValue.COMPLEX_UNIT_SP, sp)
        }
        super.onMeasure(widthMeasureSpec, heightMeasureSpec)
    }
}
