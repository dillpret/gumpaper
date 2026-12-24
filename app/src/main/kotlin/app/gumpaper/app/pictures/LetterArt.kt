package app.gumpaper.app.pictures

import android.graphics.BlurMaskFilter
import android.graphics.Canvas
import android.graphics.DashPathEffect
import android.graphics.LinearGradient
import android.graphics.Paint
import android.graphics.Path
import android.graphics.Shader
import app.gumpaper.core.Id
import app.gumpaper.core.MmRect
import app.gumpaper.core.model.Finish
import app.gumpaper.core.model.LetterStyle
import app.gumpaper.core.model.LetterTreatment
import app.gumpaper.core.model.PastedText
import app.gumpaper.ink.ShineArt
import app.gumpaper.ink.text.AndroidFonts
import app.gumpaper.ink.text.LetterShapes
import app.gumpaper.ink.text.PaintMeasurer
import app.gumpaper.ink.text.PrintedText
import app.gumpaper.ink.text.TextColours
import app.gumpaper.text.layout.BibleBinding
import app.gumpaper.text.layout.FrozenLayout
import app.gumpaper.text.letter.LetterSetting
import app.gumpaper.text.letter.LetterTypesetter
import app.gumpaper.text.letter.Lettering
import app.gumpaper.text.paste.TypedText
import kotlin.math.max

/**
 * Lettering as it is seen (LETTER-02, LETTER-04): printed, in foil, pressed or stitched, from its
 * stored layout alone (LETTER-07). Page tiles, the bag, a piece in the hand and export all draw it
 * here, on any thread. Nothing moves, so it costs a scroll nothing; how foil catches a moving
 * light is marked apart ([drawShine]).
 */
class LetterArt(val fonts: AndroidFonts, private val stored: (Id) -> PastedText?) {
    /** One piece of lettering ready to draw. */
    inner class Piece(val lettering: Lettering) {
        val shapes = LetterShapes(lettering.layout, fonts)
        internal val printed by lazy { PrintedText(lettering.layout, fonts, TextColours()) }
        val style: LetterStyle get() = lettering.setting.style
        val foil get() = style.treatment == LetterTreatment.FOIL
    }

    private val pieces = object : LinkedHashMap<Id, Piece>(64, 0.75f, true) {
        override fun removeEldestEntry(e: MutableMap.MutableEntry<Id, Piece>?) = size > KEEP
    }

    /** The lettering stored as [id], or null when it is not there. */
    fun of(id: Id): Piece? {
        synchronized(pieces) { pieces[id] }?.let { return it }
        val t = stored(id) ?: return null
        val p = Piece(Lettering(TypedText.decode(t.content), LetterSetting.decode(t.look), FrozenLayout.decode(t.layout)))
        return synchronized(pieces) { pieces.getOrPut(id) { p } }
    }

    /** Lettering named [id] that is kept somewhere else (on the bag): [words] is it. */
    fun of(id: Id, words: () -> Lettering): Piece = synchronized(pieces) { pieces[id] } ?: keep(id, words())

    /** Hands over lettering just set, so it draws before it is saved. */
    fun keep(id: Id, l: Lettering): Piece = Piece(l).also { synchronized(pieces) { pieces[id] = it } }

    /** Sets words. Only ever for the owner's own edit; what is stored is never set again (LETTER-07). */
    fun set(text: TypedText, setting: LetterSetting): Lettering = synchronized(setter) { setter.set(text, setting) }
    private val setter = LetterTypesetter(PaintMeasurer(fonts))

    /**
     * Draws [p] on [c], whose units are its own millimetres at [k] device pixels each, where it
     * meets [region]. [behindArgb] is the colour of what it lies on, which a blind press is made
     * of; null leaves what is there showing through (leather, cloth).
     */
    fun draw(c: Canvas, p: Piece, k: Double, region: MmRect, behindArgb: Int?, darkBehind: Boolean) {
        val t = p.style.treatment
        if (t == LetterTreatment.PRINTED) { p.printed.draw(c, region); return }
        val s = p.shapes
        val fine = Paint(Paint.ANTI_ALIAS_FLAG)
        s.wordsIn(region.minX, region.minY, region.maxX, region.maxY) { i ->
            val st = s.layout.styles[s.layout.runs[i].style]; val path = s.path(i)
            // How deep the press goes, never thinner than a pixel nor a chisel's cut in small print.
            val d = max((st.sizeMm * 0.03f).coerceIn(0.1f, 0.42f), (0.7 / k).toFloat())
            when (t) {
                LetterTreatment.PRINTED -> Unit
                LetterTreatment.FOIL -> foil(c, path, st.argb ?: p.style.argb, s.layout.runs[i].baseline.toFloat(), st.sizeMm, d * 0.55f, fine)
                LetterTreatment.EMBOSSED -> press(c, path, d, up = true, behindArgb, darkBehind, fine)
                LetterTreatment.DEBOSSED -> press(c, path, d, up = false, behindArgb, darkBehind, fine)
                LetterTreatment.STITCHED -> stitch(c, path, st.argb ?: p.style.argb, st.sizeMm, k, fine)
            }
        }
    }

