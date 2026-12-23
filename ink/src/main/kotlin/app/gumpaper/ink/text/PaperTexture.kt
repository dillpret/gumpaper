package app.gumpaper.ink.text

import android.graphics.Bitmap
import android.graphics.BitmapShader
import android.graphics.Matrix
import android.graphics.Paint
import android.graphics.Shader
import kotlin.math.abs
import kotlin.random.Random

/**
 * Faint paper textures chosen at binding (CREATE-08): a tiling grain fixed to the paper, so it
 * scrolls with the page and lines up across tiles. "smooth" has none.
 */
object PaperTexture {
    val KINDS = listOf("smooth" to "Smooth", "vellum" to "Vellum", "laid" to "Laid", "linen" to "Linen")

    private const val SIZE = 128
    /** Millimetres per texel; one tile of grain is 25.6 mm square. */
    private const val MM_PER_TEXEL = 0.2f
    private val bitmaps = HashMap<String, Bitmap>()

    private fun bitmap(kind: String): Bitmap? = if (kind == "smooth" || kind.isEmpty()) null else synchronized(bitmaps) {
        bitmaps.getOrPut(kind) {
            val r = Random(kind.hashCode())
            val px = IntArray(SIZE * SIZE)
            for (y in 0 until SIZE) for (x in 0 until SIZE) {
                // Signed darkness: positive darkens, negative lightens; kept within a few percent.
                val v = when (kind) {
                    "vellum" -> (r.nextFloat() - 0.5f) * 0.10f
                    "laid" -> (if (y % 4 == 0) 0.05f else 0f) + (if (x % 64 == 0) 0.035f else 0f) + (r.nextFloat() - 0.5f) * 0.04f
                    "linen" -> (if (x % 3 == 0) 0.035f else 0f) + (if (y % 3 == 0) 0.035f else 0f) + (r.nextFloat() - 0.5f) * 0.05f
                    else -> 0f
                }
                val a = (abs(v) * 255).toInt().coerceIn(0, 255)
                px[y * SIZE + x] = (a shl 24) or (if (v > 0) 0x3A2E1E else 0xFFFFFF)
            }
            Bitmap.createBitmap(px, SIZE, SIZE, Bitmap.Config.ARGB_8888)
        }
    }

    /**
     * A paint that draws [kind]'s grain. Pass [pxPerUnitMm] = 1 for a canvas in millimetres, or the
     * pixels per millimetre of a pixel canvas whose paper origin is at ([originX], [originY]).
     * Null for smooth paper.
     */
    fun paint(kind: String, pxPerUnitMm: Float = 1f, originX: Float = 0f, originY: Float = 0f): Paint? {
        val b = bitmap(kind) ?: return null
        val m = Matrix().apply { setScale(MM_PER_TEXEL * pxPerUnitMm, MM_PER_TEXEL * pxPerUnitMm); postTranslate(originX, originY) }
        return Paint(Paint.FILTER_BITMAP_FLAG).apply {
            shader = BitmapShader(b, Shader.TileMode.REPEAT, Shader.TileMode.REPEAT).apply { setLocalMatrix(m) }
        }
    }
}
