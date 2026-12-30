package app.gumpaper.app.bag

import android.graphics.Canvas
import android.graphics.Paint
import android.graphics.Path

/** The turned-up corner of a sticker book's page. */
internal class PageCorner {
    private val page = Paint(Paint.ANTI_ALIAS_FLAG)
    private val leafPath = Path()

    /** A page corner turned up at ([x], [y]): tapping it leafs on. */
    fun draw(canvas: Canvas, x: Float, y: Float, dir: Float) {
        val s = BagFace.LEAF_MM * 0.72f
        leafPath.reset(); leafPath.moveTo(x, y); leafPath.lineTo(x + dir * s, y); leafPath.lineTo(x, y - s); leafPath.close()
        page.color = 0xFFDCCFB4.toInt(); canvas.drawPath(leafPath, page)
        leafPath.reset(); leafPath.moveTo(x + dir * s, y); leafPath.quadTo(x + dir * s * 0.9f, y - s * 0.75f, x + dir * s * 0.82f, y - s * 0.82f); leafPath.quadTo(x + dir * s * 0.7f, y - s * 0.9f, x, y - s); leafPath.close()
        page.color = 0x30000000; canvas.save(); canvas.translate(dir * 0.5f, -0.5f); canvas.drawPath(leafPath, page); canvas.restore()
        page.color = 0xFFFFFDF6.toInt(); canvas.drawPath(leafPath, page)
    }
}
