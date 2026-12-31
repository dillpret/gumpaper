package app.gumpaper.app.bag

import android.graphics.Canvas
import android.graphics.DashPathEffect
import android.graphics.Paint
import android.graphics.RectF
import app.gumpaper.core.model.ToolType
import app.gumpaper.text.layout.BibleBinding

/** Where something belongs that is elsewhere now (BAG-22), as a faint print of it with a dashed edge, in millimetres. */
internal class Outlines {
    private val fill = Paint(Paint.ANTI_ALIAS_FLAG)
    private val edge = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.STROKE; strokeWidth = 0.5f; pathEffect = DashPathEffect(floatArrayOf(2f, 1.6f), 0f) }
    private val r = RectF()

    /** They lie on cloth of colour [argb]. */
    fun on(argb: Int) {
        val dark = BibleBinding.dark(argb)
        fill.color = if (dark) 0x14FFFFFF else 0x12000000; edge.color = if (dark) 0x70FFF3D6 else 0x66402E1C
    }

    /** [tool], its tip at the top in the middle. */
    fun tool(canvas: Canvas, tool: ToolType) { val s = ToolSize.of(tool); box(canvas, -s.widthMm / 2, 0f, s.widthMm / 2, s.lengthMm, minOf(3f, s.widthMm / 3)) }

    fun box(canvas: Canvas, left: Float, top: Float, right: Float, bottom: Float, corner: Float) {
        r.set(left, top, right, bottom)
        canvas.drawRoundRect(r, corner, corner, fill); canvas.drawRoundRect(r, corner, corner, edge)
    }

    /** [book], on the divider or out on the desk. */
    fun book(canvas: Canvas, book: BagBook) {
        canvas.save(); canvas.translate(book.place.xMm.toFloat(), book.place.yMm.toFloat()); canvas.rotate(book.place.rotDeg)
        box(canvas, -book.wMm / 2, 0f, book.wMm / 2, BookArt.H, 2.5f)
        canvas.restore()
    }
}
