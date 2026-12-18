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

/**
 * The reference pill's grids (NAV-01): Bible books in canonical order, then the chosen book's
 * chapters. Tapping outside the card closes it.
 */
class BookPicker(
    context: Context,
    private val books: List<String>,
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

    private fun cell(label: String, highlighted: Boolean, onTap: () -> Unit): TextView = TextView(context).apply {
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
            width = 0; columnSpec = GridLayout.spec(GridLayout.UNDEFINED, 1f); setMargins(gap, gap, gap, gap)
        })
    }

    private fun showBooks() {
        title.text = "Books"
        val cols = if (resources.configuration.screenWidthDp > 900) 6 else 4
        fill(cols, books.mapIndexed { i, name -> cell(name, i == current) { showChapters(i) } })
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
