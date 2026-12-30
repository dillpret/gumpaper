package app.gumpaper.app.create

import android.content.Context
import android.graphics.Canvas
import android.graphics.Typeface
import android.graphics.drawable.GradientDrawable
import android.graphics.drawable.InsetDrawable
import android.text.TextPaint
import android.text.TextUtils
import android.view.Gravity
import android.view.View
import android.view.ViewGroup.LayoutParams.MATCH_PARENT
import android.view.ViewGroup.LayoutParams.WRAP_CONTENT
import android.widget.HorizontalScrollView
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.SeekBar
import android.widget.Switch
import android.widget.TextView
import app.gumpaper.app.ui.BuildInTurn
import app.gumpaper.app.ui.HelpDot
import app.gumpaper.app.ui.Ui
import kotlin.math.min
import kotlin.math.roundToInt

/**
 * The options of a binding workshop, one under another (CREATE-08): each has a heading in words, a
 * faint "?" that explains it, and samples, colours, a slider or a switch to pick from (owner rule,
 * 2026-12-18: words where a choice is permanent). [B] is the binding being chosen, [now] how it
 * stands, and [change] makes a choice. Bibles and notebooks both use these.
 */
internal class OptionRows<B>(private val context: Context, private val now: () -> B, private val change: ((B) -> B) -> Unit) {
    private val column = LinearLayout(context).apply { orientation = LinearLayout.VERTICAL }
    private val inTurn = BuildInTurn(column, atOnce = 2)
    private val gap = Ui.dp(context, 10f).toInt()
    private val refreshers = ArrayList<() -> Unit>()
    val view = ScrollView(context).apply { addView(column); isVerticalScrollBarEnabled = true }
    /** A typeface by its id, for samples of type. */
    var face: (String) -> Typeface? = { null }

    init { column.setPadding(gap * 2, 0, gap * 2, gap * 3) }

    /** Shows how the binding stands now. */
    fun refresh() = refreshers.forEach { it() }
    fun onRefresh(act: () -> Unit) { refreshers += act; act() }

    /** A group heading in words (owner, 2026-12-18), its [rows] built when their turn comes. */
    fun group(title: String, rows: () -> Unit) = inTurn.add {
        column.addView(words(title, 19f), LinearLayout.LayoutParams(WRAP_CONTENT, WRAP_CONTENT).apply { topMargin = gap * 2 + gap / 2 })
        rows()
    }

    fun explain(text: String) { column.addView(quiet(text)) }

    private fun words(text: String, size: Float) = TextView(context).apply { typeface = Ui.font(context); textSize = size; setTextColor(Ui.INK); this.text = text }
    private fun quiet(text: String) = words(text, 13.5f).apply { alpha = 0.72f; setPadding(0, 0, 0, gap / 2) }

    /**
     * One option: its [name], an optional value or switch at the [end] of that row, and a "?" that
     * opens its [help] underneath. While it has no meaning ([enabled]) it is dimmed, or gone when [hides].
     */
    private fun option(name: String, help: String, enabled: (B) -> Boolean, hides: Boolean, control: View?, value: View? = null, end: View? = null) {
        val box = LinearLayout(context).apply { orientation = LinearLayout.VERTICAL; tag = name }
        val row = LinearLayout(context).apply { orientation = LinearLayout.HORIZONTAL; gravity = Gravity.CENTER_VERTICAL }
        val helpText = quiet(help).apply { visibility = View.GONE }
        val square = Ui.dp(context, 48f).toInt()
        row.addView(words(name, 15.5f), LinearLayout.LayoutParams(WRAP_CONTENT, WRAP_CONTENT).apply { topMargin = gap / 2 })
        row.addView(HelpDot(context, name) { helpText.visibility = if (helpText.visibility == View.VISIBLE) View.GONE else View.VISIBLE }, LinearLayout.LayoutParams(square, square))
        if (value != null) row.addView(value)
        if (end != null) { row.addView(View(context), LinearLayout.LayoutParams(0, 1, 1f)); row.addView(end, LinearLayout.LayoutParams(WRAP_CONTENT, square)) }
        box.addView(row, LinearLayout.LayoutParams(MATCH_PARENT, WRAP_CONTENT).apply { topMargin = gap / 2 })
        box.addView(helpText)
        if (control != null) box.addView(control, LinearLayout.LayoutParams(MATCH_PARENT, WRAP_CONTENT))
        column.addView(box, LinearLayout.LayoutParams(MATCH_PARENT, WRAP_CONTENT))
        onRefresh { showUse(enabled(now()), box, hides, listOfNotNull(control, end)) }
    }

