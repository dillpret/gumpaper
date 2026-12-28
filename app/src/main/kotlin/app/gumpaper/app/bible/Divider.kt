package app.gumpaper.app.bible

import android.content.Context
import android.graphics.Canvas
import android.graphics.Paint
import android.graphics.Rect
import android.graphics.RectF
import android.view.MotionEvent
import android.view.View
import android.view.ViewConfiguration
import app.gumpaper.app.ui.Ui
import kotlin.math.abs

/**
 * The hard divider between the Bible and the magic margin (MARGIN-02): drag to set the share,
 * drag nearly closed to collapse it to a small grab handle, drag it to reopen. A tap closes the
 * margin and opens it again at the same share.
 * Positions reported to the callbacks are in the parent's x.
 */
class Divider(context: Context) : View(context) {
    var onDrag: ((Float) -> Unit)? = null
    var onRelease: ((Float) -> Unit)? = null
    var onTap: (() -> Unit)? = null
    var collapsed = false
        set(v) { if (field != v) { field = v; invalidate(); guardHandle() } }
    /** False while something covers the divider, so its handle claims nothing from the system. */
    var reachable = true
        set(v) { if (field != v) { field = v; guardHandle() } }

    private val line = Paint().apply { color = 0x33000000 }
    private val back = Paint().apply { color = 0xFFF3EDE0.toInt() }
    private val grip = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = 0x66000000 }
    private val r = RectF()
    private var downX = 0f; private var moved = false

        private val slop = ViewConfiguration.get(context).scaledTouchSlop

    init { contentDescription = "Margin divider"; isClickable = true }

    override fun performClick(): Boolean { super.performClick(); onTap?.invoke(); return true }

    private fun handle(out: RectF) = out.set(width * 0.2f, height * 0.45f, width * 0.8f, height * 0.55f)

    /**
     * Collapsed, the handle lies on the screen edge, where Android's swipe for Back takes over
     * any drag. The handle and a little space above and below it are kept for the margin
     * (Android allows at most 200 dp of an edge); the rest of the edge still goes Back.
     */
    private fun guardHandle() {
        systemGestureExclusionRects = if (!collapsed || !reachable || width == 0) emptyList() else {
            handle(r)
            val reach = (r.height() / 2 + Ui.dp(context, 24f)).coerceAtMost(Ui.dp(context, 100f))
            listOf(Rect(0, (r.centerY() - reach).toInt(), width, (r.centerY() + reach).toInt()))
        }
    }

    override fun onSizeChanged(w: Int, h: Int, oldw: Int, oldh: Int) { super.onSizeChanged(w, h, oldw, oldh); guardHandle() }

    override fun onDraw(canvas: Canvas) {
        val w = width.toFloat(); val h = height.toFloat()
        canvas.drawRect(0f, 0f, w, h, back)
        canvas.drawRect(w / 2 - 1f, 0f, w / 2 + 1f, h, line)
        // Grab handle in the middle.
        handle(r)
        canvas.drawRoundRect(r, w * 0.3f, w * 0.3f, grip)
    }

    override fun onTouchEvent(e: MotionEvent): Boolean {
        val px = e.rawX - (parent as View).let { val loc = IntArray(2); it.getLocationOnScreen(loc); loc[0] }
        when (e.actionMasked) {
            MotionEvent.ACTION_DOWN -> { downX = e.rawX; moved = false; parent.requestDisallowInterceptTouchEvent(true) }
            MotionEvent.ACTION_MOVE -> if (moved || abs(e.rawX - downX) > slop) { moved = true; onDrag?.invoke(px) }
            MotionEvent.ACTION_UP -> if (moved) onRelease?.invoke(px) else performClick()
            MotionEvent.ACTION_CANCEL -> if (moved) onRelease?.invoke(px)
        }
        return true
    }
}
