package app.gumpaper.ink.text

import android.graphics.Canvas
import android.graphics.Paint
import app.gumpaper.core.MmRect
import app.gumpaper.text.layout.ColorRole
import app.gumpaper.text.layout.FrozenLayout
import app.gumpaper.text.layout.SmallCaps
import kotlin.math.abs

/** Binding colours for each text role (CREATE-08), as ARGB. */
data class TextColours(
    val body: Int = 0xFF262320.toInt(),
    val verseNumber: Int = 0xFF8A7A62.toInt(),
    val heading: Int = 0xFF2F3A48.toInt(),
    val christ: Int = 0xFF9E2B22.toInt(),
    val chapterNumber: Int = 0xFF7A3B2E.toInt(),
) {
    fun of(role: ColorRole) = when (role) {
        ColorRole.BODY -> body; ColorRole.VERSE_NUMBER -> verseNumber; ColorRole.HEADING -> heading
        ColorRole.CHRIST -> christ; ColorRole.CHAPTER_NUMBER -> chapterNumber
    }
}

/**
 * Draws a [FrozenLayout] on a canvas whose units are surface millimetres. Every word is drawn
 * at its frozen position and fitted to its frozen width, so even if this device measured a font
 * slightly differently from the one that bound the book, text and the ink on it stay aligned
 * (ENG-01). Safe to use from several tile threads at once.
 */
class PrintedText(private val layout: FrozenLayout, private val fonts: AndroidFonts, private val colours: TextColours) {
    /** Each plain run's horizontal fit, NaN until first drawn (tile threads may race; they write the same value). */
    private val fits = FloatArray(layout.runs.size) { Float.NaN }
    private val paints = ThreadLocal.withInitial { HashMap<Int, Paint>() }

    /**
     * Text is drawn at one large reference size and scaled down by the canvas, so glyph advances
     * are exactly proportional to size, as they were when the book was typeset ([PaintMeasurer]
     * measures the same way). Small text sizes would otherwise round advances.
     */
    private fun paint(style: Int): Paint = paints.get()!!.getOrPut(style) {
        val st = layout.styles[style]
        fonts.paint(st.font, PaintMeasurer.REF_SIZE).apply { color = st.argb ?: colours.of(st.role); letterSpacing = st.spacing }
    }

    fun draw(canvas: Canvas, local: MmRect) {
        for (li in layout.linesIn(local.minY - 20.0, local.maxY + 20.0)) {
            val ln = layout.lines[li]
            for (ri in ln.firstRun until ln.firstRun + ln.runCount) {
                val r = layout.runs[ri]
                if (r.x > local.maxX || r.x + r.width < local.minX) continue
                drawRun(canvas, ri, r)
            }
        }
    }

    private fun drawRun(canvas: Canvas, ri: Int, r: FrozenLayout.PlacedRun) {
        val st = layout.styles[r.style]
        val p = paint(r.style)
        if (!st.smallCaps) {
            // Most runs are one plain word: its fit is measured once and remembered, because
            // measuring every word of every tile again was much of a heavy tile's draw time.
            val k = st.sizeMm / PaintMeasurer.REF_SIZE
            var fx = fits[ri]
            if (fx.isNaN()) { fx = fit(p.measureText(r.text) * k, r.width); fits[ri] = fx }
            canvas.save()
            canvas.translate(r.x.toFloat(), r.baseline.toFloat())
            canvas.scale(k * fx, k)
            canvas.drawText(r.text, 0f, 0f, p)
            canvas.restore()
            return
        }
        val segs = SmallCaps.segments(r.text)
        // Width of the run at its frozen size, as this device measures it.
        var measured = 0f
        for (sg in segs) measured += p.measureText(sg.text) * st.sizeMm * sg.scale / PaintMeasurer.REF_SIZE
        val fx = fit(measured, r.width)
        var x = r.x.toFloat()
        for (sg in segs) {
            val k = st.sizeMm * sg.scale / PaintMeasurer.REF_SIZE
            canvas.save()
            canvas.translate(x, r.baseline.toFloat())
            canvas.scale(k * fx, k)
            canvas.drawText(sg.text, 0f, 0f, p)
            canvas.restore()
            x += p.measureText(sg.text) * k * fx
        }
    }

    /** Horizontal scale that makes [measured] match the frozen [width]; 1 when they already agree. */
    private fun fit(measured: Float, width: Double): Float =
        if (measured <= 0f || abs(measured - width) < 0.001) 1f else (width / measured).toFloat()
}
