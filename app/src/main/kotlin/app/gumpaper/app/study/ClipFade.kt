package app.gumpaper.app.study

import android.graphics.Bitmap
import android.graphics.BitmapShader
import android.graphics.Canvas
import android.graphics.LinearGradient
import android.graphics.Paint
import android.graphics.Shader
import app.gumpaper.core.Id
import app.gumpaper.core.StrokeCodec
import app.gumpaper.core.model.BrushStyle
import app.gumpaper.core.model.InkPortion
import app.gumpaper.text.layout.Clipping
import app.gumpaper.text.layout.FrozenLayout

/**
 * The clipping fade (MARGIN-07, GATE-09): printed words the note's ink does not mark recede, and
 * every edge of the clipping wears away unevenly into the margin paper, like the trailing edge of
 * a rubber stamp or the last copies of a fading print run: broken up by grain, ragged, never a
 * smooth digital gradient or a neat window. When the Bible paper sits well on the margin paper the
 * clipping is printed straight onto the margin (no paper rectangle at all); otherwise it keeps its
 * own paper, as a scrap whose edges are worn the same way.
 * Drawn once into the cached clipping bitmap, so it never flashes during zoom or a glide.
 */
object ClipFade {
    /** How far unmarked words fade (0 = not at all, 1 = gone). */
    private const val WORD_FADE = 0.55f
    /** Deepest wear at the left and right edges, and at the top and bottom (which cut through ascenders, so stay shallow). */
    private const val SIDE_MM = 2.4
    private const val END_MM = 0.9
    /** Length of one stretch of edge with its own wear depth. */
    private const val STEP_MM = 0.7

    /** A tile of uneven speckles: the paper showing through thinning ink. */
    private val grain: Bitmap by lazy {
        val n = 96
        val rnd = java.util.Random(23)
        val px = IntArray(n * n) {
            val v = rnd.nextFloat()
            // Mostly faint, with clumps of stronger flecks, as worn stamp ink breaks up.
            val a = when { v < 0.55f -> 0; v < 0.85f -> 70; v < 0.96f -> 150; else -> 230 }
            (a shl 24) or 0xFFFFFF
        }
        Bitmap.createBitmap(px, n, n, Bitmap.Config.ARGB_8888)
    }

    private val wash = Paint(Paint.ANTI_ALIAS_FLAG)
    private val speckle = Paint(Paint.ANTI_ALIAS_FLAG)
    private val wear = Paint()
    private val wearSpeckle = Paint(Paint.ANTI_ALIAS_FLAG)

    /**
     * True when the clipping can be printed straight onto [marginPaper]: the Bible's own paper is
     * close enough in lightness that its text keeps its contrast there.
     */
    fun printsDirect(biblePaper: Int, marginPaper: Int): Boolean = kotlin.math.abs(lum(biblePaper) - lum(marginPaper)) < 0.3

    private fun lum(c: Int) = (0.299 * ((c shr 16) and 255) + 0.587 * ((c shr 8) and 255) + 0.114 * (c and 255)) / 255

    private fun grainShader() = BitmapShader(grain, Shader.TileMode.REPEAT, Shader.TileMode.REPEAT).apply {
        // About 12 flecks per millimetre whatever the zoom.
        setLocalMatrix(android.graphics.Matrix().apply { setScale(1f / 12f, 1f / 12f) })
    }