    private fun showUse(on: Boolean, box: View, hides: Boolean, controls: List<View>) {
        box.visibility = if (on || !hides) View.VISIBLE else View.GONE
        for (v in controls) { v.alpha = if (on) 1f else 0.4f; v.isEnabled = on }
    }

    /** Opens the "?" help of option [name] and scrolls it into view (for checks and screenshots). */
    fun openHelp(name: String) {
        inTurn.finish()
        val box = column.findViewWithTag<LinearLayout>(name) ?: return
        val row = box.getChildAt(0) as LinearLayout
        row.getChildAt(1).performClick()
        view.post { view.smoothScrollTo(0, (box.top - gap * 4).coerceAtLeast(0)) }
    }

    /** A choice drawn as samples ([BindSample], by [kind]), each named underneath. */
    fun choice(kind: String, name: String, help: String, values: List<Pair<String, String>>, get: (B) -> String,
        enabled: (B) -> Boolean = { true }, hides: Boolean = false, set: (B, String) -> B) {
        val row = LinearLayout(context).apply { orientation = LinearLayout.HORIZONTAL; setPadding(0, 0, 0, gap / 3) }
        // Every chip in a row is the same width, and a row whose names need two lines gives them
        // all two (owner, 2026-12-19: captions were cut to "In the", and a longer typeface name
        // made its chip odd one out).
        val paint = TextPaint().apply { typeface = Ui.font(context); textSize = Ui.dp(context, 12.5f) }
        val chipW = Ui.dp(context, 100f).toInt()
        val lines = if (values.any { paint.measureText(it.second) > chipW - gap }) 2 else 1
        val chips = values.map { (v, caption) ->
            val chip = chip("$name: $caption") { if (enabled(now())) change { b -> set(b, v) } }
            chip.orientation = LinearLayout.VERTICAL; chip.gravity = Gravity.CENTER_HORIZONTAL
            chip.setPadding(gap / 2, gap / 2, gap / 2, gap / 2)
            chip.addView(Sample(context, kind, v, if (kind == "family") face(v) else null), LinearLayout.LayoutParams(Ui.dp(context, 60f).toInt(), Ui.dp(context, 40f).toInt()))
            chip.addView(words(caption, 12.5f).apply {
                gravity = Gravity.CENTER; setLines(lines); ellipsize = TextUtils.TruncateAt.END
            }, LinearLayout.LayoutParams(MATCH_PARENT, WRAP_CONTENT))
            row.addView(chip, LinearLayout.LayoutParams(chipW, WRAP_CONTENT).apply { rightMargin = gap / 2 })
            v to chip
        }
        option(name, help, enabled, hides, sideways(row))
        onRefresh { chips.forEach { (v, c) -> mark(c, get(now()) == v) } }
    }

    private fun sideways(row: View) = HorizontalScrollView(context).apply { isHorizontalScrollBarEnabled = false; addView(row) }

    /** An empty chip to press, for a sample and its name. */
    fun chip(described: String, act: () -> Unit) = LinearLayout(context).apply {
        contentDescription = described
        background = GradientDrawable().apply { cornerRadius = Ui.dp(context, 14f); setColor(Ui.palette.pill) }
        isClickable = true
        setOnClickListener { act() }
    }

