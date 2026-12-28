package app.gumpaper.app.study

import android.graphics.Bitmap
import android.graphics.BitmapShader
import android.graphics.BlurMaskFilter
import android.graphics.Canvas
import android.graphics.ColorMatrix
import android.graphics.ColorMatrixColorFilter
import android.graphics.Matrix
import android.graphics.Paint
import android.graphics.Path
import android.graphics.PorterDuff
import android.graphics.PorterDuffXfermode
import android.graphics.RectF
import android.graphics.Shader
import app.gumpaper.core.Id
import app.gumpaper.core.MmRect
import app.gumpaper.core.StrokeCodec
import app.gumpaper.core.model.BrushStyle
import app.gumpaper.core.model.InkPortion
import app.gumpaper.ink.SurfaceArt
import app.gumpaper.ink.TileContent
import app.gumpaper.ink.TileRenderer
import app.gumpaper.ink.saveWholeLayer
import app.gumpaper.text.layout.Clipping
import app.gumpaper.text.layout.FrozenLayout
import java.util.Random
import kotlin.math.ceil
import kotlin.math.hypot

/**
 * The margin clipping's look (MARGIN-06, MARGIN-07, GATE-09; owner 2026-12-19: "the faded print
 * effect the mockup had, and a diegetic clipping rather than a little window on the text").
 *
 * A clipping is a scrap cut from the Bible page with scissors and laid on the margin paper: Bible
 * paper with slightly uneven straight cuts and a soft shadow under it. On the scrap, the words the
 * note marks print at full strength; every other word is a faded impression, paler and broken up
 * by grain, more so the further it is from the marks (Clipping.fadeLevels), as ink thins on the
 * last copies of a print run. A word the scrap's edge would cut is not printed at all.
 * Drawn once into the cached clipping bitmap, so it never flashes during zoom or a glide.
 */
object ClipFade {
    /** Room around the scrap in its bitmap for the shadow. */
    const val PAD_MM = 1.2
    /** How much a faded word's ink pales towards the paper at full fade, before grain breaks it up. */
    private const val PALE = 0.8f
    /** How sharply the grain threshold cuts: higher is crisper flecks, lower is a softer wash. */
    private const val GRAIN_EDGE = 3.2f
    /** Millimetres per grain texel: flecks of about 0.1 to 0.2 mm, finer than a letter's stroke. */
    private const val GRAIN_MM = 0.045f

    /**
     * Smooth tiling value noise in the red, green and blue channels (0..255), two octaves plus a
     * little speckle, so thresholding it gives clumped, irregular flecks like worn letterpress.
     */
    private val noise: Bitmap by lazy {
        val n = 128
        val rnd = Random(23)
        fun lattice(cells: Int) = Array(cells) { FloatArray(cells) { rnd.nextFloat() } }
        val a = lattice(16); val b = lattice(32)
        fun sample(g: Array<FloatArray>, x: Int, y: Int): Float {
            val cells = g.size; val fx = x * cells / n.toFloat(); val fy = y * cells / n.toFloat()
            val x0 = fx.toInt(); val y0 = fy.toInt(); val tx = fx - x0; val ty = fy - y0
            fun v(i: Int, j: Int) = g[j % cells][i % cells]
            val sx = tx * tx * (3 - 2 * tx); val sy = ty * ty * (3 - 2 * ty)
            val top = v(x0, y0) + (v(x0 + 1, y0) - v(x0, y0)) * sx
            val bot = v(x0, y0 + 1) + (v(x0 + 1, y0 + 1) - v(x0, y0 + 1)) * sx
            return top + (bot - top) * sy
        }
        val px = IntArray(n * n) { i ->
            val x = i % n; val y = i / n
            val v = (0.55f * sample(a, x, y) + 0.3f * sample(b, x, y) + 0.15f * rnd.nextFloat()).coerceIn(0f, 1f)
            val g = (v * 255).toInt()
            (0xFF shl 24) or (g shl 16) or (g shl 8) or g
        }
        Bitmap.createBitmap(px, n, n, Bitmap.Config.ARGB_8888)
    }

