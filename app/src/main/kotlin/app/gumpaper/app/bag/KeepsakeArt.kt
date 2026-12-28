package app.gumpaper.app.bag

import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.DashPathEffect
import android.graphics.LinearGradient
import android.graphics.Paint
import android.graphics.Path
import android.graphics.RectF
import android.graphics.Shader
import android.util.LruCache
import app.gumpaper.app.Shade
import app.gumpaper.core.model.BrushStyle
import app.gumpaper.core.model.Sheet
import app.gumpaper.core.model.ToolLook
import app.gumpaper.core.model.ToolType
import kotlin.math.ceil

/** What a tool is called in menus, notes and the wastebasket. */
fun ToolType.title(): String = when (this) {
    ToolType.WAX -> "Wax pencil"
    ToolType.STICKY_NOTE -> "Sticky notes"
    ToolType.SCRAP -> "Paper pad"
    ToolType.TAPE -> "Roll of tape"
    ToolType.LETTERING -> "Lettering style"
    ToolType.HEADING -> "Heading stencil"
    else -> code.replaceFirstChar { it.uppercase() }
}

/** A Keepsake's name, such as "Keepsake highlighter". */
fun ToolType.keepsakeTitle(): String = "Keepsake " + title().replaceFirstChar { it.lowercase() }

/**
 * The clipping pocket of a Keepsake (TAG-05): a small paper envelope with the tool clipped to its
 * front and the prints of where it was used peeking out of the top, and the ribbon that tells a
 * Keepsake from its ordinary copies wherever it is drawn. In millimetres, tool tip down.
 */
object KeepsakeArt {
    /** Where the envelope starts below the top of the whole pocket. */
    private const val BODY_TOP = 24f
    private const val SIDE = 6f
    /** Room beside a long tool for the prints and the envelope's face. */
    private const val FACE_W = 32f
    private const val MIN_H = 74f
    /** Tools longer than this stand clipped to the side; shorter ones sit in the middle of the envelope. */
    private const val LONG_MM = 60f
    /** The most prints that peek out: after that it simply looks full. */
    const val PEEKING = 3

    private val CREAM = 0xFFF3E7CF.toInt()
    private val PRINT = 0xFFFFFCF4.toInt()
    private val INK = 0xFF000000.toInt()
    private val WHITE = 0xFFFFFFFF.toInt()

    fun size(tool: ToolType): Pair<Float, Float> {
        val s = ToolArt.size(tool)
        return if (s.lengthMm > LONG_MM) (SIDE + s.widthMm + FACE_W) to s.lengthMm + 4f
        else maxOf(s.widthMm + 2 * SIDE + 6f, 46f) to maxOf(MIN_H, BODY_TOP + s.lengthMm + 14f)
    }

    /** The envelope's front, below its opening, which can be written on. */
    fun front(b: RectF, out: RectF = RectF()): RectF = out.apply { set(b.left, b.top + BODY_TOP, b.right, b.bottom) }

    /** Where the tool stands on the pocket at [b]: its centre and its top. */
    fun toolAt(b: RectF, tool: ToolType): Pair<Float, Float> {
        val s = ToolArt.size(tool)
        return if (s.lengthMm > LONG_MM) (b.left + SIDE + s.widthMm / 2) to b.top + 2f
        else b.centerX() to (b.top + BODY_TOP + (b.height() - BODY_TOP - s.lengthMm) / 2 + 1.5f)
    }

    /** The paper a new pocket is made of: a pale version of the tool's own colour. */
    fun paperFor(look: ToolLook?): Int {
        val own = when (look) { is BrushStyle -> look.argb; is Sheet -> look.look.paperArgb; else -> CREAM }
        val hsv = FloatArray(3); Color.colorToHSV(own, hsv)
        // Black and grey ink have no colour to lend: plain cream paper.
        if (hsv[1] * hsv[2] < 0.08f) return CREAM
        hsv[1] = (hsv[1] * 0.5f).coerceIn(0.14f, 0.3f); hsv[2] = 0.94f
        return Shade.mix(Color.HSVToColor(hsv), CREAM, 0.2f)
    }

