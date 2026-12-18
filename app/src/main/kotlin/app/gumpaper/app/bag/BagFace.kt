package app.gumpaper.app.bag

import android.graphics.Canvas
import android.graphics.DashPathEffect
import android.graphics.Paint
import android.graphics.RectF
import app.gumpaper.core.Id
import app.gumpaper.core.bag.BagContents
import app.gumpaper.core.model.BrushStyle
import app.gumpaper.core.model.Divider
import app.gumpaper.core.model.ToolType

/**
 * Draws one divider face of the open bag with its tab row and the items on it, in millimetres
 * (the caller scales the canvas), and finds what is under a point. Shared by the workshop and the
 * study bag so both show the same object (BAG-01, BAG-03).
 */
class BagFace(private val styleOf: (Id) -> BrushStyle?) {
    companion object {
        const val FACE_W = 250.0
        const val FACE_H = 150.0
        const val TAB_W = 28.0
        const val TAB_H = 11.0
        const val ADD_TAB_X = 0.98f
    }

    private val bagPaint = Paint(Paint.ANTI_ALIAS_FLAG)
    private val stitch = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.STROKE; color = 0x99F5E9D4.toInt(); pathEffect = DashPathEffect(floatArrayOf(2.2f, 1.6f), 0f); strokeWidth = 0.45f }
    private val shadow = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = 0x33000000 }
    private val label = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = 0xCCFFFFFF.toInt(); textSize = 40f; textAlign = Paint.Align.CENTER }
    private val r = RectF()

    fun draw(canvas: Canvas, contents: BagContents, divider: Id?, skip: Id? = null, addTab: Boolean = false) {
        val dividers = contents.liveDividers
        val cur = dividers.firstOrNull { it.id == divider }
        // Tabs: the others behind, the current one joined to its face (BAG-03).
        for (d in dividers) if (d.id != divider) tab(canvas, d.tabX, d.argb, d.icon, false)
        if (addTab) tab(canvas, ADD_TAB_X, 0xFF9C8A70.toInt(), "+", false)
        r.set(1.2f, 1.6f, FACE_W.toFloat() + 1.2f, FACE_H.toFloat() + 1.6f); canvas.drawRoundRect(r, 6f, 6f, shadow)
        bagPaint.color = cur?.argb ?: 0xFF7A5C3E.toInt()
        r.set(0f, 0f, FACE_W.toFloat(), FACE_H.toFloat()); canvas.drawRoundRect(r, 6f, 6f, bagPaint)
        r.inset(3f, 3f); canvas.drawRoundRect(r, 4f, 4f, stitch)
        if (cur != null) tab(canvas, cur.tabX, cur.argb, cur.icon, true)
        for (it in divider?.let(contents::itemsOn).orEmpty()) {
            if (it.stationery.id == skip) continue
            drawItem(canvas, it.stationery.tool, it.stationery.style, it.place.xMm.toFloat(), it.place.yMm.toFloat(), it.place.rotDeg, false)
        }
    }

    fun drawItem(canvas: Canvas, tool: ToolType, style: Id?, x: Float, y: Float, rot: Float, lifted: Boolean) {
        canvas.save(); canvas.translate(x, y); canvas.rotate(rot)
        val s = ToolArt.size(tool)
        val lift = if (lifted) 2.5f else 0f
        r.set(-s.widthMm / 2 + 0.8f, 0.8f + lift, s.widthMm / 2 + 0.8f, s.lengthMm + 0.8f + lift)
        canvas.drawRoundRect(r, 2f, 2f, shadow)
        ToolArt.draw(canvas, tool, style?.let(styleOf))
        canvas.restore()
    }

    private fun tab(canvas: Canvas, tabX: Float, argb: Int, icon: String, front: Boolean) {
        val x = (FACE_W - TAB_W).toFloat() * tabX
        r.set(x, -TAB_H.toFloat(), x + TAB_W.toFloat(), if (front) 4f else 2f)
        bagPaint.color = if (front) argb else ToolArt.mix(argb, 0xFF000000.toInt(), 0.18f)
        canvas.drawRoundRect(r, 3f, 3f, bagPaint)
        // Set at ten times size: tiny text sizes round their advances.
        canvas.save(); canvas.scale(0.1f, 0.1f)
        canvas.drawText(icon, (x + TAB_W.toFloat() / 2) * 10, (-TAB_H.toFloat() / 2 + 1.5f) * 10, label)
        canvas.restore()
    }

    /** The item under ([mx], [my]) face millimetres, topmost first. */
    fun itemAt(contents: BagContents, divider: Id?, mx: Float, my: Float): BagContents.Item? =
        contents.itemsOn(divider ?: return null).lastOrNull {
            val s = ToolArt.size(it.stationery.tool)
            mx >= it.place.xMm - s.widthMm / 2 - 3 && mx <= it.place.xMm + s.widthMm / 2 + 3 && my >= it.place.yMm - 2 && my <= it.place.yMm + s.lengthMm + 2
        }

    /** A divider whose tab is under the point, "+" for the add tab, or null. */
    fun tabAt(contents: BagContents, mx: Float, my: Float, addTab: Boolean): Any? {
        if (my < -TAB_H - 2 || my > 2) return null
        fun hit(tabX: Float) = mx >= (FACE_W - TAB_W) * tabX && mx <= (FACE_W - TAB_W) * tabX + TAB_W
        if (addTab && hit(ADD_TAB_X)) return "+"
        return contents.liveDividers.lastOrNull { hit(it.tabX) } as Divider?
    }
}