    /** Marks how the letters of [p] catch the light: leaf as metal does, any others hide what shines beneath them. */
    fun drawShine(c: Canvas, p: Piece, art: ShineArt) {
        for (i in p.shapes.layout.runs.indices) art.surface(c, p.shapes.path(i), if (p.foil) Finish.METALLIC else Finish.MATTE)
    }

    /** Metal leaf: bands of light and shade across the slant of the letters, set just into what it lies on. */
    private fun foil(c: Canvas, path: Path, argb: Int, baseline: Float, size: Float, d: Float, p: Paint) {
        // The pressed edge: a dark lip on the lit side, a bright one opposite.
        p.shader = null
        p.color = 0x70000000; c.save(); c.translate(-d * 0.6f, -d); c.drawPath(path, p); c.restore()
        p.color = 0x66FFFFFF; c.save(); c.translate(d * 0.6f, d); c.drawPath(path, p); c.restore()
        p.color = -1
        // Bands lie at one slant over the whole piece, so words gleam as one sheet of leaf.
        val h = size * 1.15f
        p.shader = LinearGradient(0f, baseline - h, h * 0.55f, baseline + h * 0.35f,
            intArrayOf(mix(argb, 0, 0.30f), mix(argb, 0, 0.05f), mix(argb, 0xFFFFFF, 0.38f), mix(argb, 0xFFFFFF, 0.82f), mix(argb, 0xFFFFFF, 0.30f), argb or OPAQUE, mix(argb, 0, 0.34f)),
            floatArrayOf(0f, 0.2f, 0.4f, 0.48f, 0.57f, 0.76f, 1f), Shader.TileMode.MIRROR)
        c.drawPath(path, p)
        p.shader = null
    }

    /** Raised ([up]) or pressed in, with no colour but light and shade from the top left. */
    private fun press(c: Canvas, path: Path, d: Float, up: Boolean, behindArgb: Int?, dark: Boolean, p: Paint) {
        val light = if (dark) 0x8CFFFFFF.toInt() else 0xD8FFFFFF.toInt(); val shade = if (dark) 0xB0000000.toInt() else if (up) 0xB0301E10.toInt() else 0x80301E10.toInt()
        p.shader = null
        if (behindArgb != null) { p.color = behindArgb or OPAQUE; c.drawPath(path, p) }
        // On dark leather or cloth the raised face, rubbed by the press, is a shade lighter.
        if (up && dark) { p.color = 0x20FFFFFF; c.drawPath(path, p) }
        // The slope outside the letters (raised) or the well inside them (pressed in).
        c.save()
        if (up) c.clipOutPath(path) else c.clipPath(path)
        p.maskFilter = BlurMaskFilter(d * 0.8f, BlurMaskFilter.Blur.NORMAL)
        if (up) {
            p.color = shade; c.save(); c.translate(d * 0.7f, d); c.drawPath(path, p); c.restore()
            p.color = light; c.save(); c.translate(-d * 0.5f, -d * 0.7f); c.drawPath(path, p); c.restore()
        } else {
            p.maskFilter = null
            p.color = if (dark) 0x50000000 else 0x24301E10; c.drawPath(path, p)
            p.style = Paint.Style.STROKE; p.strokeWidth = d * 2.4f; p.maskFilter = BlurMaskFilter(d * 0.7f, BlurMaskFilter.Blur.NORMAL)
            p.color = shade; c.save(); c.translate(d * 0.6f, d * 0.8f); c.drawPath(path, p); c.restore()
            p.style = Paint.Style.FILL
        }
        p.maskFilter = null
        c.restore()
        // The far lip catches the light of a well; a raised face has a soft crown.
        c.save()
        if (up) {
            c.clipPath(path); p.style = Paint.Style.STROKE; p.strokeWidth = d * 1.6f; p.maskFilter = BlurMaskFilter(d * 0.6f, BlurMaskFilter.Blur.NORMAL)
            p.color = light; c.save(); c.translate(d * 0.5f, d * 0.6f); c.drawPath(path, p); c.restore()
            p.color = if (dark) 0x70000000 else 0x3C301E10; c.save(); c.translate(-d * 0.5f, -d * 0.6f); c.drawPath(path, p); c.restore()
            p.style = Paint.Style.FILL; p.maskFilter = null
        } else { c.clipOutPath(path); p.color = light; c.translate(d * 0.55f, d * 0.75f); c.drawPath(path, p) }
        c.restore()
    }