    private val p = Paint(Paint.ANTI_ALIAS_FLAG)
    private val line = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.STROKE; strokeCap = Paint.Cap.ROUND; strokeJoin = Paint.Join.ROUND }
    private val stitches = DashPathEffect(floatArrayOf(1.7f, 1.3f), 0f)
    private val r = RectF()
    private val path = Path()

    /** Pixels per millimetre for cached pictures: pockets are never drawn much larger than this. */
    private const val PX_PER_MM = 10f
    private val pictures = object : LruCache<String, Bitmap>(24 * 1024 * 1024) {
        override fun sizeOf(key: String, value: Bitmap) = value.allocationByteCount
    }
    private val placing = Paint(Paint.ANTI_ALIAS_FLAG or Paint.FILTER_BITMAP_FLAG)

    /**
     * What [draw] draws within [area] (millimetres), placed as a picture that is drawn once on the
     * CPU, as [ToolArt] does with tools: a frame only places a bitmap. (Drawn as vectors on
     * the hardware canvas, the pocket took the CI emulator offline within seconds, 2026-12-22.)
     */
    private fun placed(canvas: Canvas, key: String, area: RectF, draw: (Canvas) -> Unit) {
        val bmp = pictures.get(key) ?: Bitmap.createBitmap(ceil(area.width() * PX_PER_MM).toInt(), ceil(area.height() * PX_PER_MM).toInt(), Bitmap.Config.ARGB_8888).also { b ->
            val c = Canvas(b); c.scale(PX_PER_MM, PX_PER_MM); c.translate(-area.left, -area.top)
            draw(c); pictures.put(key, b)
        }
        canvas.drawBitmap(bmp, null, RectF(area.left, area.top, area.left + bmp.width / PX_PER_MM, area.top + bmp.height / PX_PER_MM), placing)
    }

    /**
     * Draws the pocket at [b] in paper [argb] with [prints] peeking out. [drawTool] draws the tool
     * with the canvas at its own centre and top, or is null while it is out in a quick slot.
     * [write] draws what is written on the envelope's [front], from its corner (BAG-19).
     */
    fun draw(canvas: Canvas, b: RectF, argb: Int, tool: ToolType, prints: Int, write: ((Canvas) -> Unit)? = null, drawTool: (() -> Unit)?) {
        val s = ToolArt.size(tool)
        val long = s.lengthMm > LONG_MM
        val peeking = prints.coerceIn(0, PEEKING)
        canvas.save(); canvas.translate(b.left, b.top)
        placed(canvas, "envelope|${tool.code}|$argb|$peeking|${b.width()}|${b.height()}", RectF(-2f, 0f, b.width() + 3f, b.height() + 3f)) { envelope(it, RectF(0f, 0f, b.width(), b.height()), argb, tool, peeking) }
        canvas.restore()
        if (write != null) front(b).let { f -> canvas.save(); canvas.clipRect(f); canvas.translate(f.left, f.top); write(canvas); canvas.restore() }
        val (tx, ty) = toolAt(b, tool)
        if (drawTool != null) { canvas.save(); canvas.translate(tx, ty); drawTool(); canvas.restore() }
        if (long) clip(canvas, tx, b.top + BODY_TOP + 5f, s.widthMm) else if (tool != ToolType.STICKER) clip(canvas, tx - s.widthMm / 5, ty - 2f, 8f)
    }

    /** The paper envelope at [b] with its stitching and [prints] standing in it, without its tool. */
    private fun envelope(canvas: Canvas, b: RectF, argb: Int, tool: ToolType, prints: Int) {
        val s = ToolArt.size(tool)
        val long = s.lengthMm > LONG_MM
        val top = b.top + BODY_TOP
        val dark = Shade.mix(argb, INK, 0.2f)
        // The envelope's back, a little taller than its front, with a soft shadow round it all.
        p.color = 0x33000000; r.set(b.left + 0.9f, top - 4.2f, b.right + 0.9f, b.bottom + 1.4f); canvas.drawRoundRect(r, 4f, 4f, p)
        p.color = Shade.mix(argb, INK, 0.3f); r.set(b.left, top - 5f, b.right, b.bottom - 6f); canvas.drawRoundRect(r, 4f, 4f, p)
        prints(canvas, if (long) b.left + SIDE + s.widthMm + 1f else b.left + 4f, b.right - 3f, top, prints)
        // The front, its opening dipping for a thumb.
        val dipAt = if (long) (b.left + SIDE + s.widthMm + b.right) / 2 else b.centerX()
        path.reset()
        path.moveTo(b.left, top + 3f); path.quadTo(b.left, top, b.left + 3f, top)
        path.lineTo(dipAt - 9f, top); path.cubicTo(dipAt - 5f, top, dipAt - 5f, top + 5f, dipAt, top + 5f); path.cubicTo(dipAt + 5f, top + 5f, dipAt + 5f, top, dipAt + 9f, top)
        path.lineTo(b.right - 3f, top); path.quadTo(b.right, top, b.right, top + 3f)
        path.lineTo(b.right, b.bottom - 4f); path.quadTo(b.right, b.bottom, b.right - 4f, b.bottom)
        path.lineTo(b.left + 4f, b.bottom); path.quadTo(b.left, b.bottom, b.left, b.bottom - 4f); path.close()
        canvas.save(); canvas.translate(0f, -0.7f); p.color = 0x2A000000; canvas.drawPath(path, p); canvas.restore()
        p.color = argb; canvas.drawPath(path, p)
        line.color = Shade.mix(argb, WHITE, 0.45f); line.strokeWidth = 0.5f; line.pathEffect = null; canvas.drawPath(path, line)
        // Stitched round the sides and the foot.
        line.color = dark; line.strokeWidth = 0.45f; line.pathEffect = stitches
        path.reset(); path.moveTo(b.left + 2.4f, top + 5f); path.lineTo(b.left + 2.4f, b.bottom - 5f); path.quadTo(b.left + 2.4f, b.bottom - 2.4f, b.left + 5f, b.bottom - 2.4f)
        path.lineTo(b.right - 5f, b.bottom - 2.4f); path.quadTo(b.right - 2.4f, b.bottom - 2.4f, b.right - 2.4f, b.bottom - 5f); path.lineTo(b.right - 2.4f, top + 5f)
        canvas.drawPath(path, line); line.pathEffect = null
    }

    /** Little instant prints standing in the envelope, each at its own angle. */
    private fun prints(canvas: Canvas, left: Float, right: Float, top: Float, n: Int) {
        val w = 17f
        val mid = (left + right) / 2; val spread = (right - left - w).coerceAtLeast(0f) / 2
        for ((i, at) in PRINTS.take(n).withIndex()) {
            canvas.save()
            canvas.translate(mid + at[0] * spread, top - at[1]); canvas.rotate(at[2])
            p.color = 0x30000000; r.set(-w / 2 + 0.5f, 0.8f, w / 2 + 0.5f, 26f); canvas.drawRoundRect(r, 0.9f, 0.9f, p)
            p.color = PRINT; r.set(-w / 2, 0f, w / 2, 26f); canvas.drawRoundRect(r, 0.9f, 0.9f, p)
            p.color = PICTURES[i]; r.set(-w / 2 + 1.7f, 1.8f, w / 2 - 1.7f, 16f); canvas.drawRoundRect(r, 0.5f, 0.5f, p)
            // A few lines of writing on the picture.
            line.color = 0x66604A34; line.strokeWidth = 0.7f; line.pathEffect = null
            for (k in 0 until 3) canvas.drawLine(-w / 2 + 3.6f, 5f + k * 3.4f, w / 2 - (if (k == 2) 8f else 3.6f), 5f + k * 3.4f, line)
            canvas.restore()
        }
    }

    /** A brass clip across a tool [widthMm] wide, its top edge centred on ([x], [y]). */
    private fun clip(canvas: Canvas, x: Float, y: Float, widthMm: Float) {
        val half = widthMm / 2 + 1.8f
        canvas.save(); canvas.translate(x, y)
        placed(canvas, "clip|$widthMm", RectF(-half - 1f, -1f, half + 1.5f, 6.1f)) { brass(it, 0f, 0f, half) }
        canvas.restore()
    }

    private fun brass(canvas: Canvas, x: Float, y: Float, half: Float) {
        p.color = 0x40000000; r.set(x - half + 0.4f, y + 0.7f, x + half + 0.4f, y + 5.1f); canvas.drawRoundRect(r, 1.8f, 1.8f, p)
        p.shader = LinearGradient(x - half, y, x + half, y + 4.4f, intArrayOf(0xFFF3D98B.toInt(), 0xFFC9A24E.toInt(), 0xFF8E6B2A.toInt()), floatArrayOf(0f, 0.5f, 1f), Shader.TileMode.CLAMP)
        p.color = INK
        r.set(x - half, y, x + half, y + 4.4f); canvas.drawRoundRect(r, 1.8f, 1.8f, p); p.shader = null
        line.color = 0x99FFF3CF.toInt(); line.strokeWidth = 0.4f; line.pathEffect = null; canvas.drawLine(x - half + 1.8f, y + 0.9f, x + half - 1.8f, y + 0.9f, line)
    }

    /**
     * The satin ribbon tied round a Keepsake, drawn over the tool with the canvas at its centre
     * and top: a long tool wears it round its barrel, [at] this share of the way down, a flat one
     * on its corner.
     */
    fun ribbon(canvas: Canvas, tool: ToolType, at: Float = RIBBON_AT) {
        val s = ToolArt.size(tool); val hw = s.widthMm / 2
        val long = s.lengthMm > LONG_MM
        val y = if (long) s.lengthMm * at else 0f
        val area = if (long) RectF(-maxOf(hw, 7f) - 1f, y - 3f, maxOf(hw, 7f) + 1f, y + 10f) else RectF(hw - 11f, -4f, hw + 6f, 11f)
        placed(canvas, "ribbon|${tool.code}|$at", area) { tied(it, tool, at) }
    }

    private fun tied(canvas: Canvas, tool: ToolType, at: Float) {
        val s = ToolArt.size(tool)
        val hw = s.widthMm / 2
        if (s.lengthMm > LONG_MM) {
            val y = s.lengthMm * at
            p.color = 0x33000000; r.set(-hw - 0.2f, y + 0.6f, hw + 0.4f, y + 4.4f); canvas.drawRoundRect(r, 0.8f, 0.8f, p)
            satin(-hw, hw); r.set(-hw - 0.4f, y, hw + 0.4f, y + 3.8f); canvas.drawRoundRect(r, 0.8f, 0.8f, p); p.shader = null
            bow(canvas, 0f, y + 1.9f, 1f)
        } else bow(canvas, hw - 2.5f, 1.5f, if (s.widthMm < 26f) 0.85f else 1.15f)
    }

    private fun satin(l: Float, rt: Float) {
        p.color = INK
        p.shader = LinearGradient(l, 0f, rt, 0f, intArrayOf(DEEP, ROSE, LIGHT, ROSE, DEEP), floatArrayOf(0f, 0.25f, 0.4f, 0.65f, 1f), Shader.TileMode.CLAMP)
    }

    /** A small bow with round loops and two tails. */
    private fun bow(canvas: Canvas, x: Float, y: Float, k: Float) {
        canvas.save(); canvas.translate(x, y); canvas.scale(k, k)
        for (dx in floatArrayOf(0.35f, 0f)) {
            val shade = dx > 0
            canvas.save(); if (shade) canvas.translate(dx, 0.6f)
            for (side in floatArrayOf(-1f, 1f)) {
                canvas.save(); canvas.scale(side, 1f)
                path.reset(); path.moveTo(0f, 0f); path.quadTo(2.4f, 2.6f, 3f, 6.2f); path.quadTo(3.6f, 6.8f, 4.6f, 5.6f); path.quadTo(3.6f, 2.2f, 0.6f, -0.4f); path.close()
                p.color = if (shade) 0x38000000 else DEEP; canvas.drawPath(path, p)
                path.reset(); path.moveTo(0f, 0f); path.cubicTo(2f, -3.6f, 6.4f, -3.4f, 5.8f, -0.4f); path.cubicTo(5.6f, 2f, 2f, 1.8f, 0f, 0f); path.close()
                p.color = if (shade) 0x38000000 else ROSE; canvas.drawPath(path, p)
                if (!shade) { line.color = LIGHT; line.strokeWidth = 0.45f; line.pathEffect = null; canvas.drawLine(2f, -1.1f, 4.4f, -1.5f, line) }
                canvas.restore()
            }
            canvas.restore()
        }
        p.color = DEEP; r.set(-1.2f, -1.2f, 1.2f, 1.2f); canvas.drawRoundRect(r, 0.8f, 0.8f, p)
        p.color = LIGHT; canvas.drawCircle(-0.3f, -0.4f, 0.35f, p)
        canvas.restore()
    }

    /** Above the name tape, and on the flap the part of the barrel that shows above its loop. */
    private const val RIBBON_AT = 0.39f
    const val FLAP_RIBBON_AT = 0.62f
    private val ROSE = 0xFFC5566B.toInt(); private val DEEP = 0xFF9A3C51.toInt(); private val LIGHT = 0xFFEFA3AF.toInt()
    /** Each print's place across the opening (-1 to 1), how far it stands out, and its tilt. */
    private val PRINTS = listOf(floatArrayOf(-0.7f, 17f, -8f), floatArrayOf(0.8f, 19f, 7f), floatArrayOf(0f, 14f, -2f))
    private val PICTURES = intArrayOf(0xFFF6E3B8.toInt(), 0xFFD5E3D8.toInt(), 0xFFF0D3CF.toInt())
}
