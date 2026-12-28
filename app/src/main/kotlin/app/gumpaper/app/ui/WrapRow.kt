package app.gumpaper.app.ui

import android.content.Context
import android.view.View
import android.view.ViewGroup

/**
 * A row of controls that carries on below when there is no more room beside, so none is ever
 * squeezed or lost at Android's large font sizes (ACC-01).
 */
class WrapRow(context: Context, gapDp: Float = 8f) : ViewGroup(context) {
    private val gap = Ui.dp(context, gapDp).toInt()

    /** Measures the children and gives each its place in a row [room] wide; returns the size taken. */
    private fun flow(room: Int, place: (View, Int, Int) -> Unit): Pair<Int, Int> {
        var x = 0; var y = 0; var tall = 0; var wide = 0
        for (i in 0 until childCount) {
            val v = getChildAt(i)
            if (v.visibility == GONE) continue
            if (x > 0 && x + v.measuredWidth > room) { x = 0; y += tall + gap; tall = 0 }
            place(v, x, y)
            wide = maxOf(wide, x + v.measuredWidth); tall = maxOf(tall, v.measuredHeight)
            x += v.measuredWidth + gap
        }
        return wide to y + tall
    }

    override fun onMeasure(widthMeasureSpec: Int, heightMeasureSpec: Int) {
        val room = if (MeasureSpec.getMode(widthMeasureSpec) == MeasureSpec.UNSPECIFIED) Int.MAX_VALUE else MeasureSpec.getSize(widthMeasureSpec)
        val each = if (room == Int.MAX_VALUE) MeasureSpec.makeMeasureSpec(0, MeasureSpec.UNSPECIFIED) else MeasureSpec.makeMeasureSpec(room, MeasureSpec.AT_MOST)
        for (i in 0 until childCount) getChildAt(i).measure(each, MeasureSpec.makeMeasureSpec(0, MeasureSpec.UNSPECIFIED))
        val (w, h) = flow(room) { _, _, _ -> }
        setMeasuredDimension(resolveSize(w, widthMeasureSpec), resolveSize(h, heightMeasureSpec))
    }

    override fun onLayout(changed: Boolean, l: Int, t: Int, r: Int, b: Int) {
        flow(r - l) { v, x, y -> v.layout(x, y, x + v.measuredWidth, y + v.measuredHeight) }
    }
}
