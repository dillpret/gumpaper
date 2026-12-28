package app.gumpaper.app.bag

import android.content.Context
import android.graphics.drawable.GradientDrawable
import android.view.Gravity
import android.view.View
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.TextView
import app.gumpaper.app.ui.Ui

/**
 * The workshop's "Make new" card (owner, 2026-12-19: a row of make buttons along the bottom
 * won't scale as stationery types are added). One button opens this card; things are grouped
 * under short headings (writing tools, holders, books), each shown as itself with its name
 * underneath, so a new type is one more cell in its group rather than one more button on the table.
 */
class MakeCard(context: Context, private val art: ToolArt, groups: List<Group>, private val onPick: () -> Unit) : LinearLayout(context) {
    class Entry(val what: MakeIcon.What, val name: String, val make: () -> Unit)
    class Group(val heading: String, val entries: List<Entry>)

    init {
        orientation = VERTICAL
        val pad = Ui.dp(context, 18f).toInt()
        setPadding(pad, pad * 3 / 4, pad, pad)
        background = GradientDrawable().apply { cornerRadius = Ui.dp(context, 18f); setColor(Ui.CARD); setStroke(Ui.dp(context, 1f).toInt(), Ui.palette.line) }
        elevation = Ui.dp(context, 12f)
        addView(TextView(context).apply { typeface = Ui.font(context); text = "Make new"; textSize = 20f; setTextColor(Ui.INK); isAccessibilityHeading = true })
        val rows = LinearLayout(context).apply { orientation = VERTICAL }
        var room = 0; var line: LinearLayout? = null
        for (g in groups) {
            // Short groups share a row, so the card stays shorter than the table it opens over.
            val need = g.entries.size.coerceAtMost(COLUMNS)
            val into = line?.takeIf { need <= room } ?: LinearLayout(context).apply { orientation = HORIZONTAL }.also { line = it; room = COLUMNS; rows.addView(it, LayoutParams(LayoutParams.WRAP_CONTENT, LayoutParams.WRAP_CONTENT)) }
            val block = LinearLayout(context).apply { orientation = VERTICAL }
            into.addView(block, LayoutParams(LayoutParams.WRAP_CONTENT, LayoutParams.WRAP_CONTENT).apply { if (room < COLUMNS) leftMargin = pad })
            room -= need
            block.addView(TextView(context).apply { typeface = Ui.font(context); text = g.heading; textSize = 14f; setTextColor(Ui.INK); alpha = 0.72f; isAccessibilityHeading = true },
                LayoutParams(LayoutParams.WRAP_CONTENT, LayoutParams.WRAP_CONTENT).apply { topMargin = pad * 2 / 3; bottomMargin = pad / 4 })
            // Rows of up to [COLUMNS] fixed-width cells (a GridLayout collapsed to one column in a popup).
            for (chunk in g.entries.chunked(COLUMNS)) block.addView(LinearLayout(context).apply {
                orientation = HORIZONTAL
                for (e in chunk) addView(cell(e), LayoutParams(Ui.dp(context, CELL_W).toInt(), LayoutParams.WRAP_CONTENT).apply {
                    val m = Ui.dp(context, 4f).toInt(); setMargins(m, m, m, m)
                })
            }, LayoutParams(LayoutParams.WRAP_CONTENT, LayoutParams.WRAP_CONTENT)) // A vertical parent's default is match_parent, which squeezed the rows to the title's width.
        }
        // On a low screen the rest scrolls.
        addView(ScrollView(context).apply { isVerticalFadingEdgeEnabled = true; addView(rows) }, LayoutParams(LayoutParams.WRAP_CONTENT, LayoutParams.WRAP_CONTENT))
    }

    private fun cell(e: Entry): View = LinearLayout(context).apply {
        orientation = VERTICAL; gravity = Gravity.CENTER_HORIZONTAL
        val p = Ui.dp(context, 8f).toInt(); setPadding(p, p, p, p)
        background = GradientDrawable().apply { cornerRadius = Ui.dp(context, 14f); setColor(Ui.palette.cell) }
        isClickable = true; isFocusable = true
        contentDescription = "New ${e.name.lowercase()}"
        minimumHeight = Ui.dp(context, 48f).toInt()
        val iw = Ui.dp(context, CELL_W - 20f).toInt(); val ih = Ui.dp(context, 34f).toInt()
        addView(View(context).apply { background = MakeIcon(art, e.what, iw, ih); importantForAccessibility = IMPORTANT_FOR_ACCESSIBILITY_NO }, LayoutParams(iw, ih))
        addView(TextView(context).apply {
            typeface = Ui.font(context); text = e.name; textSize = 13f; setTextColor(Ui.INK); gravity = Gravity.CENTER
            importantForAccessibility = IMPORTANT_FOR_ACCESSIBILITY_NO
        }, LayoutParams(LayoutParams.WRAP_CONTENT, LayoutParams.WRAP_CONTENT).apply { topMargin = p / 2 })
        setOnClickListener { onPick(); e.make() }
    }

    companion object {
        const val COLUMNS = 7
        const val CELL_W = 96f
    }
}
