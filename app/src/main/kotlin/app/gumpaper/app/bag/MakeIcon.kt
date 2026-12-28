package app.gumpaper.app.bag

import android.graphics.Canvas
import android.graphics.ColorFilter
import android.graphics.Paint
import android.graphics.Path
import android.graphics.PixelFormat
import android.graphics.RectF
import android.graphics.drawable.Drawable
import app.gumpaper.app.ui.Shade
import app.gumpaper.core.model.BrushStyle
import app.gumpaper.core.model.LetterStyle
import app.gumpaper.core.model.RulerStyle
import app.gumpaper.core.model.Sheet
import app.gumpaper.core.model.ToolLook
import app.gumpaper.core.model.ToolType
import app.gumpaper.store.StarterBag

/**
 * The picture on a "make a new ..." control in the workshop (UX-13): the thing itself, lying
 * down, with a small plus badge, instead of a word. Without the [badge] it is just the thing, as
 * the help guide shows it.
 */
class MakeIcon(private val art: ToolArt, private val what: What, private val widthPx: Int, private val heightPx: Int, private val badge: Boolean = true) : Drawable() {
    sealed interface What
    class Tool(val tool: ToolType) : What
    object StickerBook : What
    /** A pad or a sticker made that way. */
    class Piece(val tool: ToolType, val sheet: Sheet) : What
    object DrawSticker : What
    object PictureSticker : What
    object Pouch : What
    object TapeRing : What
    object TypeCase : What
    class Letters(val style: LetterStyle) : What
    object PenRoll : What
    object Pocket : What
    object Loop : What
    object Bible : What
    object Notebook : What

    private val p = Paint(Paint.ANTI_ALIAS_FLAG)
    private val r = RectF()

    override fun getIntrinsicWidth() = widthPx
    override fun getIntrinsicHeight() = heightPx

