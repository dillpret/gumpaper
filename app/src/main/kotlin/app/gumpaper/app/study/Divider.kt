package app.gumpaper.app.study

import android.content.Context
import android.graphics.Canvas
import android.graphics.Paint
import android.graphics.RectF
import android.view.MotionEvent
import android.view.View
import kotlin.math.abs

/**
 * The hard divider between the Bible and the magic margin (MARGIN-02): drag to set the share,
 * drag nearly closed to collapse it to a small grab handle, tap the handle to reopen.
 * Positions reported to the callbacks are in the parent's x.
 */
class Divider(context: Context) : View(context) {
    var onDrag: ((Float) -> Unit)? = null
    var onRelease: ((Float) -> Unit)? = null
    var onTapCollapsed: (() -> Unit)? = null
    var collapsed = false
        set(v) { field = v; invalidate() }

    private val line = Paint().apply { color = 0x33000000 }
    private val back = Paint().apply { color = 0xFFF3EDE0.toInt() }
    private val grip = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = 0x66000000 }
    private val r = RectF()
    private var downX = 0f; private var moved = false

    init { contentDescription = "Margin divider" }

    override fun onDraw(canvas: Canvas) {
        val w = width.toFloat(); val h = height.toFloat()
        canvas.drawRect(0f, 0f, w, h, back)
        canvas.drawRect(w / 2 - 1f, 0f, w / 2 + 1f, h, line)
        // Grab handle in the middle.
        r.set(w * 0.2f, h / 2 - h * 0.05f, w * 0.8f, h / 2 + h * 0.05f)
        canvas.drawRoundRect(r, w * 0.3f, w * 0.3f, grip)
    }

    override fun onTouchEvent(e: MotionEvent): Boolean {
        val px = e.rawX - (parent as View).let { val loc = IntArray(2); it.getLocationOnScreen(loc); loc[0] }
        when (e.actionMasked) {
            MotionEvent.ACTION_DOWN -> { downX = e.rawX; moved = false; parent.requestDisallowInterceptTouchEvent(true) }
            MotionEvent.ACTION_MOVE -> if (moved || abs(e.rawX - downX) > 12f) { moved = true; onDrag?.invoke(px) }
            MotionEvent.ACTION_UP -> if (moved) onRelease?.invoke(px) else if (collapsed) onTapCollapsed?.invoke()
            MotionEvent.ACTION_CANCEL -> if (moved) onRelease?.invoke(px)
        }
        return true
    }
}
