package app.gumpaper.app.bag

import android.graphics.Canvas
import android.graphics.Color
import android.graphics.LinearGradient
import android.graphics.Paint
import android.graphics.Path
import android.graphics.RectF
import android.graphics.Shader
import app.gumpaper.core.model.Body
import app.gumpaper.core.model.BrushStyle
import app.gumpaper.core.model.Finish
import app.gumpaper.core.model.ToolType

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
    private val cache = object : android.util.LruCache<String, android.graphics.Bitmap>(32 * 1024 * 1024) {
        override fun sizeOf(key: String, value: android.graphics.Bitmap) = value.allocationByteCount
    }
    private val bitmapPaint = Paint(Paint.ANTI_ALIAS_FLAG or Paint.FILTER_BITMAP_FLAG)
    private val dst = RectF()

    /**
     * Draws in millimetre units; the caller scales and places the canvas. The picture is drawn
     * once on the CPU into a cached bitmap and then placed, so the GPU only ever scales a
     * bitmap. (Drawn as vectors on a hardware canvas, the new art took the CI emulator's
     * software GPU offline at the first frame, 2026-12-18; caching is also cheaper per frame.)
     */
    fun draw(canvas: Canvas, tool: ToolType, style: BrushStyle?) {
        val s = size(tool)
        val key = "${tool.code}|$style"
        val bmp = cache.get(key) ?: run {
            val pad = 1f // mm around the tool for clips and sparkles that stand proud
            val w = ((s.widthMm + 2 * pad + 4f) * PX_PER_MM).toInt(); val h = ((s.lengthMm + 2 * pad) * PX_PER_MM).toInt()
            android.graphics.Bitmap.createBitmap(w, h, android.graphics.Bitmap.Config.ARGB_8888).also { b ->
                val c = Canvas(b); c.scale(PX_PER_MM, PX_PER_MM); c.translate(w / PX_PER_MM / 2f, pad)
                drawVector(c, tool, style); cache.put(key, b)
            }
        }
        val wMm = bmp.width / PX_PER_MM; val hMm = bmp.height / PX_PER_MM
        dst.set(-wMm / 2f, -1f, wMm / 2f, hMm - 1f)
        canvas.drawBitmap(bmp, null, dst, bitmapPaint)
    }

    private val shadowCache = object : android.util.LruCache<String, Pair<android.graphics.Bitmap, IntArray>>(12 * 1024 * 1024) {
        override fun sizeOf(key: String, value: Pair<android.graphics.Bitmap, IntArray>) = value.first.allocationByteCount
    }
    private val shadowPaint = Paint(Paint.ANTI_ALIAS_FLAG or Paint.FILTER_BITMAP_FLAG).apply { color = 0x48000000 }

    /**
     * A soft shadow in the tool's own shape, offset by ([dxMm], [dyMm]): the tool lying on the
     * bag rather than on a dark rectangle. Blurred once on the CPU and cached, like [draw].
     */
    fun drawShadow(canvas: Canvas, tool: ToolType, style: BrushStyle?, dxMm: Float, dyMm: Float) {
        val key = "${tool.code}|$style"
        val (alpha, off) = shadowCache.get(key) ?: run {
            draw(Canvas(), tool, style) // makes sure the picture is cached
            val bmp = cache.get(key) ?: return
            val off = IntArray(2)
            val blur = Paint().apply { maskFilter = android.graphics.BlurMaskFilter(0.9f * PX_PER_MM, android.graphics.BlurMaskFilter.Blur.NORMAL) }
            (bmp.extractAlpha(blur, off) to off).also { shadowCache.put(key, it) }
        }
        val bmp = cache.get(key) ?: return
        val wMm = bmp.width / PX_PER_MM
        val l = -wMm / 2f + off[0] / PX_PER_MM + dxMm; val t = -1f + off[1] / PX_PER_MM + dyMm
        dst.set(l, t, l + alpha.width / PX_PER_MM, t + alpha.height / PX_PER_MM)
        canvas.drawBitmap(alpha, null, dst, shadowPaint)
    }

    /** The vector drawing, for software canvases only (see [draw]). */
    private fun drawVector(canvas: Canvas, tool: ToolType, style: BrushStyle?) {
        val ink = (style?.argb ?: 0xFF888888.toInt()) or BLACK
        val body = style?.body ?: Body.SOFT
        val glitter = style?.finish == Finish.GLITTER
        when (tool) {
            ToolType.PEN -> pen(canvas, ink, body, glitter)
            ToolType.PENCIL -> pencil(canvas, ink, body)
            ToolType.HIGHLIGHTER -> highlighter(canvas, ink, body)
            ToolType.WAX -> wax(canvas, ink, body)
            ToolType.ERASER -> eraser(canvas)
            else -> { val s = size(tool); cyl(canvas, -s.widthMm / 2, 0f, s.widthMm / 2, s.lengthMm, ink, 2f) }
        }
    }

    // ---- tools ----

    private fun pen(cv: Canvas, ink: Int, body: Body, glitter: Boolean) {
        val s = size(ToolType.PEN); val hw = s.widthMm / 2; val l = s.lengthMm
        // Owner (2026-12-18): parts must read as one object, so each body is one continuous
        // outline; bands, grips and colour blocks are painted inside it, and parts that sit
        // behind (clicker, metal tip, nib) are drawn first so the body overlaps them.
        when (body) {
            Body.SOFT -> {
                // A Japanese gel pen: frosted pastel barrel with the refill showing, soft dotted grip, clicker in the ink colour.
                val c = pastel(ink, 0xFFC9D9F2.toInt()); val cl = mix(c, WHITE, 0.45f)
                cyl(cv, -2.6f, 0f, 2.6f, 9f, ink, 2.6f, 0.4f)
                cyl(cv, -0.8f, l - 4f, 0.8f, l - 0.2f, SILVER, 0.6f, 0.75f)
                val prof = profile(hw, 5f, 3.2f, l - 17, l - 2.6f, 1.05f)
                fillPath(cv, prof, hw, cl, frosted = true)
                cv.save(); cv.clipPath(prof)
                rrect(cv, -0.9f, 12f, 0.9f, l - 20, 0.9f, withAlpha(ink, 0.5f))
                band(cv, hw, l - 37, l - 18, mix(c, WHITE, 0.08f), frosted = true)
                dots(cv, -hw, l - 36, hw, l - 19, withAlpha(mix(c, BLACK, 0.28f), 0.5f), 2.2f, 0.38f)
                if (glitter) sparkle(cv, hw, 8f, l - 38)
                cv.restore(); outline(cv, prof, 0x22)
                rrect(cv, hw - 1.4f, 6.5f, hw + 1.4f, 33f, 1.4f, mix(cl, WHITE, 0.4f), outline = true)
                fill(c); cv.drawCircle(hw, 31.6f, 1.6f, paint)
            }
            Body.ACADEMIA -> {
                // A fountain pen: the gold nib tucked under the section, ink-tinted lacquer, brass bands and clip.
                val lac = mix(ink, LACQUER, 0.78f)
                val nib = Path().apply {
                    moveTo(-2.3f, l - 15); cubicTo(-2.5f, l - 7, -0.9f, l - 2.2f, -0.55f, l - 1.1f)
                    quadTo(0f, l - 0.1f, 0.55f, l - 1.1f); cubicTo(0.9f, l - 2.2f, 2.5f, l - 7, 2.3f, l - 15); close()
                }
                shaded(cv, nib, 2.4f, GOLD)
                fill(mix(GOLD, BLACK, 0.55f)); cv.drawCircle(0f, l - 7.4f, 0.45f, paint)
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
                val a = bright(ink); val b = contrast(ink)
                fill(ink); cv.drawCircle(0f, l - 2f, 1.1f, paint)
                val prof = profile(hw, 0f, hw * 0.9f, l - 17, l - 2.2f, 1.2f)
                fillPath(cv, prof, hw, a)
                cv.save(); cv.clipPath(prof)
                dots(cv, -hw, 34f, hw, l - 18, 0xAAFFFFFF.toInt(), 3.2f, 0.8f)
                band(cv, hw, 0f, 32f, b)
                band(cv, hw, l - 17, l, 0xFFFBF7F0.toInt())
                if (glitter) sparkle(cv, hw, 34f, l - 19)
                cv.restore(); outline(cv, prof, 0x30)
                cyl(cv, hw - 1.3f, 4f, hw + 1.9f, 26f, mix(b, WHITE, 0.35f), 1.6f, 0.6f)
                fill(0xFFFFE066.toInt()); cv.drawCircle(hw + 0.3f, 6.5f, 2.1f, paint)
            }
        }
    }

    private fun pencil(cv: Canvas, ink: Int, body: Body) {
        val s = size(ToolType.PENCIL); val w = s.widthMm; val hw = w / 2; val l = s.lengthMm; val third = w / 3
        fun hex(c: Int, t: Float, b: Float) {
            fill(mix(c, BLACK, 0.16f)); cv.drawRect(-hw, t, -hw + third, b, paint)
            fill(mix(c, WHITE, 0.2f)); cv.drawRect(-hw + third, t, hw - third, b, paint)
            fill(c); cv.drawRect(hw - third, t, hw, b, paint)
            r.set(-hw, t, hw, b); edge(cv, 0x26)
        }
        fun sharpened(c: Int, wood: Int, top: Float) {
            // A sharpened cone with straight sides (owner, 2026-12-19: the old bulging cone with a
            // separate lead stuck on looked wrong). The lead is the same cone's last few millimetres,
            // cut off by a gentle curve, ending in a small round nub: never a perfect point.
            val tipR = 0.6f
            val cone = Path().apply {
                moveTo(-hw, top); lineTo(-tipR, l - tipR)
                quadTo(0f, l + tipR * 0.7f, tipR, l - tipR); lineTo(hw, top); close()
            }
            shaded(cv, cone, hw, wood)
            // Faint grain lines running down the shaved wood.
            edgePaint.color = 0x1A5A3A1A
            for (f in floatArrayOf(-0.45f, 0.1f, 0.55f)) cv.drawLine(hw * f, top + 1.5f, hw * f * 0.35f, l - 6f, edgePaint)
            val cut = l - 5.4f
            val lead = Path().apply { moveTo(-hw, cut + 0.5f); quadTo(0f, cut - 0.7f, hw, cut + 0.5f); lineTo(hw, l + 1f); lineTo(-hw, l + 1f); close() }
            cv.save(); cv.clipPath(cone)
            shaded(cv, lead, hw * 0.55f, mix(ink, GRAPHITE, 0.55f))
            cv.restore()
            // The painted scallops a sharpener leaves.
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
            }
            Body.ACADEMIA -> {
                val c = mix(ink, 0xFF1F3A2E.toInt(), 0.75f)
                hex(c, 4f, top)
                fill(GOLD); cv.drawRect(-hw, 14f, hw, 14.8f, paint); cv.drawRect(-hw, 16f, hw, 16.4f, paint)
                cyl(cv, -hw, 0f, hw, 4.6f, mix(c, BLACK, 0.3f), 1.6f, 0.3f)
                sharpened(c, 0xFFD9B27C.toInt(), top)
            }
            Body.POP -> {
                val a = bright(ink); val b = contrast(ink)
                hex(a, 11f, top)
                stripes(cv, -hw, 11f, hw, top, 0.2f, intArrayOf(withAlpha(b, 0.85f), 0), 2.4f, -35f)
                cyl(cv, -hw + 0.2f, 0f, hw - 0.2f, 7.6f, 0xFFFF8FB1.toInt(), 2.4f, 0.35f)
                cyl(cv, -hw - 0.2f, 6.6f, hw + 0.2f, 11.6f, 0xFF7FD6C2.toInt(), 0.8f, 0.6f)
                sharpened(a, CEDAR, top)
            }
        }
    }

    private fun highlighter(cv: Canvas, ink: Int, body: Body) {
        val s = size(ToolType.HIGHLIGHTER); val hw = s.widthMm / 2; val l = s.lengthMm
        val soft = pastel(ink, 0xFFFFE9A0.toInt())
        // The chisel sits behind the body and comes out of its tapered end.
        val cw = hw * 0.42f
        val nib = Path().apply {
            moveTo(-cw, l - 9); lineTo(cw, l - 9); lineTo(cw, l - 3.4f); quadTo(cw, l - 2.6f, cw - 1.2f, l - 2.3f)
            lineTo(-cw + 1.2f, l - 0.2f); quadTo(-cw, l, -cw, l - 1.2f); close()
        }
        shaded(cv, nib, cw, mix(ink, WHITE, 0.15f))
        val prof = profile(hw, 0f, hw * 0.8f, l - 14, l - 7, hw * 0.5f)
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

    private fun wax(cv: Canvas, ink: Int, body: Body) {
        val s = size(ToolType.WAX); val w = s.widthMm; val hw = w / 2; val l = s.lengthMm
        // One crayon, its tip worn round; wrappers and holders are painted on it.
        val prof = profile(hw, 0f, hw * 0.9f, l - 10, l, hw * 0.55f)
        fillPath(cv, prof, hw, ink)
        cv.save(); cv.clipPath(prof)
        when (body) {
            Body.SOFT -> {
                val kraft = 0xFFE4CFAE.toInt(); val top = 13f; val bot = l - 26; val n = 5; val seg = (w + 0.4f) / n
                val wrap = Path(); wrap.moveTo(-hw - 0.2f, top)
                for (i in 0 until n) wrap.quadTo(-hw - 0.2f + seg * (i + 0.5f), top - 1.4f, -hw - 0.2f + seg * (i + 1), top)
                wrap.lineTo(hw + 0.2f, bot)
                for (i in 0 until n) wrap.quadTo(hw + 0.2f - seg * (i + 0.5f), bot + 1.4f, hw + 0.2f - seg * (i + 1), bot)
                wrap.close(); shaded(cv, wrap, hw, kraft)
                fill(withAlpha(ink, 0.8f)); cv.drawRect(-hw, top + 5, hw, top + 6.4f, paint); cv.drawRect(-hw, bot - 6.4f, hw, bot - 5, paint)
            }
            Body.ACADEMIA -> { band(cv, hw, 0f, l - 20, 0xFF7A4E2C.toInt()); cyl(cv, -hw - 1, l - 23, hw + 1, l - 19.5f, GOLD, 0f, 0.75f) }
            Body.POP -> {
                val cols = intArrayOf(contrast(ink), WHITE, 0xFFFFD84D.toInt()); var y = 10f; var i = 0
                while (y < l - 24) { fill(withAlpha(cols[i % 3], 0.9f)); cv.drawRect(-hw, y, hw, y + 1.8f, paint); y += 3.6f; i++ }
            }
        }
        cv.restore(); outline(cv, prof, 0x30)
    }

    private fun eraser(cv: Canvas) {
        val s = size(ToolType.ERASER); val hw = s.widthMm / 2; val l = s.lengthMm
        rrect(cv, -hw, 0f, hw, l, 4.5f, 0xFFFBF8F2.toInt(), outline = true)
        rrect(cv, hw - 3f, 2f, hw, l - 2f, 2f, 0x12000000)
        rrect(cv, -hw - 0.3f, l * 0.3f, hw + 0.3f, l * 0.78f, 1.2f, 0xFFB9D3EA.toInt())
        fill(0x40FFFFFF); cv.drawRect(-hw - 0.3f, l * 0.3f, -hw + 3f, l * 0.78f, paint)
        rrect(cv, -hw * 0.6f, l * 0.44f, hw * 0.6f, l * 0.64f, 2f, 0xCCFFFFFF.toInt())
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