    override fun draw(canvas: Canvas) {
        val b = bounds
        canvas.save(); canvas.translate(b.left.toFloat(), b.top.toFloat())
        val w = b.width().toFloat(); val h = b.height().toFloat()
        when (val t = what) {
            is Tool -> {
                val s = ToolSize.of(t.tool)
                val k = minOf((w * 0.86f) / s.lengthMm, (h * 0.8f) / s.widthMm)
                canvas.save()
                canvas.translate(w * 0.06f, h / 2); canvas.scale(k, k); canvas.rotate(-90f)
                art.draw(canvas, t.tool, SAMPLE[t.tool])
                canvas.restore()
            }
            is Piece -> {
                val s = ToolSize.of(t.tool); val k = minOf(w * 0.8f / s.widthMm, h * 0.96f / s.lengthMm)
                canvas.save(); canvas.translate(w * 0.44f, (h - s.lengthMm * k) / 2); canvas.scale(k, k)
                art.draw(canvas, t.tool, t.sheet); canvas.restore()
            }
            StickerBook -> {
                p.color = 0xFFF4EEDF.toInt(); r.set(w * 0.3f, h * 0.08f, w * 0.7f, h * 0.96f); canvas.drawRect(r, p)
                p.color = 0xFFB4637A.toInt(); r.set(w * 0.26f, h * 0.04f, w * 0.66f, h * 0.94f); canvas.drawRoundRect(r, 3f, 3f, p)
                p.color = 0xFFFBF7EC.toInt(); r.set(w * 0.36f, h * 0.22f, w * 0.58f, h * 0.72f); canvas.drawRoundRect(r, 3f, 3f, p)
                p.color = 0xFFE0607E.toInt(); canvas.drawCircle(w * 0.47f, h * 0.47f, h * 0.14f, p)
            }
            DrawSticker -> {
                // A blank with a pen line begun on it.
                p.color = 0xFFFDFCF8.toInt(); r.set(w * 0.24f, h * 0.06f, w * 0.64f, h * 0.94f); canvas.drawRoundRect(r, h * 0.14f, h * 0.14f, p)
                p.style = Paint.Style.STROKE; p.strokeWidth = h * 0.02f; p.color = 0x33000000; canvas.drawRoundRect(r, h * 0.14f, h * 0.14f, p)
                p.strokeWidth = h * 0.08f; p.strokeCap = Paint.Cap.ROUND; p.color = 0xFF2F6B6B.toInt()
                canvas.drawPath(Path().apply { moveTo(w * 0.32f, h * 0.62f); cubicTo(w * 0.36f, h * 0.2f, w * 0.46f, h * 0.24f, w * 0.44f, h * 0.5f); cubicTo(w * 0.42f, h * 0.8f, w * 0.52f, h * 0.76f, w * 0.56f, h * 0.42f) }, p)
                p.style = Paint.Style.FILL
            }
            PictureSticker -> {
                // A little landscape with a white cut round it.
                p.color = 0xFFFDFCF8.toInt(); r.set(w * 0.2f, h * 0.08f, w * 0.7f, h * 0.92f); canvas.drawOval(r, p)
                p.style = Paint.Style.STROKE; p.strokeWidth = h * 0.02f; p.color = 0x33000000; canvas.drawOval(r, p); p.style = Paint.Style.FILL
                canvas.save(); canvas.clipPath(Path().apply { addOval(w * 0.24f, h * 0.15f, w * 0.66f, h * 0.85f, Path.Direction.CW) })
                p.color = 0xFF9CC3D9.toInt(); canvas.drawRect(0f, 0f, w, h, p)
                p.color = 0xFFF7D774.toInt(); canvas.drawCircle(w * 0.54f, h * 0.36f, h * 0.09f, p)
                p.color = 0xFF6F8F6A.toInt(); canvas.drawCircle(w * 0.36f, h * 1.02f, h * 0.44f, p); p.color = 0xFF4E7059.toInt(); canvas.drawCircle(w * 0.6f, h * 1.08f, h * 0.44f, p)
                canvas.restore()
            }
            TapeRing -> {
                // Three rolls on a strap, each showing its edge.
                val tapes = StarterBag.TAPES
                p.style = Paint.Style.STROKE; p.strokeWidth = h * 0.05f; p.color = 0xFFB98F3C.toInt(); canvas.drawCircle(w * 0.44f, h * 0.11f, h * 0.08f, p); p.style = Paint.Style.FILL
                val k = h * 0.026f; var y = h * 0.86f
                for (t2 in listOf(tapes[5], tapes[1], tapes[0])) { y -= ToolArt.rollHeight(t2) * k * 0.72f; canvas.save(); canvas.translate(w * 0.44f, y); canvas.scale(k, k); art.drawRollBody(canvas, t2); canvas.restore() }
            }
            TypeCase -> {
                // A tray of small compartments, a few with something in them.
                p.color = 0xFF9A6B42.toInt(); r.set(w * 0.1f, h * 0.12f, w * 0.84f, h * 0.9f); canvas.drawRoundRect(r, h * 0.06f, h * 0.06f, p)
                val cw = w * 0.66f / 4; val ch = h * 0.66f / 2
                for (i in 0 until 8) {
                    val x = w * 0.14f + (i % 4) * cw; val y = h * 0.18f + (i / 4) * ch
                    p.color = 0xFF5E3F25.toInt(); r.set(x + 1.5f, y + 1.5f, x + cw - 1.5f, y + ch - 1.5f); canvas.drawRect(r, p)
                    if (i !in setOf(2, 5)) { p.color = 0xFFF6F0E2.toInt(); r.inset(cw * 0.14f, ch * 0.12f); canvas.drawRoundRect(r, 2f, 2f, p) }
                }
            }
            is Letters -> {
                val s = ToolSize.of(ToolType.LETTERING); val k = h * 0.9f / s.lengthMm
                canvas.save(); canvas.translate(w * 0.47f, h * 0.05f); canvas.scale(k, k); art.draw(canvas, ToolType.LETTERING, t.style); canvas.restore()
            }
            Pouch -> {
                p.color = 0xFF6E8FA8.toInt(); r.set(w * 0.08f, h * 0.22f, w * 0.86f, h * 0.84f); canvas.drawRoundRect(r, h * 0.16f, h * 0.16f, p)
                p.color = 0xFFDCC48A.toInt(); r.set(w * 0.08f, h * 0.36f, w * 0.86f, h * 0.42f); canvas.drawRect(r, p)
            }
            PenRoll -> {
                p.color = 0xFF8B5A2B.toInt(); r.set(w * 0.06f, h * 0.28f, w * 0.88f, h * 0.76f); canvas.drawRoundRect(r, h * 0.24f, h * 0.24f, p)
                p.color = 0xFF5A3A22.toInt(); r.set(w * 0.62f, h * 0.24f, w * 0.68f, h * 0.8f); canvas.drawRect(r, p)
            }
            Pocket -> {
                // Two pens standing in an open patch pocket.
                p.color = 0xFF2B3A67.toInt(); r.set(w * 0.3f, h * 0.08f, w * 0.4f, h * 0.6f); canvas.drawRoundRect(r, w * 0.04f, w * 0.04f, p)
                p.color = 0xFFE58FA8.toInt(); r.set(w * 0.5f, h * 0.16f, w * 0.6f, h * 0.6f); canvas.drawRoundRect(r, w * 0.04f, w * 0.04f, p)
                p.color = 0xFF8C6E52.toInt(); r.set(w * 0.16f, h * 0.42f, w * 0.78f, h * 0.9f); canvas.drawRoundRect(r, h * 0.1f, h * 0.1f, p)
                p.color = 0xFF6B513A.toInt(); r.set(w * 0.16f, h * 0.42f, w * 0.78f, h * 0.5f); canvas.drawRect(r, p)
            }
            Loop -> {
                // One pen held upright by a stitched band across it.
                p.color = 0xFF2B3A67.toInt(); r.set(w * 0.4f, h * 0.06f, w * 0.52f, h * 0.92f); canvas.drawRoundRect(r, w * 0.05f, w * 0.05f, p)
                p.color = 0xFF5A3A22.toInt(); r.set(w * 0.26f, h * 0.42f, w * 0.66f, h * 0.58f); canvas.drawRoundRect(r, h * 0.05f, h * 0.05f, p)
            }
            Bible -> {
                val b = book(canvas, w, h, 0xFFEDE6D6.toInt(), 0xFF5A3A2A.toInt())
                p.color = 0xFFC9A54A.toInt(); val x = b.left + b.width() * 0.56f; val u = b.width() * 0.05f
                canvas.drawRect(x - u, b.top + b.height() * 0.24f, x + u, b.top + b.height() * 0.7f, p)
                canvas.drawRect(x - u * 4.4f, b.top + b.height() * 0.36f, x + u * 4.4f, b.top + b.height() * 0.36f + u * 2, p)
            }
            Notebook -> {
                // A cloth notebook with an elastic band, pages showing at the edge.
                val b = book(canvas, w, h, 0xFFF4EEDF.toInt(), 0xFF3A4E6B.toInt())
                p.color = 0xFF22303F.toInt(); canvas.drawRect(b.left + b.width() * 0.82f, b.top, b.left + b.width() * 0.89f, b.bottom, p)
                p.color = 0xFFF6EEDA.toInt(); canvas.drawRoundRect(b.left + b.width() * 0.2f, b.top + b.height() * 0.2f, b.left + b.width() * 0.7f, b.top + b.height() * 0.38f, 2f, 2f, p)
            }
        }
        if (!badge) { canvas.restore(); return }
        // The plus badge in the corner: "a new one".
        val cr = minOf(w, h) * 0.2f; val cx = w - cr; val cy = h - cr
        p.color = 0xFF7A3B2E.toInt(); canvas.drawCircle(cx, cy, cr, p)
        p.color = 0xFFFFFDF7.toInt(); val a = cr * 0.55f; val t2 = cr * 0.16f
        canvas.drawRect(cx - a, cy - t2, cx + a, cy + t2, p); canvas.drawRect(cx - t2, cy - a, cx + t2, cy + a, p)
        canvas.restore()
    }

