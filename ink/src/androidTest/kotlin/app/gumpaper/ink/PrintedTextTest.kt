package app.gumpaper.ink

// Spec: ENG-10, ENG-01

import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.Typeface
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import app.gumpaper.core.MmRect
import app.gumpaper.ink.text.AndroidFonts
import app.gumpaper.ink.text.BibleArt
import app.gumpaper.ink.text.PaintMeasurer
import app.gumpaper.ink.text.PrintedText
import app.gumpaper.ink.text.TextColours
import app.gumpaper.text.ScriptureItem
import app.gumpaper.text.layout.BibleBinding
import app.gumpaper.text.layout.BibleTypesetter
import app.gumpaper.text.layout.ColorRole
import app.gumpaper.text.layout.FontRef
import app.gumpaper.text.layout.FrozenLayout
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith

/** The bundled fonts load, the typesetter measures with them, and frozen text draws where it was placed. */
@RunWith(AndroidJUnit4::class)
class PrintedTextTest {
    private val ctx = InstrumentationRegistry.getInstrumentation().targetContext
    private val fonts = AndroidFonts(ctx.assets)
    private val items = """[{"k":"h","kind":"section","t":"The Lord Is My Shepherd"},
        {"k":"v","v":1,"plain":"The LORD is my shepherd; I shall not want.","runs":[{"t":"The","br":"p","ind":1},{"t":"Lord","sc":1},{"t":"is my shepherd; I shall not want."}]},
        {"k":"v","v":2,"plain":"He makes me lie down in green pastures. He leads me beside still waters.","runs":[{"t":"He makes me lie down in green pastures.","br":"l","ind":2},{"t":"He leads me beside still waters.","br":"l","ind":1}]},
        {"k":"v","v":3,"plain":"Seeing the crowds, he went up on the mountain, and when he sat down, his disciples came to him and he opened his mouth and taught them.","runs":[{"t":"Seeing the crowds, he went up on the mountain, and when he sat down, his disciples came to him and he opened his mouth and taught them.","br":"p","red":1}]}]"""

    private fun layout(b: BibleBinding = BibleBinding(columnWidthMm = 80.0, redLetters = true)): FrozenLayout =
        BibleTypesetter(b, PaintMeasurer(fonts)).typeset(listOf(BibleTypesetter.Chapter(23, ScriptureItem.parseChapter(items))))

    @Test fun bundledFontsLoadAndDifferFromTheSystemFont() {
        val garamond = fonts.paint(FontRef("eb-garamond"), 100f).measureText("Shepherd of Israel")
        val literata = fonts.paint(FontRef("literata"), 100f).measureText("Shepherd of Israel")
        val system = Paint().apply { typeface = Typeface.DEFAULT; textSize = 100f }.measureText("Shepherd of Israel")
        assertNotEquals(garamond, system, 1f)
        assertNotEquals(garamond, literata, 1f)
        // Weight instancing works on the variable font.
        assertNotEquals(garamond, fonts.paint(FontRef("eb-garamond", 700), 100f).measureText("Shepherd of Israel"), 0.5f)
    }

    @Test fun frozenTextDrawsInsideItsColumnInItsColours() {
        val b = BibleBinding(columnWidthMm = 80.0, redLetters = true)
        val l = layout(b)
        val pxPerMm = 8.0
        val bmp = Bitmap.createBitmap((l.widthMm * pxPerMm).toInt(), (l.heightMm * pxPerMm).toInt(), Bitmap.Config.ARGB_8888)
        val canvas = Canvas(bmp)
        canvas.scale(pxPerMm.toFloat(), pxPerMm.toFloat())
        val colours = TextColours()
        BibleArt(PrintedText(l, fonts, colours), Color.WHITE).let {
            val all = MmRect(0.0, 0.0, l.widthMm, l.heightMm)
            it.drawPaper(canvas, all, pxPerMm); it.drawPrinted(canvas, all, pxPerMm)
        }
        var dark = 0; var outside = 0; var red = 0
        val right = ((b.marginLeftMm + b.columnWidthMm + 0.5) * pxPerMm).toInt()
        for (y in 0 until bmp.height) for (x in 0 until bmp.width) {
            val c = bmp.getPixel(x, y)
            if (Color.red(c) + Color.green(c) + Color.blue(c) < 300) { dark++; if (x > right) outside++ }
            if (Color.red(c) > 120 && Color.green(c) < 80 && Color.blue(c) < 80) red++
        }
        assertTrue("text drawn: $dark", dark > 2000)
        assertEquals("nothing past the column", 0, outside)
        assertTrue("words of Christ in red: $red", red > 200)
        // Every word was measured by the same fonts the same way, so none needs fitting.
        val m = PaintMeasurer(fonts)
        for (r in l.runs.filter { !l.styles[it.style].smallCaps && it.text.isNotEmpty() }) {
            val st = l.styles[r.style]
            assertEquals(r.text, r.width, m.advance(r.text, st.font, st.sizeMm), 0.002)
        }
        assertTrue(l.runs.any { l.styles[it.style].role == ColorRole.CHAPTER_NUMBER })
    }
}
