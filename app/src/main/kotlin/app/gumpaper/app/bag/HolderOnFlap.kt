package app.gumpaper.app.bag

import android.graphics.Canvas
import android.graphics.DashPathEffect
import android.graphics.LinearGradient
import android.graphics.Paint
import android.graphics.Path
import android.graphics.RectF
import android.graphics.Shader
import app.gumpaper.app.ui.Shade
import app.gumpaper.core.bag.BagContents
import app.gumpaper.core.model.ContainerKind
import app.gumpaper.core.model.Sheet

/**
 * A holder as it hangs in a quick slot (BAG-21): a small one of its kind, as wide as the slot, that
 * still shows what is inside. A pouch or pen roll has the first tools in it standing tips up, so
 * their colours show; a sticker book, tape ring or type case has its first stickers, rolls or style.
 * In flap millimetres from the slot's centre and the flap's lower edge.
 */
class HolderOnFlap internal constructor(private val art: BagArt) {
    private val face = BagFace(art, inkArt = null)
    private val body = Paint(Paint.ANTI_ALIAS_FLAG)
    private val shadow = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = 0x40000000 }
    private val stitch = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.STROKE; color = 0x99F5E9D4.toInt(); strokeWidth = 0.4f; pathEffect = DashPathEffect(floatArrayOf(1.7f, 1.2f), 0f) }
    private val zip = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.STROKE; color = 0xCCD8C9A8.toInt(); strokeWidth = 1f; pathEffect = DashPathEffect(floatArrayOf(0.7f, 0.5f), 0f) }
    private val brass = Paint(Paint.ANTI_ALIAS_FLAG)
    private val path = Path()
    private val r = RectF()

    /** [mirrored]: the flap hangs mirrored for the left hand, and what is inside must not. */
    fun draw(canvas: Canvas, contents: BagContents, h: BagContents.Holder, mirrored: Boolean = false) {
        canvas.save(); if (mirrored) canvas.scale(-1f, 1f)
        when (h.container.kind) {
            ContainerKind.PEN_ROLL -> roll(canvas, h, contents.itemsIn(h.id))
            ContainerKind.TAPE_RING -> ring(canvas, h, contents.itemsIn(h.id))
            ContainerKind.STICKER_BOOK -> shut(canvas, contents, h, BagFace.BOOK_W, BagFace.BOOK_H)
            ContainerKind.TYPE_CASE -> shut(canvas, contents, h, CASE_W, CASE_H)
            else -> pouch(canvas, h, contents.itemsIn(h.id))
        }
        canvas.restore()
    }

    /** The holder as it lies shut on a divider, [w] by [h] millimetres there, made smaller. */
    private fun shut(canvas: Canvas, contents: BagContents, holder: BagContents.Holder, w: Float, h: Float) {
        val k = minOf(WIDE / w, (BOTTOM - TOP) / h)
        canvas.save(); canvas.translate(-w * k / 2, BOTTOM - h * k); canvas.scale(k, k)
        r.set(0f, 0f, w, h); face.drawShut(canvas, contents, holder, RectF(r))
        canvas.restore()
    }

    /** The first of the tools [inside], standing side by side with their tips up at [top] and their other ends hidden below. */
    private fun standing(canvas: Canvas, inside: List<BagContents.Item>, wide: Float, top: Float) {
        val tools = inside.take(STANDING)
        val step = wide / maxOf(tools.size, 3)
        tools.forEachIndexed { i, it ->
            val s = ToolSize.of(it.stationery.tool)
            val k = minOf(step * 1.05f / s.widthMm, TOOL_SCALE)
            canvas.save(); canvas.translate((i - (tools.size - 1) / 2f) * step, top + if (i % 2 == 0) 0f else 1.2f)
            // Turned over about its tip, and no further down than the holder hides.
            canvas.clipRect(-step, -2f, step, STANDS_IN)
            canvas.scale(k, -k); canvas.translate(0f, -s.lengthMm)
            art.tools.draw(canvas, it.stationery.tool, it.stationery.style?.let(art.styleOf))
            canvas.restore()
        }
    }

    private fun pouch(canvas: Canvas, h: BagContents.Holder, inside: List<BagContents.Item>) {
        val c = h.container.argb; val lip = -11f
        r.set(-WIDE / 2 + 0.7f, lip + 0.9f, WIDE / 2 + 0.7f, BOTTOM + 0.9f); canvas.drawRoundRect(r, 3.4f, 3.4f, shadow)
        // The back of its open mouth, then the tools, then its front.
        body.color = Shade.mix(c, 0xFF000000.toInt(), 0.35f); r.set(-WIDE / 2, lip - 2.4f, WIDE / 2, 0f); canvas.drawRoundRect(r, 3f, 3f, body)
        standing(canvas, inside, WIDE - 4f, TOP)
        val mesh = h.container.material == "mesh"
        body.color = if (mesh) (c and 0xFFFFFF) or 0xB0000000.toInt() else c
        r.set(-WIDE / 2, lip, WIDE / 2, BOTTOM); canvas.drawRoundRect(r, 3.4f, 3.4f, body)
        canvas.drawLine(-WIDE / 2 + 2f, lip + 2.2f, WIDE / 2 - 2f, lip + 2.2f, zip)
        r.set(-WIDE / 2 + 1.6f, lip + 4.4f, WIDE / 2 - 1.6f, BOTTOM - 1.6f); canvas.drawRoundRect(r, 2.4f, 2.4f, stitch)
        body.color = Shade.mix(c, 0xFF000000.toInt(), 0.35f); r.set(WIDE / 2 - 5.4f, lip + 1f, WIDE / 2 - 3.4f, lip + 6f); canvas.drawRoundRect(r, 0.8f, 0.8f, body)
    }

    /** Rolled up and tied, seen from its outside, the tools' tips out of the top. */
    private fun roll(canvas: Canvas, h: BagContents.Holder, inside: List<BagContents.Item>) {
        val c = h.container.argb; val half = 8.6f; val top = -11.5f
        r.set(-half + 0.7f, top + 0.9f, half + 0.7f, BOTTOM + 0.9f); canvas.drawRoundRect(r, 3f, 3f, shadow)
        standing(canvas, inside, 2 * half - 3f, TOP)
        body.color = 0xFF000000.toInt()
        body.shader = LinearGradient(-half, 0f, half, 0f, intArrayOf(Shade.mix(c, 0xFF000000.toInt(), 0.3f), Shade.mix(c, 0xFFFFFFFF.toInt(), 0.14f), Shade.mix(c, 0xFF000000.toInt(), 0.34f)), floatArrayOf(0f, 0.36f, 1f), Shader.TileMode.CLAMP)
        r.set(-half, top, half, BOTTOM); canvas.drawRoundRect(r, 3f, 3f, body); body.shader = null
        // The end of the strip lies over the roll, and a thong is tied round it.
        canvas.drawLine(half - 4.4f, top + 1.4f, half - 4.4f, BOTTOM - 1.4f, stitch)
        body.color = Shade.mix(c, 0xFF000000.toInt(), 0.5f); r.set(-half - 0.4f, -5.4f, half + 0.4f, -3.4f); canvas.drawRoundRect(r, 0.9f, 0.9f, body)
        canvas.drawCircle(-1.4f, -4.4f, 1.7f, body)
        path.rewind(); path.moveTo(-1.4f, -4.4f); path.lineTo(-3.6f, 1.6f); path.lineTo(-2.2f, 1.9f); path.lineTo(-0.9f, -3f); path.lineTo(0.6f, 1.2f); path.lineTo(1.8f, 0.7f); path.close(); canvas.drawPath(path, body)
    }

    /** Its first rolls on a short strap, each as it really looks. */
    private fun ring(canvas: Canvas, h: BagContents.Holder, inside: List<BagContents.Item>) {
        body.color = h.container.argb
        r.set(-2.4f, TOP - 4f, 2.4f, BOTTOM); canvas.drawRoundRect(r, 1.6f, 1.6f, body)
        val k = WIDE / (2 * ToolArt.ROLL_RX)
        val rolls = inside.mapNotNull { it.stationery.style?.let(art.styleOf) as? Sheet }
        var room = BOTTOM - TOP - 2 * ToolArt.ROLL_RY * k
        val shown = rolls.takeWhile { s -> room -= ToolArt.rollHeight(s) * k; room >= 0f }.ifEmpty { rolls.take(1) }
        var y = BOTTOM - ToolArt.ROLL_RY * k
        if (shown.isNotEmpty()) { r.set(-WIDE / 2 + 0.6f, y - 3f, WIDE / 2 + 0.8f, BOTTOM + 0.9f); canvas.drawOval(r, shadow) }
        for (s in shown.asReversed()) {
            y -= ToolArt.rollHeight(s) * k
            canvas.save(); canvas.translate(0f, y); canvas.scale(k, k); art.tools.drawRollBody(canvas, s); canvas.restore()
        }
        // The strap comes up out of the top roll, with the ring it hangs by.
        body.color = h.container.argb
        r.set(-2.4f, TOP - 4f, 2.4f, y + 1f); canvas.drawRoundRect(r, 1.4f, 1.4f, body)
        if (r.height() > 3f) { r.inset(0.8f, 0.8f); canvas.drawRoundRect(r, 1f, 1f, stitch) }
        if (shown.isEmpty()) { brass.style = Paint.Style.STROKE; brass.strokeWidth = 1.3f; brass.color = 0xFFC9A24E.toInt(); canvas.drawCircle(0f, -8f, 6f, brass) }
    }

    companion object {
        /** How wide the picture is, and how far it runs above and below the flap's lower edge. */
        const val WIDE = 21f
        const val TOP = -22f
        const val BOTTOM = 4f
        private const val STANDING = 4
        /** A tool in it is drawn no larger than this. */
        private const val TOOL_SCALE = 0.55f
        private const val STANDS_IN = 16f
        /** A type case seen narrower than it is, so its label can be read. */
        private const val CASE_W = 31f
        private const val CASE_H = 37f
    }
}