    /**
     * The scrap's outline in fragment millimetres (origin at the fragment's top-left): four
     * scissor cuts, each a few straight snips at very slightly different angles, never a ruler
     * edge and never torn. Seeded by the fragment, so it is the same shape every time it is drawn.
     */
    fun outline(f: Clipping.Fragment): Path {
        val rnd = Random((f.minX * 1000).toLong() * 31 + (f.top * 1000).toLong() * 17 + f.firstLine)
        val w = f.width.toFloat(); val h = f.height.toFloat()
        fun j(max: Float) = (rnd.nextFloat() * 2 - 1) * max
        val p = Path()
        // Corners sit a little off square, as hand-cut corners do.
        val c = arrayOf(floatArrayOf(j(0.25f), j(0.2f)), floatArrayOf(w + j(0.25f), j(0.2f)), floatArrayOf(w + j(0.25f), h + j(0.2f)), floatArrayOf(j(0.25f), h + j(0.2f)))
        p.moveTo(c[0][0], c[0][1])
        for (k in 0 until 4) {
            val s = c[k]; val e = c[(k + 1) % 4]
            val len = hypot(e[0] - s[0], e[1] - s[1])
            // One snip every 5 to 12 mm, each landing slightly off the straight line.
            var t = 0f
            while (true) {
                t += (5f + rnd.nextFloat() * 7f) / len.coerceAtLeast(1f)
                if (t >= 0.97f) break
                val x = s[0] + (e[0] - s[0]) * t; val y = s[1] + (e[1] - s[1]) * t
                if (k % 2 == 0) p.lineTo(x, y + j(0.12f)) else p.lineTo(x + j(0.12f), y)
            }
            p.lineTo(e[0], e[1])
        }
        p.close()
        return p
    }

    /**
     * The whole scrap for fragment [f] on [c], in canvas pixels at [k] per millimetre with the
     * scrap's padded top-left ([PAD_MM] outside the fragment) at the canvas origin: shadow, Bible
     * paper and tints, the print in a layer of its own where it fades, ink on top (ink is never
     * faded, owner 2026-12-19), and the cut edge. [ink] is the Bible's ink around the fragment;
     * [marks] the note's own marks. The margin draws it into its clipping bitmaps, and export
     * straight onto a PDF or PNG page (EXPORT-01), so both look the same.
     */
    fun drawScrap(
        c: Canvas, k: Float, f: Clipping.Fragment, renderer: TileRenderer, art: SurfaceArt,
        layout: FrozenLayout, ink: List<Pair<InkPortion, BrushStyle>>, marks: Set<Id>, marginPaper: Int, biblePaper: Int,
    ) {
        val pad = PAD_MM
        drawShadow(c, f, k, marginPaper)
        c.save()
        c.clipPath(scrapPath(f, k))
        c.translate((pad * k).toFloat(), (pad * k).toFloat())
        c.scale(k, k)
        c.translate(-f.minX.toFloat(), -f.top.toFloat())
        val region = MmRect(f.minX - pad, f.top - pad, f.maxX + pad, f.bottom + pad)
        val (tints, inks) = ink.partition { it.second.isTint }
        renderer.draw(c, region, k.toDouble(), TileContent(PaperOnly(art), tints))
        if (renderer.vectorInk) {
            // PDF: each faded word is a DST_OUT draw, which a PDF can only express by wrapping
            // everything before it in another nested form; dozens of words nest so deep that
            // readers run out of memory. The faded print is drawn as one picture at the export's
            // density instead; paper, tints and ink around it stay vector.
            val bw = ceil(region.width * k).toInt().coerceIn(1, 8192); val bh = ceil(region.height * k).toInt().coerceIn(1, 8192)
            val bmp = Bitmap.createBitmap(bw, bh, Bitmap.Config.ARGB_8888)
            val bc = Canvas(bmp)
            bc.scale(bw / region.width.toFloat(), bh / region.height.toFloat())
            bc.translate(-region.minX.toFloat(), -region.minY.toFloat())
            art.drawPrinted(bc, region, k.toDouble())
            apply(bc, layout, f, ink, marks)
            c.drawBitmap(bmp, null, RectF(region.minX.toFloat(), region.minY.toFloat(), region.maxX.toFloat(), region.maxY.toFloat()), Paint(Paint.FILTER_BITMAP_FLAG))
            // Not recycled: the PDF page may still read its pixels until the page is finished.
        } else {
            c.saveWholeLayer(null)
            art.drawPrinted(c, region, k.toDouble())
            apply(c, layout, f, ink, marks)
            c.restore()
        }
        if (inks.isNotEmpty()) renderer.draw(c, region, k.toDouble(), TileContent(null, inks))
        c.restore()
        drawEdge(c, f, k, biblePaper)
    }