    /** Rings [chip] when it is the one chosen. */
    fun mark(chip: View, on: Boolean) {
        ((chip.background as? InsetDrawable)?.drawable ?: chip.background).let { it as GradientDrawable }.setStroke(Ui.dp(context, if (on) 2.5f else 1f).toInt(), if (on) Ui.ACCENT else Ui.palette.line)
        chip.isSelected = on
    }

    fun toggle(name: String, help: String, get: (B) -> Boolean, enabled: (B) -> Boolean = { true }, hides: Boolean = false, set: (B, Boolean) -> B) {
        @Suppress("UseSwitchCompatOrMaterialCode")
        val sw = Switch(context).apply { contentDescription = name }
        sw.setOnCheckedChangeListener { _, on -> if (on != get(now())) change { b -> set(b, on) } }
        option(name, help, enabled, hides, control = null, end = sw)
        onRefresh { if (sw.isChecked != get(now())) sw.isChecked = get(now()) }
    }

    /** A range of sizes in steps, and how one is [show]n in words. */
    class Range(val min: Double, val max: Double, val step: Double, val show: (Double) -> String)

    /** [sliding] hears when a finger takes hold of the slider and lets it go. */
    var sliding: (Boolean) -> Unit = {}

    fun slider(name: String, help: String, range: Range, get: (B) -> Double, enabled: (B) -> Boolean = { true }, hides: Boolean = false, set: (B, Double) -> B) {
        val value = words("", 14f).apply { alpha = 0.8f }
        val steps = ((range.max - range.min) / range.step).roundToInt()
        val bar = SeekBar(context).apply {
            max = steps; contentDescription = name; minimumHeight = Ui.dp(context, 48f).toInt()
            setOnSeekBarChangeListener(object : SeekBar.OnSeekBarChangeListener {
                override fun onProgressChanged(sb: SeekBar, p: Int, fromUser: Boolean) { if (fromUser) change { b -> set(b, range.min + p * range.step) } }
                override fun onStartTrackingTouch(sb: SeekBar) = sliding(true)
                override fun onStopTrackingTouch(sb: SeekBar) = sliding(false)
            })
        }
        option(name, help, enabled, hides, bar, value = value)
        onRefresh {
            val v = get(now())
            value.text = range.show(v)
            val p = ((v - range.min) / range.step).roundToInt().coerceIn(0, steps)
            if (bar.progress != p) bar.progress = p
        }
    }

    fun swatches(name: String, help: String, colours: List<Int>, get: (B) -> Int, enabled: (B) -> Boolean = { true }, hides: Boolean = false, set: (B, Int) -> B) {
        val row = LinearLayout(context).apply { orientation = LinearLayout.HORIZONTAL }
        val size = Ui.dp(context, 48f).toInt()
        val chips = colours.map { c ->
            val chip = View(context).apply {
                contentDescription = "$name ${Integer.toHexString(c)}"
                background = InsetDrawable(GradientDrawable().apply { shape = GradientDrawable.OVAL; setColor(c or 0xFF000000.toInt()) }, Ui.dp(context, 4f).toInt())
                setOnClickListener { if (enabled(now())) change { b -> set(b, c) } }
            }
            row.addView(chip, LinearLayout.LayoutParams(size, size))
            c to chip
        }
        option(name, help, enabled, hides, sideways(row))
        onRefresh { chips.forEach { (c, v) -> mark(v, get(now()) == c) } }
    }

    /** A drawn option sample. */
    private class Sample(context: Context, private val kind: String, private val value: String, private val face: Typeface?) : View(context) {
        override fun onDraw(canvas: Canvas) {
            val k = min(width / BindSample.W, height / BindSample.H)
            canvas.save()
            canvas.translate((width - BindSample.W * k) / 2, (height - BindSample.H * k) / 2); canvas.scale(k, k)
            if (!PageSample.draw(canvas, kind, value, Ui.INK)) BindSample.draw(canvas, kind, value, Ui.INK, face)
            canvas.restore()
        }
    }
}
