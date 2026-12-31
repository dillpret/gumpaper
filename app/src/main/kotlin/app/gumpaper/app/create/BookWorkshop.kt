package app.gumpaper.app.create

import android.annotation.SuppressLint
import android.content.Context
import android.content.res.Configuration
import android.graphics.Canvas
import android.graphics.Typeface
import android.graphics.drawable.GradientDrawable
import android.view.Gravity
import android.view.View
import android.widget.FrameLayout
import android.widget.LinearLayout
import android.widget.TextView
import app.gumpaper.app.graph.AppGraph
import app.gumpaper.app.graph.TrialDesk
import app.gumpaper.app.ui.HardToRead
import app.gumpaper.app.ui.IconDrawable
import app.gumpaper.app.ui.SwatchBox
import app.gumpaper.app.ui.Ui
import app.gumpaper.core.model.Book
import app.gumpaper.core.model.Legible

/**
 * What the workshops for a Bible and for a notebook share (CREATE-02 to CREATE-06): the options on
 * the left with the main action always in reach under them, the live sample on the right with its
 * controls, and "Try it full screen". Dillon, 2026-12-30: the notebook's had none of the Bible's
 * tools, so there is one workshop now, and each kind of book adds its options and its sample.
 *
 * A subclass calls [lay] once it is ready itself.
 */
@SuppressLint("ViewConstructor")
abstract class BookWorkshop<B : Any>(context: Context, protected val graph: AppGraph, val draft: Book, start: B, box: SwatchBox, /** Null where there is nothing to try full screen. */ private val tryOuts: TryOuts?) : FrameLayout(context) {
    /** The words round the options. */
    protected class Words(val title: String, val about: String, val look: String, val bind: String)

    /** The choices as they stand, saved to the draft at every change (CREATE-03). */
    var binding: B = start
        private set
    protected var changed = false
        private set
    private val gap = Ui.dp(context, 10f).toInt()
    internal val rows = OptionRows(context, box, { binding }, ::change)

    /** The sample beside the options. */
    abstract val preview: SamplePane

    /** Saves [b] behind with everything else, so it is kept trying while storage is full (SAVE-06). */
    protected abstract fun keep(b: B)
    /** [b] as it is to stand: choices that follow from others are brought in line. */
    protected open fun settled(b: B): B = b
    /** The choices went from [was] to what they are now. */
    protected abstract fun redraw(was: B)
    protected abstract fun options()
    protected abstract fun isNight(b: B): Boolean
    protected abstract fun withLook(night: Boolean): B
    /** A scrap of paper in the light or dark look, [w] by [h] pixels. */
    protected abstract fun drawLook(c: Canvas, night: Boolean, w: Float, h: Float)
    protected abstract fun confirmBind()
    /** The colours that have to be made out on [b]'s paper, as far as they are printed. */
    protected abstract fun printed(b: B): List<Printed<B>>
    protected abstract fun paperOf(b: B): Int

    /** A colour printed on the paper (or on [paper]), and the [least] contrast at which it can be made out ([Legible]). */
    class Printed<B>(val name: String, val least: Double, val get: (B) -> Int, val paper: ((B) -> Int)? = null, val set: (B, Int) -> B)
    /** What the full-screen sample is made of, or null while there is no text to print it with. */
    protected abstract fun trying(): TrialDesk.Trying?

    // ---- Laying it out ----

