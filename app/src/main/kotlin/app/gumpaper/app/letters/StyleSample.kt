package app.gumpaper.app.letters

import android.annotation.SuppressLint
import android.content.Context
import android.graphics.Canvas
import android.graphics.Paint
import android.view.View
import app.gumpaper.app.pictures.LetterArt
import app.gumpaper.app.ui.Ui
import app.gumpaper.core.model.LetterStyle
import app.gumpaper.core.model.LetterTreatment
import app.gumpaper.text.layout.BibleBinding
import app.gumpaper.text.layout.BundledFonts

/** A lettering style shown as it prints, on a slip of paper. */
@SuppressLint("ViewConstructor")
class StyleSample(context: Context, private val art: LetterArt, private val style: () -> LetterStyle, private val word: String = "Aa", private val caption: String? = null, onPick: () -> Unit) : View(context) {
    var on = false
        set(v) { if (field != v) { field = v; invalidate() } }
    private val edge = Paint(Paint.ANTI_ALIAS_FLAG).apply { this.style = Paint.Style.STROKE }
    private val fill = Paint(Paint.ANTI_ALIAS_FLAG)
    private val text = Paint(Paint.ANTI_ALIAS_FLAG).apply { typeface = Ui.font(context); textSize = Ui.dp(context, 12f); textAlign = Paint.Align.CENTER; color = Ui.INK }

    init { contentDescription = caption ?: name(style()); tooltipText = contentDescription; isClickable = true; setOnClickListener { onPick() } }

    override fun onMeasure(w: Int, h: Int) = setMeasuredDimension(resolveSize(Ui.dp(context, 60f).toInt(), w), resolveSize(Ui.dp(context, 48f).toInt(), h))

    override fun onDraw(c: Canvas) {
        val st = style(); val m = Ui.dp(context, 3f); val r = Ui.dp(context, 12f)
        val foot = if (caption == null) height - m else height - Ui.dp(context, 22f)
        fill.color = paperFor(st); c.drawRoundRect(m, m, width - m, foot, r, r, fill)
        edge.color = if (on) Ui.ACCENT else Ui.palette.line; edge.strokeWidth = Ui.dp(context, if (on) 2.5f else 1f)
        c.drawRoundRect(m, m, width - m, foot, r, r, edge)
        art.drawSample(c, art.sample(st, word), m * 3, m * 2, width - m * 3, foot - m, paperFor(st))
        if (caption != null) {
            // A long name keeps to its own cell.
            text.textScaleX = 1f; text.textScaleX = minOf(1f, (width - 2f) / text.measureText(caption))
            c.drawText(caption, width / 2f, height - Ui.dp(context, 6f), text)
        }
    }

    companion object {
        /** What a sample is shown on: paper, or leather for foil and dark card for light letters. */
        fun paperFor(s: LetterStyle): Int = when {
            s.treatment == LetterTreatment.FOIL -> 0xFF4A3527.toInt()
            s.treatment.coloured && !BibleBinding.dark(s.argb) -> 0xFF39414D.toInt()
            s.treatment == LetterTreatment.STITCHED -> 0xFFE4D6BC.toInt()
            else -> 0xFFF6F0E2.toInt()
        }

        fun name(t: LetterTreatment) = when (t) {
            LetterTreatment.PRINTED -> "Printed"; LetterTreatment.FOIL -> "Foil"; LetterTreatment.EMBOSSED -> "Embossed"
            LetterTreatment.DEBOSSED -> "Debossed"; LetterTreatment.STITCHED -> "Stitched"
        }

        fun name(s: LetterStyle): String = "${name(s.treatment)}, ${BundledFonts.face(s.family).displayName}, %.0f pt".format(s.sizeMm / LetterEditor.PT_MM)
    }
}

/** The colour of the letters under the cursor, as a dot that opens the swatch box. */
@SuppressLint("ViewConstructor")
class ColourDot(context: Context, onTap: () -> Unit) : View(context) {
    var argb = 0
        set(v) { if (field != v) { field = v; invalidate() } }
    private val fill = Paint(Paint.ANTI_ALIAS_FLAG)
    private val edge = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.STROKE; strokeWidth = Ui.dp(context, 1.5f); color = Ui.palette.line }
    init { contentDescription = "Colour"; tooltipText = "Colour"; isClickable = true; setOnClickListener { onTap() } }
    override fun onMeasure(w: Int, h: Int) = Ui.dp(context, 48f).toInt().let { setMeasuredDimension(it, it) }
    override fun onDraw(c: Canvas) {
        fill.color = argb or 0xFF000000.toInt()
        c.drawCircle(width / 2f, height / 2f, width * 0.31f, fill); c.drawCircle(width / 2f, height / 2f, width * 0.31f, edge)
    }
}
