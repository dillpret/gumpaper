package app.gumpaper.ink.text

import android.content.res.AssetManager
import android.graphics.Paint
import android.graphics.Rect
import android.graphics.Typeface
import app.gumpaper.text.layout.BundledFonts
import app.gumpaper.text.layout.FontRef
import app.gumpaper.text.layout.TextMeasurer
import java.util.concurrent.ConcurrentHashMap

/**
 * The bundled font files (repository `fonts/`, packaged as assets under `fonts/`) as Android
 * typefaces. Variable fonts are instanced by weight; never a system font (ENG-10).
 */
class AndroidFonts(private val assets: AssetManager) {
    private val cache = ConcurrentHashMap<FontRef, Typeface>()

    fun typeface(ref: FontRef): Typeface = cache.getOrPut(ref) {
        val face = BundledFonts.face(ref.family)
        Typeface.Builder(assets, "fonts/" + face.file(ref.italic, ref.weight))
            .apply { if (face.variable) setFontVariationSettings("'wght' ${ref.weight}") }
            .setWeight(ref.weight)
            .setItalic(ref.italic)
            .build() ?: error("could not load font ${face.file(ref.italic, ref.weight)}")
    }

    /** A paint set up for scalable text: no hinting, linear metrics, subpixel positions. */
    fun paint(ref: FontRef, sizeMm: Float): Paint = Paint(Paint.ANTI_ALIAS_FLAG or Paint.LINEAR_TEXT_FLAG or Paint.SUBPIXEL_TEXT_FLAG).apply {
        typeface = typeface(ref)
        textSize = sizeMm
        hinting = Paint.HINTING_OFF
    }
}

/**
 * Measures with the bundled fonts at a large reference size and scales down, so widths are
 * exactly proportional to size (the typesetter works in millimetres).
 */
class PaintMeasurer(private val fonts: AndroidFonts) : TextMeasurer {
    private val paints = HashMap<FontRef, Paint>()
    private val bounds = Rect()

    private fun paint(ref: FontRef) = paints.getOrPut(ref) { fonts.paint(ref, REF_SIZE) }

    override fun advance(text: String, font: FontRef, sizeMm: Float): Double =
        paint(font).measureText(text).toDouble() * sizeMm / REF_SIZE

    override fun capHeight(font: FontRef, sizeMm: Float): Double {
        paint(font).getTextBounds("H", 0, 1, bounds)
        return -bounds.top.toDouble() * sizeMm / REF_SIZE
    }

    companion object {
        /** Reference text size: measuring and drawing happen at this size, then scale. */
        const val REF_SIZE = 200f
    }
}
