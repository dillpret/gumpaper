package app.gumpaper.ink.text

import android.graphics.Matrix
import android.graphics.Paint
import android.graphics.Path
import android.graphics.Region
import app.gumpaper.text.layout.FrozenLayout
import kotlin.math.abs

/**
 * The shapes of a [FrozenLayout]'s letters in its own millimetres (LETTER-04): what lettering
 * covers, where it can be picked up, and what foil, a press or a needle follows. Each word is
 * traced once, when first asked for. Safe to use from several tile threads at once.
 */
class LetterShapes(val layout: FrozenLayout, private val fonts: AndroidFonts) {
    private val paths = arrayOfNulls<Path>(layout.runs.size)
    private val regions = arrayOfNulls<Region>(layout.runs.size)

    /** The outline of word [i], fitted to its frozen place and width as [PrintedText] prints it. */
    fun path(i: Int): Path = paths[i] ?: trace(i).also { paths[i] = it }

    private fun trace(i: Int): Path {
        val r = layout.runs[i]; val st = layout.styles[r.style]
        val p: Paint = fonts.paint(st.font, PaintMeasurer.REF_SIZE).apply { letterSpacing = st.spacing }
        val raw = Path(); p.getTextPath(r.text, 0, r.text.length, 0f, 0f, raw)
        val k = st.sizeMm / PaintMeasurer.REF_SIZE
        val measured = p.measureText(r.text) * k
        val fx = if (measured <= 0f || abs(measured - r.width) < 0.001) 1f else (r.width / measured).toFloat()
        // Parts of one letter overlap in some fonts: joined, so a stitch or an edge never runs through a letter.
        val whole = Path(); if (!whole.op(raw, raw, Path.Op.UNION)) whole.set(raw)
        return whole.apply { transform(Matrix().apply { setScale(k * fx, k); postTranslate(r.x.toFloat(), r.baseline.toFloat()) }) }
    }

    /** Words whose letters may reach the box from ([x0], [y0]) to ([x1], [y1]). */
    inline fun wordsIn(x0: Double, y0: Double, x1: Double, y1: Double, act: (Int) -> Unit) {
        for (li in layout.linesIn(y0 - OVERHANG_MM, y1 + OVERHANG_MM)) {
            val ln = layout.lines[li]
            for (i in ln.firstRun until ln.firstRun + ln.runCount) {
                val r = layout.runs[i]; val over = layout.styles[r.style].sizeMm * 0.4
                if (r.x - over <= x1 && r.x + r.width + over >= x0) act(i)
            }
        }
    }

    /** Whether ([x], [y]) is on a letter itself: there the eraser stops (LETTER-04). */
    fun on(x: Double, y: Double): Boolean {
        wordsIn(x, y, x, y) { i -> if (region(i).contains((x * GRAIN).toInt(), (y * GRAIN).toInt())) return true }
        return false
    }

    /** Whether ([x], [y]) is within [reachMm] of a word, so a finger there means the lettering and not the empty room in its box. */
    fun near(x: Double, y: Double, reachMm: Double): Boolean {
        wordsIn(x - reachMm, y - reachMm, x + reachMm, y + reachMm) { i ->
            val r = layout.runs[i]; val s = layout.styles[r.style].sizeMm
            if (x >= r.x - reachMm && x <= r.x + r.width + reachMm && y >= r.baseline - s * 0.72 - reachMm && y <= r.baseline + s * 0.22 + reachMm) return true
        }
        return false
    }

    private fun region(i: Int): Region = regions[i] ?: Region().apply {
        val p = Path(path(i)).apply { transform(Matrix().apply { setScale(GRAIN, GRAIN) }) }
        setPath(p, WHOLE)
    }.also { regions[i] = it }

    companion object {
        /** How far letters may reach out of their line. */
        const val OVERHANG_MM = 12.0
        /** Steps per millimetre when asking whether a point is on a letter: finer than any nib. */
        private const val GRAIN = 40f
        private val WHOLE = Region(-1_000_000, -1_000_000, 1_000_000, 1_000_000)
    }
}