    /** True when [argb] is a dark paper, which needs a deeper shadow to lift the scrap. */
    private fun dark(argb: Int) = (0.299 * ((argb shr 16) and 255) + 0.587 * ((argb shr 8) and 255) + 0.114 * (argb and 255)) < 110

    /**
     * Draws the scrap's shadow and cut edge on [c], which is in bitmap pixels with the fragment's
     * top-left at ([PAD_MM], [PAD_MM]) times [k]. Call [clipToScrap] before drawing its content.
     */
    fun drawShadow(c: Canvas, f: Clipping.Fragment, k: Float, marginPaper: Int, lift: Float = 1f) {
        val path = scrapPath(f, k)
        val m = Matrix().apply { setTranslate(0.12f * k * lift, 0.3f * k * lift) }
        val s = Path(path).apply { transform(m) }
        // Its own paint: tiles draw scraps on several threads at once.
        val shadow = Paint(Paint.ANTI_ALIAS_FLAG)
        shadow.color = if (dark(marginPaper)) 0x8C000000.toInt() else 0x3D3A2A18
        shadow.maskFilter = BlurMaskFilter((0.45f * k * lift).coerceAtLeast(1f), BlurMaskFilter.Blur.NORMAL)
        c.drawPath(s, shadow)
    }

    /** The scrap outline in bitmap pixels. */
    fun scrapPath(f: Clipping.Fragment, k: Float): Path = outline(f).apply {
        transform(Matrix().apply { setScale(k, k); postTranslate(PAD_MM.toFloat() * k, PAD_MM.toFloat() * k) })
    }

