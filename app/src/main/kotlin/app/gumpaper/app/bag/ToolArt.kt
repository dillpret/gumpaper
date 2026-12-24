package app.gumpaper.app.bag

import android.graphics.Bitmap
import android.graphics.BlurMaskFilter
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.LinearGradient
import android.graphics.Paint
import android.graphics.Path
import android.graphics.PorterDuff
import android.graphics.PorterDuffXfermode
import android.graphics.RectF
import android.graphics.Shader
import android.graphics.Typeface
import android.util.LruCache
import app.gumpaper.app.letters.StyleSample
import app.gumpaper.app.surface.RulerArt
import app.gumpaper.core.MmRect
import app.gumpaper.core.MmSize
import app.gumpaper.core.model.Body
import app.gumpaper.core.model.BrushStyle
import app.gumpaper.core.model.Finish
import app.gumpaper.core.model.LetterStyle
import app.gumpaper.core.model.Nib
import app.gumpaper.core.model.ObjectShape
import app.gumpaper.core.model.RulerStyle
import app.gumpaper.core.model.Sheet
import app.gumpaper.core.model.TapeEnd
import app.gumpaper.core.model.ToolLook
import app.gumpaper.core.model.ToolType
import java.util.Locale
import java.util.Random
import kotlin.math.cos

/**
 * Artwork for bag tools, drawn at roughly life size in millimetres (BAG-03) with soft lighting
 * from the upper left (WU-19). A tool stands upright: its top at y = 0, centred on x = 0.
 *
 * Owner direction (2026-12-18): no perfect points or hard triangles, since no real pen is a
 * perfect point. Every tip bends in gently and ends in a round nub. Each tool has three body
 * looks ([Body]): SOFT (Japanese and Korean study stationery, the default), ACADEMIA (dark
 * lacquer, wood and brass) and POP (bright colour blocks, stripes and dots).
 */
object ToolArt {
    class Size(val widthMm: Float, val lengthMm: Float)

    fun size(tool: ToolType): Size = when (tool) {
        ToolType.PEN -> Size(10f, 100f)
        ToolType.PENCIL -> Size(8f, 100f)
        ToolType.HIGHLIGHTER -> Size(15f, 92f)
        ToolType.WAX -> Size(9f, 88f)
        ToolType.ERASER -> Size(22f, 46f)
        ToolType.HEADING -> Size(24f, 66f)
        ToolType.TWEEZERS -> Size(9f, 72f)
        // Pads and stickers lie flat in the bag, smaller than life so a few fit side by side.
        ToolType.STICKY_NOTE -> Size(34f, 38f)
        ToolType.SCRAP -> Size(38f, 50f)
        ToolType.STICKER -> Size(20f, 24f)
        ToolType.TAPE -> Size(30f, 26f)
        ToolType.LETTERING -> Size(22f, 25f)
        ToolType.RULER -> Size(15f, 96f)
        else -> Size(12f, 60f)
    }