    /** Builds the workshop; without [later] there is nowhere else to go (first launch). */
    protected fun lay(words: Words, later: (() -> Unit)?) {
        isClickable = true
        setBackgroundColor(Ui.DESK)
        val row = LinearLayout(context).apply { orientation = LinearLayout.HORIZONTAL }
        row.addView(optionColumn(words, later), LinearLayout.LayoutParams(0, LayoutParams.MATCH_PARENT, 0.36f))
        val box = FrameLayout(context)
        box.addView(preview, LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.MATCH_PARENT))
        addControls(box)
        // Above the hint at the foot of the sample.
        box.addView(hard, LayoutParams(Ui.dp(context, 460f).toInt(), LayoutParams.WRAP_CONTENT, Gravity.BOTTOM or Gravity.CENTER_HORIZONTAL).apply { bottomMargin = gap * 8 })
        rows.onRefresh { hard.say(inWords(lost(binding).map { it.name })?.let { "Hard to see on this paper: $it." }) }
        row.addView(box, LinearLayout.LayoutParams(0, LayoutParams.MATCH_PARENT, 0.64f))
        addView(row, LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.MATCH_PARENT))
        rows.sliding = { preview.holdScale = it }
        options()
        setOnApplyWindowInsetsListener { v, insets -> @Suppress("DEPRECATION") v.setPadding(insets.systemWindowInsetLeft, insets.systemWindowInsetTop, insets.systemWindowInsetRight, insets.systemWindowInsetBottom); insets }
    }

    private fun optionColumn(words: Words, later: (() -> Unit)?): View {
        val column = LinearLayout(context).apply { orientation = LinearLayout.VERTICAL }
        column.background = GradientDrawable().apply { setColor(Ui.CARD and 0x00FFFFFF or 0xF7000000.toInt()) }
        column.addView(say(words.title, 22f, faint = false).apply { setPadding(gap * 2, gap * 2, gap * 2, 0) })
        column.addView(say(words.about, 14f).apply { setPadding(gap * 2, gap / 2, gap * 2, gap) })
        column.addView(lookRow(words.look))
        fun line() = column.addView(View(context).apply { setBackgroundColor(Ui.palette.line) }, LinearLayout.LayoutParams(LayoutParams.MATCH_PARENT, Ui.dp(context, 1.5f).toInt()))
        line()
        column.addView(rows.view, LinearLayout.LayoutParams(LayoutParams.MATCH_PARENT, 0, 1f))
        line()
        // Fixed at the bottom of the options, always in reach (owner, 2026-12-18).
        val actions = LinearLayout(context).apply { orientation = LinearLayout.HORIZONTAL; gravity = Gravity.CENTER_VERTICAL or Gravity.END; setPadding(gap * 2, gap, gap * 2, gap) }
        if (later != null) actions.addView(Ui.notNowPill(context, later), beside(0, gap))
        actions.addView(Ui.pill(context, words.bind) { confirmBind() }.also {
            // The one main action, filled so it never reads as disabled.
            it.background = GradientDrawable().apply { cornerRadius = Ui.dp(context, 16f); setColor(Ui.ACCENT) }
            it.setTextColor(if (Ui.palette.dark) Ui.palette.desk else 0xFFFFFFFF.toInt())
            it.typeface = Typeface.create(Ui.font(context), Typeface.BOLD)
        })
        column.addView(actions)
        return column
    }

    private fun say(text: String, size: Float, faint: Boolean = true) = TextView(context).apply {
        typeface = Ui.font(context); textSize = size; setTextColor(Ui.INK); this.text = text; if (faint) alpha = 0.72f
    }

    private fun beside(left: Int, right: Int) = LinearLayout.LayoutParams(LayoutParams.WRAP_CONTENT, LayoutParams.WRAP_CONTENT).apply { leftMargin = left; rightMargin = right }

    /**
     * Light or dark, at the top of the options where it can be flipped at any time (owner,
     * 2026-12-19). It only sets the paper and print colours, which can all still be changed and mixed.
     */
    private fun lookRow(about: String): View {
        val col = LinearLayout(context).apply { orientation = LinearLayout.VERTICAL; setPadding(gap * 2, 0, gap * 2, gap) }
        col.addView(say("Light or dark", 15.5f, faint = false))
        val row = LinearLayout(context).apply { orientation = LinearLayout.HORIZONTAL; gravity = Gravity.CENTER_VERTICAL }
        val chips = listOf(false to "Light", true to "Dark").map { (night, caption) ->
            val chip = rows.chip("$caption look") { chooseLook(night) }
            chip.gravity = Gravity.CENTER_VERTICAL
            chip.setPadding(gap, gap / 2, gap * 3 / 2, gap / 2)
            chip.addView(object : View(context) { override fun onDraw(canvas: Canvas) = drawLook(canvas, night, width.toFloat(), height.toFloat()) }, LinearLayout.LayoutParams(Ui.dp(context, 44f).toInt(), Ui.dp(context, 36f).toInt()))
            chip.addView(say(caption, 15f, faint = false).apply { setPadding(gap, 0, 0, 0) })
            row.addView(chip, LinearLayout.LayoutParams(LayoutParams.WRAP_CONTENT, Ui.dp(context, 52f).toInt()).apply { rightMargin = gap })
            night to chip
        }
        col.addView(row, LinearLayout.LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.WRAP_CONTENT).apply { topMargin = gap / 2 })
        col.addView(say(about, 13.5f).apply { setPadding(0, gap / 2, 0, 0) })
        rows.onRefresh { chips.forEach { (night, c) -> rows.mark(c, isNight(binding) == night) } }
        return col
    }

    /** What can be done with the sample, along its top. */
    private fun addControls(box: FrameLayout) {
        val bar = LinearLayout(context).apply { orientation = LinearLayout.HORIZONTAL; gravity = Gravity.CENTER_VERTICAL; setPadding(gap * 2, gap, gap * 2, 0) }
        val size = Ui.pill(context, "") { showActualSize(preview.wholeShown) }
        val wipe = Ui.pill(context, "Wipe the test writing") { preview.wipe() }
        wipe.setCompoundDrawablesRelativeWithIntrinsicBounds(IconDrawable(IconDrawable.Icon.SPONGE, Ui.dp(context, 22f).toInt()), null, null, null)
        wipe.compoundDrawablePadding = gap / 2
        bar.addView(size)
        if (tryOuts != null) bar.addView(Ui.pill(context, "Try it full screen") { showTryOut(true) }, beside(gap, 0))
        bar.addView(wipe, beside(gap, 0))
        box.addView(bar, LayoutParams(LayoutParams.WRAP_CONTENT, LayoutParams.WRAP_CONTENT, Gravity.TOP or Gravity.START))
        val steps = Stepper(context) { preview.turnTo(preview.page + it) }
        box.addView(steps, LayoutParams(LayoutParams.WRAP_CONTENT, LayoutParams.WRAP_CONTENT, Gravity.TOP or Gravity.START).apply { leftMargin = gap * 2 })
        preview.onShown = {
            steps.translationY = preview.stepperTop
            steps.show(preview.places, preview.page)
            val text = preview.sizeInWords()
            if (size.text.toString() != text) size.text = text
            wipe.visibility = if (preview.written) View.VISIBLE else View.GONE
        }
        preview.onShown()
    }

    // ---- Choosing ----

    /** Makes a choice: saved to the draft at once, and shown on the sample. */
    fun change(f: (B) -> B) {
        val was = binding
        val next = settled(f(was))
        if (next == was) return
        binding = next; changed = true
        rows.refresh()
        keep(next)
        redraw(was)
    }

    /** Picks the light or dark look. */
    internal open fun chooseLook(night: Boolean) = change { withLook(night) }

    /** Opens the "?" help of option [name] and scrolls it into view (for checks and screenshots). */
    internal fun openHelp(name: String) = rows.openHelp(name)

    internal fun showActualSize(on: Boolean) = if (on) preview.showActualSize() else preview.showWhole()

    // ---- Colours that can't be made out (Dillon, 2026-12-31: a warning, and never a rule) ----

    internal val hard = HardToRead(context, "Fix the colours") {
        change { b -> lost(b).fold(b) { all, p -> p.set(all, Legible.readable(p.get(all), under(p, b), p.least)) } }
    }
    private fun inWords(names: List<String>) = names.dropLast(1).joinToString(", ").let { if (it.isEmpty()) names.lastOrNull() else "$it and ${names.last()}" }
    private fun under(p: Printed<B>, b: B) = p.paper?.invoke(b) ?: paperOf(b)
    private fun lost(b: B) = printed(b).filterNot { Legible.reads(it.get(b), under(it, b), it.least) }

    // ---- Trying it full screen (CREATE-04) ----

    /** The sample in the real reader, while it is open. */
    internal var tryOut: TryOut? = null
        private set

    internal fun showTryOut(on: Boolean) {
        if (on == (tryOut != null)) return
        if (on) trying()?.let { t -> tryOut = tryOuts?.open(t) { share -> tryOut = null; tried(share) } } else tryOut?.close()
    }

    /** The reader is closed again; its magic margin was left at [share] of the screen. */
    protected open fun tried(share: Double?) = Unit

    protected val portrait get() = resources.configuration.orientation == Configuration.ORIENTATION_PORTRAIT

    /** Back goes through the full-screen sample first. True when it was used there. */
    protected fun backInTryOut(): Boolean { (tryOut ?: return false).back(); return true }

    open fun release() { tryOut?.close(); preview.release() }
}

/** Turns the sample's pages, as the arrows by the reference do in the reader. */
@SuppressLint("ViewConstructor")
private class Stepper(context: Context, private val by: (Int) -> Unit) : LinearLayout(context) {
    private val name = TextView(context).apply { typeface = Ui.font(context); textSize = 16f; setTextColor(Ui.INK); gravity = Gravity.CENTER; minWidth = Ui.dp(context, 120f).toInt() }
    private val back = arrow("‹", "Previous page of the sample", -1)
    private val on = arrow("›", "Next page of the sample", 1)

    init { gravity = Gravity.CENTER_VERTICAL; addView(back); addView(name); addView(on) }

    private fun arrow(sign: String, what: String, step: Int) = Ui.pill(context, sign) { by(step) }.apply { contentDescription = what }

    fun show(places: List<String>, page: Int) {
        visibility = if (places.size > 1) VISIBLE else GONE
        val text = places.getOrElse(page) { "" }
        if (name.text.toString() != text) name.text = text
        for ((v, there) in listOf(back to (page > 0), on to (page < places.lastIndex))) { v.isEnabled = there; v.alpha = if (there) 1f else 0.35f }
    }
}