    /** A fine cut edge: the paper's fibres catch the light along the scissor line. */
    fun drawEdge(c: Canvas, f: Clipping.Fragment, k: Float, biblePaper: Int) {
        val edge = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.STROKE }
        edge.strokeWidth = (0.08f * k).coerceAtLeast(1f)
        edge.color = if (dark(biblePaper)) 0x33FFFFFF else 0x24000000
        c.drawPath(scrapPath(f, k), edge)
    }

    /**
     * Fades [f]'s printed words on [c], which is set up in scroll millimetres and holds ONLY the
     * printed text, in its own layer: faded parts are taken out of the layer (DST_OUT), so the
     * paper, tints and ink drawn around that layer never fade (owner 2026-12-19: "ink is never
     * faded"). [ink] is all ink in the fragment; only the portions of [marks] count as the note's
     * own, and every ink point counts for the fade's distance.
     */
    fun apply(c: Canvas, layout: FrozenLayout, f: Clipping.Fragment, ink: List<Pair<InkPortion, BrushStyle>>, marks: Set<Id>) {
        fun line(p: InkPortion): DoubleArray {
            val pts = StrokeCodec.decode(p.points)
            return DoubleArray(pts.size * 2) { i -> if (i % 2 == 0) p.origin.x + pts.xs[i / 2] else p.origin.y + pts.ys[i / 2] }
        }
        val all = ink.map { line(it.first) }
        val strokes = ink.indices.filter { ink[it].first.mark in marks }.map { all[it] }
        fade(c, layout, f, Clipping.fadeLevels(layout, f, Clipping.emphasis(layout, f, strokes), all))
    }

    /**
     * Fades [f]'s words around the runs in [marked] (indices into the layout's runs), which print
     * at full strength, measuring distance from [ink] centre lines (scroll mm). Like [apply], [c]
     * must hold only the printed text, in its own layer. The binding workshop's sample notes use
     * this with marks it chose itself.
     */
    fun applyMarked(c: Canvas, layout: FrozenLayout, f: Clipping.Fragment, marked: Set<Int>, ink: List<DoubleArray> = emptyList()) =
        fade(c, layout, f, Clipping.fadeLevels(layout, f, marked, ink))

    private fun fade(c: Canvas, layout: FrozenLayout, f: Clipping.Fragment, levels: Map<Int, Double>) {
        // Its own paints: the margin's worker, tiles and export fade print on several threads at once.
        val gone = Paint().apply { color = 0xFF000000.toInt(); xfermode = out }
        val wash = Paint().apply { xfermode = out }
        val grain = Paint(Paint.FILTER_BITMAP_FLAG).apply { xfermode = out }
        grain.shader = BitmapShader(noise, Shader.TileMode.REPEAT, Shader.TileMode.REPEAT).apply {
            setLocalMatrix(Matrix().apply { setScale(GRAIN_MM, GRAIN_MM) })
        }
        for (li in f.firstLine..f.lastLine) {
            val ln = layout.lines[li]
            for (ri in ln.firstRun until ln.firstRun + ln.runCount) {
                val t = levels[ri]?.toFloat() ?: continue
                if (t <= 0f) continue
                val r = layout.runs[ri]
                val x0 = (r.x - 0.2).toFloat(); val x1 = (r.x + r.width + 0.2).toFloat()
                val y0 = ln.top.toFloat(); val y1 = ln.bottom.toFloat()
                if (t >= 1f) { c.drawRect(x0, y0, x1, y1, gone); continue }
                // Thin the print...
                wash.color = 0xFF000000.toInt(); wash.alpha = (PALE * t * 255).toInt()
                c.drawRect(x0, y0, x1, y1, wash)
                // ...then lose it in clumps of flecks where the ink gave out.
                grain.colorFilter = grainFilter(t, 0xFF000000.toInt())
                c.drawRect(x0, y0, x1, y1, grain)
            }
        }
    }

    private val out = PorterDuffXfermode(PorterDuff.Mode.DST_OUT)

    /** Draws only an art's paper, so the printed text can be drawn (and faded) in a layer of its own. */
    class PaperOnly(private val art: SurfaceArt) : SurfaceArt {
        override val paperArgb get() = art.paperArgb
        override fun drawPaper(canvas: Canvas, local: MmRect, pxPerMm: Double) = art.drawPaper(canvas, local, pxPerMm)
    }

    /**
     * Maps noise to paper colour whose alpha is high where the noise is below the fade level, so
     * more of the word is lost the more it fades: alpha = GRAIN_EDGE * (t' - noise), clamped,
     * where t' grows from 0 at no fade to about 0.75 at full fade.
     */
    private fun grainFilter(t: Float, paper: Int): ColorMatrixColorFilter {
        val r = ((paper shr 16) and 255).toFloat(); val g = ((paper shr 8) and 255).toFloat(); val b = (paper and 255).toFloat()
        val level = 0.08f + 0.72f * t
        return ColorMatrixColorFilter(ColorMatrix(floatArrayOf(
            0f, 0f, 0f, 0f, r,
            0f, 0f, 0f, 0f, g,
            0f, 0f, 0f, 0f, b,
            -GRAIN_EDGE, 0f, 0f, 0f, GRAIN_EDGE * level * 255f,
        )))
    }
}
