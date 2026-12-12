package app.gumpaper.text.layout

import app.gumpaper.text.ScriptureItem
import java.awt.Color
import java.awt.Font
import java.awt.RenderingHints
import java.awt.font.FontRenderContext
import java.awt.font.TextAttribute
import java.awt.geom.AffineTransform
import java.awt.image.BufferedImage
import java.io.File
import javax.imageio.ImageIO

/** Every character is half an em wide: simple, exact arithmetic for tests. */
object FixedMeasurer : TextMeasurer {
    override fun advance(text: String, font: FontRef, sizeMm: Float) = text.length * sizeMm * 0.5
}

/** Where the bundled fonts live (packaged as Android assets). */
const val FONT_DIR = "ink/src/main/assets/fonts/"

/** Repository root (tests run with the module as working directory). */
val repoRoot: File = generateSequence(File("").absoluteFile) { it.parentFile }.first { File(it, "settings.gradle.kts").exists() }

/**
 * Measures with the bundled font files through AWT, close to what Android measures, so the
 * typesetter can be looked at on real text without a device. Lengths in mm, 1 unit = 1 mm.
 */
object AwtMeasurer : TextMeasurer {
    private val frc = FontRenderContext(AffineTransform(), true, true)
    private val base = HashMap<String, Font>()

    fun font(ref: FontRef, sizeMm: Float): Font {
        val face = BundledFonts.face(ref.family)
        val f = base.getOrPut(face.file(ref.italic)) { Font.createFont(Font.TRUETYPE_FONT, File(repoRoot, FONT_DIR + face.file(ref.italic))) }
        val attrs = HashMap<TextAttribute, Any>()
        attrs[TextAttribute.SIZE] = sizeMm
        attrs[TextAttribute.WEIGHT] = when { ref.weight >= 700 -> TextAttribute.WEIGHT_BOLD; ref.weight >= 600 -> TextAttribute.WEIGHT_DEMIBOLD; ref.weight >= 500 -> TextAttribute.WEIGHT_MEDIUM; else -> TextAttribute.WEIGHT_REGULAR }
        return f.deriveFont(attrs)
    }

    override fun advance(text: String, font: FontRef, sizeMm: Float): Double =
        font(font, sizeMm).getStringBounds(text, frc).width

    override fun capHeight(font: FontRef, sizeMm: Float): Double =
        -font(font, sizeMm).createGlyphVector(frc, "H").visualBounds.y
}

/** Draws a layout band to a PNG (for looking at, not for asserting). */
fun renderPng(l: FrozenLayout, top: Double, height: Double, out: File, pxPerMm: Double = 8.0) {
    val img = BufferedImage((l.widthMm * pxPerMm).toInt(), (height * pxPerMm).toInt(), BufferedImage.TYPE_INT_RGB)
    val g = img.createGraphics()
    g.color = Color(0xFBF7EC); g.fillRect(0, 0, img.width, img.height)
    g.setRenderingHint(RenderingHints.KEY_TEXT_ANTIALIASING, RenderingHints.VALUE_TEXT_ANTIALIAS_ON)
    g.setRenderingHint(RenderingHints.KEY_FRACTIONALMETRICS, RenderingHints.VALUE_FRACTIONALMETRICS_ON)
    g.scale(pxPerMm, pxPerMm); g.translate(0.0, -top)
    for (i in l.linesIn(top, top + height)) {
        val ln = l.lines[i]
        for (r in ln.firstRun until ln.firstRun + ln.runCount) {
            val run = l.runs[r]
            val st = l.styles[run.style]
            g.color = when (st.role) { ColorRole.CHRIST -> Color(0xA0281E); ColorRole.VERSE_NUMBER -> Color(0x8A7A60); ColorRole.HEADING -> Color(0x2E3A4A); ColorRole.CHAPTER_NUMBER -> Color(0x7A3B2E); else -> Color(0x222222) }
            if (st.smallCaps) {
                var x = run.x
                for (seg in SmallCaps.segments(run.text)) {
                    val f = AwtMeasurer.font(st.font, st.sizeMm * seg.scale); g.font = f
                    g.drawString(seg.text, x.toFloat(), run.baseline.toFloat())
                    x += AwtMeasurer.advance(seg.text, st.font, st.sizeMm * seg.scale)
                }
            } else {
                g.font = AwtMeasurer.font(st.font, st.sizeMm); g.drawString(run.text, run.x.toFloat(), run.baseline.toFloat())
            }
        }
    }
    g.dispose()
    out.parentFile.mkdirs(); ImageIO.write(img, "png", out)
}

object Samples {
    /** Psalm 23:1-4 shaped like the package (poetry, small caps, heading, superscription). */
    val psalm23 = """[{"k":"h","kind":"section","t":"The Lord Is My Shepherd"},{"k":"h","kind":"superscription","t":"A Psalm of David."},
        {"k":"v","v":1,"plain":"The LORD is my shepherd; I shall not want.","runs":[{"t":"The","br":"p","ind":1},{"t":"Lord","sc":1},{"t":"is my shepherd; I shall not want."}]},
        {"k":"v","v":2,"plain":"He makes me lie down in green pastures. He leads me beside still waters.","runs":[{"t":"He makes me lie down in green pastures.","br":"l","ind":2},{"t":"He leads me beside still waters.","br":"l","ind":1}],"notes":[{"w":13,"a":"d","t":"x"}]},
        {"k":"v","v":3,"plain":"He restores my soul. He leads me in paths of righteousness for his name’s sake.","runs":[{"t":"He restores my soul.","br":"l","ind":2},{"t":"He leads me in paths of righteousness","br":"l","ind":1},{"t":"for his name’s sake.","br":"l","ind":2}],"xrefs":[{"w":0,"a":"e","refs":["Psalm 19:7"]}]},
        {"k":"v","v":4,"plain":"Even though I walk through the valley of the shadow of death, I will fear no evil, for you are with me; your rod and your staff, they comfort me.","runs":[{"t":"Even though I walk through the valley of the shadow of death,","br":"p","ind":1},{"t":"I will fear no evil,","br":"l","ind":2},{"t":"for you are with me;","br":"l","ind":1},{"t":"your rod and your staff,","br":"l","ind":2},{"t":"they comfort me.","br":"l","ind":2}]}]"""

    val prose = """[{"k":"h","kind":"section","t":"The Beatitudes"},
        {"k":"v","v":1,"plain":"Seeing the crowds, he went up on the mountain, and when he sat down, his disciples came to him.","runs":[{"t":"Seeing the crowds, he went up on the mountain, and when he sat down, his disciples came to him.","br":"p"}]},
        {"k":"v","v":2,"plain":"And he opened his mouth and taught them, saying:","runs":[{"t":"And he opened his mouth and taught them, saying:","br":"p"}]},
        {"k":"v","v":3,"plain":"“Blessed are the poor in spirit, for theirs is the kingdom of heaven.","runs":[{"t":"“Blessed are the poor in spirit, for theirs is the kingdom of heaven.","br":"p","red":1}]},
        {"k":"v","v":4,"plain":"“Blessed are those who mourn, for they shall be comforted—indeed comforted.","runs":[{"t":"“Blessed are those who mourn, for they shall be comforted—","red":1},{"t":"indeed comforted.","nsp":1,"red":1}]},
        {"k":"v","v":5,"plain":"Selah","runs":[{"t":"Selah","al":"r","i":1}]}]"""

    fun chapter(n: Int, json: String) = BibleTypesetter.Chapter(n, ScriptureItem.parseChapter(json))
}
