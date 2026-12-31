package app.gumpaper.app.ui

import android.annotation.SuppressLint
import android.content.Context
import android.view.MotionEvent
import android.view.View
import android.widget.LinearLayout

/**
 * The one way to choose a colour, wherever one is chosen (UX-14; Dillon, 2026-12-31: every place
 * that offers colours can mix one of its own): the place's own [suggested] colours, then those
 * [from] the swatch box, then "Mix a colour". What is mixed joins the box, and a press and hold
 * takes a colour out of it again.
 */
@SuppressLint("ViewConstructor")
class ColourPicker(
    context: Context,
    /** What the colour is for, as a screen reader says it. */
    name: String,
    private val box: SwatchBox,
    private val suggested: () -> List<Int>,
    private val now: () -> Int,
    /** A place with enough colours of its own offers only the mixed ones from the box. */
    private val from: SwatchBox.() -> List<Int> = { all },
    large: Boolean = false,
    /** Uses a colour, opaque: settled on, or (false) only on the way there in the mixer. */
    private val use: (Int, Boolean) -> Unit,
) : LinearLayout(context) {
    internal val grid = SwatchGrid(context, ::offered, now, large, canDrop = { it in box.all && it !in own() }, drop = box::drop) { c -> use(c, true) }
    /** The open mixer, or null. */
    internal var mixer: View? = null
        private set
    internal val mix = Ui.iconTextPill(context, IconDrawable.Icon.MIX, "Mix a colour") { openMixer(mixer == null) }.apply { elevation = 0f; textSize = 14f }
    private val changed: () -> Unit = { refresh(); grid.requestLayout() }

    init {
        orientation = VERTICAL
        // The ring round a colour may stand out a little.
        clipChildren = false; clipToPadding = false
        grid.contentDescription = name
        addView(grid, LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.WRAP_CONTENT))
        addView(mix, LayoutParams(LayoutParams.WRAP_CONTENT, LayoutParams.WRAP_CONTENT).apply { topMargin = Ui.dp(context, 6f).toInt() })
    }

    private fun own() = suggested().map { it or OPAQUE }
    internal fun offered(): List<Int> = (own() + box.from()).distinct()

    /** Shows the colour as it now is. */
    fun refresh() = grid.invalidate()

    /** The mixer is made when it is asked for, from the colour as it then is: most visits never open it. Settling on a colour closes it. */
    internal fun openMixer(open: Boolean) {
        mixer?.let(::removeView); mixer = null
        if (open) mixer = ColourMixer(context, now() or OPAQUE, preview = { use(it, false); refresh() }, keep = { box.keep(it); use(it, true); refresh(); openMixer(false) }).also { addView(it) }
    }

    /** While its colour has no use it takes no touches, and the list under it still scrolls. */
    override fun dispatchTouchEvent(e: MotionEvent): Boolean = isEnabled && super.dispatchTouchEvent(e)

    override fun onAttachedToWindow() { super.onAttachedToWindow(); box.listen(changed); changed() }
    override fun onDetachedFromWindow() { super.onDetachedFromWindow(); box.ignore(changed) }

    companion object { private const val OPAQUE = 0xFF000000.toInt() }
}

/**
 * Trying colours in the mixer on a [T] whose other parts follow the colour, as print follows its
 * paper: every try starts from how it was before the mixing, so passing through a dark colour on
 * the way to a light one leaves nothing behind.
 */
internal class Mixing<T : Any>(private val now: () -> T, private val change: ((T) -> T) -> Unit) {
    private var before: T? = null
    private var after: T? = null

    fun use(argb: Int, settled: Boolean, set: (T, Int) -> T) {
        val from = before?.takeIf { now() == after } ?: now()
        change { set(from, argb) }
        before = from.takeIf { !settled }; after = now()
    }
}
