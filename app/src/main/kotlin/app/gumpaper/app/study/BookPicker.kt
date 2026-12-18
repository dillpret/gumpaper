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
) : FrameLayout(context) {
    private val card = LinearLayout(context).apply {
        orientation = LinearLayout.VERTICAL
        val pad = Ui.dp(context, 18f).toInt()
        setPadding(pad, pad, pad, pad)
        background = GradientDrawable().apply { cornerRadius = Ui.dp(context, 16f); setColor(Ui.CARD) }
        elevation = Ui.dp(context, 8f)
        isClickable = true
    }
    private val title = Ui.title(context, "Books", 20f).apply { minHeight = Ui.dp(context, 48f).toInt() }
    private val grid = GridLayout(context)

    init {
        setBackgroundColor(if (Ui.palette.dark) 0x88000000.toInt() else 0x55000000)
        setOnClickListener { onClose() }
        card.addView(title)
        card.addView(ScrollView(context).apply { addView(grid) }, LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, 0, 1f))
        val m = Ui.dp(context, 32f).toInt()
        addView(card, LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.MATCH_PARENT).apply { setMargins(m, m * 2, m, m * 2) })
        showBooks()
    }

    private fun cell(label: String, highlighted: Boolean, onTap: () -> Unit): TextView = TextView(context).apply { typeface = app.gumpaper.app.Ui.font(context);
        text = label
        textSize = 15f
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
        title.text = "Books"
        val cols = if (resources.configuration.screenWidthDp > 900) 6 else 4
        val (old, new) = BookGroups.testaments(books.indices.toList()) { codes.getOrElse(it) { "" } }
        val cells = ArrayList<TextView>()
        for ((name, group) in listOf("Old Testament" to old, "New Testament" to new)) {
            if (group.isEmpty()) continue
            if (old.isNotEmpty() && new.isNotEmpty()) cells += heading(name)
            for (i in group) cells += cell(books[i], i == current) { showChapters(i) }.also { c ->
                // NAV-01: a soft genre tint, so law, history, wisdom, prophets, gospels and letters stand apart.
                if (i != current) BookGroups.genre(codes.getOrElse(i) { "" })?.let { g -> (c.background as GradientDrawable).setColor(genreTint(g)) }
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
        if (list.size <= 1) { onPick(book, list.firstOrNull() ?: 1); return }
        title.text = books[book]
        title.setOnClickListener { showBooks() }
        val cols = if (resources.configuration.screenWidthDp > 900) 10 else 6
        fill(cols, list.map { n -> cell(n.toString(), false) { onPick(book, n) } })
    }
}
