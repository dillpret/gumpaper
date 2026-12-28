package app.gumpaper.app.ui

import android.content.Context
import android.graphics.Canvas
import android.graphics.Paint
import android.view.MotionEvent
import android.view.View

/** The bag's swatch box (UX-14) as rows of colour dots; the chosen colour is ringed. */
class SwatchGrid(context: Context, private val colours: () -> List<Int>, private val chosen: () -> Int, private val pick: (Int) -> Unit) : View(context) {
    private val dot = Ui.dp(context, 30f); private val gap = Ui.dp(context, 8f)
    /** Room for the ring round a colour at the edge. */
    private val edgeGap = Ui.dp(context, 3f)
    private val fill = Paint(Paint.ANTI_ALIAS_FLAG)
    private val ring = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.STROKE; strokeWidth = Ui.dp(context, 2.5f); color = Ui.ACCENT }
    private val edge = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.STROKE; strokeWidth = Ui.dp(context, 1f); color = Ui.palette.line or 0x22000000 }
    private fun perRow() = ((width - 2 * edgeGap + gap) / (dot + gap)).toInt().coerceAtLeast(1)

    override fun onMeasure(w: Int, h: Int) {
        val width = MeasureSpec.getSize(w)
        val per = ((width - 2 * edgeGap + gap) / (dot + gap)).toInt().coerceAtLeast(1)
        val rows = (colours().size + per - 1) / per
        setMeasuredDimension(width, (rows * (dot + gap) - gap + 2 * edgeGap).toInt())
    }

    override fun onDraw(canvas: Canvas) {
        val per = perRow(); val now = chosen() and 0xFFFFFF
        colours().forEachIndexed { i, c ->
            val cx = edgeGap + (i % per) * (dot + gap) + dot / 2; val cy = edgeGap + (i / per) * (dot + gap) + dot / 2
            fill.color = c or 0xFF000000.toInt(); canvas.drawCircle(cx, cy, dot / 2 - 2, fill); canvas.drawCircle(cx, cy, dot / 2 - 2, edge)
            if ((c and 0xFFFFFF) == now) canvas.drawCircle(cx, cy, dot / 2 + 1, ring)
        }
    }

    override fun onTouchEvent(e: MotionEvent): Boolean {
        if (e.actionMasked == MotionEvent.ACTION_UP) {
            val i = (e.y / (dot + gap)).toInt() * perRow() + (e.x / (dot + gap)).toInt().coerceAtMost(perRow() - 1)
            colours().getOrNull(i)?.let { pick(it); invalidate() }
        }
        return true
    }
}
