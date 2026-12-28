package app.gumpaper.app.surface

import android.graphics.Canvas
import android.graphics.Paint
import android.os.SystemClock
import android.view.View

/**
 * XREF-01: the small ripple under a finger while a long-press registers, like ink spreading into
 * paper: a soft disc that grows and deepens until the press counts. Lifting early cancels it.
 * Shared by the Bible page and the margin.
 */
class PressRipple(private val view: View) {
    private var x = 0f; private var y = 0f; private var since = 0L; private var ms = 1L
    var active = false
        private set
    private val paint = Paint(Paint.ANTI_ALIAS_FLAG)

    fun start(x: Float, y: Float, ms: Long) { this.x = x; this.y = y; this.ms = ms.coerceAtLeast(1); since = SystemClock.uptimeMillis(); active = true; view.invalidate() }
    fun stop() { if (active) { active = false; view.invalidate() } }

    /** Draws it; returns true while it still grows (draw again next frame). */
    fun draw(canvas: Canvas, darkPaper: Boolean): Boolean {
        if (!active) return false
        val t = ((SystemClock.uptimeMillis() - since) / ms.toFloat()).coerceIn(0f, 1f)
        val d = view.resources.displayMetrics.density
        val radius = d * (8f + 22f * t)
        val ink = if (darkPaper) 0xF2E6C8 else 0x7A5A2E
        paint.style = Paint.Style.FILL
        paint.color = ink or ((0x10 + 0x28 * t).toInt() shl 24)
        canvas.drawCircle(x, y, radius, paint)
        paint.style = Paint.Style.STROKE; paint.strokeWidth = d * 1.2f
        paint.color = ink or ((0x30 + 0x50 * t).toInt() shl 24)
        canvas.drawCircle(x, y, radius, paint)
        return t < 1f
    }
}
