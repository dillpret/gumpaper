package app.gumpaper.app.study

import android.content.Context
import android.graphics.Canvas
import android.graphics.Paint
import android.graphics.RectF
import android.view.View
import app.gumpaper.app.Ui
import app.gumpaper.core.model.BrushStyle
import app.gumpaper.core.model.ToolType

/**
 * One bag tool in the study tray, drawn as its tip in its own colour (UX-13: an object, not a
 * label): a round nib for pens and pencils, a broad chisel for highlighters, a crayon end for wax.
 * A stand-in until the satchel's quick slots arrive (WU-15).
 */
class ToolChip(context: Context, val brush: BrushStyle, onTap: () -> Unit) : View(context) {
    var chosen = false
        set(v) { if (field != v) { field = v; invalidate() } }

    private val fill = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = brush.argb or 0xFF000000.toInt() }
    private val ring = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.STROKE; strokeWidth = Ui.dp(context, 2.5f); color = Ui.ACCENT }
    private val edge = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.STROKE; strokeWidth = Ui.dp(context, 1f); color = 0x33000000 }
    private val r = RectF()

    init {
        isClickable = true
        setOnClickListener { onTap() }
        contentDescription = brush.tool.code
    }

    override fun onMeasure(widthMeasureSpec: Int, heightMeasureSpec: Int) {
        val s = Ui.dp(context, 44f).toInt()
        setMeasuredDimension(s, s)
    }

    override fun onDraw(canvas: Canvas) {
        val cx = width / 2f; val cy = height / 2f; val u = width / 44f
        when (brush.tool) {
            ToolType.HIGHLIGHTER -> { r.set(cx - 9 * u, cy - 13 * u, cx + 9 * u, cy + 13 * u); canvas.drawRoundRect(r, 3 * u, 3 * u, fill); canvas.drawRoundRect(r, 3 * u, 3 * u, edge) }
            ToolType.WAX -> { r.set(cx - 8 * u, cy - 13 * u, cx + 8 * u, cy + 13 * u); canvas.drawRoundRect(r, 8 * u, 8 * u, fill); canvas.drawRoundRect(r, 8 * u, 8 * u, edge) }
            else -> {
                // Size shows as dot size, so a fine pen and a bold one look different.
                val rad = (5f + brush.sizeMm * 6f).coerceIn(5f, 12f) * u
                canvas.drawCircle(cx, cy, rad, fill); canvas.drawCircle(cx, cy, rad, edge)
                if (brush.tool == ToolType.PENCIL) canvas.drawCircle(cx, cy, rad * 0.45f, Paint(Paint.ANTI_ALIAS_FLAG).apply { color = 0x55FFFFFF })
            }
        }
        if (chosen) canvas.drawCircle(cx, cy, 19 * u, ring)
    }
}
