package app.gumpaper.app.create

import android.graphics.Canvas
import android.graphics.DashPathEffect
import android.graphics.Paint
import android.graphics.Path
import android.graphics.RectF
import android.graphics.Typeface
import java.util.Random
import kotlin.math.max
import kotlin.math.min

/**
 * Small drawn samples for the binding workshop's choices (UX-13: objects and pictures, not words).
 * Each option shows what it does on a scrap of page: a cover swatch, a page edge, lines that are
 * justified or ragged, a verse number in the text or in the margin, and so on. Drawn in a 48 by 32
 * unit box scaled to the chip.
 */
object BindSample {
    private val fill = Paint(Paint.ANTI_ALIAS_FLAG)
    private val line = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.STROKE; strokeCap = Paint.Cap.ROUND; strokeJoin = Paint.Join.ROUND }
    private val text = Paint(Paint.ANTI_ALIAS_FLAG).apply { textAlign = Paint.Align.CENTER }
    private val r = RectF()
    private val path = Path()

    const val W = 48f
    const val H = 32f

    /** Draws option [value] of choice [kind]. [ink] is the chip's line colour; [face] a typeface for type samples. */
    fun draw(c: Canvas, kind: String, value: String, ink: Int, face: Typeface? = null) {
        line.color = ink; line.strokeWidth = 1.6f; fill.color = ink; text.color = ink
        fun lines(x0: Float, x1: Float, y0: Float, n: Int, gap: Float = 5f, ragged: Boolean = false) {
            for (i in 0 until n) {
                val end = if (ragged) x1 - listOf(0f, 7f, 3f, 9f, 2f)[i % 5] else x1
                c.drawLine(x0, y0 + i * gap, end, y0 + i * gap, line)
            }
        }
        when (kind) {
            "material" -> {
                val base = 0xFF8C6A4F.toInt()
                fill.color = base; r.set(8f, 4f, 40f, 28f); c.drawRoundRect(r, 3f, 3f, fill)
                line.strokeWidth = 0.6f
                when (value) {
                    "leather" -> { line.color = 0x55F3E3C8; line.pathEffect = DashPathEffect(floatArrayOf(2f, 1.5f), 0f); r.inset(2.5f, 2.5f); c.drawRoundRect(r, 2f, 2f, line); line.pathEffect = null }
                    "cloth" -> { line.color = 0x30FFFFFF; var x = 9f; while (x < 40f) { c.drawLine(x, 5f, x, 27f, line); x += 1.6f } }
                    "linen" -> { line.color = 0x33FFFFFF; var x = 9f; while (x < 40f) { c.drawLine(x, 5f, x, 27f, line); x += 2.2f }; var y = 5f; while (y < 28f) { c.drawLine(9f, y, 39f, y, line); y += 2.2f } }
                    "kraft" -> { fill.color = 0xFFC9A27A.toInt(); r.set(8f, 4f, 40f, 28f); c.drawRoundRect(r, 3f, 3f, fill); val rnd = Random(5); fill.color = 0x33000000; repeat(40) { c.drawCircle(9f + rnd.nextFloat() * 30f, 5f + rnd.nextFloat() * 22f, 0.35f, fill) } }
                }
            }
            "edges" -> {
                // A closed book from the fore-edge: the page block in its edge colour.
                fill.color = 0xFF5A3A2A.toInt(); r.set(8f, 5f, 40f, 27f); c.drawRoundRect(r, 2f, 2f, fill)
                fill.color = when (value) { "gilt" -> 0xFFC9A54A.toInt(); "coloured" -> 0xFF9E2B22.toInt(); else -> 0xFFEDE6D6.toInt() }
                r.set(10f, 8f, 40f, 24f); c.drawRect(r, fill)
                line.color = 0x22000000; line.strokeWidth = 0.4f; var y = 9f; while (y < 24f) { c.drawLine(10f, y, 40f, y, line); y += 1.3f }
            }
            "texture" -> {
                fill.color = 0xFFF6F1E4.toInt(); r.set(8f, 4f, 40f, 28f); c.drawRect(r, fill)
                line.color = 0x2A000000; line.strokeWidth = 0.45f
                when (value) {
                    "vellum" -> { val rnd = Random(9); repeat(26) { val x = 9f + rnd.nextFloat() * 30f; val y = 5f + rnd.nextFloat() * 22f; c.drawLine(x, y, x + 3f, y + rnd.nextFloat(), line) } }
                    "laid" -> { var y = 5f; while (y < 28f) { c.drawLine(8f, y, 40f, y, line); y += 1.2f }; c.drawLine(18f, 4f, 18f, 28f, line); c.drawLine(30f, 4f, 30f, 28f, line) }
                    "linen" -> { var x = 9f; while (x < 40f) { c.drawLine(x, 4f, x, 28f, line); x += 1.8f }; var y = 5f; while (y < 28f) { c.drawLine(8f, y, 40f, y, line); y += 1.8f } }
                }
            }
            "family" -> { text.typeface = face; text.textSize = 17f; c.drawText("Aa", W / 2, 22f, text) }
            "lines" -> lines(10f, 38f, 8f, 4, ragged = value == "r")
            "paragraphs" -> if (value == "i") { c.drawLine(16f, 7f, 38f, 7f, line); lines(10f, 38f, 12f, 1); c.drawLine(16f, 19f, 38f, 19f, line); lines(10f, 38f, 24f, 1) }
                else { lines(10f, 38f, 6f, 2); lines(10f, 38f, 20f, 2) }
            "verseNumbers" -> {
                text.textSize = 6f; text.typeface = Typeface.DEFAULT_BOLD
                if (value == "MARGIN") { c.drawText("3", 7f, 10f, text); c.drawText("4", 7f, 20f, text); lines(12f, 40f, 8f, 4) }
                else { lines(10f, 40f, 8f, 4); fill.color = 0xFFF6F1E4.toInt(); r.set(19f, 4f, 24f, 9f); c.drawRect(r, fill); c.drawText("3", 21.5f, 9.5f, text) }
            }
            "verseLayout" -> if (value == "VERSE_PER_LINE") { for (i in 0 until 4) { text.textSize = 5f; c.drawText("${i + 1}", 9f, 9.5f + i * 6f, text); c.drawLine(13f, 8f + i * 6f, 38f - (i % 2) * 8f, 8f + i * 6f, line) } }
                else lines(10f, 38f, 8f, 4, ragged = true)
            "ruling" -> {
                fill.color = 0xFFFBF7EC.toInt(); r.set(8f, 4f, 40f, 28f); c.drawRect(r, fill)
                line.color = 0x553B5B8C; line.strokeWidth = 0.6f
                when (value) {
                    "lines" -> { var y = 9f; while (y < 28f) { c.drawLine(10f, y, 38f, y, line); y += 5f } }
                    "dots" -> { fill.color = 0x663B5B8C; var y = 9f; while (y < 28f) { var x = 11f; while (x < 39f) { c.drawCircle(x, y, 0.6f, fill); x += 4f }; y += 5f } }
                }
                line.color = 0x30000000; c.drawRect(r, line)
            }
            // Toggles: the feature shown on, or the same scrap without it.
            "headings" -> { if (value == "on") { line.strokeWidth = 3f; c.drawLine(10f, 7f, 30f, 7f, line); line.strokeWidth = 1.6f }; lines(10f, 38f, 14f, 3) }
            "smallCaps" -> { text.typeface = Typeface.SERIF; text.textSize = 10f; if (value == "on") { text.textSize = 12f; c.drawText("L", 13f, 20f, text); text.textSize = 8.5f; c.drawText("ORD", 27f, 20f, text) } else c.drawText("LORD", W / 2, 20f, text) }
            "redLetters" -> { lines(10f, 38f, 8f, 1); line.color = if (value == "on") 0xFF9E2B22.toInt() else ink; lines(10f, 38f, 14f, 2); line.color = ink; lines(10f, 38f, 24f, 1) }
            "footnotes" -> { lines(10f, 38f, 10f, 3, gap = 6f); if (value == "on") { text.textSize = 6f; text.typeface = Typeface.DEFAULT; c.drawText("a", 25f, 8f, text) } }
            "xrefs" -> { lines(10f, 38f, 10f, 3, gap = 6f); if (value == "on") { text.textSize = 6f; text.typeface = Typeface.create(Typeface.SERIF, Typeface.ITALIC); c.drawText("b", 31f, 8f, text) } }
            "dropNumeral" -> { text.typeface = Typeface.SERIF; if (value == "on") { text.textSize = 20f; c.drawText("1", 13f, 23f, text); lines(20f, 38f, 9f, 4) } else { text.textSize = 7f; c.drawText("1", 12f, 10.5f, text); lines(16f, 38f, 9f, 1); lines(10f, 38f, 15f, 3) } }
            "chapterPages" -> if (value == "on") { r.set(7f, 5f, 22f, 27f); line.strokeWidth = 1.1f; c.drawRect(r, line); r.set(26f, 5f, 41f, 27f); c.drawRect(r, line); line.strokeWidth = 1.2f; lines(9f, 20f, 9f, 3, 4f); lines(28f, 39f, 9f, 3, 4f) }
                else { r.set(14f, 3f, 34f, 29f); line.strokeWidth = 1.1f; c.drawRect(r, line); line.strokeWidth = 1.2f; lines(16f, 32f, 7f, 2, 4f); c.drawLine(16f, 16f, 22f, 16f, line); lines(16f, 32f, 20f, 2, 4f) }
            "hyphenate" -> { lines(10f, 38f, 8f, 3); if (value == "on") { c.drawLine(39.5f, 13f, 42f, 13f, line) } }
            // Row headings: what a row of colours or a slider changes.
            "icon" -> icon(c, value, ink)
            "on", "off" -> { r.set(12f, 9f, 36f, 23f); line.strokeWidth = 1.4f; c.drawRoundRect(r, 7f, 7f, line); c.drawCircle(if (value == "on") 29f else 19f, 16f, 4.5f, fill) }
        }
    }

    private fun icon(c: Canvas, what: String, ink: Int) {
        line.color = ink; line.strokeWidth = 1.6f; fill.color = ink
        when (what) {
            "cover" -> { fill.color = 0xFF5A3A2A.toInt(); r.set(16f, 4f, 34f, 28f); c.drawRoundRect(r, 2f, 2f, fill); fill.color = 0x33000000; r.set(16f, 4f, 19f, 28f); c.drawRect(r, fill) }
            "edge" -> { r.set(14f, 5f, 34f, 27f); c.drawRoundRect(r, 2f, 2f, line); fill.color = 0xFFC9A54A.toInt(); r.set(28f, 8f, 33f, 24f); c.drawRect(r, fill) }
            "paper" -> { r.set(15f, 3f, 33f, 29f); c.drawRect(r, line); path.reset(); path.moveTo(28f, 3f); path.lineTo(33f, 8f); path.lineTo(28f, 8f); path.close(); c.drawPath(path, line) }
            "text" -> { text.typeface = Typeface.SERIF; text.textSize = 18f; c.drawText("A", W / 2, 23f, text) }
            "verse" -> { text.typeface = Typeface.DEFAULT_BOLD; text.textSize = 13f; c.drawText("3", W / 2 - 6f, 15f, text); c.drawLine(24f, 18f, 36f, 18f, line) }
            "heading" -> { line.strokeWidth = 3.5f; c.drawLine(12f, 10f, 34f, 10f, line); line.strokeWidth = 1.4f; c.drawLine(12f, 18f, 38f, 18f, line); c.drawLine(12f, 24f, 38f, 24f, line) }
            "christ" -> { line.color = 0xFF9E2B22.toInt(); line.strokeWidth = 2f; c.drawLine(12f, 12f, 38f, 12f, line); c.drawLine(12f, 19f, 32f, 19f, line) }
            "chapter" -> { text.typeface = Typeface.SERIF; text.textSize = 20f; c.drawText("1", 18f, 24f, text); c.drawLine(26f, 10f, 38f, 10f, line); c.drawLine(26f, 17f, 38f, 17f, line); c.drawLine(26f, 24f, 38f, 24f, line) }
            "margin" -> { r.set(8f, 5f, 24f, 27f); c.drawRect(r, line); line.color = 0x883B5B8C.toInt(); c.drawLine(28f, 10f, 40f, 10f, line); c.drawLine(28f, 16f, 40f, 16f, line); c.drawLine(28f, 22f, 40f, 22f, line) }
            "size" -> { text.typeface = Typeface.SERIF; text.textSize = 10f; c.drawText("a", 16f, 22f, text); text.textSize = 18f; c.drawText("A", 30f, 22f, text) }
            "spacing" -> { c.drawLine(14f, 8f, 34f, 8f, line); c.drawLine(14f, 24f, 34f, 24f, line); line.strokeWidth = 1f; c.drawLine(38f, 10f, 38f, 22f, line); c.drawLine(36f, 12f, 38f, 10f, line); c.drawLine(40f, 12f, 38f, 10f, line); c.drawLine(36f, 20f, 38f, 22f, line); c.drawLine(40f, 20f, 38f, 22f, line) }
            "versegap" -> { text.textSize = 6f; text.typeface = Typeface.DEFAULT_BOLD; c.drawText("1", 12f, 11f, text); c.drawText("2", 12f, 25f, text); c.drawLine(16f, 9f, 36f, 9f, line); c.drawLine(16f, 23f, 32f, 23f, line) }
            "column" -> { r.set(10f, 4f, 38f, 28f); line.strokeWidth = 1f; c.drawRect(r, line); line.strokeWidth = 1.4f; for (i in 0 until 4) c.drawLine(15f, 9f + i * 5f, 33f, 9f + i * 5f, line) }
            "marginLeft", "marginRight" -> {
                r.set(10f, 4f, 38f, 28f); line.strokeWidth = 1f; c.drawRect(r, line)
                val left = what == "marginLeft"
                fill.color = 0x447287FD; if (left) r.set(10f, 4f, 18f, 28f) else r.set(30f, 4f, 38f, 28f); c.drawRect(r, fill)
                line.strokeWidth = 1.4f; for (i in 0 until 4) c.drawLine(if (left) 20f else 13f, 9f + i * 5f, if (left) 35f else 28f, 9f + i * 5f, line)
            }
        }
    }
    /** A cover material's grain over [rect], in whatever units the canvas is in (millimetres on pages). */
    fun grain(c: Canvas, material: String, rect: RectF) {
        val u = max(0.35f, min(rect.width(), rect.height()) / 60f)
        line.strokeWidth = u * 0.25f; line.pathEffect = null
        when (material) {
            "leather" -> { val rnd = Random(3); fill.color = 0x14000000; repeat(((rect.width() * rect.height()) / (u * u * 6f)).toInt().coerceAtMost(2500)) { c.drawCircle(rect.left + rnd.nextFloat() * rect.width(), rect.top + rnd.nextFloat() * rect.height(), u * 0.35f, fill) } }
            "cloth" -> { line.color = 0x1AFFFFFF; var x = rect.left; while (x < rect.right) { c.drawLine(x, rect.top, x, rect.bottom, line); x += u * 0.7f } }
            "linen" -> { line.color = 0x1EFFFFFF; var x = rect.left; while (x < rect.right) { c.drawLine(x, rect.top, x, rect.bottom, line); x += u } ; var y = rect.top; while (y < rect.bottom) { c.drawLine(rect.left, y, rect.right, y, line); y += u } }
            "kraft" -> { val rnd = Random(5); fill.color = 0x22000000; repeat(((rect.width() * rect.height()) / (u * u * 10f)).toInt().coerceAtMost(2000)) { c.drawCircle(rect.left + rnd.nextFloat() * rect.width(), rect.top + rnd.nextFloat() * rect.height(), u * 0.25f, fill) } }
        }
    }

    /** Behind an open page [w] by [h] millimetres, with its top left at the canvas origin: the cover with its material's grain, and the page edges down the side. */
    fun openBook(c: Canvas, w: Float, h: Float, cover: Int, material: String, edge: Int) {
        fill.color = cover
        r.set(-1.5f, -1.5f, w + 3f, h + 1.5f); c.drawRoundRect(r, 1.5f, 1.5f, fill)
        grain(c, material, r)
        fill.color = edge; r.set(w - 0.2f, -0.5f, w + 1.6f, h + 0.5f); c.drawRect(r, fill)
        line.color = 0x22000000; line.strokeWidth = 0.12f; line.pathEffect = null
        var y = 0f; while (y < h) { c.drawLine(w, y, w + 1.6f, y + 0.4f, line); y += 0.7f }
    }

    /** The bound book as it stands closed: cover in its colour and material, page block edge on the right. */
    fun closedBook(c: Canvas, x: Float, y: Float, w: Float, h: Float, cover: Int, material: String, edge: Int) {
        val block = w * 0.14f
        fill.color = edge; r.set(x + w - block - w * 0.04f, y + h * 0.03f, x + w, y + h * 0.97f); c.drawRect(r, fill)
        line.color = 0x26000000; line.strokeWidth = 1f; var ly = r.top + 2f; while (ly < r.bottom) { c.drawLine(r.left, ly, r.right, ly, line); ly += 3f }
        fill.color = cover; r.set(x, y, x + w - block, y + h); c.drawRoundRect(r, w * 0.06f, w * 0.06f, fill)
        c.save(); c.clipRect(r); grain(c, material, r); c.restore()
        fill.color = 0x30000000; r.set(x, y, x + w * 0.1f, y + h); c.drawRect(r, fill)
        if (material == "leather") { line.color = 0x55F3E3C8; line.strokeWidth = 1f; line.pathEffect = DashPathEffect(floatArrayOf(4f, 3f), 0f); r.set(x + w * 0.16f, y + w * 0.08f, x + w - block - w * 0.08f, y + h - w * 0.08f); c.drawRoundRect(r, w * 0.04f, w * 0.04f, line); line.pathEffect = null }
    }
}
