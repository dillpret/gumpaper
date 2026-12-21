package app.gumpaper.app.study

import android.content.Context
import android.graphics.drawable.GradientDrawable
import android.view.Gravity
import android.widget.FrameLayout
import android.widget.GridLayout
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.TextView
import app.gumpaper.app.Ui
import app.gumpaper.core.nav.BookGroups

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
     * CLIP-02: when set, a chapter opens its verses, and a verse is picked instead of the chapter.
     * Returns the chapter's verse numbers.
     */
    private val verses: ((book: Int, chapter: Int) -> List<Int>)? = null,
    private val onPickVerse: ((book: Int, chapter: Int, verse: Int) -> Unit)? = null,
    /** Shown above the grid (the clipping picker's Bible chooser), or null. */
    header: android.view.View? = null,
    titleText: String = "Books",
    /** Shares chapters of the book on screen as PDF or PNG (EXPORT-04). */
    private val onShare: (() -> Unit)? = null,
) : FrameLayout(context) {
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
    private val grid = GridLayout(context)

    /** A scroll that grows with its grid up to most of the screen, so a short list is a short card. */
    private inner class Scroll : ScrollView(context) {
        override fun onMeasure(widthMeasureSpec: Int, heightMeasureSpec: Int) {
            val max = (resources.displayMetrics.heightPixels * 0.62f).toInt()
            super.onMeasure(widthMeasureSpec, MeasureSpec.makeMeasureSpec(max, MeasureSpec.AT_MOST))
        }
    }

    init {
        setBackgroundColor(if (Ui.palette.dark) 0x88000000.toInt() else 0x55000000)
        setOnClickListener { onClose() }
        val head = LinearLayout(context).apply { orientation = LinearLayout.HORIZONTAL; gravity = Gravity.CENTER_VERTICAL }
        head.addView(back, LinearLayout.LayoutParams(LinearLayout.LayoutParams.WRAP_CONTENT, LinearLayout.LayoutParams.WRAP_CONTENT))
        head.addView(title, LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f))
        val share = onShare?.let { go -> Ui.iconTextPill(context, app.gumpaper.app.IconDrawable.Icon.SHARE, "Share") { go() } }
        if (share != null) head.addView(share, LinearLayout.LayoutParams(LinearLayout.LayoutParams.WRAP_CONTENT, LinearLayout.LayoutParams.WRAP_CONTENT))
        else head.addView(android.view.View(context), LinearLayout.LayoutParams(Ui.dp(context, 48f).toInt(), 1))
        card.addView(head)
        header?.let { card.addView(it, LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT).apply { bottomMargin = Ui.dp(context, 6f).toInt() }) }
        card.addView(Scroll().apply { addView(grid) }, LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT))
        val m = Ui.dp(context, 32f).toInt()
        // Hangs from just under the reference pill, as wide as it needs, never a full-screen sheet.
        addView(card, LayoutParams(kotlin.math.min(Ui.dp(context, 860f).toInt(), resources.displayMetrics.widthPixels - 2 * m), LayoutParams.WRAP_CONTENT, Gravity.TOP or Gravity.CENTER_HORIZONTAL).apply { topMargin = Ui.dp(context, 84f).toInt() })
        showBooks()
    }

    private fun cell(label: String, highlighted: Boolean, onTap: () -> Unit): TextView = WholeWords(context).apply { typeface = app.gumpaper.app.Ui.font(context);
        text = label
        textSize = 16f
        setTextColor(if (highlighted) Ui.ACCENT else Ui.INK)
        gravity = Gravity.CENTER
        val p = Ui.dp(context, 10f).toInt()
        setPadding(p, p, p, p)
        minHeight = Ui.dp(context, 48f).toInt() // ACC-01
        background = GradientDrawable().apply { cornerRadius = Ui.dp(context, 10f); setColor(if (highlighted) Ui.palette.cellOn else Ui.palette.cell) }
        setOnClickListener { onTap() }
    }

    private fun fill(columns: Int, cells: List<TextView>) {
        grid.removeAllViews()
        grid.columnCount = columns
        val gap = Ui.dp(context, 4f).toInt()
        for (c in cells) grid.addView(c, GridLayout.LayoutParams().apply {
            width = 0; setMargins(gap, gap, gap, gap)
            columnSpec = if (c.tag == HEADING) GridLayout.spec(0, columns, 1f) else GridLayout.spec(GridLayout.UNDEFINED, 1f)
        })
    }

    private fun heading(text: String) = TextView(context).apply { typeface = app.gumpaper.app.Ui.font(context);
        this.text = text; tag = HEADING; textSize = 14f; setTextColor(Ui.ACCENT)
        setPadding(Ui.dp(context, 4f).toInt(), Ui.dp(context, 10f).toInt(), 0, Ui.dp(context, 2f).toInt())
    }

    private fun showBooks() {
        title.text = booksTitle
        back.visibility = INVISIBLE
        val cols = if (resources.configuration.screenWidthDp > 900) 6 else 4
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
                    c.background = android.graphics.drawable.LayerDrawable(arrayOf(c.background, spine)).apply {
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
        /** Catppuccin accents, one per genre in canonical order. */
        val GENRE_COLOURS = intArrayOf(0xFFDC8A78.toInt(), 0xFFDF8E1D.toInt(), 0xFF40A02B.toInt(), 0xFF8839EF.toInt(), 0xFFEA76CB.toInt(),
            0xFFD20F39.toInt(), 0xFFFE640B.toInt(), 0xFF1E66F5.toInt(), 0xFF179299.toInt(), 0xFF7287FD.toInt())
    }

    private fun showChapters(book: Int) {
        val list = chapters(book)
        if (list.size <= 1 && verses == null) { onPick(book, list.firstOrNull() ?: 1); return }
        if (list.size <= 1) { showVerses(book, list.firstOrNull() ?: 1); return }
        title.text = books[book]
        back.text = "All books"; back.setOnClickListener { showBooks() }
        back.visibility = VISIBLE
        val cols = if (resources.configuration.screenWidthDp > 900) 10 else 6
        fill(cols, list.map { n -> cell(n.toString(), false) { if (verses != null) showVerses(book, n) else onPick(book, n) } })
    }

    /** CLIP-02: the chapter's verses; a tap picks where the clipping starts. */
    private fun showVerses(book: Int, chapter: Int) {
        val list = verses?.invoke(book, chapter).orEmpty()
        title.text = "${books[book]} $chapter"
        back.text = "Chapters"; back.setOnClickListener { if (chapters(book).size > 1) showChapters(book) else showBooks() }
        back.visibility = VISIBLE
        val cols = if (resources.configuration.screenWidthDp > 900) 12 else 8
        fill(cols, list.map { n -> cell(n.toString(), false) { onPickVerse?.invoke(book, chapter, n) } })
    }
}

