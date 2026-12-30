package app.gumpaper.app.create

import android.graphics.Canvas
import android.graphics.Paint
import android.graphics.Path
import android.view.MotionEvent
import android.view.View
import app.gumpaper.app.surface.PenAhead
import app.gumpaper.core.model.BrushStyle

/** The line a pen is trying out on a workshop's sample page (CREATE-04), kept up with the pen. */
class TestLine(private val view: View) {
    /** The line so far in the page's millimetres, or null with no pen down. */
    var path: Path? = null
        private set
    private var endX = 0f; private var endY = 0f
    /** From the pen to where it is about to be: drawn, never kept. */
    private val tip = Path()
    private val ahead = PenAhead(view)

    fun draw(canvas: Canvas, paint: Paint) { path?.let { canvas.drawPath(it, paint); canvas.drawPath(tip, paint) } }

    /** A pen came down; [toPage] puts a point of the view in the page's millimetres. */
    fun down(e: MotionEvent, toPage: (Float, Float) -> Pair<Float, Float>) {
        val (x, y) = toPage(e.x, e.y)
        path = Path().apply { moveTo(x, y) }; endX = x; endY = y
        tip.rewind(); ahead.down(e, BrushStyle.LIGHT_SMOOTHING); view.invalidate()
    }

    fun move(e: MotionEvent, toPage: (Float, Float) -> Pair<Float, Float>) {
        val p = path ?: return
        fun to(x: Float, y: Float) { val (a, b) = toPage(x, y); p.lineTo(a, b); endX = a; endY = b }
        ahead.move(e, line = { x, y, _, _ -> to(x, y); tip.rewind(); tip.moveTo(endX, endY) }) { x, y, _, _ ->
            val (a, b) = toPage(x, y); tip.lineTo(a, b)
        }
        view.invalidate()
    }

    /** The pen lifted: its line, or null when there was none. */
    fun up(): Path? = path.also { path = null; tip.rewind(); view.invalidate() }
}
