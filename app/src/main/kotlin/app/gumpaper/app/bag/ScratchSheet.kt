package app.gumpaper.app.bag

import android.content.Context
import android.graphics.Canvas
import android.graphics.LinearGradient
import android.graphics.Paint
import android.graphics.Shader
import android.graphics.Typeface
import android.view.MotionEvent
import android.view.ScaleGestureDetector
import android.view.View
import app.gumpaper.core.Id
import app.gumpaper.core.MmPoint
import app.gumpaper.core.MmRect
import app.gumpaper.core.StrokeCodec
import app.gumpaper.core.StrokePoints
import app.gumpaper.core.model.BrushStyle
import app.gumpaper.core.model.InkPortion
import app.gumpaper.core.model.ToolType
import app.gumpaper.ink.Strokes
import app.gumpaper.ink.SurfaceArt
import app.gumpaper.ink.TileContent
import app.gumpaper.ink.TileRenderer

/**
 * The stationery bench's scratch sheet (TOOL-02): real drawing behaviour at actual size, cut into
 * test strips (plain, ruled, printed scripture, a photo edge, a pre-inked line so tints can be
 * seen going beneath ink). Pinch to zoom; Undo and the sponge work on the sheet; nothing on it
 * is ever saved.
 */
class ScratchSheet(context: Context, private val meshes: Strokes.MeshCache, private val styleNow: () -> BrushStyle) : View(context) {
    private val renderer = TileRenderer(meshes)
    private val ink = ArrayList<Pair<InkPortion, BrushStyle>>()
    private val mark = Id.new()
    private val surface = Id.new()

    /** Physical pixels per millimetre at actual size. */
    private val actual = context.resources.displayMetrics.xdpi / 25.4f
    private var zoom = 1f
    private val k get() = actual * zoom
    private var ox = 0f; private var oy = 0f

    private val strips = listOf("Plain", "Ruled", "Scripture", "Photo edge", "Over ink")
    private val stripH = 20.0
    private val widthMm get() = (width / actual).toDouble().coerceAtLeast(60.0)
    private val sheetH get() = stripH * strips.size

    private val preInk = Pair(
        portion(StrokePoints(FloatArray(40) { it * 4f }, FloatArray(40) { (Math.sin(it / 4.0) * 1.5).toFloat() }, null, null), 12.0, stripH * 4 + stripH / 2),
        BrushStyle(ToolType.PEN, 0xFF1F2A44.toInt(), 0.6f),
    )

