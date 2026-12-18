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
 * the clipping's side edges thin out into the paper, like the uneven trailing edge of a rubber
 * stamp or a fading print run: a soft wash broken up by grain, never a smooth digital gradient.
 * Drawn once into the cached clipping bitmap, so it never flashes during zoom or a glide.
 */
object ClipFade {
    /** How far unmarked words fade (0 = not at all, 1 = gone). */
    private const val WORD_FADE = 0.55f
    /** Width of the grainy fade at the clipping's side edges. */
    private const val EDGE_MM = 1.6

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
    private val edge = Paint()

    /**
     * Fades [f]'s unmarked words on [c], which is set up in scroll millimetres. [ink] is all ink
     * in the fragment; only the portions of [marks] count as the note's own. [paper] is the Bible paper.
     */
    fun apply(c: Canvas, layout: FrozenLayout, f: Clipping.Fragment, ink: List<Pair<InkPortion, BrushStyle>>, marks: Set<Id>, paper: Int) {
        val strokes = ink.filter { it.first.mark in marks }.map { (p, _) ->
            val pts = StrokeCodec.decode(p.points)
            DoubleArray(pts.size * 2) { i -> if (i % 2 == 0) p.origin.x + pts.xs[i / 2] else p.origin.y + pts.ys[i / 2] }
        }
        val marked = Clipping.emphasis(layout, f, strokes)
        wash.color = paper; wash.alpha = (WORD_FADE * 255).toInt()
        // The grain tile at about 12 flecks per millimetre whatever the zoom.
        val shader = BitmapShader(grain, Shader.TileMode.REPEAT, Shader.TileMode.REPEAT)
        shader.setLocalMatrix(android.graphics.Matrix().apply { setScale(1f / 12f, 1f / 12f) })
        speckle.shader = shader
        speckle.colorFilter = android.graphics.PorterDuffColorFilter(paper, android.graphics.PorterDuff.Mode.SRC_IN)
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
        // The side edges thin out into the paper instead of cutting text off hard.
        val l = f.minX.toFloat(); val rgt = f.maxX.toFloat(); val t = f.top.toFloat(); val b = f.bottom.toFloat()
        val e = EDGE_MM.toFloat()
        val clear = paper and 0x00FFFFFF
        edge.shader = LinearGradient(l, 0f, l + e, 0f, paper, clear, Shader.TileMode.CLAMP)
        c.drawRect(l, t, l + e, b, edge)
        edge.shader = LinearGradient(rgt - e, 0f, rgt, 0f, clear, paper, Shader.TileMode.CLAMP)
        c.drawRect(rgt - e, t, rgt, b, edge)
        c.drawRect(l, t, l + e * 1.6f, b, speckle)
        c.drawRect(rgt - e * 1.6f, t, rgt, b, speckle)
    }
}
