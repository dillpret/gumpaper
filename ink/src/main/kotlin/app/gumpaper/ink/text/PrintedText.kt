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
    private val paints = ThreadLocal.withInitial { HashMap<Long, Paint>() }

    private fun paint(style: Int, scale: Float): Paint {
        val key = (style.toLong() shl 32) or scale.toRawBits().toLong().and(0xFFFF_FFFFL)
        return paints.get()!!.getOrPut(key) {
            val st = layout.styles[style]
            fonts.paint(st.font, st.sizeMm * scale).apply { color = colours.of(st.role) }
        }
    }

    fun draw(canvas: Canvas, local: MmRect) {
        for (li in layout.linesIn(local.top - 20.0, local.bottom + 20.0)) {
            val ln = layout.lines[li]
            for (ri in ln.firstRun until ln.firstRun + ln.runCount) {
                val r = layout.runs[ri]
                if (r.x > local.right || r.x + r.width < local.left) continue
                drawRun(canvas, r)
            }
        }
    }

    private fun drawRun(canvas: Canvas, r: FrozenLayout.PlacedRun) {
        val st = layout.styles[r.style]
        if (!st.smallCaps) {
            val p = paint(r.style, 1f)
            val measured = p.measureText(r.text)
            p.textScaleX = fit(measured, r.width)
            canvas.drawText(r.text, r.x.toFloat(), r.baseline.toFloat(), p)
            return
        }
        val segs = SmallCaps.segments(r.text)
        var total = 0f
        for (s in segs) total += paint(r.style, s.scale).apply { textScaleX = 1f }.measureText(s.text)
        val fx = fit(total, r.width)
        var x = r.x.toFloat()
        for (s in segs) {
            val p = paint(r.style, s.scale)
            p.textScaleX = 1f
            val w = p.measureText(s.text) * fx
            p.textScaleX = fx
            canvas.drawText(s.text, x, r.baseline.toFloat(), p)
            x += w
        }
    }

    /** Horizontal scale that makes [measured] match the frozen [width]; 1 when they already agree. */
    private fun fit(measured: Float, width: Double): Float =
        if (measured <= 0f || abs(measured - width) < 0.001) 1f else (width / measured).toFloat()
}
