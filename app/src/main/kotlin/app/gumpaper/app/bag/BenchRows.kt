package app.gumpaper.app.bag

import android.content.Context
import android.graphics.drawable.GradientDrawable
import android.view.Gravity
import android.view.View
import android.view.View.GONE
import android.view.View.IMPORTANT_FOR_ACCESSIBILITY_NO
import android.view.View.VISIBLE
import android.widget.LinearLayout
import android.widget.SeekBar
import android.widget.TextView
import app.gumpaper.app.ui.BuildInTurn
import app.gumpaper.app.ui.ColourPicker
import app.gumpaper.app.ui.HelpDot
import app.gumpaper.app.ui.IconDrawable
import app.gumpaper.app.ui.SwatchBox
import app.gumpaper.app.ui.Ui

/** The rows of controls on a stationery bench (UX-14), shared by the pens' bench and the pads'. */
class BenchRows(private val context: Context, private val controls: LinearLayout) {
    /** The group card that rows are being added to (F9: controls are grouped under named cards). */
    var target: LinearLayout = controls
        private set

    private val inTurn = BuildInTurn(controls, atOnce = 1)
    private var opened = false

    /** Empties the bench for new controls. The first time they appear in turn, top first; a rebuild is all at once. */
    fun clear() { if (opened) inTurn.restart(); opened = true; controls.removeAllViews(); target = controls }

    /** A named group: a paper card on the bench that holds the [rows] added in it (F9). */
    fun group(name: String, rows: () -> Unit) = inTurn.add { startGroup(name); rows() }

    private fun startGroup(name: String) {
        val pad = Ui.dp(context, 14f).toInt()
        val card = LinearLayout(context).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(pad, pad * 3 / 4, pad, pad)
            background = GradientDrawable().apply {
                cornerRadius = Ui.dp(context, 16f); setColor(Ui.CARD); setStroke(Ui.dp(context, 1f).toInt(), Ui.palette.line)
            }
            addView(TextView(context).apply {
                typeface = Ui.font(context); textSize = 16f; setTextColor(Ui.INK); text = name
                isFocusable = true; isAccessibilityHeading = true
            })
        }
        controls.addView(card, LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT).apply { bottomMargin = Ui.dp(context, 10f).toInt() })
        target = card
    }

    fun mark(v: View, on: Boolean) {
        (v.background as? GradientDrawable)?.setStroke(Ui.dp(context, if (on) 2.5f else 1f).toInt(), if (on) Ui.ACCENT else Ui.palette.line)
        v.isSelected = on
    }

    /**
     * A row's heading: a small drawn icon and a short name (UX-13: the bench has room, and names
     * like "Strongest colour" aren't simple enough for an icon alone), with the value at the end.
     */
    fun heading(icon: IconDrawable.Icon?, name: String, value: TextView? = null, help: String? = null) {
        val more = help?.let { TextView(context).apply { typeface = Ui.font(context); textSize = 13.5f; setTextColor(Ui.INK); alpha = 0.8f; text = it; visibility = GONE } }
        target.addView(LinearLayout(context).apply {
        orientation = LinearLayout.HORIZONTAL; gravity = Gravity.CENTER_VERTICAL
        setPadding(0, Ui.dp(context, 12f).toInt(), 0, Ui.dp(context, 4f).toInt())
        val s = Ui.dp(context, 20f).toInt()
        if (icon != null) addView(View(context).apply { background = IconDrawable(icon, s, Ui.INK); importantForAccessibility = IMPORTANT_FOR_ACCESSIBILITY_NO }, LinearLayout.LayoutParams(s, s))
        addView(TextView(context).apply { typeface = Ui.font(context); textSize = 14f; setTextColor(Ui.INK); alpha = 0.85f; text = name },
            LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f).apply { if (icon != null) leftMargin = Ui.dp(context, 8f).toInt() })
        if (value != null) addView(value, LinearLayout.LayoutParams(LinearLayout.LayoutParams.WRAP_CONTENT, LinearLayout.LayoutParams.WRAP_CONTENT))
        if (more != null) addView(HelpDot(context, name) { more.visibility = if (more.visibility == VISIBLE) GONE else VISIBLE }, LinearLayout.LayoutParams(Ui.dp(context, 48f).toInt(), Ui.dp(context, 40f).toInt()))
        })
        more?.let { target.addView(it) }
    }

    fun slider(icon: IconDrawable.Icon?, name: String, lo: Float, hi: Float, value: Float, fmt: String, scale: Float = 1f, help: String? = null, change: (Float, Boolean) -> Unit) {
        // Only the number shows, beside the drawn heading.
        val label = TextView(context).apply { typeface = Ui.font(context); setTextColor(Ui.INK); textSize = 14f }
        fun v(p: Int) = lo + (hi - lo) * p / 1000f
        fun show(x: Float) { label.text = fmt.format(x * scale) }
        show(value)
        heading(icon, name, label, help)
        target.addView(SeekBar(context).apply {
            contentDescription = name
            max = 1000; progress = (((value - lo) / (hi - lo)) * 1000).toInt().coerceIn(0, 1000)
            setOnSeekBarChangeListener(object : SeekBar.OnSeekBarChangeListener {
                override fun onProgressChanged(sb: SeekBar, p: Int, fromUser: Boolean) { if (fromUser) { show(v(p)); change(v(p), false) } }
                override fun onStartTrackingTouch(sb: SeekBar) {}
                override fun onStopTrackingTouch(sb: SeekBar) { change(v(sb.progress), true) }
            })
        })
    }

    /** Choices shown as little pieces with their names, [per] to a row, the chosen one marked. */
    fun <T> cells(options: List<Pair<T, View>>, per: Int, chosen: () -> T, mark: (View, Boolean) -> Unit): () -> Unit {
        val g = Ui.dp(context, 8f).toInt()
        options.chunked(per).forEach { some ->
            target.addView(LinearLayout(context).apply {
                orientation = LinearLayout.HORIZONTAL
                for (i in 0 until per) addView(some.getOrNull(i)?.second ?: View(context), LinearLayout.LayoutParams(0, Ui.dp(context, 78f).toInt(), 1f).apply { if (i < per - 1) rightMargin = g })
            }, LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT).apply { bottomMargin = g })
        }
        val show = { options.forEach { (v, cell) -> mark(cell, v == chosen()) } }
        show()
        return show
    }

    /** The colours to choose from (UX-14): this bench's [own], then the swatch [box], then the mixer. */
    fun colours(name: String, box: SwatchBox, own: () -> List<Int>, now: () -> Int, use: (Int, Boolean) -> Unit) {
        target.addView(ColourPicker(context, name, box, own, now, use = use), LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT))
    }
}
