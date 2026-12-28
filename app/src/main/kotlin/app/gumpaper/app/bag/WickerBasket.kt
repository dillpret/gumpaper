package app.gumpaper.app.bag

import android.graphics.Canvas
import android.graphics.Paint
import android.graphics.Path
import android.graphics.RectF
import app.gumpaper.app.ui.Shade

/** The worktable's woven wicker wastebasket, tapering to its base, with a lid that lifts (SAFE-15). */
internal object WickerBasket {
    private val paint = Paint(Paint.ANTI_ALIAS_FLAG)
    private val shadow = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = 0x33000000 }

    /** Draws it in [b] with its lid lifted by [open]: at 1 something is about to go in, and it darkens. */
    fun draw(canvas: Canvas, b: RectF, open: Float) {
        val base = if (open >= 1f) 0xFF8C6A42.toInt() else 0xFFB08A5A.toInt()
        val inset = b.width() * 0.12f
        val body = Path().apply { moveTo(b.left, b.top); lineTo(b.right, b.top); lineTo(b.right - inset, b.bottom); lineTo(b.left + inset, b.bottom); close() }
        canvas.drawPath(Path(body).apply { offset(3f, 4f) }, shadow)
        paint.color = base; canvas.drawPath(body, paint)
        canvas.save(); canvas.clipPath(body); weave(canvas, b, base, inset); canvas.restore()
        rimAndLid(canvas, b, base, open)
    }

    /** Alternating darker bands, and slats that lean with the taper. */
    private fun weave(canvas: Canvas, b: RectF, base: Int, inset: Float) {
        val rows = 7; val rh = b.height() / rows
        for (i in 0 until rows) {
            paint.color = if (i % 2 == 0) Shade.mix(base, 0xFF000000.toInt(), 0.12f) else Shade.mix(base, 0xFFFFFFFF.toInt(), 0.1f)
            canvas.drawRect(b.left, b.top + i * rh, b.right, b.top + i * rh + rh * 0.55f, paint)
        }
        paint.color = 0x33000000; paint.strokeWidth = 2f
        for (k in 1 until 6) {
            val t = k / 6f
            canvas.drawLine(b.left + b.width() * t, b.top, b.left + inset + (b.width() - 2 * inset) * t, b.bottom, paint)
        }
    }

    private fun rimAndLid(canvas: Canvas, b: RectF, base: Int, open: Float) {
        val lift = 10f * open
        canvas.save(); canvas.rotate(-30f * open, b.left, b.top)
        paint.color = Shade.mix(base, 0xFF000000.toInt(), 0.25f)
        canvas.drawRoundRect(RectF(b.left - 5, b.top - 9 - lift, b.right + 5, b.top - lift), 5f, 5f, paint)
        paint.color = Shade.mix(base, 0xFF000000.toInt(), 0.4f)
        canvas.drawRoundRect(RectF(b.centerX() - 10, b.top - 15 - lift, b.centerX() + 10, b.top - 8 - lift), 3f, 3f, paint)
        canvas.restore()
    }
}
