package app.gumpaper.app.ui

import android.annotation.SuppressLint
import android.app.Activity
import android.content.Context
import android.content.ContextWrapper
import android.graphics.Canvas
import android.graphics.Paint
import android.graphics.RectF
import android.view.HapticFeedbackConstants
import android.view.MotionEvent
import android.view.View
import android.view.ViewConfiguration
import android.widget.PopupWindow
import app.gumpaper.core.model.ColourName
import kotlin.math.hypot

/**
 * Colours as rows of dots, the chosen one ringed (UX-14). A tap picks one; a press and hold on one
 * that [canDrop] offers to take it out of the swatch box, on the same menu as every held thing (UX-15).
 */
@SuppressLint("ViewConstructor")
class SwatchGrid(
    context: Context,
    private val colours: () -> List<Int>,
    private val chosen: () -> Int,
    /** Larger dots, where there is room for them. */
    large: Boolean = false,
    private val canDrop: (Int) -> Boolean = { false },
    private val drop: (Int) -> Unit = {},
    private val pick: (Int) -> Unit,
) : View(context) {
    private val dot = Ui.dp(context, if (large) 40f else 30f); private val gap = Ui.dp(context, 8f)
    /** Room for the ring round a colour at the edge. */
    private val edgeGap = Ui.dp(context, 3f)
    private val fill = Paint(Paint.ANTI_ALIAS_FLAG)
    private val ring = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.STROKE; strokeWidth = Ui.dp(context, 2.5f); color = Ui.ACCENT }
    private val edge = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.STROKE; strokeWidth = Ui.dp(context, 1f); color = Ui.palette.line or 0x22000000 }
    private val spoken = SpokenParts(this) { colours().mapIndexed(::spokenDot) }
    private fun perRow(w: Int = width) = ((w - 2 * edgeGap + gap) / (dot + gap)).toInt().coerceAtLeast(1)

    /** The open menu of a held colour (test hook). */
    internal var menu: PopupWindow? = null
        private set

    override fun onMeasure(w: Int, h: Int) {
        val width = MeasureSpec.getSize(w)
        val per = perRow(width)
        val rows = (colours().size + per - 1) / per
        setMeasuredDimension(width, (rows * (dot + gap) - gap + 2 * edgeGap).toInt())
    }

    /** The middle of dot [i]. */
    internal fun middle(i: Int): Pair<Float, Float> = perRow().let { per -> edgeGap + (i % per) * (dot + gap) + dot / 2 to edgeGap + (i / per) * (dot + gap) + dot / 2 }
    private fun boundsOf(i: Int) = middle(i).let { (x, y) -> RectF(x - dot / 2, y - dot / 2, x + dot / 2, y + dot / 2) }

    override fun onDraw(canvas: Canvas) {
        val now = chosen() and RGB
        colours().forEachIndexed { i, c ->
            val (cx, cy) = middle(i)
            fill.color = c or OPAQUE; canvas.drawCircle(cx, cy, dot / 2 - 2, fill); canvas.drawCircle(cx, cy, dot / 2 - 2, edge)
            if ((c and RGB) == now) canvas.drawCircle(cx, cy, dot / 2 + 1, ring)
        }
        spoken.drawn()
    }

    private fun spokenDot(i: Int, c: Int): SpokenParts.Part {
        val hold: (() -> Unit)? = if (canDrop(c)) ({ offerDrop(i, c) }) else null
        return SpokenParts.Part(i to c, "${contentDescription ?: "Colour"}: ${ColourName.of(c)}", boundsOf(i), selected = (c and RGB) == (chosen() and RGB),
            press = { choose(c) }, holdLabel = "Remove it", hold = hold)
    }

    private fun choose(c: Int) { pick(c); invalidate() }

    // ---- Touch ----

    private var downX = 0f; private var downY = 0f
    private var held = false
    private val slop = ViewConfiguration.get(context).scaledTouchSlop
    private val holding = Runnable {
        val i = under(downX, downY); val c = colours().getOrNull(i)?.takeIf(canDrop) ?: return@Runnable
        held = true
        performHapticFeedback(HapticFeedbackConstants.LONG_PRESS)
        offerDrop(i, c)
    }

    private fun under(x: Float, y: Float) = (y / (dot + gap)).toInt() * perRow() + (x / (dot + gap)).toInt().coerceAtMost(perRow() - 1)

    @SuppressLint("ClickableViewAccessibility") // a screen reader presses the dots themselves (SpokenParts)
    override fun onTouchEvent(e: MotionEvent): Boolean {
        when (e.actionMasked) {
            MotionEvent.ACTION_DOWN -> { downX = e.x; downY = e.y; held = false; postDelayed(holding, ViewConfiguration.getLongPressTimeout().toLong()) }
            MotionEvent.ACTION_MOVE -> if (hypot(e.x - downX, e.y - downY) > slop) removeCallbacks(holding)
            MotionEvent.ACTION_UP -> { removeCallbacks(holding); if (!held) colours().getOrNull(under(e.x, e.y))?.let(::choose) }
            MotionEvent.ACTION_CANCEL -> removeCallbacks(holding)
        }
        return true
    }

    override fun onDetachedFromWindow() { super.onDetachedFromWindow(); removeCallbacks(holding); menu?.dismiss() }

    private fun offerDrop(i: Int, c: Int) {
        // A popup can't hang on a popup, and these dots are in one now and then: the menu hangs on the screen itself.
        val on = screen(); val a = IntArray(2).also(::getLocationOnScreen); val b = IntArray(2).also(on::getLocationOnScreen)
        val at = boundsOf(i).apply { offset((a[0] - b[0]).toFloat(), (a[1] - b[1]).toFloat()) }
        menu = HoldMenu.show(on, at, ColourName.of(c).replaceFirstChar { it.uppercase() },
            listOf(HoldMenu.Item(IconDrawable.Icon.THROW_AWAY, "Remove this colour", danger = true) { drop(c) }),
            // Where a keyboard is up beside these dots, it stays.
            passThrough = !hasWindowFocus(), onDismiss = { menu = null })
    }

    private fun screen(): View {
        var c: Context? = context
        while (c is ContextWrapper) { if (c is Activity) return c.window.decorView; c = c.baseContext }
        return rootView
    }

    private companion object { const val RGB = 0xFFFFFF; const val OPAQUE = 0xFF000000.toInt() }
}