    /** A closed book in the shape it has in the bag, its pages showing past the cover; returns the cover's outline. */
    private fun book(canvas: Canvas, w: Float, h: Float, pages: Int, cover: Int): RectF {
        val high = h * 0.9f; val wide = high * BookArt.W / BookArt.H
        val b = RectF(w * 0.45f - wide / 2, h * 0.04f, w * 0.45f + wide / 2, h * 0.04f + high)
        p.color = pages; canvas.drawRect(b.left + wide * 0.1f, b.top + h * 0.04f, b.right + wide * 0.07f, b.bottom + h * 0.02f, p)
        p.color = cover; canvas.drawRoundRect(b, 3f, 3f, p)
        p.color = Shade.mix(cover, 0xFF000000.toInt(), 0.25f); canvas.drawRoundRect(b.left, b.top, b.left + wide * 0.1f, b.bottom, 3f, 3f, p)
        return b
    }

    override fun setAlpha(alpha: Int) { p.alpha = alpha }
    override fun setColorFilter(colorFilter: ColorFilter?) { p.colorFilter = colorFilter }
    @Deprecated("Deprecated in Java") override fun getOpacity() = PixelFormat.TRANSLUCENT

    private companion object {
        val SAMPLE = mapOf<ToolType, ToolLook>(
            ToolType.PEN to BrushStyle(ToolType.PEN, 0xFF2B3A67.toInt(), 0.5f),
            ToolType.PENCIL to BrushStyle(ToolType.PENCIL, 0xFF4A4A4A.toInt(), 0.5f),
            ToolType.HIGHLIGHTER to BrushStyle(ToolType.HIGHLIGHTER, 0xFFFFD54A.toInt(), 5f),
            ToolType.WAX to BrushStyle(ToolType.WAX, 0xFFE58FA8.toInt(), 3f),
            ToolType.RULER to RulerStyle(),
        )
    }
}