    /** Letters cut from felt and sewn down: a running stitch just inside the edge of each. */
    private fun stitch(c: Canvas, path: Path, argb: Int, size: Float, k: Double, p: Paint) {
        val w = max((size * 0.019f).coerceIn(0.1f, 0.4f), (0.55 / k).toFloat()); val step = w * 6.4f
        p.shader = null
        // The felt stands a little off what it is sewn to.
        p.maskFilter = BlurMaskFilter(size * 0.03f, BlurMaskFilter.Blur.NORMAL)
        p.color = 0x70000000; c.save(); c.translate(size * 0.012f, size * 0.03f); c.drawPath(path, p); c.restore()
        p.maskFilter = null
        p.color = argb or OPAQUE; c.drawPath(path, p)
        // Only what falls inside the letter shows, so narrow strokes keep one clean row on each side.
        c.save(); c.clipPath(path)
        p.style = Paint.Style.STROKE; p.strokeCap = Paint.Cap.BUTT; p.strokeJoin = Paint.Join.ROUND
        p.strokeWidth = w * 1.6f; p.color = mix(argb, 0, 0.22f); c.drawPath(path, p)
        p.pathEffect = DashPathEffect(floatArrayOf(step * 0.62f, step * 0.38f), 0f)
        p.strokeWidth = w * 3.6f; p.color = mix(argb, 0xFFFFFF, 0.62f)
        // A band inside the edge: the dashes, less the rim that covers their outer half.
        c.drawPath(path, p)
        p.pathEffect = null; p.strokeWidth = w * 1.7f; p.color = argb or OPAQUE; c.drawPath(path, p)
        c.restore()
        p.style = Paint.Style.FILL; p.strokeCap = Paint.Cap.ROUND
    }

    private val samples = HashMap<Pair<LetterStyle, String>, Piece>()
    /** [word] in [style], to show the style by. */
    fun sample(style: LetterStyle, word: String): Piece = synchronized(samples) {
        if (samples.size > 200) samples.clear()
        samples.getOrPut(style to word) { Piece(set(TypedText(listOf(TypedText.Paragraph(listOf(TypedText.Run(word))))), LetterSetting(style))) }
    }

    /** Draws sample [p] on canvas [c] as large as fits the box, in the middle of it. */
    fun drawSample(c: Canvas, p: Piece, left: Float, top: Float, right: Float, bottom: Float, behindArgb: Int?, most: Float = Float.MAX_VALUE) {
        val l = p.lettering; val size = p.style.sizeMm
        // Only the letters count, not the room above and below their line.
        val k = minOf((right - left) / l.widthMm.toFloat(), (bottom - top) / (size * 0.95f), most)
        c.save()
        c.translate((left + right) / 2 - l.widthMm.toFloat() * k / 2, (top + bottom) / 2 - l.heightMm.toFloat() * k / 2); c.scale(k, k)
        draw(c, p, k.toDouble(), MmRect(-1e3, -1e3, 1e3, 1e3), behindArgb, behindArgb?.let(BibleBinding::dark) ?: true)
        c.restore()
    }

    /** The shadow of lettering held in the hand: its letters', not its box's. */
    fun drawLift(c: Canvas, p: Piece, argb: Int, blurMm: Float) {
        val paint = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = argb; maskFilter = BlurMaskFilter(blurMm, BlurMaskFilter.Blur.NORMAL) }
        for (i in p.lettering.layout.runs.indices) c.drawPath(p.shapes.path(i), paint)
    }

    companion object {
        private const val KEEP = 400
        private const val OPAQUE = 0xFF000000.toInt()

        fun mix(a: Int, b: Int, t: Float): Int {
            fun ch(s: Int) = (((a shr s) and 255) * (1 - t) + ((b shr s) and 255) * t).toInt().coerceIn(0, 255)
            return OPAQUE or (ch(16) shl 16) or (ch(8) shl 8) or ch(0)
        }

        /** What a style's letters look like while they are typed: a blind press has no colour, so it takes a deeper shade of its paper. */
        fun typingArgb(style: LetterStyle, own: Int?, behindArgb: Int): Int =
            if (style.treatment.coloured) (own ?: style.argb) or OPAQUE else mix(behindArgb, if (BibleBinding.dark(behindArgb)) 0xFFFFFF else 0, 0.45f)
    }
}
