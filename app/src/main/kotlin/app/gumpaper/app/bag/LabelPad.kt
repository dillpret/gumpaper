package app.gumpaper.app.bag

import android.content.Context
import android.graphics.Canvas
import android.graphics.DashPathEffect
import android.graphics.Paint
import android.graphics.RectF
import android.graphics.drawable.GradientDrawable
import android.view.Gravity
import android.view.MotionEvent
import android.view.View
import android.widget.FrameLayout
import android.widget.HorizontalScrollView
import android.widget.LinearLayout
import android.widget.PopupWindow
import android.widget.ScrollView
import app.gumpaper.app.ui.ColourPicker
import app.gumpaper.app.ui.IconDrawable
import app.gumpaper.app.ui.Shade
import app.gumpaper.app.ui.SwatchBox
import app.gumpaper.app.ui.Ui
import app.gumpaper.core.bag.LabelInk
import kotlin.math.hypot

/**
 * Writing a label by hand (TOOL-05, BAG-02, BAG-17): the label strip held up large over the
 * worktable, in the colour of what wears it, to write on with a finger or stylus. The eraser
 * takes whole strokes; the sponge wipes the strip. Nothing changes until it is done, and then
 * the whole label is one undo step in the workshop.
 */
class LabelPad(
    context: Context,
    initial: LabelInk,
    /** The surface under the writing: a tab's leather, a tape's cream, the satchel's flap. */
    private val surfaceArgb: Int,
    private val box: SwatchBox,
    private val onDone: (LabelInk) -> Unit,
    private val onCancel: () -> Unit,
) : FrameLayout(context) {
    var label = initial
        private set
    private val history = ArrayList<LabelInk>()
    var rubbing = false
        private set
    var inkArgb: Int = if (Shade.luma(surfaceArgb) < 0.5f) 0xFFF6EEDC.toInt() else 0xFF1F2A44.toInt()
        private set
    private val strip = Strip()
    private lateinit var rubPill: View

    init {
        isClickable = true
        setBackgroundColor(0x99000000.toInt())
        addView(strip, LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.MATCH_PARENT))
        val gap = Ui.dp(context, 10f).toInt()
        val row = LinearLayout(context).apply { orientation = LinearLayout.HORIZONTAL; gravity = Gravity.CENTER_VERTICAL }
        fun lp(right: Int = gap) = LinearLayout.LayoutParams(LinearLayout.LayoutParams.WRAP_CONTENT, LinearLayout.LayoutParams.WRAP_CONTENT).apply { rightMargin = right }
        row.addView(Ui.iconPill(context, IconDrawable.Icon.UNDO, "Take back the last stroke") { if (history.isNotEmpty()) { label = history.removeAt(history.size - 1); strip.invalidate() } }, lp())
        rubPill = Ui.iconPill(context, IconDrawable.Icon.RUB, "Rub out strokes") { setRubbing(!rubbing) }
        row.addView(rubPill, lp())
        row.addView(Ui.iconTextPill(context, IconDrawable.Icon.SPONGE, "Wipe clean") { if (!label.isEmpty) { history += label; label = LabelInk.EMPTY; strip.invalidate() } }, lp(gap * 3))
        // Ink colours: light and dark first, then the first of the bag's swatches; all of them and the mixer are a tap away.
        for (c in (INKS + box.all).distinct().take(9)) {
            row.addView(View(context).apply {
                contentDescription = "Label ink colour"
                background = GradientDrawable().apply { shape = GradientDrawable.OVAL; setColor(c); setStroke(Ui.dp(context, 1.5f).toInt(), 0x55000000) }
                setOnClickListener { inkArgb = c; setRubbing(false) }
            }, LinearLayout.LayoutParams(Ui.dp(context, 40f).toInt(), Ui.dp(context, 40f).toInt()).apply { rightMargin = gap / 2 })
        }
        val more = Ui.iconTextPill(context, IconDrawable.Icon.COLOUR, "More colours") { offerColours() }
        row.addView(more, lp(0))
        val scroll = HorizontalScrollView(context).apply { isHorizontalScrollBarEnabled = false; addView(row) }
        addView(scroll, LayoutParams(LayoutParams.WRAP_CONTENT, LayoutParams.WRAP_CONTENT, Gravity.BOTTOM or Gravity.CENTER_HORIZONTAL).apply { bottomMargin = gap * 3 })
        addView(Ui.donePill(context) { onDone(label) },
            LayoutParams(LayoutParams.WRAP_CONTENT, LayoutParams.WRAP_CONTENT, Gravity.TOP or Gravity.END).apply { topMargin = gap * 3; rightMargin = gap * 2 })
        addView(Ui.cancelPill(context, "leave the label as it was") { onCancel() },
            LayoutParams(LayoutParams.WRAP_CONTENT, LayoutParams.WRAP_CONTENT, Gravity.TOP or Gravity.START).apply { topMargin = gap * 3; leftMargin = gap * 2 })
        setOnApplyWindowInsetsListener { v, insets -> @Suppress("DEPRECATION") v.setPadding(insets.systemWindowInsetLeft, insets.systemWindowInsetTop, insets.systemWindowInsetRight, insets.systemWindowInsetBottom); insets }
    }

    /** The open card of colours (test hook), or null. */
    internal var colours: PopupWindow? = null
        private set

    private fun offerColours() {
        val pad = Ui.dp(context, 14f).toInt()
        val picker = ColourPicker(context, "Label ink colour", box, { INKS }, { inkArgb }, large = true) { c, _ -> inkArgb = c; setRubbing(false) }.apply {
            setPadding(pad, pad, pad, pad); background = GradientDrawable().apply { cornerRadius = Ui.dp(context, 18f); setColor(Ui.palette.card) }
        }
        colours?.dismiss()
        colours = PopupWindow(ScrollView(context).apply { addView(picker) }, Ui.dp(context, 420f).toInt(), LayoutParams.WRAP_CONTENT, true).apply {
            elevation = Ui.dp(context, 50f); setOnDismissListener { colours = null }
            showAtLocation(this@LabelPad, Gravity.BOTTOM or Gravity.CENTER_HORIZONTAL, 0, Ui.dp(context, 100f).toInt())
        }
    }

    override fun onDetachedFromWindow() { super.onDetachedFromWindow(); colours?.dismiss() }

    private fun setRubbing(on: Boolean) { rubbing = on; rubPill.isSelected = on; rubPill.alpha = if (on) 1f else 0.75f }

    /** Finishes as the Done pill does. */
    fun done() = onDone(label)

    /** Writes a stroke through points given in label millimetres (also used by tests). */
    fun write(vararg xy: Float) { history += label; label = label.plus(LabelInk.Stroke(inkArgb, PEN_MM, xy.copyOf())); strip.invalidate() }

    companion object {
        /** The label pen's line in label millimetres: a fine felt tip on a 60 mm strip. */
        const val PEN_MM = 1.1f
        const val RUB_MM = 1.6f
        /** Cream and navy: one of them shows on any surface. */
        private val INKS = listOf(0xFFF6EEDC.toInt(), 0xFF1F2A44.toInt())
    }

    /** The strip itself, as large as the screen allows at three to one. */
    private inner class Strip : View(context) {
        private val paper = Paint(Paint.ANTI_ALIAS_FLAG)
        private val shadow = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = 0x55000000 }
        private val stitch = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.STROKE; strokeWidth = 0.25f; pathEffect = DashPathEffect(floatArrayOf(1.2f, 0.9f), 0f) }
        private val r = RectF()
        private var k = 1f; private var ox = 0f; private var oy = 0f
        private var xs = FloatArray(64); private var n = 0

        override fun onDraw(canvas: Canvas) {
            k = minOf(width * 0.86f / LabelInk.W, height * 0.5f / LabelInk.H)
            ox = (width - LabelInk.W * k) / 2; oy = (height - LabelInk.H * k) / 2 - Ui.dp(context, 20f)
            canvas.save(); canvas.translate(ox, oy); canvas.scale(k, k)
            r.set(0.6f, 0.9f, LabelInk.W + 0.6f, LabelInk.H + 0.9f); canvas.drawRoundRect(r, 2.5f, 2.5f, shadow)
            paper.color = surfaceArgb
            r.set(0f, 0f, LabelInk.W, LabelInk.H); canvas.drawRoundRect(r, 2.5f, 2.5f, paper)
            stitch.color = if (Shade.luma(surfaceArgb) < 0.5f) 0x66F3E3C8 else 0x33000000
            r.inset(1.2f, 1.2f); canvas.drawRoundRect(r, 1.8f, 1.8f, stitch)
            for (s in label.strokes) LabelArt.stroke(canvas, s)
            if (n > 0) LabelArt.stroke(canvas, LabelInk.Stroke(inkArgb, PEN_MM, xs.copyOf(n)))
            canvas.restore()
        }

        override fun onTouchEvent(e: MotionEvent): Boolean {
            val x = ((e.x - ox) / k).coerceIn(0f, LabelInk.W); val y = ((e.y - oy) / k).coerceIn(0f, LabelInk.H)
            when (e.actionMasked) {
                MotionEvent.ACTION_DOWN -> {
                    n = 0
                    if (rubbing) rub(x, y) else add(x, y)
                }
                MotionEvent.ACTION_MOVE -> {
                    if (rubbing) rub(x, y)
                    else {
                        for (h in 0 until e.historySize) add(((e.getHistoricalX(h) - ox) / k).coerceIn(0f, LabelInk.W), ((e.getHistoricalY(h) - oy) / k).coerceIn(0f, LabelInk.H))
                        add(x, y)
                    }
                }
                MotionEvent.ACTION_UP -> if (!rubbing && n >= 2) { history += label; label = label.plus(LabelInk.Stroke(inkArgb, PEN_MM, xs.copyOf(n))); n = 0 }
                MotionEvent.ACTION_CANCEL -> n = 0
            }
            invalidate()
            return true
        }

        private fun add(x: Float, y: Float) {
            if (n >= 2 && hypot(xs[n - 2] - x, xs[n - 1] - y) < 0.15f) return
            if (n + 2 > xs.size) xs = xs.copyOf(xs.size * 2)
            xs[n++] = x; xs[n++] = y
        }

        private fun rub(x: Float, y: Float) {
            val after = label.erase(x, y, RUB_MM)
            if (after.strokes.size != label.strokes.size) { history += label; label = after }
        }
    }
}