    /**
     * Fades [f]'s unmarked words on [c], which is set up in scroll millimetres. [ink] is all ink
     * in the fragment; only the portions of [marks] count as the note's own. [paper] is the Bible
     * paper; [direct] says the bitmap has no paper (see [printsDirect]), so fading takes ink away.
     */
    fun apply(c: Canvas, layout: FrozenLayout, f: Clipping.Fragment, ink: List<Pair<InkPortion, BrushStyle>>, marks: Set<Id>, paper: Int, direct: Boolean = false) {
        val strokes = ink.filter { it.first.mark in marks }.map { (p, _) ->
            val pts = StrokeCodec.decode(p.points)
            DoubleArray(pts.size * 2) { i -> if (i % 2 == 0) p.origin.x + pts.xs[i / 2] else p.origin.y + pts.ys[i / 2] }
        }
        val marked = Clipping.emphasis(layout, f, strokes)
        val out = android.graphics.PorterDuffXfermode(android.graphics.PorterDuff.Mode.DST_OUT)
        speckle.shader = grainShader()
        if (direct) {
            wash.color = 0xFF000000.toInt(); wash.alpha = (WORD_FADE * 255).toInt(); wash.xfermode = out
            speckle.colorFilter = null; speckle.xfermode = out
        } else {
            wash.color = paper; wash.alpha = (WORD_FADE * 255).toInt(); wash.xfermode = null
            speckle.xfermode = null
            speckle.colorFilter = android.graphics.PorterDuffColorFilter(paper, android.graphics.PorterDuff.Mode.SRC_IN)
        }
        for (li in f.firstLine..f.lastLine) {
            val ln = layout.lines[li]
            for (ri in ln.firstRun until ln.firstRun + ln.runCount) {
                val r = layout.runs[ri]
                if (r.charLength <= 0 || ri in marked || r.x > f.maxX || r.x + r.width < f.minX) continue
                val x0 = (r.x - 0.25).toFloat(); val x1 = (r.x + r.width + 0.25).toFloat()
                c.drawRect(x0, ln.top.toFloat(), x1, ln.bottom.toFloat(), wash)
                c.drawRect(x0, ln.top.toFloat(), x1, ln.bottom.toFloat(), speckle)
            }
        }
        wearEdges(c, f)
    }

    /**
     * Wears all four edges away into the margin: each short stretch of edge gets its own depth, so
     * the boundary wanders like a stamp pressed unevenly, and a band of grain breaks it up further.
     */
    private fun wearEdges(c: Canvas, f: Clipping.Fragment) {
        val out = android.graphics.PorterDuffXfermode(android.graphics.PorterDuff.Mode.DST_OUT)
        wear.xfermode = out
        wearSpeckle.shader = grainShader(); wearSpeckle.xfermode = out
        val l = f.minX.toFloat(); val r = f.maxX.toFloat(); val t = f.top.toFloat(); val b = f.bottom.toFloat()
        val rnd = java.util.Random((f.minX * 1000).toLong() * 31 + (f.top * 1000).toLong())
        val gone = 0xFF000000.toInt(); val kept = 0x00000000
        fun depth(max: Double) = (max * (0.35 + 0.65 * rnd.nextDouble())).toFloat()
        val step = STEP_MM.toFloat()
        // Left and right.
        var y = t
        while (y < b) {
            val y1 = minOf(b, y + step)
            val dl = depth(SIDE_MM); val dr = depth(SIDE_MM)
            wear.shader = LinearGradient(l, 0f, l + dl, 0f, gone, kept, Shader.TileMode.CLAMP); c.drawRect(l, y, l + dl, y1, wear)
            wear.shader = LinearGradient(r - dr, 0f, r, 0f, kept, gone, Shader.TileMode.CLAMP); c.drawRect(r - dr, y, r, y1, wear)
            c.drawRect(l, y, l + dl * 1.5f, y1, wearSpeckle); c.drawRect(r - dr * 1.5f, y, r, y1, wearSpeckle)
            y = y1
        }
        // Top and bottom: shallow, so ascenders and descenders only thin, never vanish.
        var x = l
        while (x < r) {
            val x1 = minOf(r, x + step)
            val dt = depth(END_MM); val db = depth(END_MM)
            wear.shader = LinearGradient(0f, t, 0f, t + dt, gone, kept, Shader.TileMode.CLAMP); c.drawRect(x, t, x1, t + dt, wear)
            wear.shader = LinearGradient(0f, b - db, 0f, b, kept, gone, Shader.TileMode.CLAMP); c.drawRect(x, b - db, x1, b, wear)
            c.drawRect(x, t, x1, t + dt * 1.6f, wearSpeckle); c.drawRect(x, b - db * 1.6f, x1, b, wearSpeckle)
            x = x1
        }
    }
}