    private val paint = Paint(Paint.ANTI_ALIAS_FLAG)
    private val edgePaint = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.STROKE; strokeWidth = 0.3f }
    private val r = RectF()
    private const val WHITE = 0xFFFFFFFF.toInt()
    private const val BLACK = 0xFF000000.toInt()
    private const val GOLD = 0xFFC9A24E.toInt()
    private const val SILVER = 0xFFC9CCD2.toInt()
    private const val LACQUER = 0xFF1C1816.toInt()
    private const val CEDAR = 0xFFE2BF8E.toInt()
    private const val GRAPHITE = 0xFF4A4A50.toInt()

    /** Pixels per millimetre for cached tool pictures: a little sharper than a 320 dpi screen. */
    private const val PX_PER_MM = 14f
    private val cache = object : LruCache<Key, Bitmap>(48 * 1024 * 1024) {
        override fun sizeOf(key: Key, value: Bitmap) = value.allocationByteCount
    }
    private val bitmapPaint = Paint(Paint.ANTI_ALIAS_FLAG or Paint.FILTER_BITMAP_FLAG)
    private val dst = RectF()

    /**
     * Draws in millimetre units; the caller scales and places the canvas. The picture is drawn
     * once on the CPU into a cached bitmap and then placed, so the GPU only ever scales a
     * bitmap. (Drawn as vectors on a hardware canvas, the new art took the CI emulator's
     * software GPU offline at the first frame, 2026-12-18; caching is also cheaper per frame.)
     */
    fun draw(canvas: Canvas, tool: ToolType, style: ToolLook?) {
        val bmp = pictureOf(Key(tool, style))
        val wMm = bmp.width / PX_PER_MM; val hMm = bmp.height / PX_PER_MM
        dst.set(-wMm / 2f, -1f, wMm / 2f, hMm - 1f)
        canvas.drawBitmap(bmp, null, dst, bitmapPaint)
    }

    private data class Key(val tool: ToolType, val look: ToolLook?, val roll: Boolean = false)

    /** The picture of a tool, drawn when first asked for. One at a time: the drawing shares its paints. */
    private fun pictureOf(key: Key): Bitmap = cache.get(key) ?: synchronized(cache) {
        cache.get(key) ?: run {
            val s = size(key.tool)
            val pad = 1f // mm around the tool for clips and sparkles that stand proud
            val w = ((s.widthMm + 2 * pad + 4f) * PX_PER_MM).toInt(); val h = ((s.lengthMm + 2 * pad) * PX_PER_MM).toInt()
            Bitmap.createBitmap(w, h, Bitmap.Config.ARGB_8888).also { b ->
                val c = Canvas(b); c.scale(PX_PER_MM, PX_PER_MM); c.translate(w / PX_PER_MM / 2f, pad)
                drawVector(c, key.tool, key.look); cache.put(key, b)
            }
        }
    }

    /**
     * Makes a tool's picture and its shadow ready ahead of time, on any thread, so the bag opens
     * without drawing them. False once there is no room left to keep more.
     */
    fun warm(tool: ToolType, look: ToolLook?): Boolean {
        if (cache.size() > cache.maxSize() * 3 / 4) return false
        shadowOf(Key(tool, look))
        return true
    }

    /**
     * Draws one piece of a pad, or a sticker, in its own millimetres at the given pixels each: set
     * by the app with the open bag's pictures, so everything that draws tools needs only this.
     */
    var piece: ((Canvas, Sheet, ToolType, Double) -> Unit)? = null

    /** Draws a sample of a lettering style in the box given, over the paper colour given: set by the app like [piece]. */
    var letters: ((Canvas, LetterStyle, RectF, Int) -> Unit)? = null

    private val shadowCache = object : LruCache<Key, Pair<Bitmap, IntArray>>(12 * 1024 * 1024) {
        override fun sizeOf(key: Key, value: Pair<Bitmap, IntArray>) = value.first.allocationByteCount
    }
    private val shadowPaint = Paint(Paint.ANTI_ALIAS_FLAG or Paint.FILTER_BITMAP_FLAG).apply { color = 0x48000000 }

    /**
     * A soft shadow in the tool's own shape, offset by ([dxMm], [dyMm]): the tool lying on the
     * bag rather than on a dark rectangle. Blurred once on the CPU and cached, like [draw].
     */
    fun drawShadow(canvas: Canvas, tool: ToolType, style: ToolLook?, dxMm: Float, dyMm: Float) {
        val key = Key(tool, style)
        val (alpha, off) = shadowOf(key)
        val bmp = pictureOf(key)
        val wMm = bmp.width / PX_PER_MM
        val l = -wMm / 2f + off[0] / PX_PER_MM + dxMm; val t = -1f + off[1] / PX_PER_MM + dyMm
        dst.set(l, t, l + alpha.width / PX_PER_MM, t + alpha.height / PX_PER_MM)
        canvas.drawBitmap(alpha, null, dst, shadowPaint)
    }

    private fun shadowOf(key: Key): Pair<Bitmap, IntArray> = shadowCache.get(key) ?: run {
        val off = IntArray(2)
        val blur = Paint().apply { maskFilter = BlurMaskFilter(0.9f * PX_PER_MM, BlurMaskFilter.Blur.NORMAL) }
        (pictureOf(key).extractAlpha(blur, off) to off).also { shadowCache.put(key, it) }
    }

    /** The vector drawing, for software canvases only (see [draw]). */
    private fun drawVector(canvas: Canvas, tool: ToolType, look: ToolLook?) {
        if (look is Sheet) { if (tool == ToolType.TAPE) roll(canvas, look) else sheet(canvas, tool, look); return }
        if (look is LetterStyle) { proof(canvas, look); return }
        if (look is RulerStyle) { ruler(canvas, look); return }
        val style = look as? BrushStyle
        val ink = (style?.argb ?: 0xFF888888.toInt()) or BLACK
        val body = style?.body ?: Body.SOFT
        when (tool) {
            ToolType.PEN -> pen(canvas, ink, body, style)
            ToolType.PENCIL -> pencil(canvas, ink, body, style)
            ToolType.HIGHLIGHTER -> highlighter(canvas, ink, body, style)
            ToolType.WAX -> wax(canvas, ink, body, style)
            ToolType.ERASER -> eraser(canvas)
            ToolType.HEADING -> stencil(canvas)
            ToolType.TWEEZERS -> tweezers(canvas)
            else -> { val s = size(tool); cyl(canvas, -s.widthMm / 2, 0f, s.widthMm / 2, s.lengthMm, ink, 2f) }
        }
    }

    // ---- pads and stickers ----

    /**
     * A pad of notes or papers, or one sticker, fitted into the tool's size: the top piece as it
     * is, and for a pad the edges of the ones below it.
     */
    private fun sheet(canvas: Canvas, tool: ToolType, sheet: Sheet) {
        val s = size(tool); val pad = tool != ToolType.STICKER
        val seen = ObjectShape.outline(sheet.size, sheet.look)?.bounds ?: MmRect(0.0, 0.0, sheet.size.width, sheet.size.height)
        val under = if (pad) 2.6f else 0f
        val k = minOf((s.widthMm - under) / seen.width.toFloat(), (s.lengthMm - under) / seen.height.toFloat())
        val w = seen.width.toFloat() * k; val h = seen.height.toFloat() * k
        val x = -w / 2 - (if (pad) under / 4 else 0f); val y = if (pad) 0f else (s.lengthMm - h) / 2
        if (pad) {
            // The block of sheets under the top one, seen from a little above its lower right.
            val paper = sheet.look.paperArgb or BLACK
            for (i in 6 downTo 1) {
                val o = under * i / 6f
                paint.shader = null; paint.color = mix(paper, BLACK, if (i % 2 == 0) 0.2f else 0.09f)
                r.set(x + o * 0.55f, y + o, x + w + o * 0.55f, y + h + o); canvas.drawRoundRect(r, 0.5f, 0.5f, paint)
            }
        }
        canvas.save(); canvas.translate(x, y); canvas.scale(k, k); canvas.translate(-seen.minX.toFloat(), -seen.minY.toFloat())
        // A clear sticker waits on white backing paper, as on its own sheet.
        if (!sheet.look.opaque) { paint.shader = null; paint.color = 0xFFF6F3EC.toInt(); canvas.drawRect(seen.minX.toFloat(), seen.minY.toFloat(), seen.maxX.toFloat(), seen.maxY.toFloat(), paint) }
        piece?.invoke(canvas, sheet, tool, (k * PX_PER_MM).toDouble())
        canvas.restore()
        if (tool == ToolType.STICKY_NOTE) {
            // The gummed top holds flat; the lower corner lifts a little.
            paint.shader = LinearGradient(0f, y, 0f, y + h, intArrayOf(0x20000000, 0x00000000, 0x00000000, 0x24FFFFFF), floatArrayOf(0f, 0.18f, 0.7f, 1f), Shader.TileMode.CLAMP)
            r.set(x, y, x + w, y + h); canvas.drawRect(r, paint); paint.shader = null
        } else if (tool == ToolType.SCRAP) {
            // A paper band round the pad keeps loose sheets together.
            val t = y + h * 0.62f; val b = t + 6.5f
            paint.color = 0x30000000; r.set(x - 0.4f, t + 0.5f, x + w + 2f, b + 0.8f); canvas.drawRect(r, paint)
            paint.color = 0xFFC7A97E.toInt(); r.set(x - 0.5f, t, x + w + 1.7f, b); canvas.drawRoundRect(r, 0.4f, 0.4f, paint)
            paint.color = 0xFF9E7F55.toInt(); canvas.drawRect(x - 0.5f, b - 0.7f, x + w + 1.7f, b - 0.35f, paint); canvas.drawRect(x - 0.5f, t + 0.35f, x + w + 1.7f, t + 0.7f, paint)
        }
    }

    // ---- lettering ----

    /** A printer's proof of one lettering style: its letters on a small card, on leather for foil. */
    private fun proof(cv: Canvas, st: LetterStyle) {
        val s = size(ToolType.LETTERING); val paper = StyleSample.paperFor(st)
        paint.shader = null; paint.pathEffect = null; paint.color = mix(paper, BLACK, 0.18f)
        r.set(-s.widthMm / 2, 0.35f, s.widthMm / 2, s.lengthMm); cv.drawRoundRect(r, 1.2f, 1.2f, paint)
        paint.color = paper; r.set(-s.widthMm / 2, 0f, s.widthMm / 2, s.lengthMm - 0.45f); cv.drawRoundRect(r, 1.2f, 1.2f, paint)
        edgePaint.strokeWidth = 0.25f; edgePaint.color = 0x40FFFFFF; cv.drawLine(-s.widthMm / 2 + 1.2f, 0.25f, s.widthMm / 2 - 1.2f, 0.25f, edgePaint); edgePaint.strokeWidth = 0.3f
        r.set(-s.widthMm / 2 + 2.6f, 3f, s.widthMm / 2 - 2.6f, s.lengthMm - 3.4f)
        letters?.invoke(cv, st, RectF(r), paper)
    }

    // ---- rulers ----

    /** A ruler stood on end, smaller than life: a long one is slimmer, as it would look from further off. */
    private fun ruler(cv: Canvas, st: RulerStyle) {
        val s = size(ToolType.RULER)
        val w = if (st.lengthMm == RulerStyle.LONG_MM) s.widthMm * 0.68f else s.widthMm
        val k = w / RulerArt.W
        cv.save(); cv.translate(-w / 2, s.lengthMm); cv.rotate(-90f); cv.scale(k, k)
        RulerArt.draw(cv, st, s.lengthMm / k, k * PX_PER_MM)
        cv.restore()
    }

    // ---- tape ----

    /** How tall roll [tape] stands lying on its side, from how wide its tape is. */
    fun rollHeight(tape: Sheet) = (3f + tape.size.height.toFloat() * 0.62f).coerceIn(5.5f, 14f)

    /**
     * A roll of tape lying on its side, seen a little from above: its outside shows the tape as it
     * is, with a short end hanging loose, cut the way its strips are.
     */
    private fun roll(cv: Canvas, tape: Sheet) {
        val h = rollHeight(tape); val top = (size(ToolType.TAPE).lengthMm - h - 2 * ROLL_RY) / 2 + ROLL_RY
        // The loose end leaves the roll at the right and lies on what is under it.
        val k = h / tape.size.height.toFloat(); val long = 13f / k
        cv.save(); cv.translate(ROLL_X, top); cv.skew(0f, 0.12f)
        cv.translate(ROLL_RX - 13f + 5.4f, 0f); cv.scale(k, k)
        waiting(cv, tape, long, tape.size.height.toFloat())
        piece?.invoke(cv, Sheet(tape.look, MmSize(long.toDouble().coerceAtLeast(Sheet.MIN_MM), tape.size.height)), ToolType.TAPE, (k * PX_PER_MM).toDouble())
        cv.restore()
        rollBody(cv, tape, top, h)
    }

    /** A see-through tape on the roll lies over its own layers, so it looks like more of itself. */
    private fun waiting(cv: Canvas, tape: Sheet, w: Float, h: Float) {
        if (tape.look.opaque) return
        paint.shader = null; paint.color = mix(tape.look.paperArgb or BLACK, WHITE, 0.25f); r.set(0.4f, 0f, w - 1f, h); cv.drawRect(r, paint)
    }

    /** Roll [tape] by itself with no loose end, its upper rim centred on the origin: drawn once and kept, like [draw]. */
    fun drawRollBody(canvas: Canvas, tape: Sheet) {
        val key = Key(ToolType.TAPE, tape, roll = true); val h = rollHeight(tape)
        val bmp = cache.get(key) ?: synchronized(cache) {
            val w = ((2 * ROLL_RX + 2) * PX_PER_MM).toInt(); val tall = ((h + 2 * ROLL_RY + 2) * PX_PER_MM).toInt()
            Bitmap.createBitmap(w, tall, Bitmap.Config.ARGB_8888).also { b ->
                val c = Canvas(b); c.scale(PX_PER_MM, PX_PER_MM); c.translate(ROLL_RX + 1 - ROLL_X, 0f)
                rollBody(c, tape, ROLL_RY + 1, h); cache.put(key, b)
            }
        }
        canvas.drawBitmap(bmp, null, RectF(-ROLL_RX - 1, -ROLL_RY - 1, ROLL_RX + 1, h + ROLL_RY + 1), bitmapPaint)
    }

    /** The roll itself, its upper rim centred at [top], [h] tall; the tape ring stacks these. */
    private fun rollBody(cv: Canvas, tape: Sheet, top: Float, h: Float) {
        val argb = tape.look.paperArgb or BLACK
        val wall = Path().apply {
            moveTo(ROLL_X - ROLL_RX, top); lineTo(ROLL_X - ROLL_RX, top + h)
            arcTo(RectF(ROLL_X - ROLL_RX, top + h - ROLL_RY, ROLL_X + ROLL_RX, top + h + ROLL_RY), 180f, -180f)
            lineTo(ROLL_X + ROLL_RX, top); close()
        }
        cv.save(); cv.clipPath(wall)
        val k = h / tape.size.height.toFloat()
        cv.save(); cv.translate(ROLL_X - ROLL_RX, top); cv.scale(k, k)
        // Twice round, one strip a little lower, so the bulge of the wall is covered to its rim.
        for (dy in floatArrayOf(ROLL_RY / k, 0f)) {
            cv.save(); cv.translate(0f, dy)
            waiting(cv, tape, 2 * ROLL_RX / k, tape.size.height.toFloat())
            piece?.invoke(cv, Sheet(tape.look.copy(tapeEnd = TapeEnd.SQUARE, finish = Finish.MATTE), MmSize((2.0 * ROLL_RX / k).coerceIn(Sheet.MIN_MM, Sheet.MAX_MM), tape.size.height)), ToolType.TAPE, (k * PX_PER_MM).toDouble())
            cv.restore()
        }
        cv.restore()
        // Round: lit from the upper left, turning away into shade at both sides.
        paint.shader = LinearGradient(ROLL_X - ROLL_RX, 0f, ROLL_X + ROLL_RX, 0f, intArrayOf(0x3C000000, 0x00000000, 0x4DFFFFFF, 0x00FFFFFF, 0x1E000000, 0x66000000), floatArrayOf(0f, 0.14f, 0.3f, 0.48f, 0.76f, 1f), Shader.TileMode.CLAMP)
        cv.drawPath(wall, paint); paint.shader = null
        cv.restore()
        // Its side: turns of tape round a card core.
        fun ring(s: Float, c: Int) { paint.color = c; r.set(ROLL_X - ROLL_RX * s, top - ROLL_RY * s, ROLL_X + ROLL_RX * s, top + ROLL_RY * s); cv.drawOval(r, paint) }
        ring(1f, mix(argb, WHITE, 0.3f))
        edgePaint.strokeWidth = 0.16f; edgePaint.color = mix(argb, BLACK, 0.22f)
        for (s in floatArrayOf(0.96f, 0.9f, 0.84f, 0.79f)) { r.set(ROLL_X - ROLL_RX * s, top - ROLL_RY * s, ROLL_X + ROLL_RX * s, top + ROLL_RY * s); cv.drawOval(r, edgePaint) }
        ring(0.74f, 0xFFD6B585.toInt()); ring(0.66f, 0xFF9C7A4E.toInt())
        // Down inside the core: dark, with the far wall catching a little light.
        paint.shader = LinearGradient(0f, top - ROLL_RY * 0.6f, 0f, top + ROLL_RY * 0.7f, 0xFFB08C5C.toInt(), 0xFF3B2B1C.toInt(), Shader.TileMode.CLAMP)
        r.set(ROLL_X - ROLL_RX * 0.61f, top - ROLL_RY * 0.58f, ROLL_X + ROLL_RX * 0.61f, top + ROLL_RY * 0.61f); cv.drawOval(r, paint); paint.shader = null
        edgePaint.strokeWidth = 0.3f
    }

    /** The roll's middle (its loose end reaches further right), and half its width and depth as seen. */
    const val ROLL_X = -2.4f
    const val ROLL_RX = 11.6f
    const val ROLL_RY = 4.4f

    // ---- tools ----

    /**
     * What a pen's writing point looks like, from its settings (TOOL-08; owner, 2026-12-20: the
     * picture follows the nib, not only the colour): a metal cone and ball for fine round nibs, a
     * felt bullet for wide ones, a felt block cut at the nib angle for chisel nibs, and a tapered
     * brush when width follows pressure. Returns how long the point is and its half width where it
     * meets the body, so the body's nose tapers to fit it.
     */
    private class Point(val len: Float, val baseHw: Float)

    private fun penPoint(cv: Canvas, l: Float, ink: Int, st: BrushStyle?, metal: Int): Point {
        val size = st?.sizeMm ?: 0.5f
        return when {
            st?.nib == Nib.CHISEL -> {
                val w = (size * 1.1f).coerceIn(1.2f, 3.6f); val len = 5.2f
                // The cut runs at the nib angle as seen side-on: one corner longer than the other.
                val slant = (cos(Math.toRadians(st.nibAngleDeg.toDouble())) * w * 0.6f).toFloat()
                val yl = l - 0.2f - maxOf(0f, -slant); val yr = l - 0.2f - maxOf(0f, slant)
                val p = Path().apply { moveTo(-w / 2, l - len); lineTo(w / 2, l - len); lineTo(w / 2, yr); lineTo(-w / 2, yl); close() }
                paint.pathEffect = null; shaded(cv, p, w / 2, ink)
                Point(len, w / 2 + 0.25f)
            }
            st?.pressureWidth == true -> {
                val bw = (0.7f + 0.35f * size).coerceAtMost(1.9f); val len = 9f
                val p = Path().apply {
                    moveTo(-bw, l - len); cubicTo(-bw, l - len * 0.45f, -0.3f, l - 1.4f, 0f, l)
                    cubicTo(0.3f, l - 1.4f, bw, l - len * 0.45f, bw, l - len); close()
                }
                shaded(cv, p, bw, ink)
                Point(len, bw)
            }
            size >= 1.2f -> {
                val fw = (0.35f + 0.45f * size).coerceAtMost(1.7f); val len = 3.2f + size * 0.6f
                fill(0); gradient(-fw, fw, intArrayOf(mix(ink, BLACK, 0.25f), mix(ink, WHITE, 0.3f), ink, mix(ink, BLACK, 0.2f)), floatArrayOf(0f, 0.3f, 0.62f, 1f))
                r.set(-fw, l - len, fw, l); cv.drawRoundRect(r, fw, fw, paint)
                Point(len, fw)
            }
            else -> {
                // A fine point: a metal cone holding a ball whose size follows the line width.
                val cw = 0.55f + 0.45f * size; val br = 0.18f + 0.3f * size; val len = 4f
                val p = Path().apply { moveTo(-cw, l - len); lineTo(-br * 1.15f, l - br * 1.2f); quadTo(0f, l - br * 0.2f, br * 1.15f, l - br * 1.2f); lineTo(cw, l - len); close() }
                shaded(cv, p, cw, metal)
                fill(mix(ink, GRAPHITE, 0.5f)); cv.drawCircle(0f, l - br, br, paint)
                fill(0x66FFFFFF); cv.drawCircle(-br * 0.35f, l - br * 1.35f, br * 0.35f, paint)
                Point(len, cw)
            }
        }
    }

    /** A small printed mark (a size or a grade) running along a barrel, centred at ([x], [y]). */
    private fun barrelText(cv: Canvas, text: String, x: Float, y: Float, sizeMm: Float, c: Int) {
        fill(c); paint.textSize = sizeMm; paint.textAlign = Paint.Align.CENTER
        paint.typeface = Typeface.create(Typeface.SANS_SERIF, Typeface.BOLD)
        cv.save(); cv.rotate(-90f, x, y); cv.drawText(text, x, y + sizeMm * 0.36f, paint); cv.restore()
        paint.typeface = null
    }

    /** The ink as it shows through a pen: paler when the ink is see-through (opacity). */
    private fun shownInk(ink: Int, st: BrushStyle?) = mix(ink, WHITE, (1f - (st?.opacity ?: 1f)) * 0.55f)

    /** Parts showing the ink itself (refill, clicker): shinier for a metallic finish. */
    private fun inkPart(cv: Canvas, l: Float, t: Float, rt: Float, b: Float, c: Int, rad: Float, st: BrushStyle?) =
        cyl(cv, l, t, rt, b, c, rad, if (st?.finish == Finish.METALLIC) 0.85f else 0.4f)

    private fun pen(cv: Canvas, ink0: Int, body: Body, st: BrushStyle?) {
        val s = size(ToolType.PEN); val hw = s.widthMm / 2; val l = s.lengthMm
        val ink = shownInk(ink0, st)
        val glitter = st?.finish == Finish.GLITTER
        val size = st?.sizeMm ?: 0.5f
        // Owner (2026-12-18): parts must read as one object, so each body is one continuous
        // outline; bands, grips and colour blocks are painted inside it, and parts that sit
        // behind (clicker, metal tip, nib) are drawn first so the body overlaps them.
        when (body) {
            Body.SOFT -> {
                // A Japanese gel pen: frosted pastel barrel with the refill showing, soft dotted grip, clicker in the ink colour.
                val c = pastel(ink0, 0xFFC9D9F2.toInt()); val cl = mix(c, WHITE, 0.45f)
                inkPart(cv, -2.6f, 0f, 2.6f, 9f, ink, 2.6f, st)
                val pt = penPoint(cv, l, ink, st, SILVER)
                val nose = l - pt.len + 0.7f
                val prof = profile(hw, 5f, 3.2f, l - 17, nose, pt.baseHw + 0.3f)
                fillPath(cv, prof, hw, cl, frosted = true)
                cv.save(); cv.clipPath(prof)
                // The refill: as wide as the line it draws, within reason.
                val rw = (0.6f + size * 0.35f).coerceAtMost(1.6f)
                rrect(cv, -rw, 12f, rw, l - 20, rw, withAlpha(ink, 0.5f))
                if (st?.finish == Finish.GLOSSY || st?.finish == Finish.METALLIC) { fill(0x66FFFFFF); cv.drawRect(-rw * 0.5f, 13f, -rw * 0.1f, l - 21, paint) }
                band(cv, hw, l - 37, l - 18, mix(c, WHITE, 0.08f), frosted = true)
                dots(cv, -hw, l - 36, hw, l - 19, withAlpha(mix(c, BLACK, 0.28f), 0.5f), 2.2f, 0.38f)
                if (glitter) sparkle(cv, hw, 8f, l - 38)
                cv.restore(); outline(cv, prof, 0x22)
                rrect(cv, hw - 1.4f, 6.5f, hw + 1.4f, 33f, 1.4f, mix(cl, WHITE, 0.4f), outline = true)
                // The line width printed on the clip, as gel pens have.
                barrelText(cv, String.format(Locale.ROOT, "%.1f", size), hw, 19f, 1.7f, withAlpha(mix(ink0, BLACK, 0.3f), 0.85f))
                fill(c); cv.drawCircle(hw, 31.6f, 1.6f, paint)
            }
            Body.ACADEMIA -> {
                // A fountain pen: the gold nib tucked under the section, ink-tinted lacquer, brass bands and clip.
                // The nib widens with the line, and a chisel (italic) nib is cut flat (TOOL-08).
                val lac = mix(ink0, LACQUER, 0.78f)
                val f = 0.75f + 0.35f * ((size - 0.2f) / 2.8f).coerceIn(0f, 1f)
                val tipW = if (st?.nib == Nib.CHISEL) (size * 0.5f).coerceIn(0.6f, 1.6f) else 0.55f * f
                val nib = Path().apply {
                    moveTo(-2.3f * f, l - 15); cubicTo(-2.5f * f, l - 7, -0.9f * f - tipW * 0.5f, l - 2.2f, -tipW, l - 1.1f)
                    if (st?.nib == Nib.CHISEL) lineTo(tipW, l - 1.1f) else quadTo(0f, l - 0.1f, tipW, l - 1.1f)
                    cubicTo(0.9f * f + tipW * 0.5f, l - 2.2f, 2.5f * f, l - 7, 2.3f * f, l - 15); close()
                }
                shaded(cv, nib, 2.4f * f, if (st?.finish == Finish.METALLIC) mix(GOLD, WHITE, 0.15f) else GOLD)
                fill(mix(GOLD, BLACK, 0.55f)); cv.drawCircle(0f, l - 7.4f, 0.45f * f, paint)
                fill(mix(GOLD, BLACK, 0.5f)); paint.strokeWidth = 0.25f; cv.drawLine(0f, l - 7f, 0f, l - 1.4f, paint)
                val prof = profile(hw - 0.2f, 30f, 2f, l - 24, l - 10.5f, 2.3f)
                fillPath(cv, prof, hw, lac); outline(cv, prof, 0x30)
                cyl(cv, -hw + 0.1f, l - 25.4f, hw - 0.1f, l - 23.4f, GOLD, 0.4f, 0.75f)
                cyl(cv, -hw - 0.3f, 0f, hw + 0.3f, 39.5f, lac, hw, 0.4f)
                cyl(cv, -hw - 0.35f, 34f, hw + 0.35f, 37.6f, GOLD, 0.5f, 0.75f)
                cyl(cv, hw - 1.1f, 3f, hw + 1.2f, 30f, GOLD, 1.1f, 0.75f)
                fill(mix(GOLD, WHITE, 0.2f)); cv.drawCircle(hw + 0.05f, 29.2f, 1.4f, paint)
                if (glitter) sparkle(cv, hw, 41f, l - 27)
            }
            Body.POP -> {
                // Dopamine colour block in one piece: contrasting cap, polka-dot barrel, white tip, sunny clip button.
                val a = bright(ink0); val b = contrast(ink0)
                val pt = penPoint(cv, l, ink, st, 0xFFE8E4DC.toInt())
                val prof = profile(hw, 0f, hw * 0.9f, l - 17, l - pt.len + 0.7f, pt.baseHw + 0.35f)
                fillPath(cv, prof, hw, a)
                cv.save(); cv.clipPath(prof)
                dots(cv, -hw, 34f, hw, l - 18, 0xAAFFFFFF.toInt(), 3.2f, 0.8f)
                band(cv, hw, 0f, 32f, b)
                band(cv, hw, l - 17, l, 0xFFFBF7F0.toInt())
                if (glitter) sparkle(cv, hw, 34f, l - 19)
                cv.restore(); outline(cv, prof, 0x30)
                cyl(cv, hw - 1.3f, 4f, hw + 1.9f, 26f, mix(b, WHITE, 0.35f), 1.6f, 0.6f)
                fill(0xFFFFE066.toInt()); cv.drawCircle(hw + 0.3f, 6.5f, 2.1f, paint)
                // A dab of the ink on the cap end shows the colour at a glance.
                inkPart(cv, -1.6f, -0.4f, 1.6f, 2.2f, ink, 1.4f, st)
            }
        }
    }

    /** A graphite pencil's grade, from its hardness slider: 4H (hardest) to 6B (softest). */
    fun grade(hardness: Float): String {
        val grades = arrayOf("4H", "2H", "H", "HB", "B", "2B", "4B", "6B")
        return grades[(hardness.coerceIn(0f, 1f) * (grades.size - 1) + 0.5f).toInt()]
    }

    private fun pencil(cv: Canvas, ink: Int, body: Body, st: BrushStyle?) {
        val s = size(ToolType.PENCIL); val w = s.widthMm; val hw = w / 2; val l = s.lengthMm; val third = w / 3
        val t = (((st?.sizeMm ?: 0.6f) - 0.3f) / 1.7f).coerceIn(0f, 1f)
        val hard = st?.hardness ?: 0.5f
        val graphite = hsv(ink)[1] < 0.15f
        // The lead: graphite is silvery when hard and near black when soft; a coloured lead is its colour.
        val leadC = if (graphite) mix(0xFF9A9CA3.toInt(), 0xFF26262B.toInt(), hard) else mix(ink, BLACK, 0.1f + hard * 0.25f)
        fun hex(c: Int, t0: Float, b: Float) {
            fill(mix(c, BLACK, 0.16f)); cv.drawRect(-hw, t0, -hw + third, b, paint)
            fill(mix(c, WHITE, 0.2f)); cv.drawRect(-hw + third, t0, hw - third, b, paint)
            fill(c); cv.drawRect(hw - third, t0, hw, b, paint)
            r.set(-hw, t0, hw, b); edge(cv, 0x26)
        }
        fun sharpened(c: Int, wood: Int, top: Float) {
            // A sharpened cone with straight sides (owner, 2026-12-19). The lead is the same cone's
            // last few millimetres, cut off by a gentle curve, ending in a round nub: a thicker
            // line gives a blunter nub and more lead showing (TOOL-08).
            val tipR = 0.35f + 0.9f * t
            val cone = Path().apply {
                moveTo(-hw, top); lineTo(-tipR, l - tipR)
                quadTo(0f, l + tipR * 0.7f, tipR, l - tipR); lineTo(hw, top); close()
            }
            shaded(cv, cone, hw, wood)
            edgePaint.color = 0x1A5A3A1A
            for (f in floatArrayOf(-0.45f, 0.1f, 0.55f)) cv.drawLine(hw * f, top + 1.5f, hw * f * 0.35f, l - 6f, edgePaint)
            val cut = l - (4.6f + 2.6f * t)
            val lead = Path().apply { moveTo(-hw, cut + 0.5f); quadTo(0f, cut - 0.7f, hw, cut + 0.5f); lineTo(hw, l + 1f); lineTo(-hw, l + 1f); close() }
            cv.save(); cv.clipPath(cone)
            shaded(cv, lead, hw * 0.55f, leadC)
            // Graphite shines a little; softer leads more.
            if (graphite) { fill(withAlpha(WHITE, 0.12f + hard * 0.12f)); cv.drawRect(-hw * 0.35f, cut, -hw * 0.1f, l, paint) }
            cv.restore()
            val sc = Path(); sc.moveTo(-hw, top - 0.2f); val seg = w / 3
            for (i in 0 until 3) sc.quadTo(-hw + seg * (i + 0.5f), top + 2.6f, -hw + seg * (i + 1), top - 0.2f)
            sc.close(); fill(c); cv.drawPath(sc, paint)
        }
        val top = l - 17
        when (body) {
            Body.SOFT -> {
                val c = pastel(ink, 0xFFF3C6D3.toInt())
                hex(c, 11f, top)
                cyl(cv, -hw + 0.2f, 0f, hw - 0.2f, 7.6f, 0xFFF7D6DD.toInt(), 2.4f, 0.3f)
                cyl(cv, -hw - 0.2f, 6.6f, hw + 0.2f, 11.6f, mix(c, WHITE, 0.55f), 0.8f, 0.6f)
                sharpened(c, CEDAR, top)
                if (graphite) barrelText(cv, grade(hard), 0f, 46f, 2.3f, 0x99303034.toInt())
                else { fill(withAlpha(ink, 0.9f)); cv.drawRect(-hw, 40f, hw, 42f, paint) }
            }
            Body.ACADEMIA -> {
                val c = mix(ink, 0xFF1F3A2E.toInt(), 0.75f)
                hex(c, 4f, top)
                fill(GOLD); cv.drawRect(-hw, 14f, hw, 14.8f, paint); cv.drawRect(-hw, 16f, hw, 16.4f, paint)
                cyl(cv, -hw, 0f, hw, 4.6f, mix(c, BLACK, 0.3f), 1.6f, 0.3f)
                sharpened(c, 0xFFD9B27C.toInt(), top)
                barrelText(cv, if (graphite) grade(hard) else "\u25CF", 0f, 44f, 2.3f, GOLD)
            }
            Body.POP -> {
                val a = bright(ink); val b = contrast(ink)
                hex(a, 11f, top)
                stripes(cv, -hw, 11f, hw, top, 0.2f, intArrayOf(withAlpha(b, 0.85f), 0), 2.4f, -35f)
                cyl(cv, -hw + 0.2f, 0f, hw - 0.2f, 7.6f, 0xFFFF8FB1.toInt(), 2.4f, 0.35f)
                cyl(cv, -hw - 0.2f, 6.6f, hw + 0.2f, 11.6f, 0xFF7FD6C2.toInt(), 0.8f, 0.6f)
                sharpened(a, CEDAR, top)
                if (graphite) barrelText(cv, grade(hard), 0f, 46f, 2.3f, 0xDDFFFFFF.toInt())
            }
        }
    }

    private fun highlighter(cv: Canvas, ink: Int, body: Body, st: BrushStyle?) {
        val s = size(ToolType.HIGHLIGHTER); val hw = s.widthMm / 2; val l = s.lengthMm
        val soft = pastel(ink, 0xFFFFE9A0.toInt())
        val size = st?.sizeMm ?: 4.5f
        // The nib follows the settings (TOOL-08): a flat chisel as wide as its line, or a round bullet.
        val nibTop = l - 9
        val cw: Float
        if (st?.nib == Nib.ROUND) {
            cw = (size * 0.32f).coerceIn(0.9f, hw * 0.55f)
            fill(0); gradient(-cw, cw, intArrayOf(mix(ink, BLACK, 0.2f), mix(ink, WHITE, 0.4f), ink, mix(ink, BLACK, 0.18f)), floatArrayOf(0f, 0.3f, 0.62f, 1f))
            r.set(-cw, nibTop, cw, l); cv.drawRoundRect(r, cw, cw, paint)
        } else {
            cw = (size * 0.48f).coerceIn(1.0f, hw * 0.7f)
            val nib = Path().apply {
                moveTo(-cw, nibTop); lineTo(cw, nibTop); lineTo(cw, l - 3.4f); quadTo(cw, l - 2.6f, cw - 1.2f, l - 2.3f)
                lineTo(-cw + 1.2f, l - 0.2f); quadTo(-cw, l, -cw, l - 1.2f); close()
            }
            shaded(cv, nib, cw, mix(ink, WHITE, 0.15f))
        }
        val prof = profile(hw, 0f, hw * 0.8f, l - 14, l - 7, maxOf(hw * 0.5f, cw + 0.8f))
        val frosted = body == Body.SOFT
        val (base, cap) = when (body) {
            Body.SOFT -> mix(soft, WHITE, 0.6f) to soft
            Body.ACADEMIA -> mix(ink, LACQUER, 0.8f) to mix(ink, LACQUER, 0.8f)
            Body.POP -> contrast(ink) to bright(ink)
        }
        fillPath(cv, prof, hw, base, frosted)
        cv.save(); cv.clipPath(prof)
        band(cv, hw, 0f, 25f, cap, frosted)
        fill(0x22000000); cv.drawRect(-hw, 25f, hw, 25.6f, paint)
        when (body) {
            Body.SOFT -> { fill(withAlpha(ink, 0.5f)); cv.drawRect(-hw, 44f, hw, 58f, paint) }
            Body.ACADEMIA -> {
                cyl(cv, -hw - 1, 22f, hw + 1, 25f, GOLD, 0f, 0.75f); cyl(cv, -hw - 1, 46f, hw + 1, 48f, GOLD, 0f, 0.75f)
                fill(withAlpha(ink, 0.9f)); cv.drawRect(-hw, 50f, hw, 58f, paint)
            }
            Body.POP -> { var y = 28f; fill(withAlpha(WHITE, 0.5f)); while (y < l - 16) { cv.drawRect(-hw, y, hw, y + 1.6f, paint); y += 3.6f } }
        }
        band(cv, hw, l - 14, l, if (frosted) mix(soft, BLACK, 0.08f) else mix(ink, BLACK, 0.15f), frosted)
        cv.restore(); outline(cv, prof, 0x30)
    }

    /**
     * A wax pencil as a china marker (owner, 2026-12-20: the old rounded stub looked like an
     * eraser): a long paper-wrapped barrel with the spiral peel seam and its pull string, and a
     * sharpened cone of glossy wax whose nub follows the line width; grain shows as flecks in the
     * wax (TOOL-08). ACADEMIA holds the wax in a lacquered clutch holder with a brass collar.
     */
    private fun wax(cv: Canvas, ink: Int, body: Body, st: BrushStyle?) {
        val s = size(ToolType.WAX); val w = s.widthMm; val hw = w / 2; val l = s.lengthMm
        val size = st?.sizeMm ?: 2.5f
        val grain = st?.grain ?: 0.5f
        val paperEnd = l - 16f
        // The exposed wax: a cone from the barrel down to a round nub as wide as the line allows.
        val tipR = (0.35f + 0.3f * size).coerceAtMost(hw * 0.6f)
        val cone = Path().apply {
            moveTo(-hw * 0.94f, paperEnd - 2f); lineTo(-hw * 0.94f, paperEnd + 2f)
            cubicTo(-hw * 0.9f, paperEnd + 7f, -tipR * 1.6f, l - tipR * 2.2f, -tipR, l - tipR * 0.8f)
            quadTo(0f, l + tipR * 0.3f, tipR, l - tipR * 0.8f)
            cubicTo(tipR * 1.6f, l - tipR * 2.2f, hw * 0.9f, paperEnd + 7f, hw * 0.94f, paperEnd + 2f)
            lineTo(hw * 0.94f, paperEnd - 2f); close()
        }
        // Wax is glossy: a narrow bright streak over the colour.
        gradient(-hw, hw, intArrayOf(mix(ink, BLACK, 0.3f), mix(ink, WHITE, 0.15f), mix(ink, WHITE, 0.55f), ink, mix(ink, BLACK, 0.25f)), floatArrayOf(0f, 0.22f, 0.3f, 0.55f, 1f))
        cv.drawPath(cone, paint); edgePaint.color = 0x22000000; cv.drawPath(cone, edgePaint)
        cv.save(); cv.clipPath(cone)
        // A worn facet near the tip, where it has been drawing.
        fill(withAlpha(mix(ink, WHITE, 0.35f), 0.55f))
        cv.save(); cv.rotate(-28f, 0f, l - tipR * 2f); r.set(-tipR * 1.3f, l - tipR * 3.4f, tipR * 0.6f, l - tipR * 0.6f); cv.drawOval(r, paint); cv.restore()
        if (grain > 0.05f) {
            val rnd = Random(31)
            repeat((40 * grain).toInt() + 4) {
                fill(if (it % 2 == 0) withAlpha(BLACK, 0.12f + grain * 0.1f) else withAlpha(WHITE, 0.25f))
                cv.drawCircle((rnd.nextFloat() - 0.5f) * w, paperEnd + rnd.nextFloat() * (l - paperEnd), 0.15f + rnd.nextFloat() * 0.2f, paint)
            }
        }
        cv.restore()
        // The barrel.
        val barrel = Path().apply {
            moveTo(-hw, 1.2f); quadTo(-hw, 0f, -hw + 1.2f, 0f); lineTo(hw - 1.2f, 0f); quadTo(hw, 0f, hw, 1.2f)
            lineTo(hw, paperEnd)
            // The torn edge where paper has been peeled away.
            val n = 4; val seg = w / n
            for (i in 0 until n) { lineTo(hw - seg * (i + 0.5f), paperEnd + if (i % 2 == 0) 1.6f else 0.4f); lineTo(hw - seg * (i + 1), paperEnd + 0.9f) }
            close()
        }
        when (body) {
            Body.ACADEMIA -> {
                val lac = mix(ink, LACQUER, 0.82f)
                fillPath(cv, barrel, hw, lac); outline(cv, barrel, 0x30)
                // A knurled brass collar gripping the wax.
                cyl(cv, -hw - 0.3f, paperEnd - 5f, hw + 0.3f, paperEnd + 1.4f, GOLD, 0.8f, 0.75f)
                edgePaint.color = 0x40000000; var x = -hw + 0.6f
                while (x < hw) { cv.drawLine(x, paperEnd - 4.6f, x, paperEnd + 1f, edgePaint); x += 0.8f }
                cyl(cv, -hw + 0.6f, 0f, hw - 0.6f, 3.4f, GOLD, 1.2f, 0.75f)
            }
            else -> {
                val paper = if (body == Body.POP) bright(ink) else pastel(ink, 0xFFE4CFAE.toInt())
                fillPath(cv, barrel, hw, paper)
                cv.save(); cv.clipPath(barrel)
                if (body == Body.POP) {
                    // Candy spiral bands.
                    fill(withAlpha(contrast(ink), 0.85f))
                    var y = 4f; while (y < paperEnd + 6f) { val p = Path(); p.moveTo(-hw, y); p.lineTo(hw, y - 3.2f); p.lineTo(hw, y - 1.4f); p.lineTo(-hw, y + 1.8f); p.close(); cv.drawPath(p, paint); y += 6f }
                }
                // The spiral peel seam, every few millimetres, leaning like wound paper.
                edgePaint.color = 0x38000000
                var y = 6f; while (y < paperEnd + 4f) { cv.drawLine(-hw, y, hw, y - 3.2f, edgePaint); y += 7f }
                // The pull string, a fine dark thread down one seam with its little tab at the top.
                fill(0x88302420.toInt()); paint.strokeWidth = 0.28f; paint.style = Paint.Style.STROKE
                cv.drawLine(hw * 0.55f, 2.5f, hw * 0.55f, paperEnd, paint); paint.style = Paint.Style.FILL
                cv.restore(); outline(cv, barrel, 0x30)
                // The flat end shows the wax inside.
                rrect(cv, -hw + 0.8f, -0.4f, hw - 0.8f, 1.2f, 0.6f, mix(ink, BLACK, 0.1f))
                fill(0xDDFBF5E6.toInt()); r.set(hw * 0.55f - 1.1f, 1.6f, hw * 0.55f + 1.1f, 4.4f); cv.drawRoundRect(r, 0.5f, 0.5f, paint)
            }
        }
    }

    private fun eraser(cv: Canvas) {
        val s = size(ToolType.ERASER); val hw = s.widthMm / 2; val l = s.lengthMm
        rrect(cv, -hw, 0f, hw, l, 4.5f, 0xFFFBF8F2.toInt(), outline = true)
        rrect(cv, hw - 3f, 2f, hw, l - 2f, 2f, 0x12000000)
        rrect(cv, -hw - 0.3f, l * 0.3f, hw + 0.3f, l * 0.78f, 1.2f, 0xFFB9D3EA.toInt())
        fill(0x40FFFFFF); cv.drawRect(-hw - 0.3f, l * 0.3f, -hw + 3f, l * 0.78f, paint)
        rrect(cv, -hw * 0.6f, l * 0.44f, hw * 0.6f, l * 0.64f, 2f, 0xCCFFFFFF.toInt())
    }

    /**
     * The heading stencil (NOTE-07): a smoky see-through plastic card with three window cut-outs,
     * big to small, marked 1 to 3 (heading levels), and a hang hole at the top.
     */
    private fun stencil(cv: Canvas) {
        val s = size(ToolType.HEADING); val hw = s.widthMm / 2; val l = s.lengthMm
        val layer = cv.saveLayer(-hw - 1f, -1f, hw + 1f, l + 1f, null)
        rrect(cv, -hw, 0f, hw, l, 3f, 0xB8A9C7DA.toInt())
        // A sheen down the left edge, like moulded plastic.
        fill(0x50FFFFFF); cv.drawRect(-hw + 1.2f, 2f, -hw + 3.2f, l - 2f, paint)
        val cut = Paint(Paint.ANTI_ALIAS_FLAG).apply { xfermode = PorterDuffXfermode(PorterDuff.Mode.DST_OUT) }
        cv.drawCircle(0f, 5f, 2.2f, cut)
        val windows = listOf(Triple(15f, 9.5f, 1), Triple(33f, 7.5f, 2), Triple(48f, 5.5f, 3))
        val text = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = 0xCC2E4A5E.toInt(); textSize = 3.2f; isFakeBoldText = true; textAlign = Paint.Align.CENTER }
        for ((top, h, n) in windows) {
            val w = hw * 2 - 9f - (n - 1) * 3f
            r.set(-hw + 7f, top, -hw + 7f + w, top + h)
            cv.drawRoundRect(r, 0.8f, 0.8f, cut)
            edgePaint.color = 0x40000000; cv.drawRoundRect(r, 0.8f, 0.8f, edgePaint)
            cv.drawText(n.toString(), -hw + 3.6f, top + h / 2 + 1.1f, text)
        }
        r.set(-hw, 0f, hw, l); edge(cv, 0x30, 3f)
        cv.restoreToCount(layer)
    }

    /**
     * Tweezers (OBJECT-06), for picking stickers and papers up with the pen: two slim steel arms
     * joined at the top, bowed apart and nearly meeting at rounded tips, with ridges to hold.
     */
    private fun tweezers(cv: Canvas) {
        val s = size(ToolType.TWEEZERS); val hw = s.widthMm / 2; val l = s.lengthMm
        for (side in intArrayOf(1, -1)) {
            val arm = Path().apply {
                moveTo(0f, 0.6f)
                quadTo(side * 2.6f, 0f, side * 2.7f, 5f)
                cubicTo(side * (hw + 0.4f), l * 0.3f, side * (hw + 0.2f), l * 0.62f, side * 1.5f, l - 1.2f)
                quadTo(side * 1.1f, l + 0.2f, side * 0.5f, l - 1.2f)
                cubicTo(side * 1.6f, l * 0.7f, side * 1.5f, l * 0.35f, side * 0.1f, 11f)
                close()
            }
            // Light falls from the upper left: the left arm is bright, the right one in soft shade.
            fill(if (side < 0) 0xFFDADDE2.toInt() else 0xFFAEB3BB.toInt()); cv.drawPath(arm, paint)
            edgePaint.color = 0x55303640; cv.drawPath(arm, edgePaint)
            // The ridged grip.
            edgePaint.color = 0x40303640
            for (i in 0..6) { val y = l * 0.40f + i * 1.9f; cv.drawLine(side * 1.9f, y, side * (hw - 0.75f), y + 0.4f, edgePaint) }
        }
        rrect(cv, -2.7f, 0f, 2.7f, 11f, 2.2f, 0xFFC6CAD1.toInt())
        rrect(cv, -1.9f, 1f, -1.1f, 10f, 0.4f, 0x90FFFFFF.toInt())
        r.set(-2.7f, 0f, 2.7f, 11f); edge(cv, 0x38, 2.2f)
    }

    // ---- drawing helpers ----

    /**
     * One continuous outline for a tool body: a rounded top, a straight barrel to [bodyEnd],
     * then a smooth taper to a round nub of radius [tipR] at [tipY]. Never a point.
     */
    private fun profile(hw: Float, top: Float, shoulder: Float, bodyEnd: Float, tipY: Float, tipR: Float): Path {
        val h = tipY - bodyEnd
        return Path().apply {
            moveTo(-hw, top + shoulder); quadTo(-hw, top, 0f, top); quadTo(hw, top, hw, top + shoulder)
            lineTo(hw, bodyEnd)
            cubicTo(hw, bodyEnd + h * 0.55f, tipR * 1.9f, tipY - tipR * 1.4f, tipR, tipY - tipR * 0.6f)
            quadTo(0f, tipY + tipR * 0.25f, -tipR, tipY - tipR * 0.6f)
            cubicTo(-tipR * 1.9f, tipY - tipR * 1.4f, -hw, bodyEnd + h * 0.55f, -hw, bodyEnd)
            close()
        }
    }

    /** Fills [path] as round plastic or lacquer lit from the left ([frosted] for pale frosted plastic). */
    private fun fillPath(cv: Canvas, path: Path, hw: Float, c: Int, frosted: Boolean = false) {
        if (frosted) gradient(-hw, hw, intArrayOf(mix(c, BLACK, 0.12f), mix(c, WHITE, 0.5f), mix(c, WHITE, 0.3f), c, mix(c, BLACK, 0.14f)), floatArrayOf(0f, 0.24f, 0.42f, 0.72f, 1f))
        else gradient(-hw, hw, intArrayOf(mix(c, BLACK, 0.3f), mix(c, WHITE, 0.27f), mix(c, WHITE, 0.45f), c, mix(c, BLACK, 0.12f), mix(c, BLACK, 0.34f)), floatArrayOf(0f, 0.2f, 0.32f, 0.55f, 0.82f, 1f))
        cv.drawPath(path, paint)
    }

    /** A painted band from [t] to [b], inside the current clip (the body's outline). */
    private fun band(cv: Canvas, hw: Float, t: Float, b: Float, c: Int, frosted: Boolean = false) {
        val p = Path(); p.addRect(-hw - 1, t, hw + 1, b, Path.Direction.CW); fillPath(cv, p, hw, c, frosted)
    }

    private fun outline(cv: Canvas, path: Path, a: Int) { edgePaint.color = a shl 24; cv.drawPath(path, edgePaint) }


    private fun fill(c: Int) { paint.reset(); paint.isAntiAlias = true; paint.color = c }

    private fun edge(cv: Canvas, a: Int, radius: Float = 0f) {
        edgePaint.color = a shl 24; cv.drawRoundRect(r, radius, radius, edgePaint)
    }

    private fun rrect(cv: Canvas, l: Float, t: Float, rt: Float, b: Float, rad: Float, c: Int, outline: Boolean = false) {
        fill(c); r.set(l, t, rt, b); cv.drawRoundRect(r, rad, rad, paint); if (outline) edge(cv, 0x26, rad)
    }


    private fun gradient(l: Float, rt: Float, colours: IntArray, stops: FloatArray?) {
        paint.reset(); paint.isAntiAlias = true
        paint.shader = LinearGradient(l, 0f, rt, 0f, colours, stops, Shader.TileMode.CLAMP)
    }

    /** A round part lit from the upper left: darker at both edges, a soft highlight a third of the way across. */
    private fun cyl(cv: Canvas, l: Float, t: Float, rt: Float, b: Float, c: Int, rad: Float = 1.5f, gloss: Float = 0.45f) {
        gradient(l, rt, intArrayOf(mix(c, BLACK, 0.28f), mix(c, WHITE, gloss * 0.6f), mix(c, WHITE, gloss), c, mix(c, BLACK, 0.12f), mix(c, BLACK, 0.32f)),
            floatArrayOf(0f, 0.2f, 0.32f, 0.55f, 0.82f, 1f))
        r.set(l, t, rt, b); cv.drawRoundRect(r, rad, rad, paint); edge(cv, 0x26, rad)
    }

    /** Frosted pastel plastic: a pale body with a wide soft sheen and no hard highlight. */
    private fun frost(cv: Canvas, l: Float, t: Float, rt: Float, b: Float, c: Int, rad: Float) {
        gradient(l, rt, intArrayOf(mix(c, BLACK, 0.1f), mix(c, WHITE, 0.5f), mix(c, WHITE, 0.3f), c, mix(c, BLACK, 0.1f)), floatArrayOf(0f, 0.24f, 0.42f, 0.72f, 1f))
        r.set(l, t, rt, b); cv.drawRoundRect(r, rad, rad, paint); edge(cv, 0x1C, rad)
    }

    /** Fills [path] lit from the left, with a faint outline (software canvas only, see [draw]). */
    private fun shaded(cv: Canvas, path: Path, hw: Float, c: Int) {
        gradient(-hw, hw, intArrayOf(mix(c, BLACK, 0.22f), mix(c, WHITE, 0.32f), c, mix(c, BLACK, 0.2f)), floatArrayOf(0f, 0.3f, 0.62f, 1f))
        cv.drawPath(path, paint); edgePaint.color = 0x22000000; cv.drawPath(path, edgePaint)
    }

    /** A cone that bends in gently and ends in a round nub of radius [tipR]: never a point. */
    private fun taper(hw: Float, top: Float, bottom: Float, tipR: Float): Path {
        val h = bottom - top
        return Path().apply {
            moveTo(-hw, top)
            cubicTo(-hw, top + h * 0.5f, -tipR * 2f, bottom - tipR * 1.6f, -tipR, bottom - tipR)
            cubicTo(-tipR, bottom - tipR * 0.45f, -tipR * 0.55f, bottom, 0f, bottom); cubicTo(tipR * 0.55f, bottom, tipR, bottom - tipR * 0.45f, tipR, bottom - tipR)
            cubicTo(tipR * 2f, bottom - tipR * 1.6f, hw, top + h * 0.5f, hw, top)
            close()
        }
    }

    private fun dots(cv: Canvas, l: Float, t: Float, rt: Float, b: Float, c: Int, step: Float, rad: Float) {
        fill(c); var y = t + step / 2; var row = 0
        while (y < b - rad) {
            var x = l + step / 2 + if (row % 2 == 1) step / 2 else 0f
            while (x < rt - rad * 0.5f) { cv.drawCircle(x, y, rad, paint); x += step }
            y += step; row++
        }
    }

    /**
     * Candy rings in [colours] (0 = a gap), each [w] mm tall, across a barrel from [t] to [b].
     * Plain rectangles only: the CI emulator's software GPU went offline on clip paths, path
     * effects and repeating gradients in tool art (bisected 2026-12-18).
     */
    @Suppress("UNUSED_PARAMETER")
    private fun stripes(cv: Canvas, l: Float, t: Float, rt: Float, b: Float, rad: Float, colours: IntArray, w: Float, angle: Float) {
        var y = t + rad; var i = 0
        while (y < b - rad) { val c = colours[i % colours.size]; if (c != 0) { fill(c); cv.drawRect(l, y, rt, minOf(y + w, b - rad), paint) }; y += w; i++ }
    }

    private fun sparkle(cv: Canvas, hw: Float, top: Float, bottom: Float) {
        var y = top + 1; var i = 0
        while (y < bottom - 1) {
            fill(if (i % 3 == 0) 0xEEFFFFFF.toInt() else 0x99FFF6D8.toInt())
            cv.drawCircle(((i * 37) % 7 - 3) / 3f * hw * 0.75f, y, if (i % 4 == 0) 0.6f else 0.38f, paint); y += 2.3f; i++
        }
    }

    // ---- colours ----

    private fun hsv(c: Int) = FloatArray(3).also { Color.colorToHSV(c, it) }

    /** A soft pastel of the ink's hue; [fallback] for greys and blacks, which make no pastel. */
    private fun pastel(ink: Int, fallback: Int): Int {
        val h = hsv(ink); if (h[1] < 0.18f) return fallback
        return Color.HSVToColor(floatArrayOf(h[0], minOf(h[1], 0.42f), maxOf(h[2], 0.8f)))
    }

    private fun bright(ink: Int): Int {
        val h = hsv(ink); if (h[1] < 0.18f) return 0xFFFF5C8A.toInt()
        return Color.HSVToColor(floatArrayOf(h[0], maxOf(h[1], 0.75f), maxOf(h[2], 0.9f)))
    }

    private fun contrast(ink: Int): Int {
        val h = hsv(ink)
        return Color.HSVToColor(floatArrayOf(if (h[1] >= 0.18f) (h[0] + 162f) % 360f else 50f, 0.7f, 0.98f))
    }

    private fun withAlpha(c: Int, a: Float) = (c and 0xFFFFFF) or ((a * 255).toInt() shl 24)

    /** Rough perceived lightness, 0 (black) to 1 (white), to pick ink that shows on a colour. */
    fun luma(c: Int): Float = (0.2126f * ((c shr 16) and 0xFF) + 0.7152f * ((c shr 8) and 0xFF) + 0.0722f * (c and 0xFF)) / 255f

    fun mix(a: Int, b: Int, t: Float): Int {
        fun ch(s: Int) = (((a shr s) and 0xFF) * (1 - t) + ((b shr s) and 0xFF) * t).toInt().coerceIn(0, 255)
        return (0xFF shl 24) or (ch(16) shl 16) or (ch(8) shl 8) or ch(0)
    }
}
