package app.gumpaper.app.bag

import android.graphics.Canvas
import android.graphics.DashPathEffect
import android.graphics.Paint
import android.graphics.Path
import android.graphics.RectF

/** The little edit pill on an open holder (owner, 2026-12-20): a tag stitched over its top right corner, with a pencil and three dots. */
internal class EditPill {
    private val shadow = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = 0x33000000 }
    private val paper = Paint(Paint.ANTI_ALIAS_FLAG)
    private val pen = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.STROKE; strokeWidth = 0.7f; strokeCap = Paint.Cap.ROUND; strokeJoin = Paint.Join.ROUND; color = INK }
    private val stitch = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.STROKE; strokeWidth = 0.4f; pathEffect = DashPathEffect(floatArrayOf(1.4f, 1.0f), 0f); color = 0x664A3A2C }
    private val tip = Path()
    private val r = RectF()

    fun draw(canvas: Canvas, p: RectF) {
        val rad = p.height() / 2
        r.set(p.left + 0.4f, p.top + 0.7f, p.right + 0.4f, p.bottom + 0.7f); canvas.drawRoundRect(r, rad, rad, shadow)
        paper.color = 0xFFF6EBD6.toInt(); canvas.drawRoundRect(p, rad, rad, paper)
        r.set(p.left + 1f, p.top + 1f, p.right - 1f, p.bottom - 1f); canvas.drawRoundRect(r, rad - 1f, rad - 1f, stitch)
        val cx = p.left + 5.5f; val cy = p.centerY()
        canvas.save(); canvas.rotate(-45f, cx, cy)
        r.set(cx - 3f, cy - 0.9f, cx + 2f, cy + 0.9f); canvas.drawRoundRect(r, 0.4f, 0.4f, pen)
        tip.rewind(); tip.moveTo(cx + 2f, cy - 0.9f); tip.lineTo(cx + 3.6f, cy); tip.lineTo(cx + 2f, cy + 0.9f); canvas.drawPath(tip, pen)
        canvas.restore()
        paper.color = INK
        for (i in 0 until 3) canvas.drawCircle(p.left + 10.5f + i * 2.2f, cy, 0.55f, paper)
    }

    private companion object { const val INK = 0xFF4A3A2C.toInt() }
}