    private val art = object : SurfaceArt {
        private val p = Paint(Paint.ANTI_ALIAS_FLAG)
        private val text = Paint(Paint.ANTI_ALIAS_FLAG).apply { typeface = Typeface.SERIF; color = 0xFF2B2722.toInt(); textSize = 42f }
        private val label = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = 0x99000000.toInt(); textSize = 26f }
        override fun drawPaper(canvas: Canvas, local: MmRect, pxPerMm: Double) {
            val w = widthMm.toFloat(); val h = stripH.toFloat()
            p.shader = null; p.color = 0xFFFBF7EC.toInt(); canvas.drawRect(0f, 0f, w, h * strips.size, p)
            p.color = 0xFF9CB8D8.toInt(); p.strokeWidth = 0.2f
            var y = h + 7f; while (y < 2 * h) { canvas.drawLine(0f, y, w, y, p); y += 7f }
            p.shader = LinearGradient(w * 0.45f, 0f, w, 0f, 0xFF6F8F6A.toInt(), 0xFFB79B72.toInt(), Shader.TileMode.CLAMP)
            canvas.drawRect(w * 0.45f, 3 * h + 2, w - 2, 4 * h - 2, p); p.shader = null
            p.color = 0x22000000; p.strokeWidth = 0.25f
            for (i in 1 until strips.size) canvas.drawLine(0f, h * i, w, h * i, p)
            // No words on the strips (UX-13): each strip shows what it is.
        }
        override fun drawPrinted(canvas: Canvas, local: MmRect, pxPerMm: Double) {
            // Public-domain wording (KJV), never ESV text (TEXT-04).
            canvas.save(); canvas.scale(0.1f, 0.1f)
            canvas.drawText("In the beginning God created the heaven and the earth.", 60f, (stripH.toFloat() * 2 + 9f) * 10, text)
            canvas.drawText("And the earth was without form, and void.", 60f, (stripH.toFloat() * 2 + 16f) * 10, text)
            canvas.restore()
        }
    }

    private var live: MutableList<FloatArray>? = null
    private var liveT0 = 0L
    private var livePortion: InkPortion? = null
    private val scaler = ScaleGestureDetector(context, object : ScaleGestureDetector.SimpleOnScaleGestureListener() {
        override fun onScale(d: ScaleGestureDetector): Boolean {
            val before = zoom
            zoom = (zoom * d.scaleFactor).coerceIn(1f, 6f)
            val f = zoom / before
            ox = (d.focusX - (d.focusX - ox) * f).coerceAtMost(0f); oy = (d.focusY - (d.focusY - oy) * f).coerceAtMost(0f)
            invalidate(); return true
        }
    })

    val strokes get() = ink.size

    fun undo() { ink.removeLastOrNull()?.let { meshes.drop(it.first.id) }; version++; invalidate() }
    fun sponge() { ink.forEach { meshes.drop(it.first.id) }; ink.clear(); version++; invalidate() }

    // The sheet with its finished ink, rendered once into a bitmap and only again when the ink,
    // pan or zoom changes: before, every pen move re-rendered every stroke and the printed strip,
    // and drawing on the bench was choppy (owner 2026-12-21). Only the stroke under the pen is
    // drawn each frame, on top (tints matched to the paper, as on pages).
    private var base: android.graphics.Bitmap? = null
    private var baseKey: List<Any>? = null
    private var version = 0
    private val tint = app.gumpaper.ink.TintBlend(0xFFFBF7EC.toInt())

    override fun onDraw(canvas: Canvas) {
        if (width == 0 || height == 0) return
        val key = listOf(ox, oy, zoom, width, height, version)
        var b = base
        if (b == null || key != baseKey) {
            if (b == null || b.width != width || b.height != height) { b?.recycle(); b = android.graphics.Bitmap.createBitmap(width, height, android.graphics.Bitmap.Config.ARGB_8888); base = b }
            val c = Canvas(b!!)
            c.drawColor(0xFFE9E2D3.toInt())
            c.save()
            c.translate(ox, oy); c.scale(k, k)
            c.clipRect(0f, 0f, widthMm.toFloat(), sheetH.toFloat())
            val all = ArrayList<Pair<InkPortion, BrushStyle>>(ink.size + 1)
            all += preInk; all += ink
            renderer.draw(c, MmRect(0.0, 0.0, widthMm, sheetH), k.toDouble(), TileContent(art, all))
            c.restore()
            baseKey = key
        }
        canvas.drawBitmap(b, 0f, 0f, null)
        val lp = livePortion ?: return
        val st = styleNow()
        canvas.save()
        canvas.translate(ox, oy); canvas.scale(k, k)
        canvas.clipRect(0f, 0f, widthMm.toFloat(), sheetH.toFloat())
        val region = lp.bounds
        val content = TileContent(null, listOf(lp to st))
        if (st.isTint) tint.draw(canvas) { renderer.draw(canvas, region, k.toDouble(), content) }
        else renderer.draw(canvas, region, k.toDouble(), content)
        canvas.restore()
    }

    override fun onTouchEvent(e: MotionEvent): Boolean {
        scaler.onTouchEvent(e)
        if (e.pointerCount > 1) { cancelLive(); return true }
        val x = (e.x - ox) / k; val y = (e.y - oy) / k
        when (e.actionMasked) {
            MotionEvent.ACTION_DOWN -> { live = mutableListOf(floatArrayOf(x, y, e.pressure, 0f)); liveT0 = e.eventTime; parent?.requestDisallowInterceptTouchEvent(true) }
            MotionEvent.ACTION_MOVE -> live?.let { l ->
                for (h in 0 until e.historySize) l += floatArrayOf((e.getHistoricalX(h) - ox) / k, (e.getHistoricalY(h) - oy) / k, e.getHistoricalPressure(h), (e.getHistoricalEventTime(h) - liveT0).toFloat())
                l += floatArrayOf(x, y, e.pressure, (e.eventTime - liveT0).toFloat())
                rebuildLive(); invalidate()
            }
            MotionEvent.ACTION_UP -> live?.let { l ->
                l += floatArrayOf(x, y, e.pressure, (e.eventTime - liveT0).toFloat())
                rebuildLive()
                livePortion?.let { ink += it to styleNow(); version++ }
                livePortion = null; live = null; invalidate()
            }
            MotionEvent.ACTION_CANCEL -> cancelLive()
        }
        return true
    }

    private fun cancelLive() { livePortion?.let { meshes.drop(it.id) }; livePortion = null; live = null; invalidate() }

    private fun rebuildLive() {
        val l = live ?: return
        if (l.size < 2) return
        livePortion?.let { meshes.drop(it.id) }
        val x0 = l[0][0]; val y0 = l[0][1]
        val pts = StrokePoints(FloatArray(l.size) { l[it][0] - x0 }, FloatArray(l.size) { l[it][1] - y0 }, FloatArray(l.size) { l[it][2].coerceIn(0f, 1f) }, IntArray(l.size) { l[it][3].toInt() })
        livePortion = portion(pts, x0.toDouble(), y0.toDouble())
    }

    private fun portion(pts: StrokePoints, x: Double, y: Double): InkPortion =
        InkPortion(Id.new(), mark, surface, MmPoint(x, y), pts.bounds().offset(x, y).outset(6.0), StrokeCodec.encode(pts))
}