/**
 * A name that never breaks inside a word (owner 2026-12-19: "Deuteronom / y"): the text shrinks
 * a little until its longest word fits the cell, and only spaces wrap ("Song of / Solomon").
 */
private class WholeWords(context: android.content.Context) : TextView(context) {
    private var baseSp = 0f
    override fun onMeasure(widthMeasureSpec: Int, heightMeasureSpec: Int) {
        val w = MeasureSpec.getSize(widthMeasureSpec) - paddingLeft - paddingRight
        if (baseSp == 0f) baseSp = textSize / resources.displayMetrics.scaledDensity
        if (w > 0 && MeasureSpec.getMode(widthMeasureSpec) != MeasureSpec.UNSPECIFIED) {
            val probe = android.graphics.Paint(paint).apply { textSize = baseSp * resources.displayMetrics.scaledDensity }
            val longest = text.split(' ').maxOfOrNull { probe.measureText(it) } ?: 0f
            val sp = if (longest > w) (baseSp * w / longest * 0.97f).coerceAtLeast(10f) else baseSp
            if (kotlin.math.abs(textSize - sp * resources.displayMetrics.scaledDensity) > 0.5f) setTextSize(android.util.TypedValue.COMPLEX_UNIT_SP, sp)
        }
        super.onMeasure(widthMeasureSpec, heightMeasureSpec)
    }
}
